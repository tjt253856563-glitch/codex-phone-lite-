package app.codexphonelite;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import java.util.regex.Pattern;

public final class TermuxResult extends BroadcastReceiver {
    private static final Pattern READY = Pattern.compile("(?m)^PHONE_READY ([0-9]+\\.[0-9]+\\.[0-9]+)\\s*$");
    private static final Pattern ERROR = Pattern.compile("(?m)^PHONE_INIT_ERROR (packages|lock|alpine|codex|probe|publish)\\s*$");
    private static final Pattern PROGRESS = Pattern.compile("^PHONE_SETUP (packages|lock|alpine|codex|probe|publish) ([0-9]{1,9}) ([0-9]{1,9})$");
    private static long nextProgressRead;
    private static long progressAttempt = -1;

    static long beginInit(Context context) {
        long attempt = java.util.concurrent.ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        if (!Policy.prefs(context).edit().putLong("setup_attempt", attempt)
                .putLong("setup_started", SystemClock.elapsedRealtime()).putInt("setup_boot", boot(context))
                .remove("setup_progress").commit())
            throw new IllegalStateException("Unable to save setup state");
        return attempt;
    }

    static void endInit(Context context) {
        Policy.prefs(context).edit().remove("setup_attempt").remove("setup_started").remove("setup_boot").remove("setup_progress").apply();
    }

    static boolean isInitializing(Context context) {
        var prefs = Policy.prefs(context);
        long started = prefs.getLong("setup_started", -1);
        long now = SystemClock.elapsedRealtime();
        return started >= 0 && started <= now && now - started < 3_900_000L
                && prefs.getInt("setup_boot", -1) == boot(context);
    }

    private static int boot(Context context) {
        return android.provider.Settings.Global.getInt(context.getContentResolver(), android.provider.Settings.Global.BOOT_COUNT, -1);
    }

    static void poll(Context context) {
        if (!isInitializing(context) || !Termux.permitted(context)) return;
        long attempt = Policy.prefs(context).getLong("setup_attempt", -1);
        long now = SystemClock.elapsedRealtime();
        if (attempt < 0 || (attempt == progressAttempt && now < nextProgressRead)) return;
        progressAttempt = attempt;
        nextProgressRead = now + 4000;
        try { Termux.dispatch(context, "progress", "0", "", attempt); }
        catch (java.io.IOException | RuntimeException ignored) {
            // The final RUN_COMMAND result remains responsible for reporting installation errors.
        }
    }

    static String progress(Context context) {
        var prefs = Policy.prefs(context);
        if (!isInitializing(context)) return prefs.contains("setup_started")
                ? "安装暂未返回结果。可以重试，已下载的内容会保留。" : prefs.getString("setup_result", "尚未初始化");
        return prefs.getString("setup_progress", "正在等待 Termux 开始安装");
    }

    private static String phase(String stage, long bytes, long total) {
        return switch (stage) {
            case "packages" -> "正在检查和安装 Termux 依赖";
            case "lock" -> "正在检查已有运行环境";
            case "alpine", "codex" -> {
                String name = stage.equals("alpine") ? "Alpine" : "Codex";
                if (total <= 0) yield "正在准备下载 " + name;
                if (bytes >= total) yield name + " 已下载，正在校验和解压";
                yield String.format(java.util.Locale.ROOT, "正在下载 %s · %.1f / %.1f MiB",
                        name, bytes / 1048576.0, total / 1048576.0);
            }
            case "probe" -> "正在运行 Codex 版本检查";
            case "publish" -> "正在保存已验证的运行环境";
            default -> "正在等待 Termux 开始安装";
        };
    }

    @Override public void onReceive(Context context, Intent intent) {
        if ("app.codexphonelite.TERMUX_health".equals(intent.getAction())) {
            var host = HostService.running;
            var result = intent.getBundleExtra("result");
            if (host != null) host.workerHealth(intent.getLongExtra("phone_lite_attempt", -1),
                    result != null && "PHONE_WORKER_ACTIVE".equals(result.getString("stdout", "").strip()));
            return;
        }
        if ("app.codexphonelite.TERMUX_run".equals(intent.getAction())) {
            var host = HostService.running;
            var result = intent.getBundleExtra("result");
            if (host != null && result != null) {
                String category = switch (result.getString("stdout", "").strip()) {
                    case "PHONE_BRIDGE_PROTOCOL_ERROR" -> "BRIDGE_PROTOCOL_ERROR";
                    case "PHONE_BRIDGE_SOCKET_IO" -> "BRIDGE_SOCKET_IO";
                    case "PHONE_BRIDGE_SOCKET_RESET" -> "BRIDGE_SOCKET_RESET";
                    case "PHONE_BRIDGE_SOCKET_ABORTED" -> "BRIDGE_SOCKET_ABORTED";
                    case "PHONE_BRIDGE_CONNECT_IO" -> "BRIDGE_CONNECT_IO";
                    case "PHONE_BRIDGE_PEER_EOF" -> "BRIDGE_PEER_EOF";
                    case "PHONE_MISSING" -> "RUNTIME_MISSING";
                    default -> "";
                };
                String error = result.getString("errmsg", "");
                if (category.isEmpty() && error != null && error.contains("allow-external-apps")) {
                    category = "TERMUX_EXTERNAL_APPS_DISABLED";
                }
                host.termuxExited(intent.getLongExtra("phone_lite_attempt", -1), result.getInt("exitCode", -1),
                        result.getInt("err", -1), category);
            }
            return;
        }
        var prefs = Policy.prefs(context);
        long attempt = intent.getLongExtra("phone_lite_attempt", -1);
        if ("app.codexphonelite.TERMUX_progress".equals(intent.getAction())) {
            if (attempt < 0 || attempt != prefs.getLong("setup_attempt", -1) || !isInitializing(context)) return;
            var data = intent.getBundleExtra("result");
            if (data == null) return;
            var progress = PROGRESS.matcher(data.getString("stdout", "").strip());
            if (progress.matches()) prefs.edit().putString("setup_progress", phase(progress.group(1),
                    Long.parseLong(progress.group(2)), Long.parseLong(progress.group(3)))).apply();
            return;
        }
        boolean init = "app.codexphonelite.TERMUX_init".equals(intent.getAction());
        if (!init && !"app.codexphonelite.TERMUX_probe".equals(intent.getAction())) return;
        if (init && (attempt < 0 || attempt != prefs.getLong("setup_attempt", -1))) return;
        if (!init && isInitializing(context)) return;
        if (init) endInit(context);
        var bundle = intent.getBundleExtra("result");
        String stdout = bundle == null ? "" : bundle.getString("stdout", "");
        var ready = READY.matcher(stdout);
        var error = ERROR.matcher(stdout);
        if (ready.find()) {
            prefs.edit().putString("runtime", ready.group(1)).putString("setup_result", "运行环境已就绪")
                    .remove("setup_stage").apply();
            if (init) Audit.add(context, "RUNTIME_INSTALLED");
        } else if (stdout.contains("PHONE_MISSING") && !init) {
            prefs.edit().remove("runtime").putString("setup_result", "需要初始化运行环境").apply();
        } else {
            String commandError = bundle == null ? "" : bundle.getString("errmsg", "");
            String stage = error.find() ? error.group(1)
                    : commandError != null && commandError.contains("allow-external-apps") ? "external" : "termux";
            String details = switch (stage) {
                case "packages" -> "Termux 依赖安装失败。检查 Termux 软件源和网络。";
                case "lock" -> "已有初始化任务，稍后重试。";
                case "alpine" -> "Alpine 下载或校验失败。检查网络后重试。";
                case "codex" -> "Codex 下载或 SHA-256 校验失败。";
                case "probe" -> "Codex 在 PRoot 中未通过版本检查。";
                case "publish" -> "无法保存运行时。检查可用存储后重试。";
                case "external" -> "需要在 Termux 中粘贴并执行一次配置命令。";
                default -> "Termux 未返回有效状态。检查 RUN_COMMAND 权限和 allow-external-apps。";
            };
            prefs.edit().putString("setup_result", details).putString("setup_stage", stage).apply();
            Audit.add(context, "TERMUX_" + stage);
        }
    }
}
