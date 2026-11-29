package com.hamondev.shevery.api;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import java.util.Arrays;
import java.util.Objects;

/**
 * An opt-in endpoint for reviewed Shevery Agent actions.
 * Use a dedicated provider subclass and enumerate the supported action IDs in its manifest.
 */
public abstract class SheveryAgentActionProvider extends ContentProvider {
    public static final String PERMISSION = "com.hamondev.shevery.permission.AGENT_APP_ACTION";
    public static final String ACTIONS_METADATA = "com.hamondev.shevery.agent.ACTIONS";
    public static final String AUTHORITY_SUFFIX = ".shevery.agent";

    @Override
    public final boolean onCreate() {
        return true;
    }

    @Override
    public final Bundle call(String method, String action, Bundle extras) {
        Context context = Objects.requireNonNull(getContext());
        context.enforceCallingPermission(PERMISSION, "Shevery Agent permission is required.");
        if (!"com.hamondev.shevery".equals(getCallingPackage())) {
            throw new SecurityException("Only Shevery can call Agent actions.");
        }
        if (!"run".equals(method) || action == null
                || !action.matches("[a-z][a-z0-9_.-]{0,63}")
                || !Arrays.asList(getSupportedActions()).contains(action)) {
            throw new IllegalArgumentException("Unknown Agent action.");
        }
        return Objects.requireNonNull(runAction(action));
    }

    /** Action identifiers also declared in the provider's ACTIONS metadata. */
    protected abstract String[] getSupportedActions();

    /** Runs a named application operation and returns a bundle produced by result(). */
    protected abstract Bundle runAction(String action);

    protected final Bundle result(boolean success, String output) {
        Bundle result = new Bundle();
        result.putBoolean("success", success);
        String text = output == null ? "" : output;
        result.putString("output", text.substring(0, Math.min(20_000, text.length())));
        return result;
    }

    @Override
    public final Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        throw new UnsupportedOperationException();
    }

    @Override
    public final String getType(Uri uri) {
        return null;
    }

    @Override
    public final Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override
    public final int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }

    @Override
    public final int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
