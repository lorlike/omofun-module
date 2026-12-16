package com.omo.adfree;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.CompoundButton;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Module settings UI: switches for each feature.
 *
 * Uses LSPosed "New XSharedPreferences" (xposedsharedprefs meta-data):
 * LSPosed hooks our own ContextImpl.checkMode so MODE_WORLD_READABLE works
 * on any Android version, and the prefs file is made readable to the hooked
 * app, which reads it with XSharedPreferences(packageName, prefsName).
 */
public class MainActivity extends Activity {

    public static final String PREFS_NAME = "config";
    public static final String KEY_SUPPRESS = "suppress_sponsor_popup";
    public static final String KEY_BLOCK_UPDATE = "block_update_popup";
    public static final String KEY_UNLIMITED_DL = "unlimited_download";

    private Switch switchSuppress;
    private Switch switchUpdate;
    private Switch switchDownload;
    private TextView textStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        switchSuppress = findViewById(R.id.switch_suppress);
        switchUpdate = findViewById(R.id.switch_update);
        switchDownload = findViewById(R.id.switch_download);
        textStatus = findViewById(R.id.text_status);

        SharedPreferences prefs = null;
        try {
            // LSPosed hooks checkMode in our process: no SecurityException when active
            prefs = getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            // module not loaded (scope not enabled / LSPosed down) - plain fallback
            prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
        final SharedPreferences fPrefs = prefs;

        switchSuppress.setChecked(fPrefs.getBoolean(KEY_SUPPRESS, true));
        switchSuppress.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                fPrefs.edit().putBoolean(KEY_SUPPRESS, isChecked).apply();
            }
        });

        switchUpdate.setChecked(fPrefs.getBoolean(KEY_BLOCK_UPDATE, true));
        switchUpdate.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                fPrefs.edit().putBoolean(KEY_BLOCK_UPDATE, isChecked).apply();
            }
        });

        switchDownload.setChecked(fPrefs.getBoolean(KEY_UNLIMITED_DL, true));
        switchDownload.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                fPrefs.edit().putBoolean(KEY_UNLIMITED_DL, isChecked).apply();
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
