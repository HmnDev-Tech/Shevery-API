package com.hamondev.shevery.api;

import android.os.RemoteException;
import android.os.CancellationSignal;
import android.os.Parcel;

import moe.shizuku.server.IShizukuService;

/**
 * System properties access through the native Shevery Privilege API.
 * <p>
 * Includes empty-string and malformed-number fallback handling adapted from
 * Nightzuku API ({@code NightSystemProperties.kt}).
 */
public final class SheverySystemProperties {

    private SheverySystemProperties() {
    }

    public static String get(String key) throws RemoteException {
        return SheveryPrivilege.requireService().getSystemProperty(key, null);
    }

    public static String get(String key, String def) throws RemoteException {
        return SheveryPrivilege.requireService().getSystemProperty(key, def);
    }

    public static int getInt(String key, int def) throws RemoteException {
        String raw = SheveryPrivilege.requireService().getSystemProperty(key, Integer.toString(def));
        if (raw == null || raw.isEmpty()) {
            return def;
        }
        try {
            return Integer.decode(raw);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    public static long getLong(String key, long def) throws RemoteException {
        String raw = SheveryPrivilege.requireService().getSystemProperty(key, Long.toString(def));
        if (raw == null || raw.isEmpty()) {
            return def;
        }
        try {
            return Long.decode(raw);
        } catch (NumberFormatException ignored) {
            return def;
        }
    }

    public static boolean getBoolean(String key, boolean def) throws RemoteException {
        String raw = SheveryPrivilege.requireService().getSystemProperty(key, Boolean.toString(def));
        if (raw == null || raw.isEmpty()) {
            return def;
        }
        return Boolean.parseBoolean(raw);
    }

    /**
     * Read up to 32 properties in one IPC when negotiated. Results are ordered like the
     * input keys. Reads are independent and may observe different instants in time.
     * Older servers use individual reads. Cancellation stops delivery and further
     * fallback reads; an in-flight Binder transaction cannot be interrupted.
     */
    public static String[] getAll(String[] names, CancellationSignal cancellation) throws RemoteException {
        if (names == null || names.length == 0 || names.length > SheveryApiConstants.MAX_BATCH_PROPERTIES)
            throw new IllegalArgumentException("Invalid batch size");
        String[] keys = names.clone();
        for (String key : keys) {
            if (key == null || key.isEmpty() || key.length() > SheveryApiConstants.MAX_PROPERTY_KEY_LENGTH)
                throw new IllegalArgumentException("Invalid property key");
        }
        if (cancellation != null) cancellation.throwIfCanceled();
        SheveryPrivilege.Snapshot before = SheveryPrivilege.snapshot();
        IShizukuService target = SheveryPrivilege.requireService();
        if (before != SheveryPrivilege.snapshot())
            throw new IllegalStateException("Connection changed");
        String[] values;
        if ((before.features & SheveryApiConstants.FEATURE_BATCH_PROPERTIES) != 0) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(SheveryApiConstants.BINDER_DESCRIPTOR);
                data.writeInt(keys.length);
                for (String key : keys) data.writeString(key);
                if (!target.asBinder().transact(SheveryApiConstants.BINDER_TRANSACTION_readProperties, data, reply, 0))
                    throw new UnsupportedOperationException("Server rejected negotiated batch");
                reply.readException();
                if (reply.readInt() != keys.length)
                    throw new IllegalStateException("Invalid batch reply count");
                values = new String[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    if (reply.dataAvail() < 4) throw new IllegalStateException("Truncated batch reply");
                    values[i] = reply.readString();
                }
                if (reply.dataAvail() != 0) throw new IllegalStateException("Unexpected batch reply data");
            } finally {
                reply.recycle();
                data.recycle();
            }
        } else {
            values = new String[keys.length];
            for (int i = 0; i < keys.length; i++) {
                if (cancellation != null) cancellation.throwIfCanceled();
                if (before != SheveryPrivilege.snapshot())
                    throw new IllegalStateException("Connection changed");
                values[i] = target.getSystemProperty(keys[i], null);
            }
        }
        if (cancellation != null) cancellation.throwIfCanceled();
        if (before != SheveryPrivilege.snapshot())
            throw new IllegalStateException("Connection changed");
        return values;
    }

    public static void set(String key, String val) throws RemoteException {
        SheveryPrivilege.requireService().setSystemProperty(key, val);
    }
}
