package app.codexphonelite;

import android.content.Context;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.os.storage.StorageManager;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** One instance per autonomous turn. No file inventory or file handles persisted. */
final class SharedFiles {
    static final String PREF = "share_all_files";
    private static final String SOURCE = "Android.shared_storage";
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:^|/)(?:android/(?:data|obb|sandbox)|\\.ssh|\\.gnupg|\\.aws|\\.azure|\\.kube|\\.git|\\.codex|\\.config/gcloud|\\.termux|\\.password-store|\\.env(?:\\.[^/]*)?|\\.netrc|\\.npmrc|\\.git-credentials|id_(?:rsa|dsa|ecdsa|ed25519)(?:\\..+)?|[^/]*(?:password|passwd|credential|private[_ -]?key|auth[_-]?token|secret|cookie|助记词|私钥|密码|密钥)[^/]*|auth\\.json|tokens?\\.json|[^/]+\\.(?:pem|key|p12|pfx|jks|keystore|kdbx?|ovpn|ppk))(?:/|$)");
    private record Dir(Path root, Path path, int volume) {}
    private record Ref(Path root, Path path, long dev, long ino, long size, long modified, long created, long epoch, long nextOffset) {
        Ref advance(long offset) { return new Ref(root,path,dev,ino,size,modified,created,epoch,offset); }
        boolean same(StructStat s) {
            return OsConstants.S_ISREG(s.st_mode) && dev == s.st_dev && ino == s.st_ino && size == s.st_size
                    && modified == (s.st_mtim.tv_sec*1000000000L+s.st_mtim.tv_nsec) && created == (s.st_ctim.tv_sec*1000000000L+s.st_ctim.tv_nsec);
        }
    }

    private final LinkedHashMap<String,Ref> refs = new LinkedHashMap<>();
    private final ArrayDeque<Dir> queue = new ArrayDeque<>();
    private DirectoryStream<Path> stream;
    private Iterator<Path> iterator;
    private Dir directory;
    private String needle, suffix, next;
    private int volumes, skipped, protectedCount, visited;
    private long generation;
    private volatile boolean closed;
    private final Object lock = new Object();

    static boolean supports(String tool) { return "search_files".equals(tool) || "read_file".equals(tool); }
    static boolean enabled(Context host) {
        return Policy.prefs(host).getBoolean(PREF, false) && Environment.isExternalStorageManager();
    }

    static Mcp.Reply failure(String code) {
        String reason = switch (code) {
            case "FILES_PERMISSION" -> "Enable all-files access and sharing in Lite settings. Do not open other apps.";
            case "STALE_FILE", "STALE_CURSOR" -> "File, grant or task changed. Search again.";
            case "PROTECTED_FILE" -> "Protected file. Do not attempt another route.";
            case "UNSUPPORTED_FILE" -> "No supported preview. Metadata and optional digest only.";
            case "FILE_TIMEOUT" -> "The read timed out. No complete result.";
            case "FILE_TOO_LARGE" -> "The decoder reached its safety limit.";
            case "INVALID_RANGE" -> "Invalid offset or page.";
            default -> "File read unavailable or revoked.";
        };
        return new Mcp.Reply(J.obj("code", code, "message", reason, "source", SOURCE,
                "sampled_at_ms", System.currentTimeMillis(), "availability", switch(code) {
                    case "FILES_PERMISSION" -> "permission_required";
                    case "STALE_FILE","STALE_CURSOR" -> "stale";
                    case "PROTECTED_FILE" -> "restricted";
                    case "UNSUPPORTED_FILE" -> "unsupported";
                    default -> "unavailable";
                }), null, true);
    }

    Mcp.Reply query(Context host, String tool, JSONObject args, long epoch, BooleanSupplier live) {
        if (!enabled(host)) return failure("FILES_PERMISSION");
        BooleanSupplier allowed = () -> !closed && live.getAsBoolean() && enabled(host);
        if (!allowed.getAsBoolean()) return failure("REVOKED");
        try {
            var reply = "search_files".equals(tool) ? search(host, args, epoch, allowed) : read(host, args, epoch, allowed);
            return allowed.getAsBoolean() ? reply : failure("REVOKED");
        } catch (Exception unavailable) { return failure("FILE_UNAVAILABLE"); }
        finally { if (closed) endDirectory(); }
    }

    void close() {
        closed = true;
        synchronized (lock) { endDirectory(); }
    }

    private void endDirectory() {
        if (stream != null) try { stream.close(); } catch (IOException ignored) {}
        stream = null;
        iterator = null;
    }

    private static boolean inside(Path root, Path file) throws IOException {
        return file.startsWith(root) && file.equals(file.toFile().getCanonicalFile().toPath());
    }

    private void start(Context host, JSONObject args, long epoch) throws IOException {
        endDirectory();
        queue.clear();
        next = null;
        visited = volumes = skipped = protectedCount = 0;
        generation = epoch;
        needle = args.optString("name_contains").toLowerCase(Locale.ROOT);
        suffix = args.optString("extension").toLowerCase(Locale.ROOT);
        if (!suffix.isEmpty() && !suffix.startsWith(".")) suffix = "." + suffix;
        var seen = new java.util.HashSet<Path>();
        for (var storage : host.getSystemService(StorageManager.class).getStorageVolumes()) {
            File folder = storage.getDirectory();
            if (folder == null || !(Environment.MEDIA_MOUNTED.equals(storage.getState())
                    || Environment.MEDIA_MOUNTED_READ_ONLY.equals(storage.getState()))) continue;
            Path root = folder.getCanonicalFile().toPath();
            if (seen.add(root)) queue.add(new Dir(root, root, ++volumes));
        }
    }

    private Mcp.Reply search(Context host, JSONObject args, long epoch, BooleanSupplier live) throws Exception {
        if (args.has("cursor")) {
            if (epoch != generation || !args.optString("cursor").equals(next)) return failure("STALE_CURSOR");
        } else start(host, args, epoch);
        if (volumes == 0) return failure("FILE_UNAVAILABLE");
        long until = SystemClock.elapsedRealtime() + 5500;
        int limit = args.optInt("limit", 25);
        var results = J.arr();
        while (results.length() < limit && SystemClock.elapsedRealtime() < until) {
            if ((visited & 63) == 0 && !live.getAsBoolean()) return failure("REVOKED");
            Path path;
            try {
                synchronized (lock) {
                    if (closed) return failure("REVOKED");
                    if (iterator == null) {
                        if (queue.isEmpty()) break;
                        directory = queue.removeFirst();
                        if (!inside(directory.root, directory.path)) { skipped++; continue; }
                        stream = Files.newDirectoryStream(directory.path);
                        iterator = stream.iterator();
                    }
                    if (!iterator.hasNext()) { endDirectory(); continue; }
                    path = iterator.next();
                }
            } catch (IOException | RuntimeException error) { skipped++; endDirectory(); continue; }
            visited++;
            String relative = directory.root.relativize(path).toString();
            if (PRIVATE.matcher(relative).find()) { protectedCount++; continue; }
            StructStat s;
            try { s = Os.lstat(path.toString()); }
            catch (android.system.ErrnoException error) { skipped++; continue; }
            if (OsConstants.S_ISDIR(s.st_mode)) {
                if (queue.size() >= 50000) { skipped++; continue; }
                queue.addLast(new Dir(directory.root, path, directory.volume));
                continue;
            }
            if (!OsConstants.S_ISREG(s.st_mode)) { skipped++; continue; }
            String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
            if (!name.contains(needle) || !name.endsWith(suffix)) continue;
            String id = J.token().substring(0,32);
            refs.put(id, new Ref(directory.root, path, s.st_dev, s.st_ino, s.st_size, (s.st_mtim.tv_sec*1000000000L+s.st_mtim.tv_nsec),
                    (s.st_ctim.tv_sec*1000000000L+s.st_ctim.tv_nsec), epoch, 0));
            if (refs.size() > 512) refs.remove(refs.keySet().iterator().next());
            results.put(J.obj("file_id", id, "volume", directory.volume,
                    "relative_path", relative.replaceAll("[\\p{Cc}\\p{Cf}]", " "),
                    "size_bytes", s.st_size, "modified_ms", s.st_mtime * 1000L,
                    "format", FilePreviewService.kind(name)));
        }
        next = iterator == null && queue.isEmpty() ? null : J.token().substring(0, 32);
        return Mcp.Reply.ok("source", SOURCE, "sampled_at_ms", System.currentTimeMillis(), "availability", "available",
                "volumes", volumes, "visited_entries", visited, "skipped", skipped, "protected", protectedCount,
                "more", next != null, "cursor", next, "files", results);
    }

    private Mcp.Reply read(Context host, JSONObject args, long epoch, BooleanSupplier live) throws Exception {
        Ref f = refs.get(args.optString("file_id"));
        if (f == null || f.epoch != epoch) return failure("STALE_FILE");
        long offset = args.optLong("offset");
        if (offset != 0 && offset != f.nextOffset) return failure("INVALID_RANGE");
        try {
            if (!inside(f.root, f.path) || !f.same(Os.lstat(f.path.toString()))) return failure("STALE_FILE");
        } catch (android.system.ErrnoException missing) { return failure("STALE_FILE"); }
        if (!live.getAsBoolean()) return failure("REVOKED");
        FileDescriptor fd = Os.open(f.path.toString(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW
                | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC, 0);
        try {
            if (!f.same(Os.fstat(fd)) || !inside(f.root, f.path)) return failure("STALE_FILE");
            String kind = args.optBoolean("digest") ? "digest" :
                    FilePreviewService.kind(f.path.getFileName().toString().toLowerCase(Locale.ROOT));
            var result = FilePreviewService.request(host, fd, kind, args.optLong("offset"),
                    args.optInt("page",1), live);
            if (!f.same(Os.fstat(fd)) || !inside(f.root, f.path) || !f.same(Os.lstat(f.path.toString())))
                return failure("STALE_FILE");
            if (!result.error()) {
                if ("text".equals(kind)) refs.put(args.optString("file_id"), f.advance(result.value().optLong("next_offset")));
                J.put(result.value(), "file_id", args.optString("file_id"));
                J.put(result.value(), "source", SOURCE);
                J.put(result.value(), "sampled_at_ms", System.currentTimeMillis());
                J.put(result.value(), "availability", "available");
            }
            return result;
        } finally { Os.close(fd); }
    }
}
