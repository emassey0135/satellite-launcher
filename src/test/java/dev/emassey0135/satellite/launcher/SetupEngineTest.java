package dev.emassey0135.satellite.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import dev.emassey0135.satellite.launcher.SetupEngine.Outcome;
import dev.emassey0135.satellite.launcher.SetupEngine.Resume;
import dev.emassey0135.satellite.launcher.SetupEngine.Result;
import dev.emassey0135.satellite.launcher.SetupEngine.Step;
import dev.emassey0135.satellite.launcher.SetupEngine.StopException;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class SetupEngineTest {
    private final FakeDevice device = new FakeDevice();
    private final MemoryStore store = new MemoryStore();
    private final List<String> said = new ArrayList<>();
    private final List<String> ran = new ArrayList<>();

    @Test public void runsEveryStepAndFinishes() {
        SetupEngine engine = engine(step("a", Outcome.DONE), SetupEngine.RESTART, step("b", Outcome.DONE));
        assertEquals(Result.FINISHED, engine.run(true));
        assertEquals(Arrays.asList("a", "b"), ran);
        assertEquals(0, device.restarts);
        assertFalse(store.state.inProgress);
        assertEquals("Setup is complete.", said.get(said.size() - 1));
    }

    @Test public void restartsAtTheNextPointAndCarriesOnAfterwards() {
        Toggle installed = new Toggle();
        Step install = new Step() {
            @Override public String name() { return "install"; }
            @Override public Outcome run() {
                ran.add("install");
                if (installed.on) return Outcome.DONE;
                installed.on = true;
                return Outcome.NEEDS_RESTART;
            }
        };
        SetupEngine engine = engine(install, step("before restart", Outcome.DONE), SetupEngine.RESTART,
                step("after restart", Outcome.DONE));
        assertEquals(Result.RESTARTING, engine.run(true));
        assertEquals(Arrays.asList("install", "before restart"), ran);
        assertEquals(1, device.restarts);
        assertTrue(SetupEngine.resumesAfterBoot(store.state));

        device.boot++;
        ran.clear();
        assertEquals(Result.FINISHED, engine.run(false));
        assertEquals(Arrays.asList("install", "before restart", "after restart"), ran);
        assertEquals(1, device.restarts);
        assertFalse(SetupEngine.resumesAfterBoot(store.state));
    }

    @Test public void aRestartThatDidntHappenIsAskedForAgain() {
        SetupEngine engine = engine(step("a", Outcome.NEEDS_RESTART), SetupEngine.RESTART);
        engine.run(true);
        engine.run(false); // same boot: the restart never happened
        assertEquals(2, device.restarts);
    }

    @Test public void stopsAtAStepThatCantGoOnAndSaysWhy() {
        Step stop = new Step() {
            @Override public String name() { return "stop"; }
            @Override public Outcome run() throws StopException { throw new StopException("Charge the battery.", Resume.WHEN_CHARGED); }
        };
        SetupEngine engine = engine(step("a", Outcome.DONE), stop, step("never", Outcome.DONE));
        assertEquals(Result.STOPPED, engine.run(true));
        assertEquals(Arrays.asList("a"), ran);
        assertEquals("Charge the battery. Setup carries on by itself once the charger is connected.", said.get(said.size() - 1));
        assertTrue(store.state.inProgress);
        assertFalse(SetupEngine.resumesAfterBoot(store.state)); // only setup's own restarts resume it so
    }

    @Test public void aFailingStepStopsSetup() {
        Step fail = new Step() {
            @Override public String name() { return "broken"; }
            @Override public Outcome run() { throw new IllegalStateException("boom"); }
        };
        assertEquals(Result.STOPPED, engine(fail).run(true));
        assertTrue(said.get(said.size() - 1).contains("broken"));
    }

    @Test public void givesUpAfterTooManyRestarts() {
        SetupEngine engine = engine(step("never takes effect", Outcome.NEEDS_RESTART), SetupEngine.RESTART);
        Result result = engine.run(true);
        for (int i = 0; i < SetupEngine.MAX_RESTARTS && result == Result.RESTARTING; i++) {
            device.boot++;
            result = engine.run(false);
        }
        assertEquals(Result.STOPPED, result);
        assertEquals(SetupEngine.MAX_RESTARTS, device.restarts);
        device.boot++;
        assertEquals(Result.RESTARTING, engine.run(true)); // starting it again allows restarts again
    }

    /** A step that stops setup, saying "stopped", to carry on as [resume] says. */
    private Step stopping(Resume resume) {
        return new Step() {
            @Override public String name() { return "stopping"; }
            @Override public Outcome run() throws StopException { throw new StopException("stopped.", resume); }
        };
    }

    @Test public void stoppedForTheBatteryItWaitsForTheChargerAndSaysSo() {
        assertEquals(Result.STOPPED, engine(stopping(Resume.WHEN_CHARGED)).run(true));
        assertEquals("stopped. Setup carries on by itself once the charger is connected.", said.get(said.size() - 1));
        assertEquals(Resume.WHEN_CHARGED, SetupEngine.waitsFor(store.state, device.bootId()));
        assertTrue("still in progress, so it hasn't finished", store.state.inProgress);
    }

    @Test public void stoppedForSomethingElseItTriesAgainAtTheNextStartThreeTimesInARow() {
        SetupEngine engine = engine(stopping(Resume.AT_START));
        engine.run(true);
        assertEquals("stopped. Setup tries again the next time the device starts.", said.get(said.size() - 1));
        assertNull("not again in the same start of the device", SetupEngine.waitsFor(store.state, device.bootId()));
        for (int tries = 1; tries <= SetupEngine.MAX_AUTOMATIC_STARTS; tries++) {
            device.boot++;
            assertEquals(Resume.AT_START, SetupEngine.waitsFor(store.state, device.bootId()));
            engine.run(true, true);
        }
        assertEquals("stopped. To try again, open the Satellite Launcher from the list of apps.", said.get(said.size() - 1));
        device.boot++;
        assertNull("it has tried by itself as often as it may", SetupEngine.waitsFor(store.state, device.bootId()));
        engine.run(true);
        device.boot++;
        assertEquals("someone starting it begins the count again", Resume.AT_START, SetupEngine.waitsFor(store.state, device.bootId()));
    }

    @Test public void whatOnlyThePersonCanChangeWaitsForThem() {
        engine(stopping(Resume.NEVER)).run(true);
        assertEquals("stopped.", said.get(said.size() - 1));
        device.boot++;
        assertNull(SetupEngine.waitsFor(store.state, device.bootId()));
    }

    @Test public void aRunCutOffByTheDeviceGoingOffTriesAgainAtTheNextStart() {
        store.state.inProgress = true; // as a run leaves it while it is under way
        assertEquals(Resume.AT_START, SetupEngine.waitsFor(store.state, device.bootId()));
    }

    @Test public void aFinishedSetupOrOneRestartingWaitsForNothing() {
        engine(step("a", Outcome.DONE)).run(true);
        assertNull(SetupEngine.waitsFor(store.state, device.bootId()));
        engine(step("a", Outcome.NEEDS_RESTART), SetupEngine.RESTART).run(true);
        device.boot++;
        assertNull("it carries on after its restart instead", SetupEngine.waitsFor(store.state, device.bootId()));
    }

    private SetupEngine engine(Step... steps) {
        return new SetupEngine(Arrays.asList(steps), store, device, new SetupEngine.Listener() {
            @Override public void log(String message) { }
            @Override public void say(String message) { said.add(message); }
        });
    }

    private Step step(String name, Outcome outcome) {
        return new Step() {
            @Override public String name() { return name; }
            @Override public Outcome run() {
                ran.add(name);
                return outcome;
            }
        };
    }

    private static final class Toggle {
        boolean on;
    }

    private static final class FakeDevice implements SetupEngine.Device {
        int boot;
        int restarts;

        @Override public String bootId() { return "boot-" + boot; }
        @Override public void restart() { restarts++; }
    }

    /** Keeps a copy, as a file would, so that later changes to the engine's object aren't saved by accident. */
    private static final class MemoryStore implements SetupEngine.Store {
        SetupEngine.State state = new SetupEngine.State();

        @Override public SetupEngine.State load() { return copy(state); }
        @Override public void save(SetupEngine.State s) { state = copy(s); }

        private static SetupEngine.State copy(SetupEngine.State s) {
            SetupEngine.State c = new SetupEngine.State();
            c.inProgress = s.inProgress;
            c.needsRestart = s.needsRestart;
            c.restartRequestedIn = s.restartRequestedIn;
            c.restarts = s.restarts;
            c.resume = s.resume;
            c.stoppedIn = s.stoppedIn;
            c.automaticStarts = s.automaticStarts;
            return c;
        }
    }
}
