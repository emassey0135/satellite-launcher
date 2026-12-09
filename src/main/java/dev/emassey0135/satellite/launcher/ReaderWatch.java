package dev.emassey0135.satellite.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Starts the screen reader for Android apps again after it crashed. Android 11 starts a crashed accessibility service
 * again by itself only sometimes: not after it crashed twice within a minute, say, and then it stays off, though the
 * settings still say it is on, until it is turned on again. The Satellite hook tells this whenever Backtalk or SandFly
 * lets go of the Orbit display, which it does when it is turned off and when its process ends. After a moment for
 * Android to start it again itself, if it is still meant to be on but isn't running, and Android hasn't planned to start
 * it again later, it is turned off and on again. Not while Android plans to: when it did, the screen reader came back
 * connected twice, and so would get everything twice.
 *
 * <p>Not while setup runs, which turns screen readers on and off itself, and at most {@link #MAX_RESTARTS} times in
 * {@link #WINDOW_MS}, so that one that crashes as it starts isn't started for ever.
 */
public final class ReaderWatch extends BroadcastReceiver {
    static final String ACTION = "dev.emassey0135.satellite.action.READER_GONE";
    private static final String TAG = LauncherModel.TAG;
    /** How long Android has to start it again itself, as it does when the process is simply killed. */
    private static final long GRACE_MS = 10_000;
    private static final int MAX_RESTARTS = 3;
    private static final long WINDOW_MS = 10 * 60_000;
    private static final String PREFS = "reader_watch";
    private static final String RESTARTS = "restarts";
    /** How long a reader started again here has to start before it is checked again. */
    private static final long SETTLE_MS = 20_000;
    private static volatile long lastRestart;

    @Override public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction())) return;
        String pkg = intent.getStringExtra("reader");
        PendingResult pending = goAsync();
        new Thread(() -> {
            try {
                SystemClock.sleep(GRACE_MS);
                check(context.getApplicationContext(), pkg);
            } catch (RuntimeException e) {
                Log.e(TAG, "reader watch failed", e);
            } finally {
                pending.finish();
            }
        }, "reader-watch").start();
    }

    private static void check(Context context, String pkg) {
        Reader reader = Reader.enabled(context);
        if (reader == null || !reader.pkg.equals(pkg)) {
            Log.i(TAG, pkg + " let go of the Orbit display, and it is off now");
            return;
        }
        if (SetupService.isActive(context)) {
            Log.i(TAG, reader.label + " let go of the Orbit display while setup runs");
            return;
        }
        RootQuery.Result running = RootQuery.exec("pidof " + reader.pkg);
        if (!running.started || !running.output.trim().isEmpty()) {
            Log.i(TAG, reader.label + " let go of the Orbit display, and " + (running.started ? "it is running" : "root "
                    + "isn't available"));
            return;
        }
        if (restartPlanned(context, reader)) {
            Log.i(TAG, reader.label + " let go of the Orbit display, and Android is starting it again");
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastRestart < SETTLE_MS) {
            Log.i(TAG, reader.label + " was just started again, and may still be starting");
            return;
        }
        if (!allowRestart(context, now)) {
            Log.w(TAG, reader.label + " isn't running, but it was started again too often already");
            return;
        }
        Log.i(TAG, reader.label + " isn't running though it is on; turning it off and on again");
        String services = android.provider.Settings.Secure.getString(context.getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String without = DeviceSetup.withoutPackages(services, Collections.singletonList(reader.pkg));
        RootQuery.exec("settings put secure enabled_accessibility_services " + SetupBackup.quote(without)
                + " && sleep 1 && settings put secure enabled_accessibility_services " + SetupBackup.quote(services));
        lastRestart = System.currentTimeMillis();
    }

    /** Whether Android has the screen reader's accessibility service in its list of services to start again. */
    private static boolean restartPlanned(Context context, Reader reader) {
        String services = android.provider.Settings.Secure.getString(context.getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        String component = null;
        for (String entry : services == null ? new String[0] : services.split(":")) {
            if (entry.startsWith(reader.pkg + "/")) component = entry;
        }
        android.content.ComponentName name =
                android.content.ComponentName.unflattenFromString(component != null ? component : reader.defaultService());
        if (name == null) return false;
        String dump = RootQuery.exec("dumpsys activity services " + reader.pkg).output;
        return restarting(dump, name.flattenToShortString());
    }

    /** Whether {@code dump}, from dumpsys activity services, lists {@code service} as being started again. */
    static boolean restarting(String dump, String service) {
        return dump.contains("Restarting ServiceRecord{") && dump.matches("(?s).*\\* Restarting ServiceRecord\\{\\S+ u\\d+ "
                + java.util.regex.Pattern.quote(service) + "\\}.*");
    }

    /** Whether there have been fewer than {@link #MAX_RESTARTS} in the last {@link #WINDOW_MS}; if so, counts this one. */
    private static synchronized boolean allowRestart(Context context, long now) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        List<String> recent = new ArrayList<>();
        for (String t : prefs.getString(RESTARTS, "").split(",")) {
            try {
                if (!t.isEmpty() && now - Long.parseLong(t) < WINDOW_MS) recent.add(t);
            } catch (NumberFormatException ignored) {
                // Not a time: dropped.
            }
        }
        boolean allowed = recent.size() < MAX_RESTARTS;
        if (allowed) recent.add(Long.toString(now));
        prefs.edit().putString(RESTARTS, String.join(",", recent)).commit();
        return allowed;
    }
}
