package com.hamondev.shevery.api;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.Handler;
import android.util.Pair;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

final class SheveryServiceConnections {

    // A client process belongs to one Android user. Tags alone are not unique across packages.
    private static final Map<Pair<ComponentName, String>, SheveryServiceConnection> CACHE = new HashMap<>();

    private SheveryServiceConnections() {
    }

    static synchronized SheveryServiceConnection.Subscription register(
            SheveryPrivilege.UserServiceArgs args, ServiceConnection listener) {
        Pair<ComponentName, String> key = Pair.create(args.componentName, args.tag);
        return CACHE.computeIfAbsent(key, SheveryServiceConnection::new).subscribe(listener);
    }

    @Nullable
    static synchronized SheveryServiceConnection find(SheveryPrivilege.UserServiceArgs args) {
        return CACHE.get(Pair.create(args.componentName, args.tag));
    }

    static synchronized void remove(SheveryServiceConnection connection) {
        CACHE.remove(connection.key, connection);
    }

    // Invalidate before publishing the new generation. Never unlink while holding either lock.
    static synchronized void disconnectAllAsync(Handler handler) {
        if (CACHE.isEmpty()) return;
        for (SheveryServiceConnection connection : new ArrayList<>(CACHE.values())) {
            SheveryServiceConnection.Link link = connection.closeLocked(true);
            if (link != null) handler.post(link::unlink);
        }
    }
}
