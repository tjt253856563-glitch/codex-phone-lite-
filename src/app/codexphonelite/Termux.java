package app.codexphonelite;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

final class Termux {
    static final String PKG = "com.termux";
    static final String PERMISSION = "com.termux.permission.RUN_COMMAND";
    private static final ComponentName SERVICE = new ComponentName(PKG, "com.termux.app.RunCommandService");
    static final String RELEASES = "https://github.com/termux/termux-app/releases/latest";
    static final String BACKUP_GUIDE = "https://wiki.termux.com/wiki/Backing_up_Termux";
    private static final AtomicInteger IDS = new AtomicInteger(1700);

    record Installation(String version, long installedAt, boolean supportsCommands) {}

    static Installation installation(Context context) {
        var manager = context.getPackageManager();
        android.content.pm.PackageInfo installed;
        try {
            installed = manager.getPackageInfo(PKG, 0);
        } catch (PackageManager.NameNotFoundException absent) {
            return null;
        }
        boolean compatible;
        try {
            var permission = manager.getPermissionInfo(PERMISSION, 0);
            var service = manager.getServiceInfo(SERVICE, 0);
            compatible = PKG.equals(permission.packageName) && permission.getProtection() == PermissionInfo.PROTECTION_DANGEROUS
                    && service.exported && service.enabled && PERMISSION.equals(service.permission);
        } catch (PackageManager.NameNotFoundException missing) {
            compatible = false;
        }
        return new Installation(installed.versionName, installed.firstInstallTime, compatible);
    }

    static boolean permitted(Context context) {
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean stopped(Context context) {
        try {
            return (context.getPackageManager().getApplicationInfo(PKG, 0).flags & ApplicationInfo.FLAG_STOPPED) != 0;
        } catch (PackageManager.NameNotFoundException absent) { return false; }
    }

    static void dispatch(Context context, String mode, String endpoint, String secret, long attempt) throws IOException {
        Intent command = new Intent("com.termux.RUN_COMMAND").setComponent(SERVICE);
        command.putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash");
        command.putExtra("com.termux.RUN_COMMAND_ARGUMENTS", new String[]{"--noprofile", "--norc", "-s"});
        command.putExtra("com.termux.RUN_COMMAND_BACKGROUND", true);
        command.putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "Codex Phone Lite");
        String script = "PHONE_LITE_MODE=" + mode + "\nPHONE_LITE_SETUP_ID=" + attempt + "\n"
                + "PHONE_LITE_APK=" + java.util.Base64.getEncoder().encodeToString(
                        context.getApplicationInfo().sourceDir.getBytes(StandardCharsets.UTF_8)) + "\n"
                + asset(context, "bootstrap.sh")
                .replace("__PHONE_PORT__", endpoint)
                .replace("__PHONE_SECRET__", secret)
                .replace("__PHONE_PYTHON__", mode.equals("run") ? asset(context, "bridge.py") : "");
        command.putExtra("com.termux.RUN_COMMAND_STDIN", script);
        Intent result = new Intent(context, TermuxResult.class).setAction("app.codexphonelite.TERMUX_" + mode)
                .putExtra("phone_lite_attempt", attempt);
        PendingIntent callback = PendingIntent.getBroadcast(context, IDS.getAndIncrement(), result,
                PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_MUTABLE);
        command.putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", callback);
        // Termux's RunCommandService enters the foreground during onCreate.
        if (context.startForegroundService(command) == null) throw new IOException("Termux service unavailable");
    }

    private static String asset(Context context, String name) throws IOException {
        try (var input = context.getAssets().open(name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
    }

    private Termux() {}
}
