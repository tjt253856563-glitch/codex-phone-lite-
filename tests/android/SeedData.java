package app.codexphonelite.qa;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.os.Bundle;
import android.provider.CalendarContract;
import android.provider.CalendarContract.Calendars;
import android.provider.CalendarContract.Events;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.Data;
import java.time.LocalDate;
import java.time.ZoneId;

/** Synthetic records for the disposable emulator, in the separate test APK only. */
public final class SeedData extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        if (!android.os.Build.HARDWARE.startsWith("ranchu") || android.os.Build.VERSION.SDK_INT != 36
                || !"disposable".equals(args.getString("qa"))) {
            finish(Activity.RESULT_CANCELED, new Bundle());
            return;
        }
        start();
    }
    @Override public void onStart() {
        var resolver = getTargetContext().getContentResolver();
        var raw = new ContentValues();
        raw.putNull("account_name");
        raw.putNull("account_type");
        long rawId = ContentUris.parseId(resolver.insert(ContactsContract.RawContacts.CONTENT_URI, raw));
        var name = new ContentValues();
        name.put(Data.RAW_CONTACT_ID, rawId);
        name.put(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE);
        name.put(StructuredName.DISPLAY_NAME, "测试姓名");
        resolver.insert(Data.CONTENT_URI, name);
        var calendar = new ContentValues();
        calendar.put(Calendars.ACCOUNT_NAME, "LiteQA");
        calendar.put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL);
        calendar.put(Calendars.OWNER_ACCOUNT, "LiteQA");
        calendar.put(Calendars.NAME, "LiteQA");
        calendar.put(Calendars.CALENDAR_DISPLAY_NAME, "LiteQA");
        calendar.put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER);
        calendar.put(Calendars.VISIBLE, 1);
        calendar.put(Calendars.SYNC_EVENTS, 1);
        var cal = Calendars.CONTENT_URI.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(Calendars.ACCOUNT_NAME, "LiteQA")
                .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build();
        long id = ContentUris.parseId(resolver.insert(cal, calendar));
        ZoneId zone = ZoneId.systemDefault();
        long noon = LocalDate.now(zone).atTime(12,0).atZone(zone).toInstant().toEpochMilli();
        var event = new ContentValues();
        event.put(Events.CALENDAR_ID, id);
        event.put(Events.DTSTART, noon);
        event.put(Events.DTEND, noon + 900000);
        event.put(Events.TITLE, "Lite QA review");
        event.put(Events.DESCRIPTION, "QA_NOT_SHARED");
        event.put(Events.EVENT_TIMEZONE, zone.getId());
        if (resolver.insert(Events.CONTENT_URI, event) == null) throw new AssertionError("Calendar insert");
        var result = new Bundle();
        result.putString("stream", "\nPASS synthetic local records\n");
        finish(Activity.RESULT_OK, result);
    }
}
