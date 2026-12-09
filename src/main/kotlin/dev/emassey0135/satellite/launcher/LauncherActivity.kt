package dev.emassey0135.satellite.launcher

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView
import dev.emassey0135.orbit.KeyEvent
import dev.emassey0135.orbit.OrbitWords
import dev.emassey0135.orbit.session.OrbitSession
import dev.emassey0135.orbit.ui.Action
import dev.emassey0135.orbit.ui.HelperText
import dev.emassey0135.orbit.ui.Item
import dev.emassey0135.orbit.ui.ListScreen
import dev.emassey0135.orbit.ui.OrbitUi
import dev.emassey0135.satellite.launcher.LauncherModel.Node
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile

/**
 * The home screen, drawn on the Orbit SDK's screen stack ([OrbitUi]). Each folder is a list ([FolderScreen]) of its
 * visible apps, folders and built-in actions, with the keys of Orbit's own lists; the menu key offers what can be done
 * with the row in hand, then with the folder. The launcher adds going to the top (Space with Z or a full cell, and the
 * Orbit Player's HOME, which Orbit turns into Android's), the recent apps (Space with R) and the notification shade
 * (Space with N). What Orbit is told is shown in large text too, for a sighted helper.
 */
class LauncherActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val license = LicenseChecker()
    private lateinit var model: LauncherModel
    private lateinit var session: OrbitSession
    private lateinit var ui: OrbitUi
    private lateinit var view: TextView

    /** The top-level folder's list, once the menu has loaded. */
    private var home: FolderScreen? = null

    /** Whether Orbit's screen reader has been ready yet: the license and updates are first checked then. */
    private var started = false

    /** Between onResume and onStop: HOME pressed now means "go to the top". */
    private var inFront = false

    /** HOME arrived while in front: onResume, which always follows, goes to the top. */
    private var homePressed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            setPadding(32, 32, 32, 32)
            text = "Loading"
        }
        setContentView(view)

        model = LauncherModel(this)
        session = OrbitSession(this, "Launcher")
        ui = OrbitUi.on(session, reader = HelperText(session.reader, OrbitWords()) { view.text = it })
        val stackKey = session.onKey
        session.onKey = { event, phone -> key(event, phone, stackKey) }
        val stackReady = session.onReady
        session.onReady = {
            // While setup runs it speaks for itself, and the menu is told once it is done (setupChanged).
            if (!SetupService.isActive(this)) stackReady()
            if (!started) {
                started = true
                refreshLicense(false)
                checkForUpdates(false)
            }
        }
        model.load {
            val folder = FolderScreen(model.root)
            home = folder
            ui.push(folder)
        }
        BootReceiver.rescheduleOrbitAgendas(this)
        SetupService.watch(setupChanged)
        startSetupIfOpened(intent)
        showSetup()
        session.created()
    }

    override fun onResume() {
        super.onResume()
        inFront = true
        session.resumed()
        model.refreshApps { ui.refresh() } // apps may have been installed, removed, enabled or disabled meanwhile
        if (started) refreshLicense(false) // Plus may have been bought or have run out meanwhile
        if (started) checkForUpdates(false)
        // Back from an app, the menu is told again, as Orbit's own launcher is.
        if (homePressed) {
            homePressed = false
            goTop()
        } else {
            retell()
        }
    }

    override fun onPause() {
        // First thing: whatever else leaving does, the keypad is the next app's.
        session.paused()
        super.onPause()
    }

    /**
     * The keypad is the launcher's only while its window has focus. A system window over it (an app-not-responding or
     * crash dialog, a SystemUI pop-up) takes focus without pausing the launcher, and Backtalk reads and drives that
     * window, so the keypad stays with Backtalk until it closes.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        session.windowFocus(hasFocus)
    }

    override fun onStop() {
        inFront = false
        super.onStop()
    }

    /**
     * Android's Back, from Backtalk or SandFly rather than the keypad, which the launcher's lists handle themselves.
     * The home app stays: closed, Android would start a new copy at once, and nothing is gained.
     */
    @Deprecated("Android 11's way, which the Orbits run")
    override fun onBackPressed() { }

    /** HOME while the launcher is already showing goes to the top, like Space with Z. Coming back from an app keeps the place. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (inFront && intent.hasCategory(Intent.CATEGORY_HOME)) homePressed = true
        startSetupIfOpened(intent)
    }

    /**
     * Opened as an app (Open after installing it, or from a list of apps) on a device where setup has never finished:
     * setup starts, so that the launcher can be set up without a computer. Not as the home app, so a setup that keeps
     * stopping isn't started again at every start of the device, and not when Satellite Setup starts it itself.
     */
    private fun startSetupIfOpened(intent: Intent?) {
        if (intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            SetupService.startIfNeverFinished(this)
        }
    }

    override fun onDestroy() {
        SetupService.unwatch(setupChanged)
        session.destroyed()
        super.onDestroy()
    }

    // ---- keys and telling ------------------------------------------------------------------------------------------

    private fun key(event: KeyEvent, phone: Boolean, stack: (KeyEvent, Boolean) -> Unit) {
        if (!model.isLoaded) return
        if (SetupService.isActive(this)) {
            // Nothing opens while setup runs; a key only says that it is, after what setup is saying.
            if (event.action == KeyEvent.PRESS || event.action == KeyEvent.CHORD) {
                ui.say("Setup is still running. " + SetupService.lastSaid())
            }
            return
        }
        // The first key from a phone keypad (the Orbit Player, which has no Plus tier) shows the Plus apps.
        if (model.setPhoneKeypad(phone)) ui.refresh()
        if (event.action == KeyEvent.CHORD && event.name in TOP_CHORDS && ui.top is FolderScreen) {
            goTop()
            return
        }
        stack(event, phone)
    }

    /** The screen in front told again whole, as it is when the launcher comes back to the front. */
    private fun retell() {
        if (session.reader.isReady && !SetupService.isActive(this)) ui.readerReady()
    }

    /** Back to the first item of the top-level folder, closing whatever was open over it, and said. */
    private fun goTop() {
        val folder = home ?: return
        folder.atTop = true
        if (ui.top === folder) {
            retell()
        } else {
            ui.batch { ui.screens.asReversed().filter { it !== folder }.forEach(ui::close) }
        }
    }

    /** Says [text] at once, as the result of what was chosen. */
    private fun say(text: String) = session.reader.speak(text)

    /**
     * Setup started or ended. While it runs, the launcher shows only that it does, so that nobody takes the device for
     * set up or opens apps while setup works; once it ends, the menu is back and told.
     */
    private val setupChanged = Runnable {
        main.post {
            showSetup()
            if (!SetupService.isActive(this)) retell()
        }
    }

    private fun showSetup() {
        if (SetupService.isActive(this)) view.text = "Setting up the device\n\nPlease wait"
    }

    // ---- folders ---------------------------------------------------------------------------------------------------

    /** One folder's visible contents, Plus gating applied. The top level is Home, which Back never leaves. */
    private inner class FolderScreen(val folder: Node) : ListScreen("", { emptyList() }, "Empty") {
        /** Told next on its first item: going to the top. */
        var atTop = false

        override val title: String get() = if (folder === model.root) HOME else folder.folderName

        override val loaded: Boolean get() = model.isLoaded

        override fun items(): List<Item> = folder.children.filter(model::isVisible).map { row(it, folder) }

        override fun actions(): List<Action> = listOf(
            Action("New folder here") { newFolder(folder, enter = false) },
            Action("Show hidden apps") { showHiddenApps() },
        )

        override fun tellShown() {
            if (atTop) {
                atTop = false
                rebuild(items().firstOrNull()?.key)
            }
            super.tellShown()
        }

        override fun back(): Boolean {
            if (folder !== model.root) return false
            say(HOME)
            return true
        }

        /** Space with R and N, as in Backtalk: the recent apps and the notification shade. */
        override fun letter(letter: Char): Boolean = when (letter) {
            'r' -> { openRecents(); true }
            'n' -> { openNotifications(); true }
            else -> false
        }

        /** A folder deleted from under it closes. */
        override fun stands(): Boolean = folder === model.root || model.parentOf(folder) != null
    }

    /** What names a row across a refresh: an app by its package, an action by its id, a folder by itself. */
    private fun keyOf(node: Node): String = when {
        node.isApp -> "app:" + node.pkg
        node.isAction -> "action:" + node.actionId
        else -> "folder:" + System.identityHashCode(node)
    }

    private fun row(node: Node, container: Node): Item = Item(
        key = keyOf(node),
        text = model.labelOf(node),
        open = { open(node) },
        actions = nodeActions(node, container),
        detail = if (node.isFolder) "folder" else "",
        title = model.labelOf(node),
    )

    private fun open(node: Node) = when {
        node.isFolder -> ui.push(FolderScreen(node))
        node.isApp -> launch(node)
        else -> doAction(node.actionId)
    }

    /** What the menu key offers for [node], ahead of its folder's own actions. */
    private fun nodeActions(node: Node, container: Node): List<Action> = buildList {
        add(Action(if (node.isFolder) "Open" else if (node.isApp) "Launch" else "Activate") { open(node) })
        add(Action("Move up") { reorder(node, -1) })
        add(Action("Move down") { reorder(node, 1) })
        add(Action("Move to folder") { moveToFolder(node, container) })
        if (node.isFolder) {
            add(Action("Rename folder") { rename(node) })
            add(Action("New folder inside") { newFolder(node, enter = true) })
            add(Action("Delete folder") { deleteFolder(node) })
        } else if (node.isApp) {
            add(Action("Hide from menu") { hide(node) })
        }
    }

    private fun reorder(node: Node, delta: Int) {
        if (!model.reorder(node, delta)) return ui.refused(if (delta < 0) "Already first" else "Already last")
        ui.refresh()
        // The same item in hand, at its new place, which is what is said.
        ui.top?.tellMoved()
    }

    private fun moveToFolder(node: Node, container: Node) {
        val targets = model.moveTargets(node, container)
        if (targets.isEmpty()) return ui.refused("No other folders")
        val names = targets.keys.toList()
        ui.choose("Move ${model.labelOf(node)} to", names) { chosen ->
            val dest = chosen?.let { targets[names[it]] } ?: return@choose
            if (model.removeFromTree(node)) dest.children.add(node)
            model.save()
            ui.refresh()
            ui.announce("Moved to " + if (dest === model.root) HOME else dest.folderName)
        }
    }

    private fun rename(folder: Node) {
        ui.askLine("New name for ${model.labelOf(folder)}", initial = folder.folderName) { name ->
            if (name == null) return@askLine
            folder.folderName = uniqueFolderName(model.parentOf(folder) ?: model.root, name)
            model.save()
            ui.land(keyOf(folder))
            ui.announce("Renamed to " + folder.folderName)
        }
    }

    /** A new folder in [container]; with [enter], [container] is opened to show it. */
    private fun newFolder(container: Node, enter: Boolean) {
        ui.askLine("New folder name") { name ->
            if (name == null) return@askLine
            val folder = Node.folder(uniqueFolderName(container, name))
            container.children.add(folder)
            model.save()
            if (enter) ui.push(FolderScreen(container)) else ui.land(keyOf(folder))
            ui.announce("Created " + folder.folderName)
        }
    }

    private fun deleteFolder(folder: Node) {
        if (folder.children.isNotEmpty()) return ui.refused("Folder is not empty")
        model.removeFromTree(folder)
        model.save()
        ui.refresh()
        ui.announce("Folder deleted")
    }

    private fun hide(app: Node) {
        model.hidden.add(app.pkg)
        model.removeFromTree(app)
        model.save()
        ui.refresh()
        ui.announce(model.labelOf(app) + " hidden")
    }

    private fun showHiddenApps() {
        val hidden = model.hiddenApps().entries.toList()
        if (hidden.isEmpty()) return ui.refused("No hidden apps")
        ui.choose("Hidden apps", hidden.map { "Show " + it.value }) { chosen ->
            val app = chosen?.let { hidden[it] } ?: return@choose
            model.unhide(app.key)
            ui.refresh()
            ui.announce(app.value + " shown")
        }
    }

    /** A non-empty folder name unique within [container]; "Folder N" when blank. */
    private fun uniqueFolderName(container: Node, requested: String): String {
        val base = requested.trim()
        if (base.isEmpty()) return generateSequence(1) { it + 1 }.map { "Folder $it" }.first { !hasFolder(container, it) }
        if (!hasFolder(container, base)) return base
        return generateSequence(2) { it + 1 }.map { "$base $it" }.first { !hasFolder(container, it) }
    }

    private fun hasFolder(container: Node, name: String): Boolean = container.children.any { it.isFolder && it.folderName == name }

    // ---- launching and actions -------------------------------------------------------------------------------------

    private fun launch(app: Node) {
        val label = model.labelOf(app)
        val intent = packageManager.getLaunchIntentForPackage(app.pkg) ?: return say("Cannot open $label")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        say("Opening $label")
        try {
            startActivity(intent)
        } catch (e: Exception) {
            say("Could not open $label")
        }
    }

    private fun launchComponent(pkg: String, cls: String, name: String) {
        try {
            say("Opening $name")
            startActivity(Intent(Intent.ACTION_MAIN).setComponent(ComponentName(pkg, cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            say("Could not open $name")
        }
    }

    private fun doAction(id: String) {
        when (id) {
            "time" -> say(SimpleDateFormat(if (DateFormat.is24HourFormat(this)) "H:mm" else "h:mm a", Locale.getDefault()).format(Date()))
            "date" -> say(SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date()))
            "battery" -> sayInBackground { batteryText() ?: "Battery status unavailable" }
            "sr_settings" -> launchComponent("com.orbit.screenreader", "com.orbit.screenreader.settings.SettingsActivity", "Screen Reader Settings")
            "about" -> sayInBackground {
                val battery = batteryText()
                val firmware = session.reader.ask<String?>(null) { it.firmwareVersion }
                val serial = session.reader.ask<String?>(null) { it.serialNumber }
                buildString {
                    append("About device. ")
                    if (serial != null) append("Serial $serial. ")
                    if (firmware != null) append("Firmware $firmware. ")
                    if (battery != null) append("$battery.")
                }
            }
            "plus" -> refreshLicense(true)
            "updates" -> checkForUpdates(true)
            "recents" -> openRecents()
            "notifications" -> openNotifications()
            "power" -> ui.powerOptions(session.reader)
            "format" -> ui.confirm("Format SD card? This erases everything on it") { if (it) formatSdCard() }
            "userguide" -> openUserGuide()
            "setup" -> runSetup()
            "reader" -> chooseReader()
            else -> say("Not available")
        }
    }

    /**
     * The battery level, or null if neither Orbit nor Android knows it. On the Orbit Player, Orbit's screen reader works
     * out its own level from the battery's voltage and current, which can differ from Android's; until it is known which
     * is more reliable, both are given when they differ. While Orbit is still working its level out, Android's is given.
     * Off the main thread: Orbit's screen reader may ask the keypad for it.
     */
    private fun batteryText(): String? {
        val orbit = session.reader.ask(-1) { it.batteryPercentage }
        val system = Power.batteryPercent(this)
        return when {
            orbit < 0 && system < 0 -> null
            orbit < 0 || orbit == system -> "Battery ${if (orbit < 0) system else orbit} percent"
            system < 0 -> "Battery $orbit percent"
            else -> "Battery $orbit percent by Orbit, $system percent by Android"
        }
    }

    /** Says what [text] returns, worked out off the main thread. */
    private fun sayInBackground(text: () -> String) {
        Thread({
            val said = text()
            main.post { say(said) }
        }, "device-info").start()
    }

    /**
     * The stock Android app switcher (Overview), where Backtalk reads the recent apps and their close action. The
     * launcher is not an accessibility service, so it can't call performGlobalAction(RECENTS); instead it presses the
     * recents key through root, which opens the same Overview.
     */
    private fun openRecents() {
        Thread({ RootQuery.run("input keyevent 187") }, "recents").start() // KEYCODE_APP_SWITCH
    }

    /** The notification shade, where Backtalk reads notifications and their actions (dismiss, reply). */
    private fun openNotifications() {
        Thread({ RootQuery.run("cmd statusbar expand-notifications") }, "notifications").start()
    }

    /**
     * Satellite Setup from the menu: to try again once something it stopped for is put right, or to check and repair a
     * device that was set up. Asked first, since it may restart the device.
     */
    private fun runSetup() {
        if (SetupService.isActive(this)) return say("Setup is already running.")
        ui.confirm("Run Satellite Setup? It checks everything Satellite needs and puts right what isn't, and the device may restart.") { yes ->
            if (yes) startForegroundService(Intent(this, SetupService::class.java))
        }
    }

    /**
     * Which screen reader reads Android apps: Backtalk or SandFly. Choosing the other runs setup with it, which installs
     * it if it isn't, has the user allow it to use the Orbit's keys and install its step aside script, and turns it on in
     * place of the first. Setup puts the choice right if it is stopped partway, as it would any other setup.
     */
    private fun chooseReader() {
        if (SetupService.isActive(this)) return say("Setup is running. Choose once it has finished.")
        val readers = Reader.values()
        val on = Reader.enabled(this)
        ui.launch {
            val names = readers.map { if (it == on) "${it.label}, on" else it.label }
            val chosen = ui.choose("Android screen reader", names, (on ?: Reader.chosen(this)).ordinal)
                ?.let { readers[it] } ?: return@launch
            if (chosen == on) return@launch ui.announce("${chosen.label} is already on")
            val download = if (DeviceSetup.isInstalled(packageManager, chosen.pkg)) "" else "downloads ${chosen.label}, "
            val instead = if (on != null) " in place of ${on.label}" else ""
            val question = "Switch to ${chosen.label}? Setup ${download}asks you to let it use the Orbit's keys and to " +
                "install its step aside script, then turns it on$instead."
            if (!ui.confirm(question)) return@launch
            startForegroundService(Intent(this, SetupService::class.java).putExtra(SetupService.EXTRA_READER, chosen.id))
        }
    }

    // ---- user guide ------------------------------------------------------------------------------------------------

    /** Orbit's user guide, from Orbit's installed launcher, in the Book Reader, as Orbit's launcher opens it. */
    private fun openUserGuide() {
        val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
        val out = File(cacheDir, GuideProvider.FILE)
        Thread({
            val problem = try {
                if (extractUserGuide(lang, out)) null else "User guide not found"
            } catch (e: Exception) {
                "Could not open the user guide"
            }
            main.post { if (problem != null) say(problem) else showUserGuide(out) }
        }, "user-guide").start()
    }

    /** Copies the guide in the device's language, else English, to [out]; false if Orbit's launcher has neither. */
    private fun extractUserGuide(lang: String, out: File): Boolean {
        val apk = packageManager.getApplicationInfo("com.orbit.homelauncher", 0).sourceDir
        ZipFile(apk).use { zip ->
            val entry = zip.getEntry("assets/userGuide/user_guide_$lang.docx")
                ?: zip.getEntry("assets/userGuide/user_guide_en.docx")
                ?: return false
            zip.getInputStream(entry).use { input -> FileOutputStream(out).use { Streams.copy(input, it) } }
            return true
        }
    }

    private fun showUserGuide(file: File) {
        val intent = Intent(Intent.ACTION_VIEW).setPackage("com.orbit.bookreader")
            .setDataAndType(Uri.parse("content://$packageName.guide/${GuideProvider.FILE}"),
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("path", file.path)
            .putExtra("skip_db_entry", true)
            .putExtra("from_where", "SatelliteLauncher")
        say("Opening User Guide")
        try {
            startActivity(intent)
        } catch (e: Exception) {
            say("Could not open the user guide")
        }
    }

    // ---- format SD card --------------------------------------------------------------------------------------------

    /** Formats the SD card as portable storage, the way Orbit does: sm partition <adoptable disk> public. */
    private fun formatSdCard() {
        ui.announce("Please wait, formatting the SD card")
        Thread({
            val disk = RootQuery.run("sm list-disks adoptable")?.lines()?.firstOrNull { it.startsWith("disk:") }?.trim()
            if (disk == null) {
                main.post { say("No SD card found") }
                return@Thread
            }
            val result = RootQuery.run("sm partition $disk public")
            val lower = result?.lowercase(Locale.ROOT).orEmpty()
            val ok = result != null && "error" !in lower && "exception" !in lower
            main.post { say(if (ok) "SD card formatted" else "Could not format the SD card") }
        }, "format-sd").start()
    }

    // ---- updates and the license -----------------------------------------------------------------------------------

    /**
     * Looks for newer releases of the hook and the launcher ([Updates]). Asked for (Satellite Updates), it says what it
     * found and offers to install it. By itself, at most once a day, it only says that an update is available, once for
     * each.
     */
    private fun checkForUpdates(asked: Boolean) {
        if (SetupService.isActive(this)) return // setup brings everything up to date itself
        val prefs = getSharedPreferences("launcher", MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!asked && now - prefs.getLong("updates_checked", 0) < UPDATE_CHECK_MS) return
        prefs.edit().putLong("updates_checked", now).apply()
        if (asked) say("Checking for Satellite updates")
        Thread({
            val releases = Updates.available(packageManager)
            main.post {
                when {
                    releases == null -> if (asked) say("Couldn't check for Satellite updates. Check that the device is connected to Wi-Fi.")
                    releases.isEmpty() -> if (asked) say("Satellite is up to date.")
                    asked -> offerUpdates(releases)
                    else -> {
                        val found = Updates.describe(releases)
                        if (found != prefs.getString("updates_announced", "")) {
                            prefs.edit().putString("updates_announced", found).apply()
                            ui.say("A Satellite update is available: $found. Satellite Updates is in the Tools folder.")
                        }
                    }
                }
            }
        }, "updates").start()
    }

    private fun offerUpdates(releases: List<Updates.Release>) {
        val restarts = releases.any { it.app == Updates.App.HOOK }
        val question = "Update ${Updates.describe(releases)}? " +
            if (restarts) "The device restarts to finish." else "The launcher starts again by itself."
        ui.confirm(question) { yes ->
            if (yes) startForegroundService(Intent(this, SetupService::class.java).putExtra(SetupService.EXTRA_UPDATE, true))
        }
    }

    private fun refreshLicense(announce: Boolean) {
        if (announce) say("Checking Plus license")
        license.check { known, active ->
            val changed = known && active != model.licensed
            if (known) model.setLicensed(active)
            if (changed) goTop()
            if (announce) {
                say(if (!known) "Could not check the Plus license" else if (active) "Plus license is active" else "Plus license is not active")
            }
        }
    }

    private companion object {
        const val HOME = "Home"

        /** Space with Z, and Space with a full cell: to the top, as in Orbit's own launcher. */
        val TOP_CHORDS = setOf("SPACE_DOT1_DOT3_DOT5_DOT6", "SPACE_DOT1_DOT2_DOT3_DOT4_DOT5_DOT6")

        /** How often the launcher looks for updates by itself, when it comes to the front. */
        const val UPDATE_CHECK_MS = 24 * 60 * 60 * 1000L
    }
}
