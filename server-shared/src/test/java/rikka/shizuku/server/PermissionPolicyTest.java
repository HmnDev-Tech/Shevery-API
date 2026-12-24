package rikka.shizuku.server;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class PermissionPolicyTest {
    private static final int UID = 12345;
    private static final List<String> PACKAGES = Collections.singletonList("example.client");

    private static final class Config extends ConfigManager {
        int flags;
        int writes;

        @Override public ConfigPackageEntry find(int uid) {
            return new ConfigPackageEntry() {
                @Override public boolean isAllowed() { return (flags & FLAG_ALLOWED) != 0; }
                @Override public boolean isDenied() { return (flags & FLAG_DENIED) != 0; }
            };
        }

        @Override public void update(int uid, List<String> packages, int mask, int value) {
            assertEquals(UID, uid);
            flags = (flags & ~mask) | (value & mask);
            writes++;
        }

        @Override public void remove(int uid) { flags = 0; }
    }

    @Test public void resetToAskIsNeitherAllowedNorDeniedAndCanBeGrantedAgain() {
        Config config = new Config();
        ClientManager<Config> manager = new ClientManager<>(config);
        manager.updatePermissionPolicy(UID, PACKAGES, false, 0, true);
        assertTrue(config.find(UID).isDenied());
        manager.updatePermissionPolicy(UID, PACKAGES, false, 0, ConfigManager.MASK_PERMISSION, 0);
        assertFalse(config.find(UID).isDenied());
        assertFalse(config.find(UID).isAllowed());
        manager.updatePermissionPolicy(UID, PACKAGES, true, 1, true);
        assertTrue(config.find(UID).isAllowed());
        assertFalse(config.find(UID).isDenied());
        assertEquals(3, config.writes);
    }

    @Test public void oneTimeDecisionDoesNotWritePolicy() {
        Config config = new Config();
        ClientManager<Config> manager = new ClientManager<>(config);
        manager.updatePermissionPolicy(UID, PACKAGES, true, 1, false);
        assertEquals(0, config.writes);
    }

    @Test public void cannotPersistGrantWithoutVerifiedPackages() {
        Config config = new Config();
        ClientManager<Config> manager = new ClientManager<>(config);
        assertThrows(SecurityException.class, () -> manager.updatePermissionPolicy(UID,
                Collections.emptyList(), false, 0, ConfigManager.MASK_PERMISSION, ConfigManager.FLAG_ALLOWED));
        assertEquals(0, config.writes);
    }
}
