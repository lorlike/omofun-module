package com.omo.adfree;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.CompoundButton;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Module settings UI: single switch controlling the sponsor-popup suppression.
 *
 * Uses LSPosed "New XSharedPreferences" (xposedsharedprefs meta-data):
 * LSPosed hooks our own ContextImpl.checkMode so MODE_WORLD_READABLE works
 * on any Android version, and the prefs file is made readable to the hooked
 * app, which reads it with XSharedPreferences(packageName, prefsName).
 */
public class MainActivity extends Activity {

    public static final String PREFS_NAME = "config";
    public static final String KEY_SUPPRESS = "suppress_sponsor_popup";

    private Switch switchSuppress;
    private TextView textStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        switchSuppress = findViewById(R.id.switch_suppress);
        textStatus = findViewById(R.id.text_status);

        final SharedPreferences prefs;
        try {
            // LSPosed hooks checkMode in our process: no SecurityException when active
            prefs = getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            // module not loaded (scope not enabled / LSPosed down) - plain fallback
            prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        boolean enabled = prefs.getBoolean(KEY_SUPPRESS, true);

        switchSuppress.setChecked(enabled);
        switchSuppress.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                prefs.edit().putBoolean(KEY_SUPPRESS, isChecked).apply();
            }
        });

        textStatus.setText(isModuleActive() ? R.string.status_active : R.string.status_inactive);
    }

    @Override
    protected void onResume() {
        super.onResume();
        textStatus.setText(isModuleActive() ? R.string.status_active : R.string.status_inactive);
    }

    private static boolean isModuleActive() {
        // LSPosed injects the module's own UI process too; when active the real
        // XposedBridge (boot classloader) is visible. compileOnly stub is not.
        try {
            Class.forName("de.robv.android.xposed.XposedBridge");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
