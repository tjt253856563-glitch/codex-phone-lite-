package app.codexphonelite;

import android.content.Context;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

final class Audit {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    static synchronized void add(Context context, String code) {
        if (!code.matches("[a-zA-Z0-9_ .-]{1,100}")) return;
        var prefs = context.getSharedPreferences("audit", Context.MODE_PRIVATE);
        String log = prefs.getString("log", "") + LocalTime.now().format(TIME) + "  " + code + "\n";
        if (log.length() > 9000) log = log.substring(log.indexOf('\n', log.length() - 8000) + 1);
        prefs.edit().putString("log", log).apply();
    }

    static String read(Context context) {
        return context.getSharedPreferences("audit", Context.MODE_PRIVATE).getString("log", "");
    }

    private Audit() {}
}
