package app.codexphonelite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction()) || !Policy.prefs(context).getBoolean("boot", false)) return;
        try {
            context.startForegroundService(new Intent(context, HostService.class).setAction(HostService.BOOT));
        } catch (RuntimeException e) {
            Audit.add(context, "BOOT_START_RESTRICTED");
            var notifications = context.getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel("codex_host", "Codex 本地服务", NotificationManager.IMPORTANCE_LOW));
            var open = PendingIntent.getActivity(context, 3, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            notifications.notify(113, new Notification.Builder(context, "codex_host")
                    .setSmallIcon(R.drawable.icon).setContentTitle("Codex Phone Lite")
                    .setContentText("打开应用时会自动连接 Codex").setContentIntent(open).setAutoCancel(true).build());
        }
    }
}
