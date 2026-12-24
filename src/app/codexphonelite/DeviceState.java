package app.codexphonelite;

import android.app.ActivityManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.StatFs;
import android.os.SystemClock;
import java.util.function.Supplier;
import org.json.JSONObject;

/** Single-topic samples. No history, device identifiers, app inventory or screen text. */
final class DeviceState {
    static final String GRANT = "share_device_state";
    static final long TTL = 10_000;

    static boolean shared(Context c) {
        return Policy.prefs(c).getBoolean(GRANT, false);
    }

    record Sample(String topic, String source, long time, long start, String status, JSONObject data) {
        String availability(long now) {
            if (now < start || now - start >= TTL) return "stale";
            return status;
        }

        Mcp.Reply reply() {
            String state = availability(SystemClock.elapsedRealtime());
            boolean ok = state.equals("available");
            JSONObject value = J.obj("topic", topic, "source", source, "sampled_at_ms", time,
                    "valid_for_ms", TTL, "availability", state, "data", ok ? data : JSONObject.NULL);
            if (!ok) {
                J.put(value, "code", "STATE_" + state.toUpperCase(java.util.Locale.ROOT));
                J.put(value, "message", reason(state));
            }
            return new Mcp.Reply(value, null, !ok);
        }
    }

    static String reason(String state) {
        return switch (state) {
            case "permission_required" -> "缺少授权，请检查 Lite 设置和系统权限";
            case "unsupported" -> "设备不支持该项";
            case "stale" -> "采样已过期，请重新读取";
            case "restricted" -> "当前窗口不在允许范围";
            default -> "暂时无法读取";
        };
    }

    static Sample measure(String topic, String source, Supplier<JSONObject> query) {
        long time = System.currentTimeMillis();
        long start = SystemClock.elapsedRealtime();
        String state = "available";
        JSONObject data = null;
        try {
            data = query.get();
            if (data == null) state = "unavailable";
        } catch (SecurityException denied) {
            state = "permission_required";
        } catch (UnsupportedOperationException unsupported) {
            state = "unsupported";
        } catch (RuntimeException unavailable) {
            state = "unavailable";
        }
        return new Sample(topic, source, time, start, state, data);
    }

    private static <T> T service(Context context, Class<T> type) {
        T api = context.getSystemService(type);
        if (api == null) throw new UnsupportedOperationException();
        return api;
    }

    static Sample network(Context c) {
        return measure("network", "ConnectivityManager", () -> {
            var cm = service(c, ConnectivityManager.class);
            var active = cm.getActiveNetwork();
            if (active == null) return J.obj("connected", false);
            var caps = cm.getNetworkCapabilities(active);
            if (caps == null || !active.equals(cm.getActiveNetwork())) return null;
            return J.obj("connected", true,
                    "internet", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    "validated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    "captive_portal", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                    "metered", !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        });
    }

    // A validated default network is not evidence of a successful Codex request.
    enum Route {
        OFFLINE("网络不可用"), PORTAL("需要先登录网络"), UNKNOWN("网络状态待重查"),
        UNVALIDATED("系统尚未验证联网"), READY("网络已验证");
        final String label;
        Route(String label) { this.label = label; }
        boolean canTry() { return this == READY || this == UNVALIDATED; }
    }

    static Route route(Sample s) {
        if (!"available".equals(s.availability(SystemClock.elapsedRealtime()))) return Route.UNKNOWN;
        if (s.data.optBoolean("captive_portal")) return Route.PORTAL;
        if (!s.data.optBoolean("connected") || !s.data.optBoolean("internet")) return Route.OFFLINE;
        return s.data.optBoolean("validated") ? Route.READY : Route.UNVALIDATED;
    }

    static Sample read(HostService host, String topic, Supplier<Mcp.Reply> window) {
        if (!shared(host)) return new Sample(topic, "Lite.settings", System.currentTimeMillis(),
                SystemClock.elapsedRealtime(), "permission_required", null);
        return switch (topic) {
            case "network" -> network(host);
            case "battery" -> measure(topic, "BatteryManager", () -> {
                BatteryManager api = service(host, BatteryManager.class);
                int level = api.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (level == Integer.MIN_VALUE) throw new UnsupportedOperationException();
                if (level < 0 || level > 100) return null;
                return J.obj("percent", level, "charging", api.isCharging());
            });
            case "memory" -> measure(topic, "ActivityManager.MemoryInfo", () -> {
                var info = new ActivityManager.MemoryInfo();
                service(host, ActivityManager.class).getMemoryInfo(info);
                return J.obj("available_bytes", info.availMem, "total_bytes", info.totalMem,
                        "low_memory", info.lowMemory);
            });
            case "storage" -> measure(topic, "StatFs.app_volume", () -> {
                var volume = new StatFs(host.getFilesDir().getAbsolutePath());
                return J.obj("available_bytes", volume.getAvailableBytes(), "total_bytes", volume.getTotalBytes());
            });
            case "system" -> measure(topic, "Build.VERSION", () ->
                    J.obj("api_level", Build.VERSION.SDK_INT, "android", Build.VERSION.RELEASE));
            case "runtime" -> measure(topic, "Lite.HostService", () -> J.obj("bridge_connected", host.isLinked(),
                    "accessibility_connected", PhoneAccess.connected != null, "paused", host.isPaused()));
            case "foreground" -> {
                Sample sample = measure(topic, "AccessibilityService.activeWindow", () -> {
                    Mcp.Reply result = window.get();
                    if (!result.error()) return J.obj("package", result.value().optString("package"));
                    return switch (result.value().optString("code")) {
                        case "ACCESS_DISABLED" -> throw new SecurityException();
                        case "TARGET_OUTSIDE_TASK", "APP_NOT_ALLOWED", "PROTECTED_WINDOW", "SENSITIVE_WINDOW" -> J.obj();
                        default -> null;
                    };
                });
                yield sample.data != null && sample.data.length() == 0
                        ? new Sample(topic, sample.source, sample.time, sample.start, "restricted", null) : sample;
            }
            default -> throw new IllegalArgumentException("Unknown topic");
        };
    }

    private DeviceState() {}
}
