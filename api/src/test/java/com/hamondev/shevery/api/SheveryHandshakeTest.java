package com.hamondev.shevery.api;

import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.Looper;
import android.os.Parcel;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import moe.shizuku.server.IShizukuApplication;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuApiConstants;

import static com.hamondev.shevery.api.SheveryApiConstants.*;
import static com.hamondev.shevery.api.SheveryPrivilege.State.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class SheveryHandshakeTest {
    private static final String PACKAGE = "example.client";
    private static final int UNKNOWN = 1 << 24;

    // Exercise the actual attach parcel and AIDL callback without depending on a privileged daemon.
    private static final class Endpoint extends Binder {
        IShizukuApplication callback;
        DeathRecipient death;
        int requests;
        boolean accepts = true;
        CancellationSignal cancelAfterRead;

        @Override
        public void linkToDeath(DeathRecipient recipient, int flags) {
            death = recipient;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            requests++;
            if (code == 10 || code == BINDER_TRANSACTION_readProperties) {
                data.enforceInterface(BINDER_DESCRIPTOR);
                reply.writeNoException();
                if (code == 10) {
                    reply.writeString(data.readString());
                    if (cancelAfterRead != null) cancelAfterRead.cancel();
                } else {
                    int count = data.readInt();
                    assertTrue(count > 0 && count <= MAX_BATCH_PROPERTIES);
                    String[] values = new String[count];
                    for (int i = 0; i < count; i++) values[i] = data.readString();
                    reply.writeStringArray(values);
                }
                return true;
            }
            if (code != 18 || !accepts) return false;
            data.enforceInterface(BINDER_DESCRIPTOR);
            callback = IShizukuApplication.Stub.asInterface(data.readStrongBinder());
            assertEquals(1, data.readInt());
            Bundle args = Bundle.CREATOR.createFromParcel(data);
            assertEquals(PACKAGE, args.getString(ShizukuApiConstants.ATTACH_APPLICATION_PACKAGE_NAME));
            reply.writeNoException();
            return true;
        }
    }

    private static Bundle handshake(boolean allowed) {
        Bundle reply = new Bundle();
        reply.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_UID, 2000);
        reply.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_VERSION, 14);
        reply.putBoolean(ShizukuApiConstants.BIND_APPLICATION_PERMISSION_GRANTED, allowed);
        reply.putInt(BIND_APPLICATION_SUPPORTED_CAPABILITIES, CAP_SHELL_EXEC | CAP_USER_SERVICE | UNKNOWN);
        reply.putInt(BIND_APPLICATION_CAPABILITIES, CAP_SHELL_EXEC | CAP_BINDER_PROXY | UNKNOWN);
        return reply;
    }

    @After
    public void reset() {
        SheveryPrivilege.onBinderReceived(null, null);
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void noEarlySuccessOrDuplicateAttachAcrossFacades() throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        Shizuku.onBinderReceived(endpoint, PACKAGE);
        assertEquals(HANDSHAKING, SheveryPrivilege.snapshot().state);
        assertFalse(SheveryPrivilege.connectFast(RuntimeEnvironment.getApplication()));
        assertThrows(IllegalStateException.class, SheveryPrivilege::requireService);
        endpoint.callback.bindApplication(handshake(true));
        assertTrue(SheveryPrivilege.connectFast(RuntimeEnvironment.getApplication()));
        assertEquals(1, endpoint.requests);
        assertSame(endpoint, Shizuku.getBinder());
        assertEquals(2000, Shizuku.getUid());
        assertEquals(14, Shizuku.getVersion());
    }

    @Test
    public void replacementIgnoresOldGrantDeathAndHandshake() throws Exception {
        Endpoint old = new Endpoint();
        Endpoint current = new Endpoint();
        SheveryPrivilege.onBinderReceived(old, PACKAGE);
        long generation = SheveryPrivilege.snapshot().generation;
        Shizuku.onBinderReceived(current, PACKAGE);
        assertTrue(SheveryPrivilege.snapshot().generation > generation);
        old.callback.bindApplication(handshake(true));
        assertEquals(HANDSHAKING, SheveryPrivilege.snapshot().state);
        current.callback.bindApplication(handshake(false));
        Bundle grant = new Bundle();
        grant.putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, true);
        grant.putInt(REQUEST_PERMISSION_REPLY_CAPABILITIES, MASK_CAPABILITIES);
        old.callback.dispatchRequestPermissionResult(42, grant);
        old.death.binderDied();
        assertSame(current, Shizuku.getBinder());
        assertEquals(PERMISSION_REQUIRED, SheveryPrivilege.snapshot().state);
        assertEquals(0, SheveryPrivilege.getCapabilities());
        current.death.binderDied();
        assertEquals(DISCONNECTED, SheveryPrivilege.snapshot().state);
        assertNull(Shizuku.getBinder());
    }

    @Test
    public void revokeDuringHandshakeOverridesOlderAttachGrant() throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        endpoint.callback.dispatchRequestPermissionResult(-1, new Bundle());
        endpoint.callback.bindApplication(handshake(true));
        assertEquals(PERMISSION_REQUIRED, SheveryPrivilege.snapshot().state);
        assertEquals(0, SheveryPrivilege.getCapabilities());
    }

    @Test
    public void filtersUnknownAndUnsupportedBitsAndClearsOnDenial() throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        endpoint.callback.bindApplication(handshake(true));
        assertEquals(CAP_SHELL_EXEC | CAP_USER_SERVICE, SheveryPrivilege.snapshot().supportedCapabilities);
        assertEquals(CAP_SHELL_EXEC, SheveryPrivilege.getCapabilities());
        assertTrue(SheveryPrivilege.hasAnyCapability(CAP_SHELL_EXEC | UNKNOWN));
        assertFalse(SheveryPrivilege.hasAllCapabilities(CAP_SHELL_EXEC | UNKNOWN));
        assertFalse(SheveryPrivilege.hasAllCapabilities(0));
        endpoint.callback.dispatchRequestPermissionResult(1, new Bundle());
        assertEquals(PERMISSION_REQUIRED, SheveryPrivilege.snapshot().state);
        assertEquals(0, SheveryPrivilege.getCapabilities());
    }

    @Test
    public void repeatedAndStaleReadyEventsAreSuppressed() throws Exception {
        AtomicInteger events = new AtomicInteger();
        Shizuku.OnBinderReceivedListener listener = events::incrementAndGet;
        Shizuku.addBinderReceivedListener(listener);
        try {
            Endpoint first = new Endpoint();
            Endpoint second = new Endpoint();
            SheveryPrivilege.onBinderReceived(first, PACKAGE);
            first.callback.bindApplication(handshake(true));
            SheveryPrivilege.onBinderReceived(second, PACKAGE);
            second.callback.bindApplication(handshake(false));
            second.callback.bindApplication(handshake(true));
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, events.get());
            assertEquals(PERMISSION_REQUIRED, SheveryPrivilege.snapshot().state);
        } finally {
            Shizuku.removeBinderReceivedListener(listener);
        }
    }

    @Test
    public void rejectedNativeAttachAndLateTimeoutReplyCannotReportSuccess() throws Exception {
        Endpoint endpoint = new Endpoint();
        endpoint.accepts = false;
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        assertEquals(UNAVAILABLE, SheveryPrivilege.snapshot().state);
        assertEquals(1, endpoint.requests);
        assertNull(Shizuku.getBinder());
        endpoint.accepts = true;
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        shadowOf(Looper.getMainLooper()).idleFor(11, TimeUnit.SECONDS);
        endpoint.callback.bindApplication(handshake(true));
        assertEquals(UNAVAILABLE, SheveryPrivilege.snapshot().state);
        assertNull(Shizuku.getBinder());
    }

    @Test
    public void rejectedPrivilegedTransactionsAreNotRetried() throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        endpoint.callback.bindApplication(handshake(true));
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            assertThrows(UnsupportedOperationException.class, () -> Shizuku.transactRemote(data, reply, 0));
            assertThrows(UnsupportedOperationException.class, () -> SheveryPrivilege.execFast(new String[]{"id"}));
            assertEquals(3, endpoint.requests);
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    @Test
    public void negotiatedBatchPreservesOrderAndDuplicatesInOneCall() throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, PACKAGE);
        Bundle reply = handshake(true);
        reply.putInt(BIND_APPLICATION_FEATURES, FEATURE_BATCH_PROPERTIES | UNKNOWN);
        endpoint.callback.bindApplication(reply);
        String[] keys = {"ro.build.id", "ro.product.model", "ro.build.id"};
        assertArrayEquals(keys, SheverySystemProperties.getAll(keys, null));
        assertEquals(2, endpoint.requests);
        assertEquals(FEATURE_BATCH_PROPERTIES, SheveryPrivilege.snapshot().features);
    }

    @Test
    public void oldServerFallsBackAndCancellationStopsFurtherReads() throws Exception {
        Endpoint endpoint = new Endpoint();
        Shizuku.onBinderReceived(endpoint, PACKAGE);
        endpoint.callback.bindApplication(handshake(true));
        String[] keys = {"ro.build.id", "ro.product.model"};
        assertArrayEquals(keys, SheverySystemProperties.getAll(keys, null));
        assertEquals(3, endpoint.requests);
        CancellationSignal signal = new CancellationSignal();
        endpoint.cancelAfterRead = signal;
        assertThrows(OperationCanceledException.class, () -> SheverySystemProperties.getAll(keys, signal));
        assertEquals(4, endpoint.requests);
        assertThrows(OperationCanceledException.class, () -> SheverySystemProperties.getAll(keys, signal));
        assertEquals(4, endpoint.requests);
    }

    @Test
    public void invalidBatchFailsBeforeAnyTransaction() {
        assertThrows(IllegalArgumentException.class,
                () -> SheverySystemProperties.getAll(new String[MAX_BATCH_PROPERTIES + 1], null));
        assertThrows(IllegalArgumentException.class,
                () -> SheverySystemProperties.getAll(new String[]{"ro.build.id", ""}, null));
    }
}
