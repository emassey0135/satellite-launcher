package dev.emassey0135.satellite.launcher;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Reading whether Android plans to start a screen reader again, from dumpsys activity services. */
public class ReaderWatchTest {
    private static final String SERVICE = "io.github.aaron_gh.sandfly/com.google.android.marvin.talkback.TalkBackService";
    private static final String IME = "io.github.aaron_gh.sandfly/com.google.android.accessibility.brailleime.BrailleIme";

    private static String dump(String... restarting) {
        StringBuilder s = new StringBuilder("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  User 0 active services:\n"
                + "  * ServiceRecord{9ad3564 u0 " + SERVICE + "}\n    restartCount=1 nextRestartTime=+737ms\n");
        if (restarting.length > 0) s.append("\n  Restarting services:\n");
        for (String r : restarting) s.append("  * Restarting ServiceRecord{827e202 u0 ").append(r).append("}\n");
        return s.toString();
    }

    @Test public void aPlannedRestartIsFound() {
        assertTrue(ReaderWatch.restarting(dump(IME, SERVICE), SERVICE));
    }

    @Test public void onlyTheAccessibilityServiceCounts() {
        assertFalse(ReaderWatch.restarting(dump(IME), SERVICE));
        assertFalse(ReaderWatch.restarting(dump(), SERVICE));
    }
}
