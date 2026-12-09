package dev.emassey0135.satellite.launcher;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;
import android.util.Log;

import dev.emassey0135.orbit.KeyEvent;
import dev.emassey0135.orbit.OrbitReader;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Runs the device setup ({@link SetupSteps}) and speaks its progress through Orbit's screen reader. The computer starts
 * it with root, since it isn't exported:
 * {@code adb shell su -c am start-foreground-service -n dev.emassey0135.satellite.launcher/.SetupService}
 * and {@link SetupResumeJob} starts it again after setup restarts the device, or {@link BootReceiver} if that doesn't.
 * It writes what it does to {@code files/setup.log}.
 *
 * <p>The computer's choices, each on unless a start says otherwise and kept for later runs (including after setup's
 * restarts) until another start changes it: {@code --ez google_play false} leaves Google Play as it is rather than
 * turning it on where it was turned off, {@code --ez turn_off_dnd false} leaves Do Not Disturb as it is on the first
 * run rather than turning it off, {@code --es locale en-GB} sets the device's language, which is otherwise left
 * alone, and {@code --es reader sandfly} chooses SandFly as the screen reader for Android apps ({@link Reader}; Backtalk
 * unless chosen, or the one that is on). The launcher's own menu also starts setup with a reader, to switch to it.
 *
 * <p>Setup also brings the Satellite hook and the launcher up to date with their latest releases; the launcher starts it
 * with {@link #EXTRA_UPDATE} when the user chooses to install updates.
 */
public final class SetupService extends Service {
    private static final String TAG = LauncherModel.TAG;
    /** Set when the device has come back up from setup's own restart, rather than someone starting setup. */
    static final String EXTRA_RESUME = "resume";
    /** Set when the user chose to install updates, which setup brings in with everything else. */
    static final String EXTRA_UPDATE = "update";
    /** Setup started by itself, to carry on after it stopped ({@link SetupResume}). */
    static final String EXTRA_AUTOMATIC = "automatic";
    /** Where the computer's choices are kept. */
    static final String OPTIONS = "setup";
    /** Whether to turn Google Play on where it was turned off (default true). */
    static final String EXTRA_GOOGLE_PLAY = "google_play";
    /** Whether the first run turns off Do Not Disturb (default true). */
    static final String EXTRA_TURN_OFF_DND = "turn_off_dnd";
    /** The device's language as a language tag, such as en-GB; left alone unless given. */
    static final String EXTRA_LOCALE = "locale";
    /** The screen reader for Android apps, by {@link Reader#id}. */
    static final String EXTRA_READER = "reader";
    private static final String CHANNEL = "setup";

    /** Orbit's screen reader, which setup only speaks through: it never takes the keypad, which stays the launcher's. */
    private OrbitReader sr;
    private final List<String> unspoken = new ArrayList<>();
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    /**
     * Messages wait until this time (uptime). After setup's own restart, Orbit's screen reader says it is ready before
     * its speech engine is, and then its welcome message cuts off whatever it was asked to say.
     */
    private volatile long speakAfter;
    private boolean resuming;
    /** How long after Orbit's screen reader is ready, after a restart, that setup first speaks. */
    private static final long SPEAK_AFTER_RESTART_MS = 6000;
    /** How long setup's last message has before going home makes the launcher speak. */
    private static final long LAST_MESSAGE_MS = 4000;
    private boolean running;

    /** Whether setup is running now, in this process (the launcher's, which shows the menu only when it isn't). */
    private static volatile boolean active;
    /** The last thing setup said, which the launcher repeats while setup runs. */
    private static volatile String lastSaid = "";
    /** Told when setup starts or ends. */
    private static final List<Runnable> watchers = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(1, notification());
        if (running) return START_NOT_STICKY;
        running = true;
        setActive(true);
        boolean started = intent == null || !intent.getBooleanExtra(EXTRA_RESUME, false);
        boolean updating = intent != null && intent.getBooleanExtra(EXTRA_UPDATE, false);
        boolean automatic = intent != null && intent.getBooleanExtra(EXTRA_AUTOMATIC, false);
        resuming = !started;
        android.content.SharedPreferences options = getSharedPreferences(OPTIONS, MODE_PRIVATE);
        for (String option : new String[] {EXTRA_GOOGLE_PLAY, EXTRA_TURN_OFF_DND}) {
            if (intent != null && intent.hasExtra(option)) {
                options.edit().putBoolean(option, intent.getBooleanExtra(option, true)).commit();
            }
        }
        if (intent != null && intent.hasExtra(EXTRA_LOCALE)) {
            options.edit().putString(EXTRA_LOCALE, intent.getStringExtra(EXTRA_LOCALE)).commit();
        }
        // One it doesn't know, such as from a newer computer installer, leaves the choice as it was.
        Reader reader = intent == null ? null : Reader.withId(intent.getStringExtra(EXTRA_READER));
        if (reader != null) options.edit().putString(EXTRA_READER, reader.id).commit();
        sr = new OrbitReader(this, new OrbitReader.Listener() {
            @Override public void readerReady() {
                if (resuming && speakAfter == 0) {
                    speakAfter = android.os.SystemClock.uptimeMillis() + SPEAK_AFTER_RESTART_MS;
                    main.postDelayed(SetupService.this::speakUnspoken, SPEAK_AFTER_RESTART_MS);
                } else {
                    speakUnspoken();
                }
            }
            @Override public boolean key(KeyEvent event, boolean phoneKeypad) { return false; }
            @Override public void settingsChanged() { }
        }, null);
        sr.bind();
        new Thread(() -> {
            SetupEngine.Listener listener = new Listener(this);
            SetupSteps steps = new SetupSteps(this, listener);
            SetupEngine engine = new SetupEngine(steps.steps(), new FileStore(this),
                    new SetupEngine.Device() {
                        @Override public String bootId() { return bootIdOf(); }
                        @Override public void restart() throws Exception {
                            SetupResumeJob.schedule(SetupService.this);
                            if (!Power.go(sr, true)) throw new Exception("svc power reboot failed");
                        }
                    }, listener);
            if (!started) waitUntilStarted();
            listener.say(!started || automatic ? "Continuing setup." : updating ? "Installing updates." : "Setting up the device.");
            SetupEngine.Result result = engine.run(started, automatic);
            Log.i(TAG, "setup: " + result);
            if (result == SetupEngine.Result.FINISHED) {
                File update = steps.launcherUpdate();
                // Finish at home, wherever setup left the user (such as the screen reader's scripts), once the last
                // message has been said: the launcher's own announcement would cut it off.
                long held = Math.max(0, speakAfter - android.os.SystemClock.uptimeMillis());
                android.os.SystemClock.sleep(held + LAST_MESSAGE_MS);
                // Unless the launcher is in front already, which going home would only announce again.
                if (!RootQuery.exec("dumpsys window | grep mCurrentFocus").output.contains(getPackageName() + "/")) {
                    RootQuery.exec(SetupSteps.GO_HOME);
                }
                if (update != null) {
                    // Last, as installing it stops the launcher, and this with it; Android starts it again as the home app.
                    listener.say("Updating the launcher. It starts again by itself.");
                    android.os.SystemClock.sleep(LAST_MESSAGE_MS);
                    listener.log("updating the launcher");
                    RootQuery.Result installed = RootQuery.exec("pm install -r " + update);
                    // Once it has taken, Android stops this, maybe before it gets here.
                    if (!installed.output.contains("Success")) {
                        listener.log("the launcher's update failed: " + installed.output.trim());
                        listener.say("The launcher couldn't be updated.");
                    }
                }
            }
            if (result != SetupEngine.Result.RESTARTING) stopSelf();
            setActive(false);
            // Stopped: carry on by itself once what it waits for is there, if it does.
            main.post(() -> SetupResume.watch(this));
        }, "setup").start();
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (sr != null) sr.unbind();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /**
     * Waits until the device has finished starting (sys.boot_completed). The launcher can start setup well before then,
     * and Android announces it to apps only after a long queue of others.
     */
    private static void waitUntilStarted() {
        for (int i = 0; i < 300; i++) {
            try {
                Process p = new ProcessBuilder("getprop", "sys.boot_completed").start();
                String value;
                try (java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    value = r.readLine();
                }
                p.destroy();
                if ("1".equals(value == null ? null : value.trim())) return;
            } catch (Exception e) {
                return;
            }
            android.os.SystemClock.sleep(1000);
        }
    }

    /**
     * Carries on with setup if it restarted the device: it asked for a restart, and the device has started since. The
     * launcher may also start in the moments between asking and the restart.
     */
    static void resumeIfRestarted(Context context) {
        if (resumePending(context)) {
            context.startForegroundService(new Intent(context, SetupService.class).putExtra(EXTRA_RESUME, true));
        }
    }

    /** Whether setup restarted the device, which has started since, so setup is about to carry on. */
    private static boolean resumePending(Context context) {
        SetupEngine.State state = new FileStore(context).load();
        return SetupEngine.resumesAfterBoot(state) && !state.restartRequestedIn.equals(bootIdOf());
    }

    /**
     * Whether setup has run to the end on this device. Never run, there is no progress file; stopped partway, or ended
     * by the device going off in the middle, the file still says it is in progress. A run of Satellite Updates counts
     * the same way.
     */
    static boolean hasFinished(Context context) {
        return FileStore.file(context).exists() && !new FileStore(context).load().inProgress;
    }

    /**
     * Starts setup, with its default options, if it has never finished and isn't running: for a launcher opened as an
     * app, which is how it is started on a device it was installed on without a computer (Satellite Setup starts setup
     * itself). Until setup has installed the hook, the launcher gets none of the keypad, so there is nothing else it
     * could do.
     */
    static void startIfNeverFinished(Context context) {
        if (isActive(context) || hasFinished(context)) return;
        Log.i(TAG, "setup has never finished: starting it");
        context.startForegroundService(new Intent(context, SetupService.class));
    }

    /** Whether setup is running, or about to carry on after its restart. */
    static boolean isActive(Context context) {
        return active || resumePending(context);
    }

    /** The last thing setup said. */
    static String lastSaid() { return lastSaid; }

    /** Have {@code watcher} told (on any thread) when setup starts or ends. */
    static void watch(Runnable watcher) { watchers.add(watcher); }

    static void unwatch(Runnable watcher) { watchers.remove(watcher); }

    private static void setActive(boolean value) {
        active = value;
        for (Runnable watcher : watchers) watcher.run();
    }

    /** Speak now if Orbit's screen reader is ready, or else as soon as it is. */
    private void say(String message) {
        lastSaid = message;
        synchronized (unspoken) {
            if (sr == null || !sr.isReady() || android.os.SystemClock.uptimeMillis() < speakAfter) {
                unspoken.add(message);
                return;
            }
        }
        sr.speak(message);
    }

    private void speakUnspoken() {
        if (android.os.SystemClock.uptimeMillis() < speakAfter) return; // a later call says them
        List<String> messages;
        synchronized (unspoken) {
            messages = new ArrayList<>(unspoken);
            unspoken.clear();
        }
        if (!messages.isEmpty()) sr.speak(String.join(" ", messages));
    }

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Setup", NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("Setting up the device")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .build();
    }

    /** How setup was left: its progress as saved. */
    static SetupEngine.State savedState(Context context) {
        return new FileStore(context).load();
    }

    /** An id that changes with every start of the device. */
    static String bootIdOf() {
        try {
            return new String(Files.readAllBytes(new File("/proc/sys/kernel/random/boot_id").toPath()),
                    StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    /** Writes to files/setup.log and Android's log, and speaks. */
    private static final class Listener implements SetupEngine.Listener {
        private final SetupService service;
        private final File log;

        Listener(SetupService service) {
            this.service = service;
            this.log = new File(service.getFilesDir(), "setup.log");
        }

        @Override public synchronized void log(String message) {
            Log.i(TAG, "setup: " + message);
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()) + " " + message + "\n";
            try (FileOutputStream out = new FileOutputStream(log, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                Log.e(TAG, "setup log not written", e);
            }
        }

        @Override public void say(String message) {
            log("said: " + message);
            service.say(message);
        }
    }

    /** Setup's progress in files/setup-state.json. */
    private static final class FileStore implements SetupEngine.Store {
        private final File file;

        FileStore(Context context) { file = file(context); }

        static File file(Context context) { return new File(context.getFilesDir(), "setup-state.json"); }

        @Override public SetupEngine.State load() {
            SetupEngine.State state = new SetupEngine.State();
            try {
                JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                state.inProgress = o.optBoolean("inProgress");
                state.needsRestart = o.optBoolean("needsRestart");
                state.restartRequestedIn = o.optString("restartRequestedIn", null);
                state.restarts = o.optInt("restarts");
                String resume = o.optString("resume", null);
                if (resume != null) {
                    try {
                        state.resume = SetupEngine.Resume.valueOf(resume);
                    } catch (IllegalArgumentException e) {
                        // A kind this version doesn't know: as if cut off.
                    }
                }
                state.stoppedIn = o.optString("stoppedIn", null);
                state.automaticStarts = o.optInt("automaticStarts");
            } catch (Exception e) {
                // Never run, or unreadable: start afresh.
            }
            return state;
        }

        @Override public void save(SetupEngine.State state) {
            try {
                JSONObject o = new JSONObject();
                o.put("inProgress", state.inProgress);
                o.put("needsRestart", state.needsRestart);
                if (state.restartRequestedIn != null) o.put("restartRequestedIn", state.restartRequestedIn);
                o.put("restarts", state.restarts);
                if (state.resume != null) o.put("resume", state.resume.name());
                if (state.stoppedIn != null) o.put("stoppedIn", state.stoppedIn);
                o.put("automaticStarts", state.automaticStarts);
                File tmp = new File(file.getPath() + ".new");
                Files.write(tmp.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
                if (!tmp.renameTo(file)) throw new Exception("rename failed");
            } catch (Exception e) {
                Log.e(TAG, "setup state not saved", e);
            }
        }
    }
}
