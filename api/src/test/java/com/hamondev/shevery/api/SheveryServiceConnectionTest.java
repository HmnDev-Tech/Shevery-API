package com.hamondev.shevery.api;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public class SheveryServiceConnectionTest {

    private static final class Listener implements ServiceConnection {
        final List<IBinder> events = new ArrayList<>();

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            events.add(service);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            events.add(null);
        }
    }

    private static class TrackedBinder extends Binder {
        DeathRecipient recipient;
        int unlinks;

        @Override
        public void linkToDeath(DeathRecipient recipient, int flags) {
            assertNull(this.recipient);
            this.recipient = recipient;
        }

        @Override
        public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            assertSame(this.recipient, recipient);
            unlinks++;
            this.recipient = null;
            return true;
        }
    }

    private static SheveryPrivilege.UserServiceArgs args(String pkg, String cls) {
        return new SheveryPrivilege.UserServiceArgs(new ComponentName(pkg, cls)).tag("shared");
    }

    private final SheveryPrivilege.UserServiceArgs args = args("client.a", "Service");
    private final Listener listener = new Listener();

    private static SheveryServiceConnection attach(SheveryPrivilege.UserServiceArgs args, Listener listener) {
        SheveryServiceConnection.Subscription registration = SheveryServiceConnections.register(args, listener);
        registration.finish(true);
        return registration.connection;
    }

    @After
    public void cleanUp() {
        SheveryServiceConnections.disconnectAllAsync(new Handler(Looper.getMainLooper()));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void tagsAreScopedToPackageAndClassNamesAreUsedWithoutTags() {
        SheveryServiceConnection first = attach(args, listener);
        assertNotSame(first, attach(args("client.b", "Service"), listener));
        assertSame(first, attach(args("client.a", "Other"), listener));
        assertNotSame(attach(new SheveryPrivilege.UserServiceArgs(new ComponentName("client.a", "Service")), listener),
                attach(new SheveryPrivilege.UserServiceArgs(new ComponentName("client.a", "Other")), listener));
        assertSame(first, attach(args("client.a", "Service"), new Listener()));
    }

    @Test
    public void versionUpgradeDoesNotReuseOldDeathCallback() {
        SheveryServiceConnection old = attach(args, listener);
        old.connected(new TrackedBinder());
        SheveryPrivilege.UserServiceArgs upgraded = args("client.a", "Service").version(2);
        SheveryServiceConnection current = attach(upgraded, listener);
        assertNotSame(old, current);
        old.died();
        TrackedBinder binder = new TrackedBinder();
        current.connected(binder);
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(current, SheveryServiceConnections.find(upgraded));
        assertSame(binder, listener.events.get(listener.events.size() - 1));
    }

    @Test
    public void replacementIgnoresLateDeathAndSupersededConnect() {
        SheveryServiceConnection connection = attach(args, listener);
        TrackedBinder old = new TrackedBinder();
        TrackedBinder current = new TrackedBinder();
        connection.connected(old);
        IBinder.DeathRecipient stale = old.recipient;
        connection.connected(current);
        connection.connected(current);
        stale.binderDied();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, old.unlinks);
        assertEquals(1, listener.events.size());
        assertSame(current, listener.events.get(0));
        assertSame(connection, SheveryServiceConnections.find(args));
    }

    @Test
    public void deathEvictsBeforeMainThreadAndDoesNotAffectRebind() {
        SheveryServiceConnection first = attach(args, listener);
        TrackedBinder old = new TrackedBinder();
        first.connected(old);
        old.recipient.binderDied();
        SheveryServiceConnection second = attach(args, listener);
        assertNotSame(first, second);
        TrackedBinder current = new TrackedBinder();
        second.connected(current);
        first.died();
        first.connected(old);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(2, listener.events.size());
        assertNull(listener.events.get(0));
        assertSame(current, listener.events.get(1));
        assertSame(second, SheveryServiceConnections.find(args));
    }

    @Test
    public void partialDetachSuppressesQueuedEventsAndKeepsOtherListener() {
        SheveryServiceConnection connection = attach(args, listener);
        TrackedBinder binder = new TrackedBinder();
        connection.connected(binder);
        Listener next = new Listener();
        assertSame(connection, attach(args, next));
        assertFalse(connection.unsubscribe(listener));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(listener.events.isEmpty());
        assertSame(binder, next.events.get(0));
        assertTrue(connection.unsubscribe(next));
        assertEquals(1, binder.unlinks);
        assertNull(SheveryServiceConnections.find(args));
    }

    @Test
    public void failedLookupDoesNotRetainListenerOrUndoSuccessfulBind() {
        SheveryServiceConnections.register(args, listener).finish(false);
        assertNull(SheveryServiceConnections.find(args));
        SheveryServiceConnection.Subscription pending = SheveryServiceConnections.register(args, listener);
        SheveryServiceConnection connection = attach(args, listener);
        pending.finish(false);
        assertSame(connection, SheveryServiceConnections.find(args));
        connection.connected(new Binder());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, listener.events.size());
    }

    @Test
    public void concurrentBindsShareOneStubAndOneNotification() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<SheveryServiceConnection>> results = new ArrayList<>();
            for (int i = 0; i < 64; i++) results.add(pool.submit(() -> attach(args, listener)));
            SheveryServiceConnection first = results.get(0).get();
            for (Future<SheveryServiceConnection> result : results) assertSame(first, result.get());
            first.connected(new Binder());
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, listener.events.size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void deathDuringLinkCannotPostSuccessOrLeakRecipient() {
        SheveryServiceConnection connection = attach(args, listener);
        TrackedBinder binder = new TrackedBinder() {
            @Override
            public void linkToDeath(DeathRecipient recipient, int flags) {
                assertFalse(Thread.holdsLock(SheveryServiceConnections.class));
                super.linkToDeath(recipient, flags);
                recipient.binderDied();
            }
        };
        connection.connected(binder);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, listener.events.size());
        assertNull(listener.events.get(0));
        assertEquals(1, binder.unlinks);
        assertNull(SheveryServiceConnections.find(args));
    }

    @Test
    public void serverChangeClosesAllStubsAndDiscardsLateReplies() {
        SheveryServiceConnection first = attach(args, listener);
        Listener second = new Listener();
        SheveryPrivilege.UserServiceArgs other = args("client.b", "Service");
        SheveryServiceConnection pending = attach(other, second);
        TrackedBinder binder = new TrackedBinder();
        first.connected(binder);
        SheveryServiceConnections.disconnectAllAsync(new Handler(Looper.getMainLooper()));
        assertNull(SheveryServiceConnections.find(args));
        assertNull(SheveryServiceConnections.find(other));
        pending.connected(new Binder());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, binder.unlinks);
        assertEquals(1, listener.events.size());
        assertNull(listener.events.get(0));
        assertEquals(1, second.events.size());
        assertNull(second.events.get(0));
    }
}
