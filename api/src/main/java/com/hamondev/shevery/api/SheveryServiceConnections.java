package com.hamondev.shevery.api;

import android.content.ServiceConnection;
import android.os.Handler;
import android.util.Pair;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

final class SheveryServiceConnections {

    // One client process belongs to one user. Match the stable server wire identity:
    // package + explicit tag (which survives obfuscation), or class name when no tag is supplied.
    private static final Map<Pair<String, String>, SheveryServiceConnection> CACHE = new HashMap<>();

    private SheveryServiceConnections() {
    }

    static synchronized SheveryServiceConnection.Subscription register(
            SheveryPrivilege.UserServiceArgs args, ServiceConnection listener) {
        return register(args, listener, false);
    }

    static synchronized SheveryServiceConnection.Subscription register(
            SheveryPrivilege.UserServiceArgs args, ServiceConnection listener, boolean peek) {
        Pair<String, String> key = key(args);
        SheveryServiceConnection previous = CACHE.get(key);
        if (!peek && previous != null && previous.version != args.versionCode) {
            SheveryServiceConnection.Link link = previous.closeLocked(true);
            if (link != null) new Handler(android.os.Looper.getMainLooper()).post(link::unlink);
        }
        return CACHE.computeIfAbsent(key, k -> new SheveryServiceConnection(k, args.versionCode))
                .subscribe(listener, args.componentName);
    }

    @Nullable
    static synchronized SheveryServiceConnection find(SheveryPrivilege.UserServiceArgs args) {
        return CACHE.get(key(args));
    }

    private static Pair<String, String> key(SheveryPrivilege.UserServiceArgs args) {
        return Pair.create(args.componentName.getPackageName(),
                args.tag == null ? args.componentName.getClassName() : args.tag);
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
