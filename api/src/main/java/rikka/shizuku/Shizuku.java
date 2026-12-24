package rikka.shizuku;

import static androidx.annotation.RestrictTo.Scope.LIBRARY_GROUP_PREFIX;
import com.hamondev.shevery.api.SheveryPrivilege;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

import java.util.List;

import moe.shizuku.server.IShizukuService;

public class Shizuku {

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void onBinderReceived(@Nullable IBinder newBinder, String packageName) {
        SheveryPrivilege.receiveLegacy(newBinder, packageName);
    }

    public interface OnBinderReceivedListener extends SheveryPrivilege.OnBinderReceivedListener {
        void onBinderReceived();
    }

    public interface OnBinderDeadListener extends SheveryPrivilege.OnBinderDeadListener {
        void onBinderDead();
    }

    public interface OnRequestPermissionResultListener extends SheveryPrivilege.OnPermissionResultListener {

        /**
         * Callback for the result from requesting permission.
         *
         * @param requestCode The code passed in {@link #requestPermission(int)}.
         * @param grantResult The grant result for which is either {@link android.content.pm.PackageManager#PERMISSION_GRANTED}
         *                    or {@link android.content.pm.PackageManager#PERMISSION_DENIED}.
         */
        void onRequestPermissionResult(int requestCode, int grantResult);

        @Override default void onPermissionResult(int requestCode, int grantResult) {
            onRequestPermissionResult(requestCode, grantResult);
        }
    }

    /**
     * Add a listener that will be called when binder is received.
     * <p>
     * Shizuku APIs can only be used when the binder is received, or a
     * {@link IllegalStateException} will be thrown.
     *
     * <p>Note:</p>
     * <ul>
     * <li>The listener will be called in main thread.</li>
     * <li>The listener could be called multiply times. For example, user restarts Shizuku when app is running.</li>
     * </ul>
     * <p>
     *
     * @param listener OnBinderReceivedListener
     */
    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        SheveryPrivilege.addBinderReceivedListener(listener);
    }

    /**
     * Add a listener that will be called when binder is received.
     * <p>
     * Shizuku APIs can only be used when the binder is received, or a
     * {@link IllegalStateException} will be thrown.
     *
     * <p>Note:</p>
     * <ul>
     * <li>The listener could be called multiply times. For example, user restarts Shizuku when app is running.</li>
     * </ul>
     * <p>
     *
     * @param listener OnBinderReceivedListener
     * @param handler  Where the listener would be called. If null, the listener will be called in main thread.
     */
    public static void addBinderReceivedListener(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        SheveryPrivilege.addBinderReceivedListener(listener, handler);
    }

    /**
     * Same to {@link #addBinderReceivedListener(OnBinderReceivedListener)} but only call the listener
     * immediately if the binder is already received.
     *
     * @param listener OnBinderReceivedListener
     */
    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener) {
        SheveryPrivilege.addBinderReceivedListenerSticky(listener);
    }

    /**
     * Same to {@link #addBinderReceivedListener(OnBinderReceivedListener)} but only call the listener
     * immediately if the binder is already received.
     *
     * @param listener OnBinderReceivedListener
     * @param handler  Where the listener would be called. If null, the listener will be called in main thread.
     */
    public static void addBinderReceivedListenerSticky(@NonNull OnBinderReceivedListener listener, @Nullable Handler handler) {
        SheveryPrivilege.addBinderReceivedListenerSticky(listener, handler);
    }

    /**
     * Remove the listener added by {@link #addBinderReceivedListener(OnBinderReceivedListener)}
     * or {@link #addBinderReceivedListenerSticky(OnBinderReceivedListener)}.
     *
     * @param listener OnBinderReceivedListener
     * @return If the listener is removed.
     */
    public static boolean removeBinderReceivedListener(@NonNull OnBinderReceivedListener listener) {
        return SheveryPrivilege.removeBinderReceivedListener(listener);
    }

    /**
     * Add a listener that will be called when binder is dead.
     * <p>Note:</p>
     * <ul>
     * <li>The listener will be called in main thread.</li>
     * </ul>
     * <p>
     *
     * @param listener OnBinderReceivedListener
     */
    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        SheveryPrivilege.addBinderDeadListener(listener);
    }

    /**
     * Add a listener that will be called when binder is dead.
     *
     * @param listener OnBinderReceivedListener
     * @param handler  Where the listener would be called. If null, the listener will be called in main thread.
     */
    public static void addBinderDeadListener(@NonNull OnBinderDeadListener listener, @Nullable Handler handler) {
        SheveryPrivilege.addBinderDeadListener(listener, handler);
    }

    /**
     * Remove the listener added by {@link #addBinderDeadListener(OnBinderDeadListener)}.
     *
     * @param listener OnBinderDeadListener
     * @return If the listener is removed.
     */
    public static boolean removeBinderDeadListener(@NonNull OnBinderDeadListener listener) {
        return SheveryPrivilege.removeBinderDeadListener(listener);
    }

    /**
     * Add a listener to receive the result of {@link #requestPermission(int)}.
     * <p>Note:</p>
     * <ul>
     * <li>The listener will be called in main thread.</li>
     * </ul>
     * <p>
     *
     * @param listener OnBinderReceivedListener
     */
    public static void addRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener) {
        SheveryPrivilege.addPermissionResultListener(listener);
    }

    /**
     * Add a listener to receive the result of {@link #requestPermission(int)}.
     *
     * @param listener OnBinderReceivedListener
     * @param handler  Where the listener would be called. If null, the listener will be called in main thread.
     */
    public static void addRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener, @Nullable Handler handler) {
        SheveryPrivilege.addPermissionResultListener(listener, handler);
    }

    /**
     * Remove the listener added by {@link #addRequestPermissionResultListener(OnRequestPermissionResultListener)}.
     *
     * @param listener OnRequestPermissionResultListener
     * @return If the listener is removed.
     */
    public static boolean removeRequestPermissionResultListener(@NonNull OnRequestPermissionResultListener listener) {
        return SheveryPrivilege.removePermissionResultListener(listener);
    }

    @NonNull
    protected static IShizukuService requireService() {
        return SheveryPrivilege.requireService();
    }

    /**
     * Get the binder.
     * <p>
     * Normal apps should not use this method.
     */
    @Nullable
    public static IBinder getBinder() {
        return SheveryPrivilege.getBinder();
    }

    /**
     * Check if the binder is alive.
     * <p>
     * Normal apps should use listeners rather calling this method everytime.
     *
     * @see #addBinderReceivedListener(OnBinderReceivedListener)
     * @see #addBinderReceivedListenerSticky(OnBinderReceivedListener)
     * @see #addBinderDeadListener(OnBinderDeadListener)
     */
    public static boolean pingBinder() {
        return SheveryPrivilege.pingBinder();
    }

    private static RuntimeException rethrowAsRuntimeException(RemoteException e) {
        return new RuntimeException(e);
    }

    /**
     * Call {@link IBinder#transact(int, Parcel, Parcel, int)} at remote service.
     * <p>
     * Use {@link ShizukuBinderWrapper} to wrap the original binder.
     *
     * @see ShizukuBinderWrapper
     */
    public static void transactRemote(@NonNull Parcel data, @Nullable Parcel reply, int flags) {
        SheveryPrivilege.transactRemote(data, reply, flags);
    }

    /**
     * Start a new process at remote service, parameters are passed to {@link Runtime#exec(String, String[], java.io.File)}.
     * <br>From version 11, like "su", the process will be killed when the caller process is dead. If you have complicated
     * requirements, use {@link Shizuku#bindUserService(UserServiceArgs, ServiceConnection)}.
     * <p>
     * Note, you may need to read/write streams from RemoteProcess in different threads.
     * </p>
     *
     * @return RemoteProcess holds the binder of remote process
     * @deprecated This method should only be used when you are transitioning from "su".
     * Use {@link Shizuku#transactRemote(Parcel, Parcel, int)} for binder calls and {@link Shizuku#bindUserService(UserServiceArgs, ServiceConnection)}
     * for complicated requirements.
     * <p>This method is planned to be removed from Shizuku API 14.
     */
    private static ShizukuRemoteProcess newProcess(@NonNull String[] cmd, @Nullable String[] env, @Nullable String dir) {
        try {
            return new ShizukuRemoteProcess(requireService().newProcess(cmd, env, dir));
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    /**
     * Returns uid of remote service.
     *
     * @return uid
     * @throws IllegalStateException if called before binder is received
     */
    public static int getUid() {
        return SheveryPrivilege.getUid();
    }

    /**
     * Returns remote service version.
     *
     * @return server version
     */
    public static int getVersion() {
        return SheveryPrivilege.getVersion();
    }

    /**
     * Returns if the remote service version belows 11.
     *
     * @return If the remote service version belows 11
     */
    public static boolean isPreV11() {
        return SheveryPrivilege.snapshot().legacy;
    }

    /**
     * Return latest service version when this library was released.
     *
     * @return Latest service version
     * @see Shizuku#getVersion()
     */
    public static int getLatestServiceVersion() {
        return ShizukuApiConstants.SERVER_VERSION;
    }

    /**
     * Returns SELinux context of Shizuku server process.
     *
     * <p>For adb, context should always be <code>u:r:shell:s0</code>.
     * <br>For root, context depends on su the user uses. E.g., context of Magisk is <code>u:r:magisk:s0</code>.
     * If the user's su does not allow binder calls between su and app, Shizuku will switch to context <code>u:r:shell:s0</code>.
     * </p>
     *
     * @return SELinux context
     * @since Added from version 6
     */
    public static String getSELinuxContext() {
        return SheveryPrivilege.getSELinuxContext();
    }

    public static class UserServiceArgs {

        final ComponentName componentName;
        int versionCode = 1;
        String processName = "";
        String tag;
        boolean debuggable = false;
        boolean daemon = true;
        boolean use32BitAppProcess = false;

        public UserServiceArgs(@NonNull ComponentName componentName) {
            this.componentName = componentName;
        }

        /**
         * Daemon controls if the service should be run as daemon mode.
         * <br>Under non-daemon mode, the service will be stopped when the app process is dead.
         * <br>Under daemon mode, the service will run forever until {@link Shizuku#unbindUserService(UserServiceArgs, ServiceConnection, boolean)} is called.
         * <p>For upward compatibility reason, {@code daemon} is {@code true} by default.
         *
         * @param daemon Daemon
         */
        public UserServiceArgs daemon(boolean daemon) {
            this.daemon = daemon;
            return this;
        }

        /**
         * Tag is used to distinguish different services.
         * <p>If you want to obfuscate the user service class, you need to set a stable tag.
         * <p>Shevery scopes the service to the caller’s Android user and package.
         *
         * @param tag Tag
         */
        public UserServiceArgs tag(@NonNull String tag) {
            this.tag = tag;
            return this;
        }

        /**
         * Version code is used to distinguish different services.
         * <p>Use a different version code when the service code is updated, so that
         * the Shizuku or Sui server can recreate the user service for you.
         *
         * @param versionCode Version code
         */
        public UserServiceArgs version(int versionCode) {
            this.versionCode = versionCode;
            return this;
        }

        /**
         * Set if the service is debuggable. The process can be found when "Show all processes" is enabled.
         *
         * @param debuggable Debuggable
         */
        public UserServiceArgs debuggable(boolean debuggable) {
            this.debuggable = debuggable;
            return this;
        }

        /**
         * Set if the name suffix of the user service process. The final process name will like
         * <code>com.example:suffix</code>.
         *
         * @param processNameSuffix Name suffix
         */
        public UserServiceArgs processNameSuffix(String processNameSuffix) {
            this.processName = processNameSuffix;
            return this;
        }

        /**
         * Set if the 32-bits app_process should be used on 64-bits devices.
         * <p>This method will not work on 64-bits only devices.
         * <p>You should NEVER use this method unless if you have special requirements.
         * <p><strong>Reasons:</strong>
         * <p><a href="https://developer.android.com/distribute/best-practices/develop/64-bit">Google has required since August 2019 that all apps submitted to Google Play are 64-bit.</a>
         * <p><a href="https://www.arm.com/blogs/blueprint/64-bit">ARM announced that all Arm Cortex-A CPU mobile cores will be 64-bit only from 2023.</a>
         *
         * @param use32BitAppProcess Use 32bit app_process
         */
        private UserServiceArgs use32BitAppProcess(boolean use32BitAppProcess) {
            this.use32BitAppProcess = use32BitAppProcess;
            return this;
        }

        private SheveryPrivilege.UserServiceArgs toShevery() {
            SheveryPrivilege.UserServiceArgs args = new SheveryPrivilege.UserServiceArgs(componentName)
                    .version(versionCode).daemon(daemon).debuggable(debuggable)
                    .use32BitAppProcess(use32BitAppProcess).processNameSuffix(processName);
            return tag == null ? args : args.tag(tag);
        }
    }

    /**
     * User Service is similar to <a href="https://developer.android.com/guide/components/bound-services">Bound Services</a>.
     * The difference is that the service runs in a different process and as
     * the identity (Linux UID) of root (UID 0) or shell (UID 2000, if the
     * backend is Shizuku and user starts Shizuku with adb).
     * <p>
     * The user service can run under "Daemon mode".
     * Under "Daemon mode" (default behavior), the service will run forever
     * until you call the "unbind" method. Under "Non-daemon mode", the service
     * will be stopped when the process which called the "bind" method is dead.
     * <p>
     * When the "unbind" method is called, the user service will NOT be killed.
     * You need to implement a "destroy" method in your service. The transaction
     * code for that method is {@code 16777115} (use {@code 16777114} in aidl).
     * In this method, you can do some cleanup jobs and call
     * {@link System#exit(int)} in the end.
     * <p>
     * If the backend is Shizuku, whether in daemon mode or not, user service
     * will be killed when Shizuku service is stopped or restarted.
     * Shizuku sends binder to all Shizuku apps. Therefore, you only need to
     * start the user service again.
     * <p>
     * <b>Use Android APIs in user service:</b>
     * <p>
     * There is no restrictions on non-SDK APIs in user service process.
     * However, it is not an valid Android application process. Therefore,
     * even you can acquire an {@code Context} instance, many APIs, such as
     * {@code Context#registerReceiver} and {@code Context#getContentResolver}
     * will not work. You will need to dig into Android source code to find
     * out how things works, so that you will be able to implement your service
     * safely and elegantly.
     * <p>
     * Be aware that, to let the UserService to use the latest code, "Run/Debug congfigurations" -
     * "Always install with package manager" in Android Studio should be checked.
     *
     * @see UserServiceArgs
     * @since Added from version 10
     */
    public static void bindUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        SheveryPrivilege.bindUserService(args.toShevery(), conn);
    }

    /**
     * Similar to {@link Shizuku#bindUserService(UserServiceArgs, ServiceConnection)},
     * but does not start user service if it is not running.
     *
     * @return service version if the service is running, -1 if the service is not running.
     * For Shizuku pre-v13, version is always 0 if service is running.
     * @see Shizuku#bindUserService(UserServiceArgs, ServiceConnection)
     * @since Added from version 12
     */
    public static int peekUserService(@NonNull UserServiceArgs args, @NonNull ServiceConnection conn) {
        return SheveryPrivilege.peekUserService(args.toShevery(), conn);
    }

    /**
     * Remove user service.
     * <p>
     * You need to implement a "destroy" method in your service,
     * or the service will not be killed.
     *
     * @param remove Remove (kill) the remote user service.
     * @see Shizuku#bindUserService(UserServiceArgs, ServiceConnection)
     */
    public static void unbindUserService(@NonNull UserServiceArgs args, @Nullable ServiceConnection conn, boolean remove) {
        SheveryPrivilege.unbindUserService(args.toShevery(), conn, remove);
    }

    /**
     * Check if remote service has specific permission.
     *
     * @param permission permission name
     * @return PackageManager.PERMISSION_DENIED or PackageManager.PERMISSION_GRANTED
     */
    public static int checkRemotePermission(String permission) {
        try {
            return requireService().checkPermission(permission);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    /**
     * Request permission.
     * <p>
     * Different from runtime permission, you need to add a listener to receive
     * the result.
     *
     * @param requestCode Application specific request code to match with a result
     *                    reported to {@link OnRequestPermissionResultListener#onRequestPermissionResult(int, int)}.
     * @see #addRequestPermissionResultListener(OnRequestPermissionResultListener)
     * @see #removeRequestPermissionResultListener(OnRequestPermissionResultListener)
     * @since Added from version 11
     */
    public static void requestPermission(int requestCode) {
        try {
            requireService().requestPermission(requestCode);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    /**
     * Check if self has permission.
     * <p>
     * Queries the server. Callers should
     * use {@link #addBinderReceivedListenerSticky(OnBinderReceivedListener)} to re-check after reconnect.
     *
     * @return Either {@link android.content.pm.PackageManager#PERMISSION_GRANTED}
     * or {@link android.content.pm.PackageManager#PERMISSION_DENIED}.
     * @since Added from version 11
     */
    public static int checkSelfPermission() {
        return SheveryPrivilege.checkSelfPermission();
    }

    /**
     * Should show UI with rationale before requesting the permission.
     *
     * @since Added from version 11
     */
    public static boolean shouldShowRequestPermissionRationale() {
        return SheveryPrivilege.shouldShowRequestPermissionRationale();
    }

    // --------------------- non-app ----------------------

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void exit() {
        try {
            requireService().exit();
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void attachUserService(@NonNull IBinder binder, @NonNull Bundle options) {
        try {
            requireService().attachUserService(binder, options);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void dispatchPermissionConfirmationResult(int requestUid, int requestPid, int requestCode, @NonNull Bundle data) {
        try {
            requireService().dispatchPermissionConfirmationResult(requestUid, requestPid, requestCode, data);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static int getFlagsForUid(int uid, int mask) {
        try {
            return requireService().getFlagsForUid(uid, mask);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void updateFlagsForUid(int uid, int mask, int value) {
        try {
            requireService().updateFlagsForUid(uid, mask, value);
        } catch (RemoteException e) {
            throw rethrowAsRuntimeException(e);
        }
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static int getServerPatchVersion() {
        return SheveryPrivilege.getServerPatchVersion();
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void syncFromShevery(
            @Nullable IBinder newBinder,
            int uid,
            int apiVer,
            int patchVer,
            @Nullable String seContext,
            boolean granted,
            boolean showRationale
    ) {
        SheveryPrivilege.syncFromShizuku(newBinder, uid, apiVer, patchVer, seContext, granted, showRationale);
    }

    @RestrictTo(LIBRARY_GROUP_PREFIX)
    public static void syncPermissionResultFromShevery(int requestCode, boolean allowed) {
        SheveryPrivilege.syncPermissionResultFromShizuku(requestCode, allowed);
    }
}
