package dev.emassey0135.satellite.launcher;

import java.util.List;

/**
 * Runs the device setup's steps in order. Every step checks first and only changes what isn't already as it should be,
 * so the whole list is run from the top each time: after a restart, after a step stopped, or to repair a setup later.
 * Nothing records which step was reached; the device itself is the record.
 *
 * <p>A step that changed something that only takes effect after a restart says so, and the next {@link #RESTART}
 * point in the list restarts the device; setup carries on from the top once it is back up. Restarts are counted, so a
 * change that never takes effect stops setup instead of restarting forever.
 */
final class SetupEngine {
    /** The most restarts one run of setup may make; the full setup needs at most three. */
    static final int MAX_RESTARTS = 5;

    /**
     * How many times in a row setup starts by itself to try again after stopping for something that may go right
     * another time ({@link Resume#AT_START}), before it waits for someone to start it.
     */
    static final int MAX_AUTOMATIC_STARTS = 3;

    /** When setup that stopped carries on by itself. */
    enum Resume {
        /** Once the charger is connected or the battery is at least half full: it stopped for the battery. */
        WHEN_CHARGED,
        /** Once the device is online: it stopped for a download it couldn't make. */
        WHEN_ONLINE,
        /** The next time the device starts, a few times at most: something failed that may go right another time. */
        AT_START,
        /** Only when someone starts setup again: something only they can change, or that would fail the same way. */
        NEVER,
    }

    /** What a step found or did. */
    enum Outcome {
        /** Already as it should be, or done now. */
        DONE,
        /** Done, but it takes effect only after a restart. */
        NEEDS_RESTART,
    }

    interface Step {
        /** What the step is for, as written to the log. */
        String name();
        Outcome run() throws Exception;
    }

    /** Setup can't go on: the device isn't suitable, something failed, or it waits for the user. */
    static final class StopException extends Exception {
        /** What to tell the user. */
        final String spoken;

        /** When setup carries on by itself. */
        final Resume resume;

        StopException(String spoken) {
            this(spoken, Resume.AT_START);
        }

        StopException(String spoken, Resume resume) {
            super(spoken);
            this.spoken = spoken;
            this.resume = resume;
        }
    }

    /** In the list of steps, the point where the device restarts if an earlier step needs it. */
    static final Step RESTART = new Step() {
        @Override public String name() { return "restart if needed"; }
        @Override public Outcome run() { return Outcome.DONE; }
    };

    /** Setup's progress kept across restarts. */
    static final class State {
        boolean inProgress;
        boolean needsRestart;
        /** The boot that asked for a restart, so that the next run can tell whether it happened. */
        String restartRequestedIn;
        int restarts;
        /** When a run that stopped carries on by itself; null for one that didn't stop (cut off by the device going off). */
        Resume resume;
        /** The boot a run stopped in, so that {@link Resume#AT_START} waits for the next one. */
        String stoppedIn;
        /** How many runs in a row setup started by itself; someone starting it begins the count again. */
        int automaticStarts;
    }

    interface Store {
        State load();
        void save(State state);
    }

    interface Device {
        /** An id that changes with every boot. */
        String bootId();
        void restart() throws Exception;
    }

    interface Listener {
        void log(String message);
        /** Something the user should hear. */
        void say(String message);
    }

    /** How a run ended. */
    enum Result { FINISHED, RESTARTING, STOPPED }

    private final List<Step> steps;
    private final Store store;
    private final Device device;
    private final Listener listener;

    SetupEngine(List<Step> steps, Store store, Device device, Listener listener) {
        this.steps = steps;
        this.store = store;
        this.device = device;
        this.listener = listener;
    }

    /**
     * Run the steps from the top. {@code started} is true when someone started setup (rather than the device coming
     * back up from setup's own restart), which also allows it as many restarts again.
     */
    Result run(boolean started) {
        return run(started, false);
    }

    /** {@link #run(boolean)}, {@code automatic} when setup started by itself to carry on after it stopped. */
    Result run(boolean started, boolean automatic) {
        State state = store.load();
        String boot = device.bootId();
        if (!state.inProgress) {
            state = new State();
            state.inProgress = true;
        }
        if (started) state.restarts = 0;
        if (automatic) state.automaticStarts++;
        else if (started) state.automaticStarts = 0;
        state.resume = null;
        state.stoppedIn = null;
        if (state.restartRequestedIn != null && !state.restartRequestedIn.equals(boot)) {
            state.needsRestart = false; // the restart happened
            state.restartRequestedIn = null;
        }
        store.save(state);

        for (Step step : steps) {
            if (step == RESTART) {
                if (!state.needsRestart) continue;
                if (state.restarts >= MAX_RESTARTS) {
                    return stop(state, "Setup stopped, because the device restarted " + state.restarts
                            + " times without finishing.", Resume.NEVER);
                }
                state.restarts++;
                state.restartRequestedIn = boot;
                store.save(state);
                listener.log("restarting (" + state.restarts + ")");
                listener.say("Restarting to continue setup.");
                try {
                    device.restart();
                } catch (Exception e) {
                    listener.log("restart failed: " + e);
                    return stop(state, "Setup stopped, because the device couldn't restart.", Resume.AT_START);
                }
                return Result.RESTARTING;
            }
            listener.log("step: " + step.name());
            try {
                if (step.run() == Outcome.NEEDS_RESTART) {
                    state.needsRestart = true;
                    store.save(state);
                }
            } catch (StopException e) {
                listener.log("stopped at " + step.name() + ": " + e.spoken);
                return stop(state, e.spoken, e.resume);
            } catch (Exception e) {
                listener.log("failed at " + step.name() + ": " + e);
                return stop(state, "Setup stopped, because a step failed: " + step.name() + ".", Resume.AT_START);
            }
        }
        state.inProgress = false;
        state.needsRestart = false;
        state.restartRequestedIn = null;
        store.save(state);
        listener.log("finished");
        listener.say("Setup is complete.");
        return Result.FINISHED;
    }

    /** Whether setup restarted the device and should carry on now that it is back up. */
    static boolean resumesAfterBoot(State state) {
        return state.inProgress && state.restartRequestedIn != null;
    }

    /** Stop where setup is, saying why and when it carries on by itself; starting it again carries on. */
    private Result stop(State state, String spoken, Resume resume) {
        state.resume = resume;
        state.stoppedIn = device.bootId();
        store.save(state);
        listener.say(spoken + carriesOn(state));
        return Result.STOPPED;
    }

    /** What is said after why setup stopped: when it carries on by itself, if it does. */
    private static String carriesOn(State state) {
        switch (state.resume) {
            case WHEN_CHARGED: return " Setup carries on by itself once the charger is connected.";
            case WHEN_ONLINE: return " Setup carries on by itself once the device is online.";
            case AT_START:
                if (state.automaticStarts < MAX_AUTOMATIC_STARTS) return " Setup tries again the next time the device starts.";
                return " To try again, open the Satellite Launcher from the list of apps.";
            default: return "";
        }
    }

    /**
     * What setup that stopped waits for before it carries on by itself, as of the boot {@code boot}; null when it won't:
     * it finished, carries on after its own restart instead ({@link #resumesAfterBoot}), waits for someone, or has
     * tried by itself as often as it may. A run cut off by the device going off tries again at the next start.
     */
    static Resume waitsFor(State state, String boot) {
        if (!state.inProgress || resumesAfterBoot(state)) return null;
        Resume resume = state.resume != null ? state.resume : Resume.AT_START;
        switch (resume) {
            case AT_START:
                return state.automaticStarts < MAX_AUTOMATIC_STARTS && !boot.equals(state.stoppedIn) ? resume : null;
            case NEVER: return null;
            default: return resume;
        }
    }
}
