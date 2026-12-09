package dev.emassey0135.satellite.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Carries on with a setup that stopped, by itself, once what it waited for is there ({@link SetupEngine.Resume}): the
 * charger connected or the battery half charged, the device online, or the next start of the device. Setup that
 * restarted the device carries on too ({@link SetupService#resumeIfRestarted}). Set going as the launcher's process
 * starts, which as the home app is at every start of the device, and again each time setup ends. Nothing is needed
 * of the person, unlike setup that stopped for something only they can change, which opening the launcher as an app
 * starts again.
 */
final class SetupResume {
    private static final String TAG = LauncherModel.TAG;
    private static final Handler main = new Handler(Looper.getMainLooper());

    /** Waiting for the battery, or for the device to be online; at most one of them at a time. */
    private static BroadcastReceiver battery;
    private static ConnectivityManager.NetworkCallback network;

    private SetupResume() { }

    /** Looks at how setup was left, and carries on now or waits for what it waits for. On the main thread. */
    static synchronized void watch(Context context) {
        Context app = context.getApplicationContext();
        stopWaiting(app);
        SetupService.resumeIfRestarted(app);
        if (SetupService.isActive(app)) return;
        SetupEngine.Resume resume = SetupEngine.waitsFor(SetupService.savedState(app), SetupService.bootIdOf());
        if (resume == null) return;
        switch (resume) {
            case AT_START:
                start(app, "the device started again");
                break;
            case WHEN_CHARGED:
                if (SetupSteps.batteryReady(app)) {
                    start(app, "the battery is ready");
                    break;
                }
                Log.i(TAG, "setup waits for the charger or a half-charged battery");
                battery = new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent intent) {
                        if (SetupSteps.batteryReady(app)) ready(app, "the battery is ready");
                    }
                };
                IntentFilter changes = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
                changes.addAction(Intent.ACTION_POWER_CONNECTED);
                app.registerReceiver(battery, changes);
                break;
            case WHEN_ONLINE:
                Log.i(TAG, "setup waits for the device to be online");
                network = new ConnectivityManager.NetworkCallback() {
                    @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities capabilities) {
                        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                            main.post(() -> ready(app, "the device is online"));
                        }
                    }
                };
                app.getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
                break;
            default:
                break;
        }
    }

    /** What setup waited for is there: stop waiting, and carry on, once. */
    private static synchronized void ready(Context app, String why) {
        if (battery == null && network == null) return; // already carried on
        stopWaiting(app);
        start(app, why);
    }

    private static void start(Context app, String why) {
        Log.i(TAG, "setup carries on by itself: " + why);
        app.startForegroundService(new Intent(app, SetupService.class).putExtra(SetupService.EXTRA_AUTOMATIC, true));
    }

    private static void stopWaiting(Context app) {
        if (battery != null) {
            app.unregisterReceiver(battery);
            battery = null;
        }
        if (network != null) {
            app.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
            network = null;
        }
    }
}
