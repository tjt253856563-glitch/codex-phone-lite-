package app.codexphonelite;

import android.app.AppOpsManager;
import android.app.usage.StorageStatsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Process;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

final class StorageInspection {
    private static final String FOLDER = "inspection_folder";
    private static final String LOCAL_DOCUMENTS = "com.android.externalstorage.documents";
    private static final int MAX_DOCUMENTS = 4000;
    private static final int MAX_DEPTH = 10;
    private static final long INSPECTION_MS = 12_000;
    private static final long DAYS_30 = 30L * 24 * 60 * 60 * 1000;
    private record AppRow(String pkg, String label, long installed, long updated, long lastUse,
                          long app, long data, long cache) {
        long bytes() { return app < 0 ? -1 : app + data; }
        JSONObject json() {
            return J.obj("package", pkg, "label", label, "first_install_ms", known(installed), "last_update_ms", known(updated),
                    "last_observed_use_ms", known(lastUse), "total_bytes", known(bytes()),
                    "app_bytes", known(app), "data_including_cache_bytes", known(data), "cache_bytes", known(cache));
        }
    }
    private record Directory(String id, String relativePath, int depth) {}
    private record FileRow(String name, long size, long modified) {
        JSONObject json() {
            String path = name.length() <= 450 ? name : name.substring(0, 150) + "…" + name.substring(name.length() - 299);
            return J.obj("relative_path", path, "path_truncated", !path.equals(name),
                    "size_bytes", known(size), "last_modified_ms", known(modified));
        }
    }

    private StorageInspection() {}

    @SuppressWarnings("deprecation")
    static boolean usageAllowed(Context context) {
        return context.getSystemService(AppOpsManager.class).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), context.getPackageName()) == AppOpsManager.MODE_ALLOWED;
    }

    static Uri folder(Context context) {
        String value = Policy.prefs(context).getString(FOLDER, null);
        if (value == null) return null;
        Uri uri = Uri.parse(value);
        if (!validTree(uri)) return null;
        for (var grant : context.getContentResolver().getPersistedUriPermissions()) {
            if (grant.isReadPermission() && grant.getUri().equals(uri)) return uri;
        }
        return null;
    }

    static void chooseFolder(Context context, Uri uri, int flags) {
        if (!validTree(uri) || (flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)
            throw new IllegalArgumentException("Local tree required");
        Uri previous = folder(context);
        context.getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        boolean saved = Policy.prefs(context).edit().putString(FOLDER, uri.toString()).commit();
        if (!saved) {
            if (!uri.equals(previous)) release(context, uri);
            throw new IllegalStateException("Could not save tree");
        }
        if (previous != null && !previous.equals(uri)) release(context, previous);
    }

    static void forgetFolder(Context context) {
        Uri previous = folder(context);
        Policy.prefs(context).edit().remove(FOLDER).apply();
        if (previous != null) release(context, previous);
    }

    private static boolean validTree(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && LOCAL_DOCUMENTS.equals(uri.getAuthority())
                && DocumentsContract.isTreeUri(uri);
    }

    private static void release(Context context, Uri uri) {
        try { context.getContentResolver().releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch (SecurityException revoked) { /* Android already removed the grant. */ }
    }

    static Mcp.Reply storage(Context context, String target, boolean all, String order, int limit, BooleanSupplier live) {
        long deadline = SystemClock.elapsedRealtime() + INSPECTION_MS;
        var stats = context.getSystemService(StorageStatsManager.class);
        long total = -1, available = -1;
        try {
            total = stats.getTotalBytes(StorageManager.UUID_DEFAULT);
            available = stats.getFreeBytes(StorageManager.UUID_DEFAULT);
        } catch (java.io.IOException | RuntimeException unavailable) { /* Report unavailable metrics separately. */ }
        boolean usage = usageAllowed(context);
        Map<String, UsageStats> recentlyUsed = Map.of();
        if (usage) {
            long now = System.currentTimeMillis();
            try {
                var values = context.getSystemService(UsageStatsManager.class).queryAndAggregateUsageStats(now - DAYS_30, now);
                if (values != null) recentlyUsed = values;
            } catch (RuntimeException unavailable) { /* Per-app size can still be available. */ }
        }
        var apps = Policy.allowedApps(context, target, all);
        var pm = context.getPackageManager();
        var rows = new ArrayList<AppRow>();
        int statsRead = 0;
        for (int i = 0; i < apps.length() && SystemClock.elapsedRealtime() < deadline && live.getAsBoolean(); i++) {
            JSONObject app = apps.optJSONObject(i);
            String pkg = app.optString("package");
            long installed = -1, updated = -1, lastUse = -1, code = -1, data = -1, cache = -1;
            try {
                var info = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0));
                installed = info.firstInstallTime;
                updated = info.lastUpdateTime;
                UsageStats last = recentlyUsed.get(pkg);
                if (last != null && last.getLastTimeUsed() > 0) lastUse = last.getLastTimeUsed();
                ApplicationInfo application = info.applicationInfo;
                if (usage && application != null) {
                    UUID volume = application.storageUuid == null ? StorageManager.UUID_DEFAULT : application.storageUuid;
                    var size = stats.queryStatsForPackage(volume, pkg, Process.myUserHandle());
                    code = size.getAppBytes();
                    data = size.getDataBytes();
                    cache = size.getCacheBytes();
                    statsRead++;
                }
            } catch (PackageManager.NameNotFoundException | java.io.IOException | RuntimeException unavailable) {
                // An uninstalled, inaccessible or unmounted app retains only the metadata we could verify.
            }
            rows.add(new AppRow(pkg, label(app.optString("label"), 130), installed, updated, lastUse, code, data, cache));
        }
        if (!live.getAsBoolean()) return Mcp.Reply.fail("REVOKED", "The inspection ended or permission was revoked.");
        if (usage && !usageAllowed(context)) return Mcp.Reply.fail("USAGE_ACCESS_REVOKED", "Usage access was revoked. Try again for basic metadata.");
        Comparator<AppRow> sort = switch (order) {
            case "cache" -> Comparator.comparingLong(AppRow::cache).reversed();
            case "least_recent" -> Comparator.comparingLong(row -> row.lastUse < 0 ? Long.MAX_VALUE : row.lastUse);
            default -> Comparator.comparingLong(AppRow::bytes).reversed();
        };
        rows.sort(sort.thenComparing(AppRow::pkg));
        JSONArray result = new JSONArray();
        rows.stream().limit(limit).map(AppRow::json).forEach(result::put);
        return Mcp.Reply.ok("source", "Android StorageStatsManager and PackageManager", "scope", "task_authorized_launchable_apps",
                "total_bytes", known(total), "available_bytes_including_reclaimable", known(available),
                "usage_access", usage, "usage_window_days", 30, "eligible_apps", apps.length(),
                "scanned_apps", rows.size(), "app_sizes_read", statsRead,
                "truncated", rows.size() < apps.length() || result.length() < rows.size(), "apps", result);
    }

    static Mcp.Reply files(Context context, String order, String query, int limit, BooleanSupplier live, CompletableFuture<Void> cancelled) {
        Uri tree = folder(context);
        if (tree == null) return Mcp.Reply.fail("FOLDER_ACCESS_REQUIRED", "Open Lite settings → 存储与文件盘点 and pick a local folder. Only its metadata will be inspected.");
        var resolver = context.getContentResolver();
        var signal = new CancellationSignal();
        cancelled.thenRun(signal::cancel);
        long deadline = SystemClock.elapsedRealtime() + INSPECTION_MS;
        String root = DocumentsContract.getTreeDocumentId(tree);
        var pending = new ArrayDeque<Directory>();
        var seen = new HashSet<String>();
        var files = new ArrayList<FileRow>();
        seen.add(root);
        pending.add(new Directory(root, "", 0));
        String[] projection = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
        int entries = 0, inaccessible = 0;
        long knownBytes = 0;
        boolean truncated = false;
        while (!pending.isEmpty() && live.getAsBoolean() && entries < MAX_DOCUMENTS && SystemClock.elapsedRealtime() < deadline) {
            Directory dir = pending.removeFirst();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir.id);
            try (var cursor = resolver.query(children, projection, null, null, null, signal)) {
                if (cursor == null) { inaccessible++; continue; }
                while (cursor.moveToNext()) {
                    if (!live.getAsBoolean() || entries >= MAX_DOCUMENTS || SystemClock.elapsedRealtime() >= deadline) {
                        truncated = true;
                        break;
                    }
                    entries++;
                    String id = cursor.getString(0);
                    if (id == null || !seen.add(id)) continue;
                    String item = label(cursor.getString(1), 150);
                    String path = dir.relativePath.isEmpty() ? item : dir.relativePath + "/" + item;
                    if (Document.MIME_TYPE_DIR.equals(cursor.getString(2))) {
                        if (dir.depth < MAX_DEPTH) pending.addLast(new Directory(id, path, dir.depth + 1));
                        else truncated = true;
                    } else {
                        if (!item.toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT))) continue;
                        long size = cursor.isNull(3) ? -1 : cursor.getLong(3);
                        long changed = cursor.isNull(4) || cursor.getLong(4) <= 0 ? -1 : cursor.getLong(4);
                        files.add(new FileRow(path, size, changed));
                        if (size >= 0) knownBytes += Math.min(size, Long.MAX_VALUE - knownBytes);
                    }
                }
            } catch (SecurityException revoked) {
                return Mcp.Reply.fail("FOLDER_ACCESS_REQUIRED", "Android rejected the folder grant. Select the folder again in Lite settings.");
            } catch (RuntimeException unavailable) {
                inaccessible++;
            }
        }
        if (!live.getAsBoolean() || !tree.equals(folder(context)))
            return Mcp.Reply.fail("REVOKED", "Folder access or the task was revoked.");
        Comparator<FileRow> sort = order.equals("oldest")
                ? Comparator.comparingLong(row -> row.modified < 0 ? Long.MAX_VALUE : row.modified)
                : order.equals("newest") ? Comparator.comparingLong(FileRow::modified).reversed()
                : Comparator.comparingLong(FileRow::size).reversed();
        files.sort(sort.thenComparing(FileRow::name));
        JSONArray result = new JSONArray();
        files.stream().limit(limit).map(FileRow::json).forEach(result::put);
        return Mcp.Reply.ok("source", "Android local document provider", "scope", "user_authorized_folder_metadata",
                "truncated", truncated || !pending.isEmpty() || result.length() < files.size(),
                "unavailable_directories", inaccessible, "name_filter_applied", !query.isEmpty(), "scanned_files", files.size(),
                "observed_file_bytes", knownBytes, "files", result);
    }

    private static Object known(long value) { return value < 0 ? JSONObject.NULL : value; }

    private static String label(String value, int max) {
        String cleaned = value == null ? "" : Policy.displayLabel(value).replace('/', '／');
        if (cleaned.isBlank()) return "未命名";
        return cleaned.substring(0, Math.min(max, cleaned.length()));
    }
}
