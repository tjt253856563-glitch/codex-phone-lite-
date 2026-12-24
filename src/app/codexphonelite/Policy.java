package app.codexphonelite;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.PowerManager;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONArray;

final class Policy {
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
    }

    static boolean automaticLowRisk(Context context) {
        return !prefs(context).getBoolean("confirm_every_action", false);
    }

    static boolean taskHaptics(Context context) {
        return prefs(context).getBoolean("task_haptics", true);
    }

    static boolean installedSystemApp(Context context, String pkg) {
        try {
            int flags = context.getPackageManager().getApplicationInfo(pkg, 0).flags;
            return (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (PackageManager.NameNotFoundException unavailable) { return false; }
    }

    static boolean awake(Context context) {
        return context.getSystemService(PowerManager.class).isInteractive()
                && !context.getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    static Set<String> allowlist(Context context) {
        return new HashSet<>(prefs(context).getStringSet("apps", Set.of()));
    }

    static boolean allApps(Context context) { return prefs(context).getBoolean("allow_all_apps", false); }

    static boolean allowed(Context context, String pkg) {
        return allowed(context, pkg, false);
    }

    static boolean allowed(Context context, String pkg, boolean all) {
        if (blocked(context, pkg)) return false;
        if (allowlist(context).contains(pkg)) return true;
        if (!all) return false;
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
        return launch != null && launch.getComponent() != null && pkg.equals(launch.getComponent().getPackageName());
    }

    private static boolean blocked(Context context, String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(context.getPackageName())) return true;
        String value = pkg.toLowerCase(Locale.ROOT);
        if (value.equals("android") || value.startsWith("com.termux") || value.equals("com.openai.chatgpt")
                || value.equals("com.android.vending") || value.equals("com.google.android.gms")) return true;
        for (String component : new String[]{"systemui", "packageinstaller", "permissioncontroller",
                "settings", "keychain", "credential", "authenticator", "launcher", "inputmethod", "passwordmanager",
                "systemmanager", "securitycenter", "devicepolicy"}) {
            if (value.contains(component)) return true;
        }
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        for (ResolveInfo item : context.getPackageManager().queryIntentActivities(home, 0)) {
            if (item.activityInfo.packageName.equals(pkg)) return true;
        }
        return false;
    }

    record App(String pkg, String label) {}

    static List<App> apps(Context context) {
        var pm = context.getPackageManager();
        List<App> apps = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String category : List.of(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_INFO)) {
            Intent query = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo item : pm.queryIntentActivities(query, 0)) {
                String pkg = item.activityInfo.packageName;
                if (item.activityInfo.exported && seen.add(pkg) && !blocked(context, pkg)) {
                    apps.add(new App(pkg, String.valueOf(item.loadLabel(pm))));
                }
            }
        }
        apps.sort(Comparator.comparing(App::label, String.CASE_INSENSITIVE_ORDER).thenComparing(App::pkg));
        return apps;
    }

    static JSONArray allowedApps(Context context, String target, boolean all) {
        JSONArray result = new JSONArray();
        Set<String> allow = allowlist(context);
        for (App app : apps(context)) {
            if ((all || allow.contains(app.pkg())) && (target == null || target.equals(app.pkg())))
                result.put(J.obj("package", app.pkg(), "label", app.label()));
        }
        return result;
    }

    static String displayLabel(String label) { return label.replaceAll("[\\p{Cf}\\p{Cc}]", "�"); }

    private Policy() {}
}
