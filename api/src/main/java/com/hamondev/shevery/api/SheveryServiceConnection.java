package com.hamondev.shevery.api;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.util.Pair;

import androidx.annotation.Nullable;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.NoSuchElementException;

import moe.shizuku.server.IShizukuServiceConnection;

final class SheveryServiceConnection extends IShizukuServiceConnection.Stub {

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    // Cache lookup, listener registration and eviction must be atomic. Never call Binder or
    // application code while holding this lock.
    private static final Object LOCK = SheveryServiceConnections.class;

    final Pair<ComponentName, String> key;
    private final Map<ServiceConnection, Subscription> listeners = new IdentityHashMap<>();
    private Link current;
    private boolean closed;

    SheveryServiceConnection(Pair<ComponentName, String> key) {
        this.key = key;
    }

    // Called under LOCK. Concurrent requests for the same listener share one registration.
    Subscription subscribe(ServiceConnection listener) {
        Subscription subscription = listeners.computeIfAbsent(listener, Subscription::new);
        subscription.pending++;
        return subscription;
    }

    final class Subscription {
        final SheveryServiceConnection connection = SheveryServiceConnection.this;
        private final ServiceConnection listener;
        private int pending;
        private boolean accepted;
        private Link scheduled;

        Subscription(ServiceConnection listener) {
            this.listener = listener;
        }

        void finish(boolean success) {
            Link detached = null;
            synchronized (LOCK) {
                if (listeners.get(listener) != this) return;
                pending--;
                accepted |= success;
                if (accepted) {
                    dispatchLocked();
                } else if (pending == 0) {
                    listeners.remove(listener);
                    if (listeners.isEmpty()) detached = closeLocked(false);
                }
            }
            if (detached != null) detached.unlink();
        }

        void dispatchLocked() {
            Link link = current;
            if (!accepted || link == null || !link.linked || scheduled == link) return;
            scheduled = link;
            MAIN_HANDLER.post(() -> {
                synchronized (LOCK) {
                    if (current != link || listeners.get(listener) != this) return;
                }
                listener.onServiceConnected(key.first, link.binder);
            });
        }
    }

    // Return true only when the last listener detached and the remote stub can be unregistered.
    boolean unsubscribe(@Nullable ServiceConnection listener) {
        Link detached;
        synchronized (LOCK) {
            if (closed) return false;
            if (listener != null) {
                listeners.remove(listener);
                if (!listeners.isEmpty()) return false;
            }
            detached = closeLocked(false);
        }
        if (detached != null) detached.unlink();
        return true;
    }

    final class Link implements IBinder.DeathRecipient {
        final IBinder binder;
        boolean linked;

        Link(IBinder binder) {
            this.binder = binder;
        }

        @Override
        public void binderDied() {
            disconnect(this);
        }

        void unlink() {
            try {
                binder.unlinkToDeath(this, 0);
            } catch (NoSuchElementException ignored) {
                // The driver may already have delivered the death notification.
            }
        }
    }

    @Override
    public void connected(IBinder serviceBinder) {
        if (serviceBinder == null) {
            died();
            return;
        }

        Link previous;
        Link next;
        synchronized (LOCK) {
            if (closed || (current != null && current.binder == serviceBinder)) return;
            previous = current != null && current.linked ? current : null;
            current = next = new Link(serviceBinder);
        }
        if (previous != null) previous.unlink();
        try {
            serviceBinder.linkToDeath(next, 0);
        } catch (RemoteException e) {
            disconnect(next);
            return;
        }

        synchronized (LOCK) {
            if (current == next) {
                next.linked = true;
                for (Subscription listener : listeners.values()) listener.dispatchLocked();
                return;
            }
        }
        next.unlink();
    }

    @Override
    public void died() {
        disconnect(null);
    }

    private void disconnect(@Nullable Link expected) {
        Link detached;
        synchronized (LOCK) {
            if (closed || (expected != null && current != expected)) return;
            detached = closeLocked(true);
        }
        if (detached != null) detached.unlink();
    }

    @Nullable
    Link closeLocked(boolean notify) {
        closed = true;
        SheveryServiceConnections.remove(this);
        Link detached = current;
        current = null;
        if (notify) {
            for (ServiceConnection listener : listeners.keySet()) {
                MAIN_HANDLER.post(() -> listener.onServiceDisconnected(key.first));
            }
        }
        listeners.clear();
        return detached != null && detached.linked ? detached : null;
    }
}
