package com.hamondev.shevery.api;

import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.Parcel;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import moe.shizuku.server.IShizukuApplication;
import rikka.shizuku.ShizukuApiConstants;

import static com.hamondev.shevery.api.SheveryApiConstants.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {24, 34, 37}, manifest = Config.NONE)
public class SheveryPropertyBatchTest {
    private static final String[] KEYS = {"ro.product.name", "ro.build.id", "ro.product.name"};

    // A local Binder wire fixture exercises both client encodings, without a privileged daemon.
    private static final class Endpoint extends Binder {
        Endpoint() { attachInterface(null, BINDER_DESCRIPTOR); }

        IShizukuApplication callback;
        int batches;
        int reads;
        boolean reject;
        boolean malformed;
        Runnable duringRead = () -> {};

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
            data.enforceInterface(BINDER_DESCRIPTOR);
            if (code == 18) {
                callback = IShizukuApplication.Stub.asInterface(data.readStrongBinder());
                reply.writeNoException();
                return true;
            }
            if (code == BINDER_TRANSACTION_readProperties) {
                batches++;
                if (reject) return false;
                assertEquals(0, flags);
                assertEquals(KEYS.length, data.readInt());
                for (String key : KEYS) assertEquals(key, data.readString());
                assertEquals(0, data.dataAvail());
                duringRead.run();
                reply.writeNoException();
                reply.writeStringArray(malformed ? new String[0] : KEYS);
                return true;
            }
            if (code == 10) { // IShizukuService.getSystemProperty
                reads++;
                String key = data.readString();
                assertNull(data.readString());
                duringRead.run();
                reply.writeNoException();
                reply.writeString(key);
                return true;
            }
            throw new AssertionError("Unexpected transaction " + code);
        }
    }

    private Endpoint attach(int features) throws Exception {
        Endpoint endpoint = new Endpoint();
        SheveryPrivilege.onBinderReceived(endpoint, "example.batch");
        Bundle reply = new Bundle();
        reply.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_UID, 2000);
        reply.putInt(ShizukuApiConstants.BIND_APPLICATION_SERVER_VERSION, 14);
        reply.putBoolean(ShizukuApiConstants.BIND_APPLICATION_PERMISSION_GRANTED, true);
        reply.putInt(BIND_APPLICATION_CAPABILITIES, CAP_SYSTEM_PROPS);
        if (features != 0) reply.putInt(BIND_APPLICATION_FEATURES, features);
        endpoint.callback.bindApplication(reply);
        return endpoint;
    }

    @After
    public void disconnect() {
        SheveryPrivilege.onBinderReceived(null, null);
    }

    @Test
    public void negotiatedRequestPreservesOrderAndDuplicates() throws Exception {
        Endpoint endpoint = attach(FEATURE_BATCH_PROPERTIES | (1 << 26));
        assertArrayEquals(KEYS, SheverySystemProperties.getAll(KEYS, null));
        assertEquals(1, endpoint.batches);
        assertEquals(0, endpoint.reads);
    }

    @Test
    public void noNegotiationUsesIndividualReadsAndHonorsCancellation() throws Exception {
        Endpoint endpoint = attach(0);
        assertArrayEquals(KEYS, SheverySystemProperties.getAll(KEYS, null));
        assertEquals(KEYS.length, endpoint.reads);
        CancellationSignal signal = new CancellationSignal();
        endpoint.duringRead = signal::cancel;
        assertThrows(OperationCanceledException.class, () -> SheverySystemProperties.getAll(KEYS, signal));
        assertEquals(KEYS.length + 1, endpoint.reads);
        assertEquals(0, endpoint.batches);
    }

    @Test
    public void invalidOrCancelledRequestsNeverReachBinder() throws Exception {
        Endpoint endpoint = attach(FEATURE_BATCH_PROPERTIES);
        for (String[] keys : new String[][]{null, {}, {null}, {""},
                {new String(new char[MAX_PROPERTY_KEY_LENGTH + 1])}, new String[MAX_BATCH_PROPERTIES + 1]}) {
            assertThrows(IllegalArgumentException.class, () -> SheverySystemProperties.getAll(keys, null));
        }
        CancellationSignal signal = new CancellationSignal();
        signal.cancel();
        assertThrows(OperationCanceledException.class, () -> SheverySystemProperties.getAll(KEYS, signal));
        assertEquals(0, endpoint.batches + endpoint.reads);
    }

    @Test
    public void negotiatedFailureNeverRetriesOrFallsBack() throws Exception {
        Endpoint endpoint = attach(FEATURE_BATCH_PROPERTIES);
        endpoint.reject = true;
        assertThrows(UnsupportedOperationException.class, () -> SheverySystemProperties.getAll(KEYS, null));
        endpoint.reject = false;
        endpoint.malformed = true;
        assertThrows(IllegalStateException.class, () -> SheverySystemProperties.getAll(KEYS, null));
        assertEquals(2, endpoint.batches);
        assertEquals(0, endpoint.reads);
    }

    @Test
    public void discardsReplyAfterCancellationOrDisconnect() throws Exception {
        Endpoint endpoint = attach(FEATURE_BATCH_PROPERTIES);
        CancellationSignal signal = new CancellationSignal();
        endpoint.duringRead = signal::cancel;
        assertThrows(OperationCanceledException.class, () -> SheverySystemProperties.getAll(KEYS, signal));
        endpoint.duringRead = this::disconnect;
        assertThrows(IllegalStateException.class, () -> SheverySystemProperties.getAll(KEYS, null));
        assertEquals(2, endpoint.batches);
    }
}
