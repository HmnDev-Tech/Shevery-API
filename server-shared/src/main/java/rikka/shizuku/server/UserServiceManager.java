package rikka.shizuku.server;

import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_DAEMON;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_DEBUGGABLE;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_NO_CREATE;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_PROCESS_NAME;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_REMOVE;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_TAG;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_USE_32_BIT_APP_PROCESS;
import static rikka.shizuku.ShizukuApiConstants.USER_SERVICE_ARG_VERSION_CODE;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.text.format.DateUtils;
import android.util.ArrayMap;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import moe.shizuku.server.IShizukuServiceConnection;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.ShizukuApiConstants;
import rikka.shizuku.server.util.AbiUtil;
import rikka.shizuku.server.util.Logger;
import rikka.shizuku.server.util.UserHandleCompat;

public abstract class UserServiceManager {

    protected static final Logger LOGGER = new Logger("UserServiceManager");
    private static final int MAX_SPAWN_RETRIES = 3;

    private final Executor executor = Executors.newSingleThreadExecutor();
    private final Map<String, UserServiceRecord> userServiceRecords = Collections.synchronizedMap(new ArrayMap<>());
    private final Map<String, List<UserServiceRecord>> packageUserServiceRecords = Collections.synchronizedMap(new ArrayMap<>());

    public UserServiceManager() {
    }

    private static String buildRecordKey(int userId, String packageName, String tagOrClass) {
        // Multi-user key isolation adapted from Porter API (UserServiceOptions.key(userId))
        return userId + ":" + packageName + ":" + tagOrClass;
    }

    public PackageInfo ensureCallingPackageForUserService(String packageName, int appId, int userId) {
        @SuppressLint("UnsafeOptInUsageError")
        PackageInfo packageInfo = PackageManagerApis.getPackageInfoNoThrow(packageName, 0x00002000 /*PackageManager.MATCH_UNINSTALLED_PACKAGES*/, userId);
        if (packageInfo == null || packageInfo.applicationInfo == null) {
            throw new SecurityException("unable to find package " + packageName);
        }

        if (UserHandleCompat.getAppId(packageInfo.applicationInfo.uid) != appId) {
            throw new SecurityException("package " + packageName + " is not owned by " + appId);
        }
        return packageInfo;
    }

    public int removeUserService(IShizukuServiceConnection conn, Bundle options) {
        Objects.requireNonNull(options, "options is null");
        options.setClassLoader(ComponentName.class.getClassLoader());
        ComponentName componentName = Objects.requireNonNull(options.getParcelable(USER_SERVICE_ARG_COMPONENT), "component is null");

        int uid = Binder.getCallingUid();
        int appId = UserHandleCompat.getAppId(uid);
        int userId = UserHandleCompat.getUserId(uid);

        String packageName = componentName.getPackageName();
        ensureCallingPackageForUserService(packageName, appId, userId);

        String className = Objects.requireNonNull(componentName.getClassName(), "class is null");
        String tag = options.getString(USER_SERVICE_ARG_TAG);
        String key = buildRecordKey(userId, packageName, tag != null ? tag : className);

        // API < 13.1.4 will not send USER_SERVICE_ARG_REMOVE, true by default
        boolean remove = true;
        if (options.containsKey(USER_SERVICE_ARG_REMOVE)) {
            remove = options.getBoolean(USER_SERVICE_ARG_REMOVE);
        }

        synchronized (this) {
            UserServiceRecord record = getUserServiceRecordLocked(key);
            if (record == null) return 1;
            if (remove) {
                if (record.service == null) {
                    record.pendingDestroy = true;
                    removeUserServiceLocked(record);
                } else {
                    removeUserServiceLocked(record);
                }
            } else {
                record.callbacks.unregister(conn);
            }
        }
        return 0;
    }

    private void removeUserServiceLocked(UserServiceRecord record) {
        if (userServiceRecords.values().remove(record)) {
            // Also prune packageUserServiceRecords to prevent memory leaks (from Nightzuku & Porter API)
            synchronized (packageUserServiceRecords) {
                Iterator<Map.Entry<String, List<UserServiceRecord>>> it = packageUserServiceRecords.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, List<UserServiceRecord>> entry = it.next();
                    List<UserServiceRecord> list = entry.getValue();
                    list.remove(record);
                    if (list.isEmpty()) {
                        it.remove();
                    }
                }
            }
            record.destroy();
            onUserServiceRecordRemoved(record);
        }
    }

    public int addUserService(IShizukuServiceConnection conn, Bundle options, int callingApiVersion) {
        Objects.requireNonNull(conn, "connection is null");
        Objects.requireNonNull(options, "options is null");
        options.setClassLoader(ComponentName.class.getClassLoader());

        int uid = Binder.getCallingUid();
        int appId = UserHandleCompat.getAppId(uid);
        int userId = UserHandleCompat.getUserId(uid);

        ComponentName componentName = Objects.requireNonNull(options.getParcelable(USER_SERVICE_ARG_COMPONENT), "component is null");
        String packageName = Objects.requireNonNull(componentName.getPackageName(), "package is null");
        PackageInfo packageInfo = ensureCallingPackageForUserService(packageName, appId, userId);

        String className = Objects.requireNonNull(componentName.getClassName(), "class is null");
        Objects.requireNonNull(packageInfo.applicationInfo.sourceDir, "apk path is null");

        int versionCode = options.getInt(USER_SERVICE_ARG_VERSION_CODE, 1);
        String tag = options.getString(USER_SERVICE_ARG_TAG);
        String processNameSuffix = options.getString(USER_SERVICE_ARG_PROCESS_NAME);
        if (processNameSuffix == null || processNameSuffix.isEmpty()) {
            processNameSuffix = "user_service";
        }
        boolean debug = options.getBoolean(USER_SERVICE_ARG_DEBUGGABLE, false);
        boolean noCreate = options.getBoolean(USER_SERVICE_ARG_NO_CREATE, false);
        boolean daemon = options.getBoolean(USER_SERVICE_ARG_DAEMON, true);
        boolean use32Bits = options.getBoolean(USER_SERVICE_ARG_USE_32_BIT_APP_PROCESS, false);
        String key = buildRecordKey(userId, packageName, tag != null ? tag : className);

        synchronized (this) {
            UserServiceRecord record = getUserServiceRecordLocked(key);
            if (noCreate) {
                if (record != null && record.service != null && record.service.pingBinder()) {
                    record.callbacks.register(conn);
                    record.broadcastBinderReceived();
                    return callingApiVersion >= 13 ? record.versionCode : 0;
                }

                if (callingApiVersion >= 13) {
                    return -1;
                } else {
                    return 1;
                }
            } else {
                UserServiceRecord newRecord = createUserServiceRecordIfNeededLocked(record, key, versionCode, daemon, packageInfo);
                newRecord.callbacks.register(conn);

                if (newRecord.service != null && newRecord.service.pingBinder()) {
                    newRecord.broadcastBinderReceived();
                } else if (!newRecord.starting) {
                    newRecord.setStartingTimeout(DateUtils.SECOND_IN_MILLIS * 30);

                    final String finalProcessSuffix = processNameSuffix;
                    Runnable runnable = () -> startUserService(
                            newRecord, key, newRecord.token, packageName, className,
                            finalProcessSuffix, uid, use32Bits, debug);
                    newRecord.spawnRunnable = runnable;
                    executor.execute(runnable);
                    return 0;
                }
                return 0;
            }
        }
    }

    private UserServiceRecord getUserServiceRecordLocked(String key) {
        return userServiceRecords.get(key);
    }

    private UserServiceRecord createUserServiceRecordIfNeededLocked(
            UserServiceRecord record, String key, int versionCode, boolean daemon, PackageInfo packageInfo) {

        if (record != null) {
            if (record.versionCode != versionCode) {
                LOGGER.v("Remove service record %s because version code not matched (old=%d, new=%d)", key, record.versionCode, versionCode);
            } else if (!record.starting && (record.service == null || !record.service.pingBinder())) {
                LOGGER.v("Service in record %s is dead", key);
            } else {
                LOGGER.i("Found existing service record %s", key);

                if (record.daemon != daemon) {
                    record.setDaemon(daemon);
                }
                record.pendingDestroy = false;
                return record;
            }

            removeUserServiceLocked(record);
        }

        record = new UserServiceRecord(versionCode, daemon) {

            @Override
            public void removeSelf() {
                synchronized (UserServiceManager.this) {
                    removeUserServiceLocked(this);
                }
            }
        };

        String packageName = packageInfo.packageName;
        List<UserServiceRecord> list = packageUserServiceRecords.get(packageName);
        if (list == null) {
            list = Collections.synchronizedList(new ArrayList<>());
            packageUserServiceRecords.put(packageName, list);
        }
        list.add(record);

        onUserServiceRecordCreated(record, packageInfo);

        userServiceRecords.put(key, record);
        LOGGER.i("New service record %s: version=%d, daemon=%s, apk=%s", key, versionCode, Boolean.toString(daemon), packageInfo.applicationInfo.sourceDir);
        return record;
    }

    private void startUserService(
            UserServiceRecord record, String key, String token, String packageName,
            String classname, String processNameSuffix, int callingUid, boolean use32Bits, boolean debug) {

        if (record.removed || record.pendingDestroy) {
            LOGGER.v("Service record %s was removed before it could start", key);
            return;
        }

        LOGGER.v("Starting process for service record %s...", key);

        String cmd = getUserServiceStartCmd(record, key, token, packageName, classname, processNameSuffix, callingUid, use32Bits && AbiUtil.has32Bit(), debug);
        int exitCode;
        java.lang.Process process = null;
        try {
            process = Runtime.getRuntime().exec("sh");
            // Drain/close the shell's output pipes so a chatty or blocked child cannot
            // stall waitFor() forever. Adapted from Porter API.
            try {
                process.getInputStream().close();
            } catch (IOException ignored) {
            }
            try {
                process.getErrorStream().close();
            } catch (IOException ignored) {
            }
            try (OutputStream os = process.getOutputStream()) {
                os.write(cmd.getBytes(StandardCharsets.UTF_8));
                os.flush();
            }

            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IllegalStateException("Timed out waiting for user service process");
            }
            exitCode = process.exitValue();
        } catch (Throwable e) {
            if (process != null) {
                process.destroy();
            }
            LOGGER.w("Failed to start process for service record %s: %s", key, e.getMessage());
            dropRecordIfNotAttachedLocked(record);
            return;
        }
        if (exitCode != 0) {
            LOGGER.w("Process for service record %s exited with %d before attaching", key, exitCode);
            dropRecordIfNotAttachedLocked(record);
        }
    }

    private void dropRecordIfNotAttachedLocked(UserServiceRecord record) {
        synchronized (this) {
            if (record.service != null || record.removed) {
                return;
            }
            if (record.callbacks.getRegisteredCallbackCount() > 0
                    && record.spawnRunnable != null
                    && userServiceRecords.containsValue(record)
                    && record.spawnAttempts < MAX_SPAWN_RETRIES) {
                record.spawnAttempts++;
                LOGGER.w("Spawn for service record %s failed with %d waiting connection(s); respawning (attempt %d/%d)",
                        record.hashCode(), record.callbacks.getRegisteredCallbackCount(), record.spawnAttempts, MAX_SPAWN_RETRIES);
                executor.execute(record.spawnRunnable);
                return;
            }
            removeUserServiceLocked(record);
        }
    }

    public abstract String getUserServiceStartCmd(
            UserServiceRecord record, String key, String token, String packageName,
            String classname, String processNameSuffix, int callingUid, boolean use32Bits, boolean debug);

    private void sendUserServiceLocked(IBinder binder, String token) {
        Map.Entry<String, UserServiceRecord> entry = null;
        for (Map.Entry<String, UserServiceRecord> e : userServiceRecords.entrySet()) {
            if (e.getValue().token.equals(token)) {
                entry = e;
                break;
            }
        }

        if (entry == null) {
            LOGGER.w("Attach for unknown/expired token: no matching record, destroying the attaching binder instead");
            destroyUnknownBinder(binder);
            return;
        }

        UserServiceRecord record = entry.getValue();
        if (record.removed || record.service != null) {
            LOGGER.w("Rejecting duplicate attach for service record %s", entry.getKey());
            destroyUnknownBinder(binder);
            return;
        }

        LOGGER.v("Received binder for service record %s", entry.getKey());

        record.setBinder(binder);
    }

    private void destroyUnknownBinder(IBinder binder) {
        if (binder == null || binder instanceof Binder || !binder.pingBinder()) {
            return;
        }
        String descriptor;
        try {
            descriptor = binder.getInterfaceDescriptor();
        } catch (Throwable tr) {
            descriptor = null;
        }
        if (descriptor == null) {
            return;
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(descriptor);
            binder.transact(ShizukuApiConstants.USER_SERVICE_TRANSACTION_destroy, data, reply, Binder.FLAG_ONEWAY);
        } catch (Throwable e) {
            LOGGER.w("Failed to destroy unknown/orphaned user service binder", e);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public void attachUserService(IBinder binder, Bundle options) {
        Objects.requireNonNull(binder, "binder is null");
        Objects.requireNonNull(options, "options is null");
        options.setClassLoader(Bundle.class.getClassLoader());
        String token = Objects.requireNonNull(options.getString(ShizukuApiConstants.USER_SERVICE_ARG_TOKEN), "token is null");

        synchronized (this) {
            sendUserServiceLocked(binder, token);
        }
    }

    public void onUserServiceRecordCreated(UserServiceRecord record, PackageInfo packageInfo) {
    }

    public void onUserServiceRecordRemoved(UserServiceRecord record) {
    }

    public void removeUserServicesForPackage(String packageName, int userId) {
        String prefix = userId + ":" + packageName + ":";
        synchronized (this) {
            List<UserServiceRecord> records = new ArrayList<>();
            for (Map.Entry<String, UserServiceRecord> entry : userServiceRecords.entrySet()) {
                if (entry.getKey().startsWith(prefix)) records.add(entry.getValue());
            }
            for (UserServiceRecord record : records) removeUserServiceLocked(record);
        }
    }

    public void removeUserServicesForPackage(String packageName) {
        List<UserServiceRecord> list = packageUserServiceRecords.remove(packageName);
        if (list != null) {
            List<UserServiceRecord> snapshot;
            synchronized (list) {
                snapshot = new ArrayList<>(list);
            }
            for (UserServiceRecord record : snapshot) {
                record.removeSelf();
                LOGGER.i("Remove user service for package %s", packageName);
            }
        }
    }
}
