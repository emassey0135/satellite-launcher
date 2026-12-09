package dev.emassey0135.satellite.launcher

import android.app.Activity
import android.os.Bundle
import dev.emassey0135.orbit.session.OrbitSession
import dev.emassey0135.orbit.ui.OrbitUi

/**
 * The power options ([powerOptions]), shown as a dialog over whatever app is in front when the power button is
 * pressed: the power button receiver in [LauncherApp] opens it in place of Orbit's own power dialog. Going back from
 * the options, or cancelling, closes it. It opens in a task of its own (an empty task affinity in the manifest), so
 * that closing it returns to the app it opened over; in the launcher's task it would bring the home screen forward.
 *
 * It takes the keypad under a name of its own ([KEYPAD_NAME]): Orbit keeps one registration for each name, and under
 * the launcher's it would replace the launcher's and take it away as it closed.
 */
class PowerDialogActivity : Activity() {
    private lateinit var session: OrbitSession
    private lateinit var ui: OrbitUi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(true)
        session = OrbitSession(this, "Power", keypadName = KEYPAD_NAME)
        ui = OrbitUi.on(session)
        ui.onEmpty = ::finish
        ui.powerOptions(session.reader)
        session.created()
    }

    override fun onResume() {
        super.onResume()
        session.resumed()
    }

    override fun onPause() {
        session.paused()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        session.windowFocus(hasFocus)
    }

    override fun onDestroy() {
        session.destroyed()
        super.onDestroy()
    }

    private companion object {
        const val KEYPAD_NAME = "dev.emassey0135.satellite.launcher.power"
    }
}
