package dev.emassey0135.satellite.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.RemoteException;
import android.os.SystemClock;

import dev.emassey0135.orbit.OrbitReader;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shuts down or restarts the device the way Orbit's screen reader does: tell the keypad's microcontroller first (UART
 * command 8: 3 to shut down, 4 to restart), then ask Android through root. Without the message, the microcontroller
 * doesn't answer for a while after the device starts again, and Orbit's screen reader announces a communication error.
 */
final class Power {
    private static final byte COMMAND = 8;
    private static final byte SHUT_DOWN = 3;
    private static final byte RESTART = 4;
    /** Time for the microcontroller to take the message before Android goes down. */
    private static final long SETTLE_MS = 1000;

    private Power() { }

    /** Restarts the device, or shuts it down; returns false if root wouldn't do it. Call off the main thread. */
    static boolean go(OrbitReader reader, boolean restart) {
        // Without root, Android can't be asked, so the microcontroller isn't told either: it would stop the keys for a
        // restart that doesn't happen.
        if (!RootQuery.exec("id").ok()) return false;
        if (reader != null && reader.isReady()) {
            byte[] payload = {restart ? RESTART : SHUT_DOWN};
            // Through Orbit's screen reader, which owns the keypad's serial line (its sendData, which the SDK leaves to
            // the app), waited for so that the time to settle starts once it is sent.
            reader.ask(Boolean.FALSE, service -> {
                try {
                    service.sendData(COMMAND, payload);
                    return Boolean.TRUE;
                } catch (RemoteException e) {
                    return Boolean.FALSE;
                }
            });
            SystemClock.sleep(SETTLE_MS);
        }
        return RootQuery.exec(restart ? "svc power reboot" : "svc power shutdown").ok();
    }

    /**
     * {@link #go} on a thread of its own, from the main thread, saying so if it fails. Once the device is going down,
     * choosing again does nothing.
     */
    static void goInBackground(OrbitReader reader, boolean restart) {
        if (!going.compareAndSet(false, true)) return;
        new Thread(() -> {
            if (go(reader, restart)) return;
            going.set(false);
            if (reader != null) {
                reader.speak("The device couldn't " + (restart ? "restart" : "shut down")
                        + ", because the launcher doesn't have root access.");
            }
        }, "power").start();
    }

    private static final AtomicBoolean going = new AtomicBoolean();

    /** Android's battery level in percent, or -1 if it doesn't know it. */
    static int batteryPercent(Context context) {
        Intent status = batteryStatus(context);
        if (status == null) return -1;
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        return level >= 0 && scale > 0 ? Math.round(level * 100f / scale) : -1;
    }

    /** Whether the charger is connected. */
    static boolean isCharging(Context context) {
        Intent status = batteryStatus(context);
        return status != null && status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    private static Intent batteryStatus(Context context) {
        return context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }
}
