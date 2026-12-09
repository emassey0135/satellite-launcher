package dev.emassey0135.satellite.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

/**
 * The screen readers that read Android apps on the Orbit, with the Orbit's keys as their braille display: Backtalk or
 * SandFly, a fork of Backtalk. Their braille display APIs are the same under their own names, so most of what setup
 * needs to know follows from the package name. One of them is on at a time; the user chooses which, and setup sets it
 * up ({@link SetupSteps}).
 */
enum Reader {
    BACKTALK("backtalk", "Backtalk", "fyi.quin.backtalk",
            // Backtalk's development builds, which it updates itself from.
            "https://github.com/trypsynth/backtalk/releases/download/dev/backtalk.apk",
            "8ddba1d5edf9b7470850b19f756e4755b6a4d99ee793d5d9b608918a91ba0eb0",
            ".OrbitDisplayService", "orbit-step-aside.js", "application/javascript", "main.js"),
    SANDFLY("sandfly", "SandFly", "io.github.aaron_gh.sandfly",
            // SandFly's releases, rather than its development builds, which change faster than setup is tested with.
            "https://github.com/aaron-gh/SandFly/releases/latest/download/sandfly.apk",
            "bd5fd3c56cabfb69fdbc851aae7ba1e955c9e971caab1a8115c61243d46f576a",
            ".SandFlyDisplayService", "orbit-step-aside.lua", "text/x-lua", "main.lua");

    /** How setup's options name it. */
    final String id;
    /** How the user knows it. */
    final String label;
    final String pkg;
    final String url;
    /** SHA-256 of the key its maker signs it with. */
    final String cert;
    /** The Satellite hook's service that is its braille display. */
    final String hookService;
    /** The step aside script for it, in the launcher's assets. */
    final String script;
    final String scriptType;
    /** The script's main file, as the screen reader keeps it once installed. */
    final String scriptMain;

    Reader(String id, String label, String pkg, String url, String cert, String hookService, String script,
            String scriptType, String scriptMain) {
        this.id = id;
        this.label = label;
        this.pkg = pkg;
        this.url = url;
        this.cert = cert;
        this.hookService = hookService;
        this.script = script;
        this.scriptType = scriptType;
        this.scriptMain = scriptMain;
    }

    /** The name of the APK setup downloads, or that a computer can provide. */
    String apk() { return id + ".apk"; }

    /** The permission that lets an app ask to be its braille display. */
    String displayPermission() { return pkg + ".permission.BRAILLE_DISPLAY"; }

    /** Opens its question about whether an app may be its braille display. */
    String askAction() { return pkg + ".action.ASK_BRAILLE_DISPLAY"; }

    /** The extra that names the app {@link #askAction} asks about. */
    String askExtra() { return pkg + ".extra.PACKAGE"; }

    /** Where it keeps the apps the user allowed to be braille displays; read with root. */
    @android.annotation.SuppressLint("SdCardPath")
    String displayPrefs() { return "/data/user_de/0/" + pkg + "/shared_prefs/braille_display.xml"; }

    /** Where it keeps the step aside script once installed; read with root. */
    @android.annotation.SuppressLint("SdCardPath")
    String installedScript() { return "/data/data/" + pkg + "/files/scripts/orbit-step-aside/" + scriptMain; }

    /** The address setup opens the step aside script from ({@link ScriptProvider}). */
    String scriptUri() { return "content://" + SetupSteps.LAUNCHER + ".scripts/" + script; }

    /**
     * Its accessibility service, as the installed copy declares it, or TalkBack's name, which both have kept, if it
     * isn't installed.
     */
    ComponentName service(PackageManager pm) {
        Intent intent = new Intent("android.accessibilityservice.AccessibilityService").setPackage(pkg);
        for (ResolveInfo info : pm.queryIntentServices(intent, PackageManager.GET_META_DATA)) {
            if (info.serviceInfo != null) return new ComponentName(info.serviceInfo.packageName, info.serviceInfo.name);
        }
        return new ComponentName(pkg, "com.google.android.marvin.talkback.TalkBackService");
    }

    /**
     * Whether an APK of it can use another app as a braille display through the names the hook uses: Backtalk from when
     * it had the screen that asks the user, SandFly from 0.8.0, which brought its own names.
     */
    boolean hasDisplayApi(PackageInfo info) {
        if (this == SANDFLY) return info.getLongVersionCode() >= SANDFLY_0_8_0;
        if (info.activities == null) return false;
        for (android.content.pm.ActivityInfo a : info.activities) if (BACKTALK_APPROVAL.equals(a.name)) return true;
        return false;
    }

    private static final long SANDFLY_0_8_0 = 100003153L;
    private static final String BACKTALK_APPROVAL =
            "com.google.android.accessibility.braille.brailledisplay.platform.external.ExternalDisplayApprovalActivity";

    /** The one named {@code id} in setup's options, or null. */
    static Reader withId(String id) {
        for (Reader r : values()) if (r.id.equals(id)) return r;
        return null;
    }

    /**
     * The one the user chose, kept in setup's options; if they never chose, the one that is on (a device set up before
     * there was a choice has Backtalk), else Backtalk.
     */
    static Reader chosen(Context context) {
        Reader chosen = withId(context.getSharedPreferences(SetupService.OPTIONS, Context.MODE_PRIVATE)
                .getString(SetupService.EXTRA_READER, null));
        if (chosen != null) return chosen;
        Reader on = enabled(context);
        return on != null ? on : BACKTALK;
    }

    /** The one that is on now, or null. */
    static Reader enabled(Context context) {
        String services = Settings.Secure.getString(context.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (services == null) return null;
        for (Reader r : values()) if (services.contains(r.pkg + "/")) return r;
        return null;
    }
}
