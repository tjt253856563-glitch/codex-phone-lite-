package app.codexphonelite;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;

/** Narrow provider queries only. No account names, numbers, notes, locations, IDs or arbitrary URIs. */
final class DirectData {
    static final String AGENDA = "read_agenda", CONTACT = "find_contact";
    static boolean supports(String tool) { return AGENDA.equals(tool) || CONTACT.equals(tool); }
    static String permission(String tool) {
        return AGENDA.equals(tool) ? Manifest.permission.READ_CALENDAR : Manifest.permission.READ_CONTACTS;
    }

    static boolean enabled(Context c, String tool) {
        return Policy.prefs(c).getBoolean(tool, false)
                && c.checkSelfPermission(permission(tool)) == PackageManager.PERMISSION_GRANTED;
    }

    static Mcp.Reply read(Context c, String tool, JSONObject args, BooleanSupplier live, CompletableFuture<Void> cancelled) {
        boolean agenda = AGENDA.equals(tool);
        String source = agenda ? "CalendarContract.Instances" : "ContactsContract.Contacts";
        long start = System.currentTimeMillis();
        if (!enabled(c, tool)) return error(source, start, "permission_required");
        var signal = new CancellationSignal();
        cancelled.thenRun(signal::cancel);
        var handler = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable expire = signal::cancel;
        handler.postDelayed(expire, 6000);
        try {
            Uri uri;
            String[] fields;
            String where = null, sort = null;
            ZoneId zone = ZoneId.systemDefault();
            LocalDate day = LocalDate.now(zone).plusDays(args.optInt("day_offset"));
            int days = args.optInt("days", 1);
            if (agenda) {
                var builder = CalendarContract.Instances.CONTENT_URI.buildUpon();
                ContentUris.appendId(builder, day.atStartOfDay(zone).toInstant().toEpochMilli());
                ContentUris.appendId(builder, day.plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli() - 1);
                uri = builder.build();
                fields = new String[]{"title", "begin", "end", "allDay"};
                where = "visible=1 AND (eventStatus IS NULL OR eventStatus<>2)";
                sort = "begin ASC";
            } else {
                String query = args.optString("name").strip();
                if (query.isEmpty() || !query.codePoints().allMatch(ch -> Character.isLetter(ch) || ch == ' ' || ch == '-' || ch == '·'))
                    return error(source, start, "invalid_name");
                uri = ContactsContract.Contacts.CONTENT_FILTER_URI.buildUpon().appendPath(query).build();
                fields = new String[]{ContactsContract.Contacts.DISPLAY_NAME, ContactsContract.Contacts.HAS_PHONE_NUMBER};
            }
            try (var cursor = c.getContentResolver().query(uri, fields, where, null, sort, signal)) {
                if (cursor == null) return error(source, start, "unavailable");
                var rows = J.arr();
                int limit = agenda ? 20 : 5;
                boolean partial = false;
                while (cursor.moveToNext()) {
                    if (rows.length() >= limit) { partial = true; break; }
                    if (!live.getAsBoolean() || !enabled(c, tool)) return error(source, start, "revoked");
                    String label = cursor.isNull(0) ? "" : cursor.getString(0).replaceAll("[\\p{Cc}\\p{Cf}]", " ");
                    if (label.length() > 120) label = label.substring(0, 119) + "…";
                    rows.put(agenda ? J.obj("title", label, "start_ms", cursor.getLong(1),
                            "end_ms", cursor.getLong(2), "all_day", cursor.getInt(3) != 0)
                            : J.obj("display_name", label, "has_phone", cursor.getInt(1) != 0));
                }
                if (!live.getAsBoolean() || !enabled(c, tool)) return error(source, start, "revoked");
                if (signal.isCanceled()) return error(source, start, "stale");
                var value = J.obj("source", source, "sampled_at_ms", start, "availability", "available",
                        "truncated", partial, "rows", rows);
                if (agenda) {
                    J.put(value, "first_local_date", day.toString());
                    J.put(value, "days", days);
                    J.put(value, "timezone", zone.getId());
                }
                return new Mcp.Reply(value, null, false);
            }
        } catch (SecurityException denied) { return error(source, start, "permission_required"); }
        catch (UnsupportedOperationException unsupported) { return error(source, start, "unsupported"); }
        catch (RuntimeException failed) { return error(source, start, signal.isCanceled() ? "stale" : "unavailable"); }
        finally { handler.removeCallbacks(expire); }
    }

    private static Mcp.Reply error(String source, long time, String state) {
        return new Mcp.Reply(J.obj("source", source, "sampled_at_ms", time, "availability", state,
                "code", "DIRECT_" + state.toUpperCase(java.util.Locale.ROOT),
                "message", "Direct data unavailable. Check Lite settings. Do not open an app as a workaround."), null, true);
    }
    private DirectData() {}
}
