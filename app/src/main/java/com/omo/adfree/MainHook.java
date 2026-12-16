package com.omo.adfree;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Omofun (com.omofuns.com) sponsor popup suppressor.
 *
 * The app is Flutter; the popup (SponsorRequestSheet) trigger state lives in
 * GetStorage ("app_flutter/GetStorage.gs", a UTF-8 JSON file):
 *
 *   episode_counter_watched_count.<uid>              total episodes watched
 *   episode_counter_last_prompt.<uid>                watched-count snapshot when last prompted
 *                                                    (prompt fires when watched - last_prompt >= threshold)
 *   episode_counter_last_support_at.<uid>            last time user watched a reward ad / sponsored
 *                                                    (24h no-popup window)
 *   episode_counter_prompt_presentation_count.<uid>  presentation count
 *
 * Hook strategy: hook android.app.ContextImpl#getFilesDir (called by GetStorage init
 * before Dart runs) as an early-entry point, then rewrite GetStorage.gs in-place:
 *
 *   last_support_at -> now        (permanent 24h suppression window)
 *   last_prompt     -> watched    (counter gap always 0)
 *   presentation_count -> 99999   (belt & braces)
 *
 * The .gs file is rewritten by the app on every state change, so we also keep a
 * per-boot "pressed" marker and re-press keys whenever we see the file change is
 * pointless after init; instead we simply neutralize the values once at startup
 * AND continuously afterwards via a background watcher thread for the first few
 * seconds, plus hook java.io.File#setLastModified-free approach:
 * simplest robust approach = hook File readable? No - keep it simple:
 * rewrite at startup + a short-lived watchdog that rewrites on mtime change
 * during the session is unnecessary because Dart caches values in memory;
 * it only re-reads at process start. Any write by the app goes through the
 * same file we already fixed, and GetStorage writes the whole map each flush,
 * which would resurrect values from memory...
 *
 * IMPORTANT: GetStorage keeps its map in Dart memory. If the app writes AFTER
 * our rewrite, it writes its in-memory map back and resurrects old values.
 * So the correct moment to fix the file is BEFORE Dart reads it at startup,
 * and any later app write will then persist our pressed values too (because
 * Dart's in-memory map was loaded from our pressed file). That is exactly why
 * we hook an early method and finish before Flutter engine init reads the file.
 */
public class MainHook implements IXposedHookLoadPackage, IXposedHookZygoteInit {

    private static final String TARGET_PKG = "com.omofuns.com";
    private static final String TAG = "OmofunAdFree";
    private static final String PREFS_NAME = "config";
    private static final String KEY_SUPPRESS = "suppress_sponsor_popup";
    private static final String KEY_BLOCK_UPDATE = "block_update_popup";
    private static final String KEY_UNLIMITED_DL = "unlimited_download";

    // Top-up value for download.free_credits (unlimited downloads).
    // NOTE: 999999 crashed the app on the vod-detail page (local credits vs
    // server-side record consistency check). Keep the value plausible -
    // large enough to be practically unlimited, small enough to pass checks.
    private static final long UNLIMITED_CREDITS = 99999; // verified working on device

    // Fake versionCode reported to the app when block-update is ON.
    // Kept well inside int32 and formatted like a real version so downstream
    // string/protobuf handling does not blow up (huge values caused the app
    // to throw and abort the whole update flow - worked by accident).
    private static final int FAKE_VERSION_CODE = 99999999;
    private static final String FAKE_VERSION_NAME = "9.9.9";

    private static String modulePath = null;

    @Override
    public void initZygote(StartupParam startupParam) {
        modulePath = startupParam.modulePath;
    }

    /** Read a boolean from the module prefs; default `def`. */
    private static boolean pref(String key, boolean def) {
        try {
            // New XSharedPreferences (xposedsharedprefs meta-data): LSPosed redirects
            // this to the module's prefs and handles SELinux
            XSharedPreferences prefs = new XSharedPreferences("com.omo.adfree", PREFS_NAME);
            prefs.reload();
            return prefs.getBoolean(key, def);
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] prefs " + key + " read failed, default " + def + ": " + t);
            return def;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpp) {
        if (!TARGET_PKG.equals(lpp.packageName)) return;

        boolean suppress = pref(KEY_SUPPRESS, true);
        boolean blockUpdate = pref(KEY_BLOCK_UPDATE, true);
        boolean unlimitedDl = pref(KEY_UNLIMITED_DL, true);
        XposedBridge.log("[" + TAG + "] loaded in " + lpp.packageName
                + ", suppress=" + suppress + " blockUpdate=" + blockUpdate
                + " unlimitedDl=" + unlimitedDl);

        if (blockUpdate) {
            hookFakeVersionCode(lpp.classLoader);
        } else {
            XposedBridge.log("[" + TAG + "] blockUpdate OFF, skipping version spoof");
        }

        if (!suppress) {
            XposedBridge.log("[" + TAG + "] suppress OFF, skipping sponsor hook");
            return;
        }

        if (!suppress && !unlimitedDl) {
            XposedBridge.log("[" + TAG + "] suppress+unlimitedDl OFF, skipping storage press");
            // note: skip only the storage press; blockUpdate hook is independent
            return;
        }
        // Hook ContextImpl.getFilesDir - called extremely early (Application attach),
        // long before the Flutter engine / Dart EpisodeCounterService reads GetStorage.
        try {
            XposedHelpers.findAndHookMethod(
                    "android.app.ContextImpl", lpp.classLoader, "getFilesDir",
                    new XC_MethodHook() {
                        private boolean done = false;

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (done) return;
                            done = true;
                            try {
                                Context ctx = (Context) param.thisObject;
                                pressStorageKeys(ctx, suppress, unlimitedDl);
                            } catch (Throwable t) {
                                XposedBridge.log("[" + TAG + "] press failed: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] hook install failed: " + t);
        }
    }

    /**
     * Fake the app's own versionCode so the server-side CheckAppVersion always
     * reports "no update". package_info_plus may read either getPackageInfo
     * (PackageInfo) or getApplicationInfo (ApplicationInfo) - spoof both.
     */
    private static void hookFakeVersionCode(ClassLoader cl) {
        try {
            XC_MethodHook replaceVersion = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object info = param.getResult();
                        if (info == null) return;
                        String pkg = (String) XposedHelpers.getObjectField(info, "packageName");
                        if (!TARGET_PKG.equals(pkg)) return;
                        XposedHelpers.setIntField(info, "versionCode", FAKE_VERSION_CODE);
                        try {
                            XposedHelpers.setLongField(info, "longVersionCode", FAKE_VERSION_CODE);
                        } catch (Throwable ignored) {
                        }
                        try {
                            XposedHelpers.setObjectField(info, "versionName", FAKE_VERSION_NAME);
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable t) {
                        XposedBridge.log("[" + TAG + "] spoof failed: " + t);
                    }
                }
            };

            // PackageManager.getPackageInfo(String, int) / (String, PackageInfoFlags)
            XposedHelpers.findAndHookMethod(
                    "android.app.ApplicationPackageManager", cl,
                    "getPackageInfo", String.class, int.class, replaceVersion);
            try {
                Class<?> flagsCls = XposedHelpers.findClass(
                        "android.content.pm.PackageManager$PackageInfoFlags", cl);
                XposedHelpers.findAndHookMethod(
                        "android.app.ApplicationPackageManager", cl,
                        "getPackageInfo", String.class, flagsCls, replaceVersion);
            } catch (Throwable ignored) {
            }

            // PackageManager.getApplicationInfo(String, int) / (String, ApplicationInfoFlags)
            XposedHelpers.findAndHookMethod(
                    "android.app.ApplicationPackageManager", cl,
                    "getApplicationInfo", String.class, int.class, replaceVersion);
            try {
                Class<?> flagsCls2 = XposedHelpers.findClass(
                        "android.content.pm.PackageManager$ApplicationInfoFlags", cl);
                XposedHelpers.findAndHookMethod(
                        "android.app.ApplicationPackageManager", cl,
                        "getApplicationInfo", String.class, flagsCls2, replaceVersion);
            } catch (Throwable ignored) {
            }

            // PackageManager.getPackageInfoAsUser(String, int, int) - some ROM paths
            try {
                XposedHelpers.findAndHookMethod(
                        "android.app.ApplicationPackageManager", cl,
                        "getPackageInfoAsUser", String.class, int.class, int.class, replaceVersion);
            } catch (Throwable ignored) {
            }

            XposedBridge.log("[" + TAG + "] versionCode spoof installed (" + FAKE_VERSION_CODE + ")");
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] fake versionCode hook failed: " + t);
        }
    }

    private static void pressStorageKeys(Context ctx, boolean suppress, boolean unlimitedDl) {
        File dir = ctx.getFilesDir(); // .../files  -> app_flutter lives next to it: /data/user/0/<pkg>/app_flutter
        // Actually GetStorage container dir is ctx.getFilesDir().getParentFile() + "/app_flutter"
        File base = dir.getParentFile();
        File gs = new File(base, "app_flutter/GetStorage.gs");
        if (!gs.exists()) {
            XposedBridge.log("[" + TAG + "] GetStorage.gs not found at " + gs);
            return;
        }
        String json = readFile(gs);
        if (json == null) return;

        long now = System.currentTimeMillis();
        boolean changed = false;

        // Parse JSON manually (no org.json on compile classpath at runtime? android.jar has org.json - it's fine at runtime)
        try {
            org.json.JSONObject obj = new org.json.JSONObject(json);

            Iterator<String> keys = obj.keys();
            java.util.List<String> watchedKeys = new java.util.ArrayList<>();
            while (keys.hasNext()) {
                String k = keys.next();
                if (suppress && k.startsWith("episode_counter_last_support_at")) {
                    if (obj.optLong(k, 0) < now - 60_000L) {
                        obj.put(k, now);
                        changed = true;
                    }
                } else if (suppress && k.startsWith("episode_counter_watched_count")) {
                    watchedKeys.add(k);
                } else if (unlimitedDl && k.equals("download.free_credits")) {
                    // Unlimited downloads: top up free credits before Dart reads them.
                    // All subsequent decrements happen on this large value in memory,
                    // so the "watch an ad for more credits" prompt can never trigger.
                    if (unlimitedDl && obj.optLong(k, 0) < UNLIMITED_CREDITS) {
                        obj.put(k, UNLIMITED_CREDITS);
                        changed = true;
                    }
                }
            }
            for (String wk : watchedKeys) {
                String suffix = wk.substring("episode_counter_watched_count".length());
                String lpKey = "episode_counter_last_prompt" + suffix;
                long watched = obj.optLong(wk, 0);
                if (obj.optLong(lpKey, -1) != watched) {
                    obj.put(lpKey, watched);
                    changed = true;
                }
                String pcKey = "episode_counter_prompt_presentation_count" + suffix;
                if (obj.optLong(pcKey, 0) < 9999) {
                    obj.put(pcKey, 9999);
                    changed = true;
                }
            }

            if (changed) {
                writeFile(gs, obj.toString());
                XposedBridge.log("[" + TAG + "] pressed sponsor keys in " + gs);
            } else {
                XposedBridge.log("[" + TAG + "] keys already pressed");
            }
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] json parse/write failed: " + t);
        }
    }

    private static String readFile(File f) {
        try (FileInputStream fis = new FileInputStream(f);
             BufferedReader r = new BufferedReader(new InputStreamReader(fis, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            return sb.toString();
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] read failed: " + t);
            return null;
        }
    }

    private static void writeFile(File f, String s) {
        try {
            // GetStorage reads whole file; write in-place, same or shorter length not required,
            // we rewrite the file completely (it is opened/closed by us before Dart touches it)
            File tmp = new File(f.getParentFile(), "GetStorage.gs.tmp_press");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(s.getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!f.delete() || !tmp.renameTo(f)) {
                // fallback: direct overwrite
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(s.getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                tmp.delete();
            }
        } catch (Throwable t) {
            XposedBridge.log("[" + TAG + "] write failed: " + t);
        }
    }
}
