package app.codexphonelite;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

final class TaskNotifications {
    static final int SERVICE_ID = 112;
    static final int INTERRUPTED_ID = 113;
    static final int COMPLETED_ID = 114;
    private static final int CONFIRMATION_ID = 115;
    static final String OPEN_TASK = "app.codexphonelite.OPEN_TASK";
    // The documented extra is available on newer Android 16 system builds than the compile SDK.
    static final String REQUEST_PROMOTION = "android.requestPromotedOngoing";
    private static final String SERVICE_CHANNEL = "codex_host";
    private static final String ALERT_CHANNEL = "phone_task_attention";
    private static final String COMPLETION_CHANNEL = "phone_task_completion";
    private static final String CONFIRMATION_CHANNEL = "phone_task_confirmation";
    private static final VibrationEffect TICK = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK);
    private static final VibrationAttributes NOTIFICATION_VIBRATION = new VibrationAttributes.Builder()
            .setUsage(VibrationAttributes.USAGE_NOTIFICATION).build();

    record Status(String summary, String chip) {}

    private final Context context;
    private final NotificationManager manager;
    private final Vibrator vibrator;
    private final PendingIntent open;
    private final PendingIntent stop;
    private Status lastPosted;

    TaskNotifications(Context context) {
        this.context = context;
        manager = context.getSystemService(NotificationManager.class);
        var vibrationManager = context.getSystemService(VibratorManager.class);
        vibrator = vibrationManager == null ? null : vibrationManager.getDefaultVibrator();
        manager.createNotificationChannel(new NotificationChannel(SERVICE_CHANNEL, "Codex 本地服务", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(ALERT_CHANNEL, "手机任务中断与待处理", NotificationManager.IMPORTANCE_HIGH));
        manager.createNotificationChannel(new NotificationChannel(COMPLETION_CHANNEL, "手机任务结束", NotificationManager.IMPORTANCE_LOW));
        manager.createNotificationChannel(new NotificationChannel(CONFIRMATION_CHANNEL, "手机任务待确认", NotificationManager.IMPORTANCE_LOW));
        int immutable = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        open = PendingIntent.getActivity(context, 1, taskIntent(context), immutable);
        stop = PendingIntent.getService(context, 2, new Intent(context, HostService.class).setAction(HostService.EMERGENCY), immutable);
    }

    Notification foreground(Status status) {
        lastPosted = status;
        Notification.Builder builder = base(SERVICE_CHANNEL)
                .setContentTitle(status.chip == null ? "Codex Phone Lite" : "Codex 手机任务")
                .setContentText(status.summary).setStyle(new Notification.BigTextStyle().bigText(status.summary))
                .setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(new Notification.Action.Builder(null, "紧急停止", stop).build());
        if (Build.VERSION.SDK_INT >= 36 && status.chip != null) {
            var extras = new Bundle();
            extras.putBoolean(REQUEST_PROMOTION, true);
            builder.addExtras(extras).setShortCriticalText(status.chip);
        }
        return builder.build();
    }

    void update(Status status) {
        if (!status.equals(lastPosted)) manager.notify(SERVICE_ID, foreground(status));
    }

    void resetPostedState() { lastPosted = null; }

    void attention(String details) {
        manager.notify(INTERRUPTED_ID, base(ALERT_CHANNEL).setContentTitle("Codex 手机任务需要查看")
                .setContentText(details).setStyle(new Notification.BigTextStyle().bigText(details))
                .setAutoCancel(true).setOnlyAlertOnce(true).build());
    }

    void clearAttention() { manager.cancel(INTERRUPTED_ID); }

    void completed() {
        manager.notify(COMPLETED_ID, base(COMPLETION_CHANNEL).setContentTitle("Codex 本轮已结束")
                .setContentText("点此返回对话查看结果").setAutoCancel(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(null, "返回 Codex", open).build()).build());
    }

    void clearCompletion() { manager.cancel(COMPLETED_ID); }

    void requestConfirmation() {
        tick(null);
        manager.notify(CONFIRMATION_ID, new Notification.Builder(context, CONFIRMATION_CHANNEL)
                .setSmallIcon(R.drawable.ic_progress).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentTitle("Codex 等待你确认")
                .setContentText("请在当前应用查看操作。60 秒内有效。")
                .setShowWhen(false).setOnlyAlertOnce(true).setOngoing(true)
                .setTimeoutAfter(60_000).build());
    }

    void clearConfirmation() { manager.cancel(CONFIRMATION_ID); }

    void taskEndCue(boolean attention, boolean completionNotice) {
        tick(attention ? ALERT_CHANNEL : completionNotice ? COMPLETION_CHANNEL : null);
    }

    private void tick(String postedChannel) {
        if (!Policy.taskHaptics(context) || vibrator == null || !vibrator.hasVibrator()) return;
        var channel = postedChannel == null ? null : manager.getNotificationChannel(postedChannel);
        if (channel != null && manager.areNotificationsEnabled() && channel.shouldVibrate()
                && channel.getImportance() >= NotificationManager.IMPORTANCE_DEFAULT) return;
        try { vibrator.vibrate(TICK, NOTIFICATION_VIBRATION); }
        catch (RuntimeException unavailable) { /* Keep the on-screen prompt available on devices without haptics. */ }
    }

    static Intent taskIntent(Context context) {
        return new Intent(context, MainActivity.class).setAction(OPEN_TASK)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    private Notification.Builder base(String channel) {
        return new Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_progress)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setShowWhen(false).setContentIntent(open);
    }
}
