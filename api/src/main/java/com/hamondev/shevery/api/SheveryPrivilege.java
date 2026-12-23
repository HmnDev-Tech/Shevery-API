package com.hamondev.shevery.api;

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP_PREFIX;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_API_VERSION;
import static rikka.shizuku.ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_PERMISSION_GRANTED;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_PATCH_VERSION;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_SECONTEXT;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_UID;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SERVER_VERSION;
import static rikka.shizuku.ShizukuApiConstants.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE;
import static rikka.shizuku.ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArraySet;

import moe.shizuku.api.BinderContainer;
import moe.shizuku.server.IShizukuApplication;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.SystemServiceHelper;

/**
 * Native, low-latency Privilege API for Shevery ({@code com.hamondev.shevery.permission.PRIVILEGED_API}).
 * <p>
 * Key features and improvements:
 * <ul>
 *     <li><b>Fast Pull Acquisition ({@link #connectFast(Context)})</b>: Directly pulls the active
 *     server binder from Shevery's provider in a single IPC call without waiting for
 *     {@code IActivityManager} process/UID observers or retry backoffs.</li>
 *     <li><b>One-Shot Fast Execution ({@link #execFast(String[], String[], String, long)})</b>:
 *     Executes short-lived commands over a single flat Parcel transaction with bounded output
 *     ({@link SheveryApiConstants#EXEC_FAST_MAX_OUTPUT_BYTES}) and timeout control (adapted from Nightzuku API).</li>
 *     <li><b>Fine-Grained Capability Inspection ({@link #hasCapability(int)})</b>: Supports checking
 *     capability bitmasks ({@code CAP_SHELL_EXEC}, {@code CAP_BINDER_PROXY}, {@code CAP_USER_SERVICE},
 *     {@code CAP_SYSTEM_PROPS}) adapted from Nightzuku API.</li>
 *     <li><b>Lock-Free Listener Dispatch</b>: Uses {@link CopyOnWriteArraySet} for binder and
 *     permission callbacks instead of a single contended global lock.</li>
 * </ul>
 */
public final class SheveryPrivilege {

    private static final String TAG = "SheveryPrivilege";
    private static final int TRANSACTION_attachApplication_v13 = 18;

    /**
     * Result of a one-shot command executed via {@link #execFast(String[], String[], String, long)}.
     * Adapted from Nightzuku API ({@code NightClient.ExecResult}).
     */
    public static final class ExecResult {
        public final int exitCode;
        public final boolean timedOut;
        @NonNull
        public final byte[] stdout;
        @NonNull
        public final byte[] stderr;

        public ExecResult(int exitCode, boolean timedOut, @Nullable byte[] stdout, @Nullable byte[] stderr) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.stdout = stdout != null ? stdout : new byte[0];
            this.stderr = stderr != null ? stderr : new byte[0];
        }

        @NonNull
        public String getOutputText() {
            return new String(stdout, StandardCharsets.UTF_8);
        }

        @NonNull
        public String getErrorText() {
            return new String(stderr, StandardCharsets.UTF_8);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ExecResult)) return false;
            ExecResult that = (ExecResult) o;
            return exitCode == that.exitCode
                    && timedOut == that.timedOut
                    && Arrays.equals(stdout, that.stdout)
                    && Arrays.equals(stderr, that.stderr);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(exitCode, timedOut);
            result = 31 * result + Arrays.hashCode(stdout);
            result = 31 * result + Arrays.hashCode(stderr);
            return result;
        }
    }

    public interface OnBinderReceivedListener {
        void onBinderReceived();
    }

    public interface OnBinderDeadListener {
        void onBinderDead();
    }

    public interface OnPermissionResultListener {
        void onPermissionResult(int requestCode, int grantResult);
    }

    private static final class ListenerEntry<T> {
        final T listener;
        final Handler handler;

        ListenerEntry(@NonNull T listener, @Nullable Handler handler) {
            this.listener = listener;
            this.handler = handler;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ListenerEntry)) return false;
            ListenerEntry<?> that = (ListenerEntry<?>) o;
            return Objects.equals(listener, that.listener) && Objects.equals(handler, that.handler);
        }

        @Override
        public int hashCode() {
            return Objects.hash(listener, handler);
        }
    }

    private static final CopyOnWriteArraySet<ListenerEntry<OnBinderReceivedListener>> RECEIVED_LISTENERS = new CopyOnWriteArraySet<>();
    private static final CopyOnWriteArraySet<ListenerEntry<OnBinderDeadListener>> DEAD_LISTENERS = new CopyOnWriteArraySet<>();
    private static final CopyOnWriteArraySet<ListenerEntry<OnPermissionResultListener>> PERMISSION_LISTENERS = new CopyOnWriteArraySet<>();
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    public enum State {
        DISCONNECTED, CONNECTING, HANDSHAKING, CONNECTED, RECONNECTING, PERMISSION_REQUIRED, UNAVAILABLE
    }

    /** Local observations only. Each privileged operation is authorized again by the server. */
    public static final class Snapshot {
        public final State state;
        public final long generation;
        public final int uid, protocol, patch, capabilities, supportedCapabilities, features;
        public final long handshakeNanos;
        public final boolean legacy;
        private final String context;
        private final boolean rationale;
        private final Link link;

        private Snapshot(State state, long generation, Link link, Bundle reply, boolean legacy) {
            this.state = state;
            this.generation = generation;
            this.link = link;
            this.legacy = legacy;
            uid = reply == null ? -1 : reply.getInt(BIND_APPLICATION_SERVER_UID, -1);
            protocol = reply == null ? -1 : reply.getInt(BIND_APPLICATION_SERVER_VERSION, -1);
            patch = reply == null ? -1 : reply.getInt(BIND_APPLICATION_SERVER_PATCH_VERSION, -1);
            context = reply == null ? null : reply.getString(BIND_APPLICATION_SERVER_SECONTEXT);
            rationale = reply != null && reply.getBoolean(BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE);
            supportedCapabilities = reply == null ? 0 :
                    reply.getInt(SheveryApiConstants.BIND_APPLICATION_SUPPORTED_CAPABILITIES,
                            reply.containsKey(SheveryApiConstants.BIND_APPLICATION_CAPABILITIES)
                                    ? SheveryApiConstants.MASK_CAPABILITIES : 0)
                            & SheveryApiConstants.MASK_CAPABILITIES;
            features = reply == null ? 0 : reply.getInt(SheveryApiConstants.BIND_APPLICATION_FEATURES)
                    & SheveryApiConstants.FEATURE_BATCH_PROPERTIES;
            capabilities = state == State.CONNECTED && reply != null
                    ? reply.getInt(SheveryApiConstants.BIND_APPLICATION_CAPABILITIES) & supportedCapabilities : 0;
            handshakeNanos = link == null || !isReady() ? 0 : System.nanoTime() - link.start;
        }

        private Snapshot(Snapshot previous, boolean granted, int mask) {
            state = granted ? State.CONNECTED : State.PERMISSION_REQUIRED;
            link = previous.link;
            generation = previous.generation;
            uid = previous.uid;
            protocol = previous.protocol;
            patch = previous.patch;
            context = previous.context;
            legacy = previous.legacy;
            rationale = !granted && previous.rationale;
            supportedCapabilities = previous.supportedCapabilities;
            features = previous.features;
            capabilities = granted ? mask & supportedCapabilities : 0;
            handshakeNanos = previous.handshakeNanos;
        }

        /** Permission may still be required after transport setup. */
        public boolean isReady() {
            return state == State.CONNECTED || state == State.PERMISSION_REQUIRED;
        }
    }

    private static final Object LOCK = new Object();
    private static volatile Snapshot snapshot = new Snapshot(State.DISCONNECTED, 0, null, null, false);
    private static final java.util.concurrent.ScheduledExecutorService CONNECTOR =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "Shevery-connect"));
    private static final java.util.concurrent.atomic.AtomicBoolean pending = new java.util.concurrent.atomic.AtomicBoolean();

    private static volatile Context reconnectContext;
    private static final int MAX_RECONNECT_ATTEMPTS = 4;
    private static void reconnect(long generation, int attempt) {
        if (reconnectContext == null || attempt >= MAX_RECONNECT_ATTEMPTS) return;
        long delay = (250L << attempt) + java.util.concurrent.ThreadLocalRandom.current().nextLong(125);
        CONNECTOR.schedule(() -> {
            Snapshot current = snapshot;
            if (current.generation != generation || current.isReady() || current.link != null) return;
            Context context = reconnectContext;
            if (context == null) return;
            connectFast(context);
            current = snapshot;
            if (current.generation == generation && current.state == State.UNAVAILABLE)
                reconnect(generation, attempt + 1);
        }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @NonNull
    public static Snapshot snapshot() {
        return snapshot;
    }

    /** Coalesce startup requests without blocking ContentProvider.onCreate. */
    public static void connectAsync(@NonNull Context context) {
        Context app = context.getApplicationContext();
        if (app == null || !pending.compareAndSet(false, true)) return;
        CONNECTOR.execute(() -> {
            try {
                connectFast(app);
            } finally {
                pending.set(false);
            }
        });
    }

    private static final class Link extends IShizukuApplication.Stub implements IBinder.DeathRecipient, Runnable {
        final IBinder target;
        final IShizukuService service;
        final long start = System.nanoTime();
        // A permission callback may arrive while an attach reply is still in transit.
        // Accessed only under LOCK; do not allow the older attach snapshot to overwrite it.
        Boolean pendingGrant;
        int pendingCapabilities;
        int pendingRequestCode;

        Link(IBinder target) {
            this.target = target;
            service = IShizukuService.Stub.asInterface(target);
        }

        @Override public void binderDied() {
            if (retire(this, State.DISCONNECTED, false)) reconnect(snapshot.generation, 0);
        }

        @Override public void run() {
            retire(this, State.UNAVAILABLE, true);
        }

        @Override public void bindApplication(Bundle data) {
            if (data == null || data.getInt(BIND_APPLICATION_SERVER_VERSION, -1) <= 0
                    || data.getInt(BIND_APPLICATION_SERVER_UID, -1) < 0) {
                run();
                return;
            }
            complete(data, false);
        }

        void complete(Bundle data, boolean legacy) {
            synchronized (LOCK) {
                if (snapshot.link != this || snapshot.state != State.HANDSHAKING) return;
                MAIN_HANDLER.removeCallbacks(this);
                State state = data != null && data.getBoolean(BIND_APPLICATION_PERMISSION_GRANTED)
                        ? State.CONNECTED : State.PERMISSION_REQUIRED;
                Snapshot ready = new Snapshot(state, snapshot.generation, this, data, legacy);
                if (pendingGrant != null) {
                    ready = new Snapshot(ready, pendingGrant, pendingCapabilities);
                }
                publish(ready);
                dispatchBinderReceived();
                if (pendingGrant != null) {
                    dispatchPermissionResult(pendingRequestCode, pendingGrant
                            ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED);
                    pendingGrant = null;
                }
            }
        }

        @Override public void dispatchRequestPermissionResult(int code, Bundle data) {
            boolean granted = data != null && data.getBoolean(REQUEST_PERMISSION_REPLY_ALLOWED);
            int mask = granted ? data.getInt(SheveryApiConstants.REQUEST_PERMISSION_REPLY_CAPABILITIES) : 0;
            synchronized (LOCK) {
                if (snapshot.link != this) return;
                if (snapshot.state == State.HANDSHAKING) {
                    pendingGrant = granted;
                    pendingCapabilities = mask;
                    pendingRequestCode = code;
                    return;
                }
                if (!snapshot.isReady()) return;
                publish(new Snapshot(snapshot, granted, mask));
                dispatchPermissionResult(code, granted ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED);
            }
        }

        @Override public void showPermissionConfirmation(int uid, int pid, String pkg, int code) {}
    }

    private static void unlink(Link link) {
        MAIN_HANDLER.removeCallbacks(link);
        try {
            link.target.unlinkToDeath(link, 0);
        } catch (java.util.NoSuchElementException ignored) {
            // Replacement may race with linkToDeath.
        }
    }

    private static boolean retire(Link link, State state, boolean onlyPending) {
        synchronized (LOCK) {
            if (snapshot.link != link || (onlyPending && snapshot.isReady())) return false;
            boolean notify = snapshot.isReady();
            publish(new Snapshot(state, snapshot.generation + 1, null, null, false));
            if (notify) dispatchBinderDead();
        }
        if (link != null) unlink(link);
        return true;
    }

    private SheveryPrivilege() {}

    /** Returns true only after attach completes. Use a sticky listener for asynchronous replies. */
    public static boolean connectFast(@NonNull Context context) {
        Context app = context.getApplicationContext();
        if (app != null) reconnectContext = app;
        Snapshot before = snapshot;
        if (before.isReady() && before.link.target.isBinderAlive()) return snapshot.generation == before.generation && snapshot.isReady();
        if (before.link != null) {
            if (before.link.target.isBinderAlive()) return false;
            retire(before.link, State.DISCONNECTED, false);
        }
        Snapshot attempt;
        synchronized (LOCK) {
            if (snapshot.link != null || snapshot.state == State.CONNECTING || snapshot.state == State.RECONNECTING)
                return snapshot.isReady();
            attempt = new Snapshot(snapshot.generation == 0 ? State.CONNECTING : State.RECONNECTING,
                    snapshot.generation, null, null, false);
            publish(attempt);
        }
        try {
            pull(context, attempt);
        } finally {
            synchronized (LOCK) {
                if (snapshot == attempt)
                    publish(new Snapshot(State.UNAVAILABLE, attempt.generation, null, null, false));
            }
        }
        Snapshot result = snapshot;
        return result.isReady() && result.link.target.isBinderAlive();
    }

    private static void pull(Context context, Snapshot attempt) {
        final String pkg = context.getPackageName();
        final String[] authorities = new String[]{
                SheveryApiConstants.MANAGER_PROVIDER_AUTHORITY,
                SheveryApiConstants.MANAGER_LEGACY_PROVIDER_AUTHORITY,
                pkg + SheveryApiConstants.PROVIDER_SUFFIX
        };

        for (String authority : authorities) {
            final String expectedPackage = authority.equals(pkg + SheveryApiConstants.PROVIDER_SUFFIX)
                    ? pkg
                    : SheveryApiConstants.MANAGER_APPLICATION_ID;
            if (snapshot != attempt) return;
            ProviderInfo providerInfo = context.getPackageManager().resolveContentProvider(authority, 0);
            if (providerInfo == null || !expectedPackage.equals(providerInfo.packageName)) {
                continue;
            }
            try {
                Bundle extras = new Bundle();
                extras.putString(ATTACH_APPLICATION_PACKAGE_NAME, pkg);
                extras.putString(SheveryApiConstants.ATTACH_APPLICATION_CLIENT_CHANNEL, SheveryApiConstants.CHANNEL_SHEVERY_NATIVE);
                Bundle reply = context.getContentResolver().call(
                        Uri.parse("content://" + authority),
                        SheveryApiConstants.METHOD_REQUEST_BINDER,
                        pkg,
                        extras
                );
                if (reply != null) {
                    IBinder extracted = LegacyParcelCodec.extractBinderFromBundle(reply);
                    if (extracted == null) {
                        reply.setClassLoader(BinderContainer.class.getClassLoader());
                        BinderContainer container = reply.getParcelable(SheveryApiConstants.EXTRA_BINDER);
                        if (container == null) {
                            container = reply.getParcelable(SheveryApiConstants.LEGACY_EXTRA_BINDER);
                        }
                        if (container != null) {
                            extracted = container.binder;
                        }
                    }
                    if (extracted != null && extracted.isBinderAlive()) {
                        receive(extracted, pkg, true, attempt);
                        return;
                    }
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "Could not acquire provider binder", e);
            }
        }
    }

    private static boolean attach(Link link, String pkg, boolean nativeChannel, boolean old) throws RemoteException {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SheveryApiConstants.BINDER_DESCRIPTOR);
            data.writeStrongBinder(link);
            if (old) {
                data.writeString(pkg);
            } else {
                Bundle args = new Bundle();
                args.putInt(ATTACH_APPLICATION_API_VERSION, SheveryApiConstants.SERVER_VERSION);
                args.putString(ATTACH_APPLICATION_PACKAGE_NAME, pkg);
                if (nativeChannel) {
                    args.putString(SheveryApiConstants.ATTACH_APPLICATION_CLIENT_CHANNEL, SheveryApiConstants.CHANNEL_SHEVERY_NATIVE);
                    args.putString(SheveryApiConstants.EXTRA_REQUESTED_PERMISSION, SheveryApiConstants.PERMISSION_PRIVILEGED_API);
                }
                data.writeInt(1);
                args.writeToParcel(data, 0);
            }
            if (!link.target.transact(old ? 14 : TRANSACTION_attachApplication_v13, data, reply, 0)) return false;
            reply.readException();
            return true;
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void onBinderReceived(@Nullable IBinder target, @Nullable String pkg) {
        receive(target, pkg, true, null);
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void receiveLegacy(@Nullable IBinder target, @Nullable String pkg) {
        receive(target, pkg, false, null);
    }

    private static void receive(IBinder target, String pkg, boolean nativeChannel, Snapshot attempt) {
        Snapshot before = snapshot;
        if (target == null) {
            reconnectContext = null;
            retire(before.link, State.DISCONNECTED, false);
            return;
        }
        if (pkg == null || (before.link != null && before.link.target == target)) return;
        Link link = new Link(target);
        Link old;
        synchronized (LOCK) {
            if (attempt != null && snapshot != attempt) return;
            old = snapshot.link;
            if (old != null && old.target == target) return;
            boolean notify = snapshot.isReady();
            publish(new Snapshot(State.HANDSHAKING, snapshot.generation + 1, link, null, false));
            if (notify) dispatchBinderDead();
            MAIN_HANDLER.postDelayed(link, 10000);
        }
        if (old != null) unlink(old);
        try {
            target.linkToDeath(link, 0);
            if (snapshot.link != link) {
                unlink(link);
                return;
            }
            if (!attach(link, pkg, nativeChannel, false)) {
                if (nativeChannel) link.run();
                else if (snapshot.link == link && !attach(link, pkg, false, true)) {
                    if (SheveryApiConstants.BINDER_DESCRIPTOR.equals(target.getInterfaceDescriptor()))
                        link.complete(null, true);
                    else link.run();
                }
            }
        } catch (RemoteException | RuntimeException e) {
            retire(link, State.UNAVAILABLE, false);
            Log.w(TAG, "Binder attachment failed", e);
        }
    }

    /** Compatibility bridge for SDK modules built before shared connection tracking. */
    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void syncFromShizuku(@Nullable IBinder target, int uid, int version, int patch,
                                        @Nullable String context, boolean granted, boolean rationale) {
        Link link = snapshot.link;
        if (link == null || target != link.target) return;
        Bundle data = new Bundle();
        data.putInt(BIND_APPLICATION_SERVER_UID, uid);
        data.putInt(BIND_APPLICATION_SERVER_VERSION, version);
        data.putInt(BIND_APPLICATION_SERVER_PATCH_VERSION, patch);
        data.putString(BIND_APPLICATION_SERVER_SECONTEXT, context);
        data.putBoolean(BIND_APPLICATION_PERMISSION_GRANTED, granted);
        data.putBoolean(BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, rationale);
        link.bindApplication(data);
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void syncPermissionResultFromShizuku(int requestCode, boolean allowed) {
        Link link = snapshot.link;
        if (link == null) return;
        Bundle data = new Bundle();
        data.putBoolean(REQUEST_PERMISSION_REPLY_ALLOWED, allowed);
        link.dispatchRequestPermissionResult(requestCode, data);
    }

    private static final java.util.Set<Observer> observers = new java.util.HashSet<>();

    private static final class Observer implements AutoCloseable {
        volatile java.util.function.Consumer<Snapshot> callback;

        void emit(Snapshot value) {
            MAIN_HANDLER.post(() -> {
                java.util.function.Consumer<Snapshot> active = callback;
                if (active != null) active.accept(value);
            });
        }

        @Override public void close() {
            synchronized (LOCK) {
                callback = null;
                observers.remove(this);
            }
        }
    }

    /** Receive ordered state transitions on the main looper. Close to unsubscribe. */
    @NonNull
    public static AutoCloseable observe(@NonNull java.util.function.Consumer<Snapshot> callback) {
        Observer observer = new Observer();
        observer.callback = Objects.requireNonNull(callback);
        synchronized (LOCK) {
            observers.add(observer);
            observer.emit(snapshot);
        }
        return observer;
    }

    private static void publish(Snapshot next) {
        if (snapshot.link != null && snapshot.link != next.link)
            SheveryServiceConnections.disconnectAllAsync(MAIN_HANDLER);
        snapshot = next;
        for (Observer observer : observers) observer.emit(next);
    }

    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        addBinderReceivedListener(listener, null);
    }

    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        RECEIVED_LISTENERS.add(new ListenerEntry<>(Objects.requireNonNull(listener), handler));
    }

    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener) {
        addBinderReceivedListenerSticky(listener, null);
    }

    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        Objects.requireNonNull(listener);
        synchronized (LOCK) {
            ListenerEntry<OnBinderReceivedListener> entry = new ListenerEntry<>(listener, handler);
            if (RECEIVED_LISTENERS.add(entry) && snapshot.isReady()) notifyReady(entry);
        }
    }

    public static boolean removeBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        return RECEIVED_LISTENERS.removeIf(entry -> entry.listener == listener);
    }

    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        addBinderDeadListener(listener, null);
    }

    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener, @Nullable Handler handler) {
        DEAD_LISTENERS.add(new ListenerEntry<>(Objects.requireNonNull(listener), handler));
    }

    public static boolean removeBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        return DEAD_LISTENERS.removeIf(entry -> entry.listener == listener);
    }

    public static void addPermissionResultListener(@NonNull OnPermissionResultListener listener) {
        addPermissionResultListener(listener, null);
    }

    public static void addPermissionResultListener(@NonNull OnPermissionResultListener listener, @Nullable Handler handler) {
        PERMISSION_LISTENERS.add(new ListenerEntry<>(Objects.requireNonNull(listener), handler));
    }

    public static boolean removePermissionResultListener(@NonNull OnPermissionResultListener listener) {
        return PERMISSION_LISTENERS.removeIf(entry -> entry.listener == listener);
    }

    private static void postToHandler(@Nullable Handler handler, @NonNull Runnable action) {
        (handler != null ? handler : MAIN_HANDLER).post(action);
    }

    private static void notifyReady(ListenerEntry<OnBinderReceivedListener> entry) {
        long generation = snapshot.generation;
        postToHandler(entry.handler, () -> {
            if (snapshot.generation == generation && snapshot.isReady() && RECEIVED_LISTENERS.contains(entry))
                entry.listener.onBinderReceived();
        });
    }

    private static void dispatchBinderReceived() {
        for (ListenerEntry<OnBinderReceivedListener> entry : RECEIVED_LISTENERS) notifyReady(entry);
    }

    private static void dispatchBinderDead() {
        long generation = snapshot.generation;
        for (ListenerEntry<OnBinderDeadListener> entry : DEAD_LISTENERS) {
            postToHandler(entry.handler, () -> {
                if (snapshot.generation == generation && DEAD_LISTENERS.contains(entry)) entry.listener.onBinderDead();
            });
        }
    }

    private static void dispatchPermissionResult(int requestCode, int result) {
        long generation = snapshot.generation;
        for (ListenerEntry<OnPermissionResultListener> entry : PERMISSION_LISTENERS) {
            postToHandler(entry.handler, () -> {
                if (snapshot.generation == generation && PERMISSION_LISTENERS.contains(entry))
                    entry.listener.onPermissionResult(requestCode, result);
            });
        }
    }

    @NonNull
    public static IShizukuService requireService() {
        Snapshot current = snapshot;
        if (!current.isReady()) throw new IllegalStateException("Shevery handshake is incomplete");
        return current.link.service;
    }

    @Nullable
    public static IBinder getBinder() {
        Link current = snapshot.link;
        return current == null ? null : current.target;
    }

    public static boolean pingBinder() {
        IBinder current = getBinder();
        return snapshot.isReady() && current != null && current.pingBinder();
    }

    /**
     * Returns the current fine-grained capability bitmask granted to this client.
     * Adapted from Nightzuku API ({@code NightClient.getCapabilities()}).
     */
    public static int getCapabilities() {
        Snapshot current = snapshot;
        return current.link != null && current.link.target.isBinderAlive() ? current.capabilities : 0;
    }

    /**
     * Checks whether a specific capability bitmask (e.g. {@link SheveryApiConstants#CAP_SHELL_EXEC})
     * is granted to this client. Adapted from Nightzuku API ({@code NightClient.hasCapability(int)}).
     */
    public static boolean hasCapability(int capabilityFlag) {
        return hasAnyCapability(capabilityFlag);
    }

    /** True only for a non-empty subset of the last confirmed grant. */
    public static boolean hasAllCapabilities(int mask) {
        return mask != 0 && (getCapabilities() & mask) == mask;
    }

    /** Unknown bits never count as granted. */
    public static boolean hasAnyCapability(int mask) {
        return (getCapabilities() & mask) != 0;
    }

    @NonNull
    public static SheveryBinderWrapper wrapBinder(@NonNull IBinder original) {
        return new SheveryBinderWrapper(original);
    }

    @Nullable
    public static IBinder getSystemService(@NonNull String name) {
        IBinder raw = SystemServiceHelper.getSystemService(name);
        return raw != null ? new SheveryBinderWrapper(raw) : null;
    }

    public static void transactRemote(@NonNull Parcel data, @Nullable Parcel reply, int flags) {
        try {
            if (!requireService().asBinder().transact(SheveryApiConstants.BINDER_TRANSACTION_transact, data, reply, flags))
                throw new UnsupportedOperationException("Server rejected transaction");
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @NonNull
    public static SheveryRemoteProcess newProcess(@NonNull String[] cmd, @Nullable String[] env, @Nullable String dir) {
        try {
            return new SheveryRemoteProcess(requireService().newProcess(cmd, env, dir));
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Executes a short-lived command in a single flat Parcel transaction with default timeout (30s)
     * and bounded output ({@link SheveryApiConstants#EXEC_FAST_MAX_OUTPUT_BYTES}).
     * Adapted from Nightzuku API ({@code NightClient.execFast}).
     */
    @NonNull
    public static ExecResult execFast(@NonNull String[] cmd) {
        return execFast(cmd, null, null, SheveryApiConstants.EXEC_FAST_DEFAULT_TIMEOUT_MS);
    }

    /**
     * Executes a short-lived command in a single flat Parcel transaction with bounded output
     * ({@link SheveryApiConstants#EXEC_FAST_MAX_OUTPUT_BYTES}) and explicit timeout.
     * Adapted from Nightzuku API ({@code NightClient.execFast}).
     */
    @NonNull
    public static ExecResult execFast(
            @NonNull String[] cmd,
            @Nullable String[] env,
            @Nullable String dir,
            long timeoutMs
    ) {
        Objects.requireNonNull(cmd, "cmd must not be null");
        if (cmd.length == 0) {
            throw new IllegalArgumentException("cmd must not be empty");
        }
        IBinder current = requireService().asBinder();
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(SheveryApiConstants.BINDER_DESCRIPTOR);
            data.writeStringArray(cmd);
            data.writeStringArray(env);
            data.writeString(dir);
            data.writeLong(timeoutMs);
            if (!current.transact(SheveryApiConstants.BINDER_TRANSACTION_execFast, data, reply, 0))
                throw new UnsupportedOperationException("Server rejected transaction");
            reply.readException();
            int exitCode = reply.readInt();
            boolean timedOut = reply.readInt() != 0;
            byte[] stdout = reply.createByteArray();
            byte[] stderr = reply.createByteArray();
            return new ExecResult(exitCode, timedOut, stdout, stderr);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    public static final class UserServiceArgs {

        final ComponentName componentName;
        int versionCode = 1;
        String processName = "";
        String tag;
        boolean debuggable = false;
        boolean daemon = true;
        boolean use32BitAppProcess = false;

        public UserServiceArgs(@NonNull ComponentName componentName) {
            this.componentName = Objects.requireNonNull(componentName, "componentName must not be null");
        }

        public UserServiceArgs daemon(boolean daemon) {
            this.daemon = daemon;
            return this;
        }

        public UserServiceArgs tag(@NonNull String tag) {
            this.tag = Objects.requireNonNull(tag, "tag must not be null");
            return this;
        }

        public UserServiceArgs version(int versionCode) {
            this.versionCode = versionCode;
            return this;
        }

        public UserServiceArgs debuggable(boolean debuggable) {
            this.debuggable = debuggable;
            return this;
        }

        public UserServiceArgs processNameSuffix(@NonNull String processNameSuffix) {
            this.processName = Objects.requireNonNull(processNameSuffix, "processNameSuffix must not be null");
            return this;
        }

        public UserServiceArgs use32BitAppProcess(boolean use32BitAppProcess) {
            this.use32BitAppProcess = use32BitAppProcess;
            return this;
        }

        Bundle forAdd() {
            Bundle options = new Bundle();
            options.putParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT, componentName);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_DEBUGGABLE, debuggable);
            options.putInt(ShizukuApiConstants.USER_SERVICE_ARG_VERSION_CODE, versionCode);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_DAEMON, daemon);
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_USE_32_BIT_APP_PROCESS, use32BitAppProcess);
            options.putString(ShizukuApiConstants.USER_SERVICE_ARG_PROCESS_NAME, processName);
            if (tag != null) {
                options.putString(ShizukuApiConstants.USER_SERVICE_ARG_TAG, tag);
            }
            return options;
        }

        Bundle forRemove(boolean remove) {
            Bundle options = new Bundle();
            options.putParcelable(ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT, componentName);
            if (tag != null) {
                options.putString(ShizukuApiConstants.USER_SERVICE_ARG_TAG, tag);
            }
            options.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_REMOVE, remove);
            return options;
        }
    }

    public static void bindUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        addUserService(args, conn, false);
    }

    public static int peekUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        return addUserService(args, conn, true);
    }

    private static int addUserService(UserServiceArgs args, ServiceConnection conn, boolean peek) {
        Bundle bundle = args.forAdd();
        if (peek) bundle.putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_NO_CREATE, true);
        IShizukuService target;
        int protocol;
        SheveryServiceConnection.Subscription subscription;
        synchronized (LOCK) {
            target = requireService();
            protocol = snapshot.protocol;
            subscription = SheveryServiceConnections.register(args, Objects.requireNonNull(conn), peek);
        }
        boolean accepted = false;
        try {
            int result = target.addUserService(subscription.connection, bundle);
            // Before v13 a successful peek returned zero, and a miss returned one.
            if (peek && protocol < 13 && result != 0) return -1;
            accepted = result >= 0;
            return result;
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        } finally {
            subscription.finish(accepted);
        }
    }

    /** Detach one listener, or all listeners if conn is null. Removal stops the entire service. */
    public static void unbindUserService(@NonNull UserServiceArgs args, @Nullable ServiceConnection conn, boolean remove) {
        SheveryServiceConnection connection;
        Snapshot before;
        synchronized (LOCK) {
            before = snapshot;
            connection = SheveryServiceConnections.find(args);
        }
        if (!remove) {
            if (connection == null || !connection.unsubscribe(conn)) return;
            // Older servers ignore the remove flag and would destroy the remote service.
            if (before.protocol < 13 || (before.protocol == 13 && before.patch < 4)) return;
        }
        if (!before.isReady()) throw new IllegalStateException("Shevery handshake is incomplete");
        try {
            before.link.service.removeUserService(remove ? null : connection, args.forRemove(remove));
            if (remove && connection != null) connection.died();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean isGranted() {
        return checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    }

    public static int checkSelfPermission() {
        Snapshot before = snapshot;
        try {
            boolean granted = requireService().checkSelfPermission();
            synchronized (LOCK) {
                if (snapshot != before) return PackageManager.PERMISSION_DENIED;
                if (granted != (before.state == State.CONNECTED)) {
                    publish(new Snapshot(before, granted, 0));
                }
            }
            return granted ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static void requestPermission(int requestCode) {
        try {
            requireService().requestPermission(requestCode);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean shouldShowRequestPermissionRationale() {
        try {
            return requireService().shouldShowRequestPermissionRationale();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static int checkRemotePermission(@NonNull String permission) {
        try {
            return requireService().checkPermission(permission);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    public static int getUid() {
        Snapshot current = snapshot;
        if (current.uid != -1) return current.uid;
        try {
            return requireService().getUid();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        } catch (SecurityException e) {
            return -1;
        }
    }

    public static int getVersion() {
        Snapshot current = snapshot;
        if (current.protocol != -1) return current.protocol;
        try {
            return requireService().getVersion();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        } catch (SecurityException e) {
            return -1;
        }
    }

    public static int getLatestServiceVersion() {
        return SheveryApiConstants.SERVER_VERSION;
    }

    public static int getServerPatchVersion() {
        return snapshot.patch;
    }

    @Nullable
    public static String getSELinuxContext() {
        Snapshot current = snapshot;
        if (current.context != null) return current.context;
        try {
            return requireService().getSELinuxContext();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        } catch (SecurityException e) {
            return null;
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void exit() {
        try {
            requireService().exit();
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void attachUserService(@NonNull IBinder serviceBinder, @NonNull Bundle options) {
        try {
            requireService().attachUserService(serviceBinder, options);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, @NonNull Bundle data) {
        try {
            requireService().dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static int getFlagsForUid(int uid, int mask) {
        try {
            return requireService().getFlagsForUid(uid, mask);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void updateFlagsForUid(int uid, int mask, int value) {
        try {
            requireService().updateFlagsForUid(uid, mask, value);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }
    }
}
