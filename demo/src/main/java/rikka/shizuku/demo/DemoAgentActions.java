package rikka.shizuku.demo;

import android.os.Build;
import android.os.Bundle;

import com.hamondev.shevery.api.SheveryAgentActionProvider;

/** Sample action that reports the Android version without changing device settings. */
public final class DemoAgentActions extends SheveryAgentActionProvider {
    @Override
    protected String[] getSupportedActions() {
        return new String[] {"android-version"};
    }

    @Override
    protected Bundle runAction(String action) {
        return result(true, "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
    }
}
