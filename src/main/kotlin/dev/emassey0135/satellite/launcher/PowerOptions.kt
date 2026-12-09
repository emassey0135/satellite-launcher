package dev.emassey0135.satellite.launcher

import dev.emassey0135.orbit.OrbitReader
import dev.emassey0135.orbit.ui.OrbitUi

/**
 * The power options, the same in the launcher's menu and in the dialog the power button opens: Shut Down and Restart,
 * each asked about again before it is done, and Cancel. [cancelled] runs when nothing is done.
 */
internal fun OrbitUi.powerOptions(reader: OrbitReader, cancelled: () -> Unit = {}) = launch {
    val choice = choose("Power", listOf("Shut Down", "Restart", "Cancel"))
    if (choice == null || choice == 2) return@launch cancelled()
    val restart = choice == 1
    if (!confirm(if (restart) "Restart the device?" else "Shut down the device?")) return@launch cancelled()
    reader.speak(if (restart) "Restarting" else "Shutting down")
    Power.goInBackground(reader, restart)
}
