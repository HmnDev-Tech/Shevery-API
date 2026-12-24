package rikka.shizuku.server;

import android.os.IBinder;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import moe.shizuku.server.IShizukuApplication;
import rikka.hidden.compat.PackageManagerApis;
import rikka.shizuku.server.util.Logger;

public class ClientManager<ConfigMgr extends ConfigManager> {
    protected static final Logger LOGGER = new Logger("ClientManager");

    private final ConfigMgr configManager;
    private long permissionRevision;
    private final List<ClientRecord> clientRecords = Collections.synchronizedList(new ArrayList<>());

    public ClientManager(ConfigMgr configManager) {
        this.configManager = configManager;
    }

    public ConfigMgr getConfigManager() {
        return configManager;
    }

    public List<ClientRecord> findClients(int uid) {
        synchronized (clientRecords) {
            List<ClientRecord> res = new ArrayList<>();
            for (ClientRecord clientRecord : clientRecords) {
                if (clientRecord.uid == uid) {
                    res.add(clientRecord);
                }
            }
            return res;
        }
    }

    public ClientRecord findClient(int uid, int pid) {
        synchronized (clientRecords) {
            for (ClientRecord clientRecord : clientRecords) {
                if (clientRecord.pid == pid && clientRecord.uid == uid) {
                    return clientRecord;
                }
            }
            return null;
        }
    }

    public ClientRecord requireClient(int callingUid, int callingPid) {
        return requireClient(callingUid, callingPid, false);
    }

    public ClientRecord requireClient(int callingUid, int callingPid, boolean requiresPermission) {
        ClientRecord clientRecord = findClient(callingUid, callingPid);
        if (clientRecord == null) {
            LOGGER.w("Caller (uid %d, pid %d) is not an attached client", callingUid, callingPid);
            throw new IllegalStateException("Not an attached client");
        }
        if (requiresPermission && !clientRecord.allowed) {
            throw new SecurityException("Caller has no permission");
        }
        return clientRecord;
    }

    public static void enforcePackageOwnership(int callingUid, String packageName, Collection<String> ownedPackages) {
        if (packageName == null || packageName.isEmpty()) {
            throw new SecurityException("Request package must not be empty for uid " + callingUid);
        }
        if (ownedPackages == null || !ownedPackages.contains(packageName)) {
            throw new SecurityException("Request package " + packageName + " does not belong to uid " + callingUid);
        }
    }

    public ClientRecord addClient(int uid, int pid, IShizukuApplication client, String packageName, int apiVersion) {
        if (client == null || packageName == null || packageName.isEmpty()) {
            return null;
        }
        enforcePackageOwnership(uid, packageName, PackageManagerApis.getPackagesForUidNoThrow(uid));
        ClientRecord clientRecord = new ClientRecord(uid, pid, client, packageName, apiVersion);

        // A concurrent permission change may happen while resolving persisted identity.
        for (int retry = 0; retry < 4; retry++) {
            final long revision;
            synchronized (clientRecords) {
                revision = permissionRevision;
            }
            ConfigPackageEntry entry = configManager.find(uid);
            synchronized (clientRecords) {
                if (revision != permissionRevision) continue;
                if (findClient(uid, pid) != null) return null;
                clientRecord.allowed = entry != null && entry.isAllowed();
                clientRecord.capabilities = clientRecord.allowed ? entry.getCapabilities() : 0;
                clientRecords.add(clientRecord);
                try {
                    replaceCallback(clientRecord, client);
                } catch (IllegalStateException e) {
                    clientRecords.remove(clientRecord);
                    LOGGER.w(e, "addClient: linkToDeath failed");
                    return null;
                }
                return clientRecord;
            }
        }
        return null;
    }

    /**
     * Persist a manager permission decision and update every attached process before
     * a new attachment can publish a grant read from the previous configuration.
     * No callback or package-manager IPC runs while the records are locked.
     */
    public List<ClientRecord> updatePermissionPolicy(int uid, List<String> packages,
                                                     boolean allowed, int capabilities,
                                                     boolean persist) {
        return updatePermissionPolicy(uid, packages, allowed, capabilities,
                persist ? ConfigManager.MASK_PERMISSION : 0,
                allowed ? ConfigManager.FLAG_ALLOWED : ConfigManager.FLAG_DENIED);
    }

    /** Preserve the manager's exact permission flags, including reset-to-ASK (zero). */
    public List<ClientRecord> updatePermissionPolicy(int uid, List<String> packages,
                                                     boolean allowed, int capabilities,
                                                     int permissionMask, int permissionValue) {
        if ((permissionMask & ~ConfigManager.MASK_PERMISSION) != 0)
            throw new IllegalArgumentException("Not a permission mask");
        if ((allowed || (permissionMask & permissionValue & ConfigManager.FLAG_ALLOWED) != 0)
                && (packages == null || packages.isEmpty()))
            throw new SecurityException("Cannot grant permission without verified packages");
        synchronized (clientRecords) {
            if (permissionMask != 0) {
                configManager.update(uid, packages, permissionMask, permissionValue);
            }
            permissionRevision++;
            List<ClientRecord> affected = new ArrayList<>();
            for (ClientRecord record : clientRecords) {
                if (record.uid != uid) continue;
                boolean grant = allowed && packages != null && packages.contains(record.packageName);
                record.updateGrant(grant, capabilities);
                affected.add(record);
            }
            return affected;
        }
    }

    /** A callback replacement must own its death notification before becoming visible. */
    public void replaceCallback(ClientRecord record, IShizukuApplication client) {
        synchronized (clientRecords) {
            if (!clientRecords.contains(record)) throw new IllegalStateException("Client already died");
            IBinder binder = client.asBinder();
            IShizukuApplication previous = record.client;
            IBinder.DeathRecipient old = record.deathRecipient;
            if (old != null && previous.asBinder() == binder) return;
            IBinder.DeathRecipient deathRecipient = () -> {
                boolean removed;
                synchronized (clientRecords) {
                    removed = record.client.asBinder() == binder && clientRecords.remove(record);
                }
                if (removed) onClientDied(record);
            };
            try {
                binder.linkToDeath(deathRecipient, 0);
            } catch (RemoteException e) {
                throw new IllegalStateException("Client callback is dead", e);
            }
            record.client = client;
            record.deathRecipient = deathRecipient;
            if (old != null) {
                try {
                    previous.asBinder().unlinkToDeath(old, 0);
                } catch (java.util.NoSuchElementException ignored) {}
            }
        }
    }

    /**
     * Hook invoked on a binder thread after a client's process dies and its record is removed.
     */
    protected void onClientDied(ClientRecord record) {
    }
}
