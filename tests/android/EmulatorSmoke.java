package app.codexphonelite;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

public final class EmulatorSmoke extends Instrumentation {
    private static final String FIXTURE = "app.codexphonelite.qa";
    private final Bundle output = new Bundle();
    private record Reply(JSONObject value, String image, boolean error) {}
    private String mode;
    private int modelPort;
    private boolean capture;
    private String honorModel;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        mode = arguments == null ? "" : arguments.getString("phone_lite_qa", "");
        capture = arguments != null && "1".equals(arguments.getString("phone_lite_capture"));
        honorModel = arguments == null ? "" : arguments.getString("phone_lite_honor_model", "");
        if (mode.startsWith("model-")) modelPort = Integer.parseInt(arguments.getString("phone_lite_model_port", "0"));
        start();
    }

    @Override public void onStart() {
        if (Set.of("honor-calculator", "honor-display", "honor-other-apps", "honor-clock-navigation", "honor-long-task").contains(mode)) {
            try {
                if ("honor-display".equals(mode)) checkHonorDisplay();
                else if ("honor-long-task".equals(mode)) checkHonorLongTask();
                else if ("honor-other-apps".equals(mode) || "honor-clock-navigation".equals(mode)) checkHonorOtherApps("honor-clock-navigation".equals(mode));
                else checkHonorCalculator();
                finish(Activity.RESULT_OK, output);
            } catch (Exception | AssertionError | LinkageError failure) {
                output.putString("stream", output.getString("stream", "\n") + "FAIL " + failure.getMessage() + "\n" + honorAudit(getTargetContext()));
                finish(Activity.RESULT_CANCELED, output);
            }
            return;
        }
        var prefs = getTargetContext().getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        boolean hadStrictMode = prefs.contains("confirm_every_action");
        boolean originalStrictMode = prefs.getBoolean("confirm_every_action", false);
        boolean automaticRiskTest = Set.of("auto-risk", "screen-tools", "tab-tools", "study-workflow").contains(mode);
        try {
            prefs.edit().putBoolean("confirm_every_action", !automaticRiskTest
                    && !Set.of("model-risk", "model-state", "model-chain", "model-all", "model-page", "storage").contains(mode)).commit();
            if (automaticRiskTest) {
                if ("study-workflow".equals(mode)) checkStudyWorkflow();
                else checkAutomaticRiskPolicy();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("auto-nav".equals(mode) || "auto-nav-gesture".equals(mode)) {
                checkAutoNavigation("auto-nav-gesture".equals(mode));
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("ui".equals(mode)) {
                checkGuidedUi();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("runtime".equals(mode)) {
                checkRunningCodex();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("notice-restart".equals(mode)) {
                checkInterruptedServiceNotice();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("chat".equals(mode)) {
                checkPersistentChat();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("work".equals(mode)) {
                checkPhoneWork();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if ("storage".equals(mode)) {
                checkStorageInspection();
                finish(Activity.RESULT_OK, output);
                return;
            }
            if (mode.startsWith("model-")) {
                checkPhoneModelTurn();
                finish(Activity.RESULT_OK, output);
                return;
            }
            Context context = getTargetContext();
            UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            waitUntil(() -> field(PhoneAccess.class, null, "connected") != null, 8_000, "Android accessibility service");
            runOnMainSync(() -> {
                context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE).edit()
                        .putStringSet("apps", Set.of(FIXTURE)).apply();
                context.startForegroundService(new Intent(context, HostService.class).setAction("app.codexphonelite.BOOT"));
            });
            waitUntil(() -> {
                HostService host = (HostService) field(HostService.class, null, "running");
                return host != null && (boolean) method(host, "isMcpUp");
            }, 6_000, "MCP foreground service");
            HostService host = (HostService) field(HostService.class, null, "running");
            var generation = (AtomicLong) field(HostService.class, host, "generation");
            runOnMainSync(() -> method(host, "setPaused", new Class<?>[]{boolean.class}, false));

            call(host, generation.get(), automation, "open_app", obj("package", FIXTURE), "仅批准本次");
            Reply screen = call(host, generation.get(), automation, "read_screen", obj(), null);
            require(screen.value.optJSONArray("nodes").length() > 3, "Rendered accessible node tree");
            require(screen.value.toString().contains("QA target"), "Accessible nodes contain fixture button");
            var selector = obj("selector", obj("text", "QA target"));
            call(host, generation.get(), automation, "wait_for_element", selector, null);
            Reply denied = invoke(host, generation.get(), automation, "tap_element", selector, "拒绝");
            require(denied.error && denied.value.optString("code").equals("USER_DENIED"), "Local denial");
            call(host, generation.get(), automation, "tap_element", selector, "仅批准本次");
            Reply after = call(host, generation.get(), automation, "read_screen", obj(), null);
            require(after.value.toString().contains("QA clicked"), "Fixture button state changed");
            var box = call(host, generation.get(), automation, "wait_for_element",
                    obj("selector", obj("text", "QA clicked")), null).value
                    .optJSONObject("element").optJSONArray("bounds");
            JSONObject point = obj("x", (box.optInt(0) + box.optInt(2)) / 2, "y", (box.optInt(1) + box.optInt(3)) / 2);
            call(host, generation.get(), automation, "tap", point, "仅批准本次");
            require(call(host, generation.get(), automation, "read_screen", obj(), null).value.toString()
                    .contains("QA coordinate tap"), "A real coordinate gesture changed fixture");
            call(host, generation.get(), automation, "long_press", point, "仅批准本次");
            require(call(host, generation.get(), automation, "read_screen", obj(), null).value.toString()
                    .contains("QA held"), "A long press changed fixture");
            call(host, generation.get(), automation, "type_text",
                    obj("selector", obj("description", "QA entry"), "text", "QA typed"), "仅批准本次");
            require(call(host, generation.get(), automation, "read_screen", obj(), null).value.toString()
                    .contains("QA typed"), "Android ACTION_SET_TEXT changed fixture");
            Reply picture = call(host, generation.get(), automation, "screenshot", obj(), "仅批准本次");
            require(picture.image != null && picture.image.startsWith("/9j/"), "Android window JPEG");
            Reply preSwipe = call(host, generation.get(), automation, "read_screen", obj(), null);
            var view = preSwipe.value.optJSONArray("bounds");
            int x = (view.optInt(2) + view.optInt(0)) / 2;
            int yBottom = view.optInt(3) - 280;
            int yTop = view.optInt(1) + 400;
            call(host, generation.get(), automation, "swipe", obj("x1", x, "y1", yBottom,
                    "x2", x, "y2", yTop, "duration_ms", 420), "仅批准本次");
            Reply scrolled = call(host, generation.get(), automation, "read_screen", obj(), null);
            require(!scrolled.value.toString().equals(preSwipe.value.toString()), "Android swipe changed viewport");
            context.startActivity(new Intent().setClassName(FIXTURE, FIXTURE + ".FixtureActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("secure", true));
            SystemClock.sleep(600);
            Reply protectedPicture = invoke(host, generation.get(), automation, "screenshot", obj(), "仅批准本次");
            require(protectedPicture.error && protectedPicture.image == null, "Android protected window denied capture");
            context.startActivity(new Intent().setClassName(FIXTURE, FIXTURE + ".FixtureActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            SystemClock.sleep(600);
            var waiting = startCall(host, generation.get(), "press_back", obj());
            waitUntil(() -> approval("仅批准本次") != null, 3500, "Have pending Android approval");
            require("press_back".equals(method(host, "approvalTool")), "Real approval overlay exposes waiting state");
            runOnMainSync(() -> host.onStartCommand(new Intent("app.codexphonelite.EMERGENCY"), 0, 1));
            var stopped = parse(waiting.get(4, TimeUnit.SECONDS));
            require(stopped.error && !(boolean) method(host, "isMcpUp"), "Emergency stop revoked pending action");
            var service = (PhoneAccess) field(PhoneAccess.class, null, "connected");
            runOnMainSync(service::disableSelf);
            waitUntil(() -> field(PhoneAccess.class, null, "connected") == null, 5000, "Android accessibility service unbound");
            output.putString("stream", "\nPASS Android launch, window nodes, selectors, deny, click, tap, long press, type, swipe, JPEG, secure window rejection, emergency stop, service unbind\n");
            finish(Activity.RESULT_OK, output);
        } catch (Throwable failure) {
            output.putString("stream", "\nFAIL " + failure + "\n" + android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, output);
        } finally {
            var restore = prefs.edit();
            if (hadStrictMode) restore.putBoolean("confirm_every_action", originalStrictMode);
            else restore.remove("confirm_every_action");
            restore.commit();
        }
    }

    private void checkAutoNavigation(boolean gesture) throws Exception {
        Context context = getTargetContext();
        UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService host = (HostService) field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && "未登录".equals(field(HostService.class, host, "account"));
        }, 20_000, "Opening Lite connects real Codex without a start button or opening the Termux UI");
        require("TASK".equals(field(MainActivity.class, activity, "page").toString()), "Configured cold launch goes directly to chat");
        require(automation.getRootInActiveWindow().getPackageName().toString().equals(context.getPackageName()), "Lite remains foreground");

        systemBack(automation, activity, gesture, "HOME");
        chooseDialogItem(automation, "设置");
        waitForPage(activity, "PERMISSIONS");
        runOnMainSync(() -> {
            var item = find(activity.getWindow().getDecorView(), "管理允许操控的应用");
            require(item != null, "Settings has the application authorization entry");
            item.requestRectangleOnScreen(new android.graphics.Rect(0, 0, item.getWidth(), item.getHeight()), true);
        });
        chooseDialogItem(automation, "管理允许操控的应用");
        waitForPage(activity, "APPS");
        var monitor = addMonitor(MainActivity.class.getName(), null, false);
        runOnMainSync(activity::recreate);
        MainActivity recreated = (MainActivity) waitForMonitorWithTimeout(monitor, 5000);
        require(recreated != null && recreated != activity, "Activity is recreated to validate the saved page stack");
        waitForPage(recreated, "APPS");
        systemBack(automation, recreated, gesture, "PERMISSIONS");
        systemBack(automation, recreated, gesture, "HOME");

        HostService host = (HostService) field(HostService.class, null, "running");
        Object link = field(HostService.class, host, "link");
        shell(automation, "am start -n " + FIXTURE + "/.FixtureActivity");
        waitUntil(() -> {
            var foreground = automation.getRootInActiveWindow();
            return foreground != null && FIXTURE.contentEquals(foreground.getPackageName());
        }, 5500, "Another app is foreground while Lite stays in the background");
        breakWorkerLink(link);
        waitUntil(() -> field(HostService.class, host, "link") != link && (boolean) method(host, "isLinked"),
                22_000, "Real Termux bridge reconnects automatically while another app is foreground");
        shell(automation, "am start -f 131072 -n app.codexphonelite/.MainActivity");
        waitUntil(() -> (boolean) field(MainActivity.class, recreated, "resumed"), 6500, "Return to Lite after reconnect");
        waitForPage(recreated, "HOME");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        boolean wasPaused = prefs.getBoolean("phone_control_paused", false);
        try {
            runOnMainSync(() -> {
                method(host, "setPaused", new Class<?>[]{boolean.class}, true);
                method(recreated, "stopHost", new Class<?>[]{boolean.class}, false);
            });
            waitUntil(() -> field(HostService.class, null, "running") == null, 4500, "Explicit stop respected while Lite is visible");
            SystemClock.sleep(900);
            require(field(HostService.class, null, "running") == null, "Visible screen does not undo explicit stop");
            runOnMainSync(() -> context.startForegroundService(new Intent(context, HostService.class).setAction("app.codexphonelite.BOOT")));
            waitUntil(() -> {
                HostService prepared = (HostService) field(HostService.class, null, "running");
                return prepared != null && (boolean) field(HostService.class, prepared, "waitingForApp");
            }, 4500, "Boot preparation waits for the visible Activity");
            shell(automation, "am start -n " + FIXTURE + "/.FixtureActivity");
            waitUntil(() -> !(boolean) field(MainActivity.class, recreated, "resumed"), 4500, "Leave the activity");
            shell(automation, "am start -f 131072 -n app.codexphonelite/.MainActivity");
            waitUntil(() -> {
                HostService prepared = (HostService) field(HostService.class, null, "running");
                return prepared != null && (boolean) method(prepared, "isLinked") && (boolean) method(prepared, "isPaused");
            }, 20_000, "Returning connects boot-prepared service while preserving the user's phone-control pause");
        } finally {
            prefs.edit().putBoolean("phone_control_paused", wasPaused).commit();
            HostService current = (HostService) field(HostService.class, null, "running");
            if (current != null) runOnMainSync(() -> current.onStartCommand(new Intent("app.codexphonelite.STOP"), 0, 1));
        }
        output.putString("stream", "\nPASS real cold auto-connect, " + (gesture ? "edge-back gesture" : "system Back key")
                + ", nested pages and recreation, background bridge recovery, explicit stop, boot reentry and retained phone-control pause\n");
    }

    private void systemBack(UiAutomation automation, MainActivity activity, boolean gesture, String expectedPage) throws Exception {
        var bounds = activity.getWindowManager().getMaximumWindowMetrics().getBounds();
        if (gesture) shell(automation, "input swipe 1 " + bounds.centerY() + " " + bounds.width() / 3 + " " + bounds.centerY() + " 310");
        else shell(automation, "input keyevent KEYCODE_BACK");
        waitForPage(activity, expectedPage);
    }

    private static void waitForPage(MainActivity activity, String expected) {
        waitUntil(() -> expected.equals(field(MainActivity.class, activity, "page").toString()) && !activity.isFinishing(),
                5000, "System stays on " + expected);
    }

    private static void shell(UiAutomation automation, String command) throws java.io.IOException {
        try (var result = new android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))) {
            result.readAllBytes();
        }
    }

    private void checkGuidedUi() throws Exception {
        Context context = getTargetContext();
        UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var preferences = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        String originalRuntime = preferences.getString("runtime", null);
        String originalStage = preferences.getString("setup_stage", null);
        Set<String> originalApps = preferences.getStringSet("apps", null);
        require(originalRuntime != null, "Initialize Termux once before running the UI fixture");
        preferences.edit().remove("runtime").remove("setup_stage").commit();
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            runOnMainSync(() -> {
                show(activity, "HOME");
                require(button(activity, "start").getText().toString().equals("配置运行环境"), "Fresh setup guidance");
                button(activity, "start").performClick();
                require(button(activity, "install").getText().toString().equals("安装运行环境"),
                        "Previously granted Termux permission skips the system prompt");
                preferences.edit().putString("setup_stage", "external").apply();
                method(activity, "update");
                require(button(activity, "install").getText().toString().equals("复制命令并打开 Termux"),
                        "Termux denial shows the combined repair action");
                button(activity, "install").performClick();
            });
            waitUntil(() -> !(boolean) field(MainActivity.class, activity, "resumed"), 6000, "Termux opened in front");
            try (var result = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    automation.executeShellCommand("am start -f 131072 -n app.codexphonelite/.MainActivity"))) {
                result.readAllBytes();
            }
            waitUntil(() -> {
                HostService host = (HostService) field(HostService.class, null, "running");
                return originalRuntime.equals(preferences.getString("runtime", null)) && host != null
                        && (boolean) method(host, "isLinked") && button(activity, "start").getText().toString().equals("连接 ChatGPT");
            }, 40_000, "Returning from Termux starts real initialization and Codex without another press");
            runOnMainSync(() -> {
                long attempt = TermuxResult.beginInit(context);
                try {
                    var payload = new android.os.Bundle();
                    payload.putString("stdout", "PHONE_SETUP codex 12582912 92208108");
                    var report = new Intent("app.codexphonelite.TERMUX_progress").putExtra("result", payload);
                    var receiver = new TermuxResult();
                    receiver.onReceive(context, report.putExtra("phone_lite_attempt", 0L));
                    require(!preferences.contains("setup_progress"), "Setup ignores a stale progress attempt");
                    receiver.onReceive(context, report.putExtra("phone_lite_attempt", attempt));
                    show(activity, "SETUP");
                    require(!button(activity, "install").isEnabled()
                            && ((android.widget.TextView) field(MainActivity.class, activity, "info"))
                            .getText().toString().contains("12.0 / 87.9 MiB"),
                            "Setup reports validated byte progress and prevents a duplicate install");
                } finally {
                    TermuxResult.endInit(context);
                }
                var stale = new android.os.Bundle();
                stale.putString("stdout", "PHONE_READY 99.99.99");
                new TermuxResult().onReceive(context, new Intent("app.codexphonelite.TERMUX_init")
                        .putExtra("phone_lite_attempt", attempt).putExtra("result", stale));
                require(originalRuntime.equals(preferences.getString("runtime", null)), "Stale setup results cannot replace the runtime version");
                preferences.edit().putStringSet("apps", Set.of("not.installed.app")).apply();
                show(activity, "APPS");
                var search = (EditText) field(MainActivity.class, activity, "appSearch");
                var choices = (LinearLayout) field(MainActivity.class, activity, "appChoices");
                search.setText("nonexistent_search_token");
                require(!(choices.getChildAt(0) instanceof CheckBox), "Search empty state");
                search.setText("PHONE LITE QA");
                require(choices.getChildCount() == 1 && choices.getChildAt(0) instanceof CheckBox, "Search by app name");
                search.setText(FIXTURE);
                require(choices.getChildCount() == 1 && choices.getChildAt(0) instanceof CheckBox, "Search by package");
                var choice = (CheckBox) choices.getChildAt(0);
                choice.performClick();
                require(preferences.getStringSet("apps", Set.of()).contains(FIXTURE), "Allowlist selection persists");
                choice.performClick();
                require(!preferences.getStringSet("apps", Set.of()).contains(FIXTURE), "Allowlist revocation persists");
                show(activity, "TASK");
                require(button(activity, "prerequisite").getText().toString().startsWith("连接 ChatGPT")
                        && !button(activity, "send").isEnabled(), "Task offers the missing prerequisite next to the composer");
                require(button(activity, "emergency").isEnabled(), "Task has its own emergency stop");
                button(activity, "modeButton").performClick();
            });
            HostService controlsHost = (HostService) field(HostService.class, null, "running");
            chooseDialogItem(automation, "暂停操控");
            waitUntil(() -> (boolean) method(controlsHost, "isPaused"), 3500, "Task can pause from its composer menu");
            runOnMainSync(() -> button(activity, "modeButton").performClick());
            chooseDialogItem(automation, "恢复操控");
            waitUntil(() -> !(boolean) method(controlsHost, "isPaused"), 3500, "Task can resume from its composer menu");
            runOnMainSync(() -> {
                ((EditText) field(MainActivity.class, activity, "prompt")).setText("draft retained during setup");
                show(activity, "HOME");
                show(activity, "TASK");
                require(((EditText) field(MainActivity.class, activity, "prompt")).getText().toString()
                        .equals("draft retained during setup"), "Unsent task kept while navigating");
                show(activity, "HOME");
            });
        } finally {
            preferences.edit().putString("runtime", originalRuntime).putString("setup_stage", originalStage)
                    .putStringSet("apps", originalApps).commit();
        }
        HostService host = (HostService) field(HostService.class, null, "running");
        runOnMainSync(() -> {
            Object priorLogin = field(HostService.class, host, "loggedIn");
            Object priorNetwork = field(HostService.class, host, "network");
            try {
                activateFixtureAccount(host, "guided-ui-" + java.util.UUID.randomUUID());
                writeField(host, "loggedIn", true);
                writeField(host, "network", true);
                require((boolean) method(host, "sendTask", new Class<?>[]{String.class}, "cancel before model turn"),
                        "Thread request accepted by real Codex");
                method(host, "interruptTask");
                require((boolean) method(host, "isTaskInterruptPending"), "Immediate cancellation registered");
            } finally {
                writeField(host, "loggedIn", priorLogin);
                writeField(host, "network", priorNetwork);
            }
        });
        waitUntil(() -> "任务已中止".equals(field(HostService.class, host, "taskStatus"))
                && field(HostService.class, host, "thread") != null
                && field(HostService.class, host, "turn") == null, 6000, "Cancel before any model turn is started");
        var monitor = addMonitor(MainActivity.class.getName(), null, false);
        runOnMainSync(activity::recreate);
        var recreated = (MainActivity) waitForMonitorWithTimeout(monitor, 5000);
        require(recreated != null && recreated != activity, "Dashboard Activity recreated");
        runOnMainSync(() -> {
            show(recreated, "TASK");
            require(((EditText) field(MainActivity.class, recreated, "prompt")).getText().toString()
                    .equals("draft retained during setup"), "Unsent task kept across Activity recreation");
            show(recreated, "HOME");
        });
        SystemClock.sleep(250);
        require(!isSecure(recreated) && !blackAppWindow(automation), "Android screenshot contains the dashboard");
        checkCodeProtection(recreated, automation, host, "ACCOUNT", "loginCode", "loginUntil");
        checkCodeProtection(recreated, automation, host, "REMOTE", "pairCode", "pairUntil");
        runOnMainSync(() -> {
            show(recreated, "TASK");
            button(recreated, "emergency").performClick();
        });
        waitUntil(() -> field(HostService.class, null, "running") == null && !(boolean) method(host, "isMcpUp"),
                6000, "Emergency stop from the task page stops the real foreground service and MCP");
        output.putString("stream", "\nPASS automatic Termux return and real Codex startup, app search and authorization, "
                + "task prerequisite and draft through recreation, task pause and emergency stop, early interrupt, dashboard screenshot, "
                + "device code and Remote code protection, capture restored after leaving\n");
    }

    private void checkPersistentChat() throws Exception {
        Context context = getTargetContext();
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService host = (HostService) field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && "未登录".equals(field(HostService.class, host, "account"));
        }, 18_000, "Real Termux app-server reached signed-out state");
        HostService host = (HostService) field(HostService.class, null, "running");
        String fixture = "chat-" + java.util.UUID.randomUUID();
        runOnMainSync(() -> {
            activateFixtureAccount(host, fixture);
            writeField(host, "loggedIn", true);
            writeField(host, "network", true);
            require((boolean) method(host, "sendTask", new Class<?>[]{String.class}, "第一条测试消息"), "Create a real persistent Codex thread");
            method(host, "interruptTask");
        });
        waitUntil(() -> field(HostService.class, host, "thread") != null && !((boolean) field(HostService.class, host, "taskBusy")),
                10_000, "Persisted thread created without submitting a model turn");
        String id = (String) field(HostService.class, host, "thread");
        Object history = field(HostService.class, host, "chat");
        require(!((String) method(history, "model")).isEmpty(), "Pinned app-server returns a model name");
        require(method(history, "thread") == null, "Cancelled before first turn leaves no unmaterialized thread pointer");
        rpc(host, "thread/inject_items", obj("threadId", id, "items", new org.json.JSONArray().put(
                obj("type", "message", "role", "user", "content", new org.json.JSONArray().put(
                        obj("type", "input_text", "text", "local persistence fixture"))))));
        runOnMainSync(() -> {
            show(activity, "TASK");
            writeField(host, "taskBusy", true);
            notify(host, "turn/started", obj("threadId", id, "turn", obj("id", "qa-turn")));
            notify(host, "item/agentMessage/delta", obj("threadId", id, "turnId", "qa-turn", "itemId", "qa-answer-1", "delta", "第一条回复"));
            notify(host, "item/started", obj("threadId", id, "turnId", "qa-turn", "item", obj("type", "mcpToolCall", "server", "phone",
                    "tool", "read_screen", "id", "qa-tool", "arguments", obj("secret", "fixture-raw-tool-argument"))));
            String live = method(history, "entries").toString();
            require(live.contains("读取屏幕") && live.contains("执行中"), "Tool is visible while running");
            notify(host, "item/completed", obj("threadId", id, "turnId", "qa-turn", "item", obj("type", "mcpToolCall", "server", "phone",
                    "tool", "read_screen", "id", "qa-tool", "status", "completed", "result", obj("structuredContent", obj("code", "ACCESS_DISABLED")))));
            notify(host, "model/rerouted", obj("threadId", id, "turnId", "qa-turn", "toModel", "qa-rerouted-model"));
            notify(host, "turn/completed", obj("threadId", id, "turn", obj("id", "qa-turn", "status", "completed")));
            require(method(history, "entries").toString().contains("无障碍服务已关闭"), "MCP error shows the actual failing prerequisite");
            require(!method(history, "entries").toString().contains("fixture-raw-tool-argument"), "Raw tool arguments are excluded");
            method(history, "user", new Class<?>[]{String.class}, "第二条测试消息");
            method(history, "agent", new Class<?>[]{String.class, String.class, boolean.class}, "qa-answer-2", "第二条回复", false);
            method(history, "save");
            method(activity, "update");
            require(((android.widget.TextView) field(MainActivity.class, activity, "model")).getText().toString()
                    .startsWith("qa-rerouted-model"), "Task screen uses the official model reroute field");
            var list = (android.widget.ListView) field(MainActivity.class, activity, "timeline");
            require(list.getCount() >= 5, "Both turns and the tool stage are visible in the task timeline");
        });

        long idleUntil = SystemClock.elapsedRealtime() + 70_000;
        Object link = field(HostService.class, host, "link");
        while (SystemClock.elapsedRealtime() < idleUntil) {
            require(field(HostService.class, host, "link") == link && (boolean) method(host, "isLinked"), "Same live connection during idle");
            SystemClock.sleep(1000);
        }
        runOnMainSync(() -> {
            method(history, "user", new Class<?>[]{String.class}, "断线夹具消息");
            writeField(host, "taskBusy", true);
            notify(host, "turn/started", obj("threadId", id, "turn", obj("id", "qa-inflight")));
        });
        breakWorkerLink(link);
        waitUntil(() -> field(HostService.class, host, "link") != link && (boolean) method(host, "isLinked")
                && "未登录".equals(field(HostService.class, host, "account")), 18_000, "A real new bridge reconnects after socket loss");
        require(context.getSharedPreferences("audit", Context.MODE_PRIVATE).getString("log", "")
                .matches("(?s).*CODEX_LINK_LOST (READ_IO|WRITE_IO|PEER_EOF) after_ms [0-9]+.*"), "Transport loss has a classified audit entry");
        runOnMainSync(() -> {
            require(method(history, "entries").toString().equals("[]"), "Signed-out state hides private transcript");
            activateFixtureAccount(host, fixture);
            writeField(host, "loggedIn", true);
            method(host, "restoreChat");
        });
        waitUntil(() -> id.equals(field(HostService.class, host, "thread")) && !(boolean) field(HostService.class, host, "restoringChat"),
                16_000, "Real app-server restored the same persistent thread after reconnect");
        require(field(HostService.class, host, "turn") == null && !(boolean) field(HostService.class, host, "taskBusy"), "Nothing replayed on reconnect");
        String restored = method(history, "entries").toString();
        require(restored.contains("第一条回复") && restored.contains("第二条回复") && restored.contains("连接中断"),
                "Both replies and the interrupted turn load from private storage after disconnect");
        JSONObject catalog = rpc(host, "mcpServerStatus/list", obj("serverName", "phone"));
        require(catalog.optJSONArray("data").optJSONObject(0).optJSONObject("tools").length() == 15,
                "Resumed worker negotiated the replacement MCP endpoint");
        runOnMainSync(() -> {
            method(host, "switchChatAccount", new Class<?>[]{String.class}, (Object) null);
            writeField(host, "loggedIn", false);
            show(activity, "TASK");
            button(activity, "emergency").performClick();
        });
        output.putString("stream", "\nPASS 70s live idle bridge; socket loss and real same-thread resume; model response and reroute, multiple messages, tool failure, account isolation, replacement MCP, no replay\n");
    }

    private static void activateFixtureAccount(HostService host, String fixture) {
        var history = field(HostService.class, host, "chat");
        String key = (String) methodOnClass(history.getClass(), null, "accountKey", new Class<?>[]{String.class}, fixture);
        method(host, "switchChatAccount", new Class<?>[]{String.class}, key);
    }

    private static void notify(HostService host, String method, JSONObject params) {
        method(host, "receive", new Class<?>[]{JSONObject.class}, obj("rpc", obj("method", method, "params", params)));
    }

    private void checkPhoneWork() throws Exception {
        Context context = getTargetContext();
        UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService host = (HostService) field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && "未登录".equals(field(HostService.class, host, "account"));
        }, 18_000, "Real linked app-server reached signed-out state");
        waitUntil(() -> field(PhoneAccess.class, null, "connected") != null, 6000, "Android accessibility for phone operations");
        HostService host = (HostService) field(HostService.class, null, "running");
        Object history = field(HostService.class, host, "chat");
        var preferences = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        var originalApps = preferences.getStringSet("apps", null);
        String identity = "qa-work-" + java.util.UUID.randomUUID();
        String key = (String) methodOnClass(history.getClass(), null, "accountKey", new Class<?>[]{String.class}, identity);
        var legacy = obj("entries", new org.json.JSONArray().put(obj("id", "old", "kind", "user", "text", "旧版会话记录", "status", "")));
        context.getSharedPreferences("conversations", Context.MODE_PRIVATE).edit().putString("chat_" + key, legacy.toString()).commit();
        Class<?> checkpointType = Class.forName("app.codexphonelite.ChatHistory$PhoneTask", false, history.getClass().getClassLoader());
        var checkpointConstructor = checkpointType.getDeclaredConstructor(String.class, String.class, String.class, String.class);
        checkpointConstructor.setAccessible(true);
        Object allAppsCheckpoint = checkpointConstructor.newInstance("列出旧文件", null, "读取目录（已完成）", FIXTURE);
        try {
            runOnMainSync(() -> {
                preferences.edit().putStringSet("apps", Set.of(FIXTURE, "com.android.camera2")).apply();
                activateFixtureAccount(host, identity);
                writeField(host, "loggedIn", true);
                writeField(host, "network", true);
                show(activity, "TASK");
                require(method(history, "entries").toString().contains("旧版会话记录"), "0.1.4 transcript migrates in place");
                button(activity, "newConversation").performClick();
                require(method(history, "entries").toString().equals("[]"), "New session has an independent transcript");
                method(history, "setPhoneTask", new Class<?>[]{checkpointType}, allAppsCheckpoint);
                ((EditText) field(MainActivity.class, activity, "prompt")).setText("保留在这里的草稿");
                button(activity, "conversations").performClick();
            });
            String workingSession = (String) method(history, "sessionId");
            captureChat(automation, "chat-drawer");
            chooseDialogItem(automation, "旧版会话记录");
            runOnMainSync(() -> {
                require(method(history, "entries").toString().contains("旧版会话记录"), "Conversation picker restores previous entries");
                require(method(history, "phoneTask") == null, "Another conversation does not inherit the saved task");
                require(((EditText) field(MainActivity.class, activity, "prompt")).getText().length() == 0, "Draft is isolated from the prior conversation");
                button(activity, "conversations").performClick();
            });
            chooseDialogItem(automation, "新会话");
            waitUntil(() -> workingSession.equals(method(history, "sessionId")), 3500, "Conversation choice switches the selected session");
            runOnMainSync(() -> {
                require(workingSession.equals(method(history, "sessionId")), "Picker selects the actual session ID");
                require(allAppsCheckpoint.equals(method(history, "phoneTask")), "All-app checkpoint loads with its original prompt and last app");
                method(history, "setPhoneTask", new Class<?>[]{checkpointType}, (Object) null);
                require(((EditText) field(MainActivity.class, activity, "prompt")).getText().toString().equals("保留在这里的草稿"),
                        "Draft follows its conversation");
            });

            JSONObject catalog = rpc(host, "model/list", obj("limit", 50, "includeHidden", false));
            org.json.JSONArray models = catalog.getJSONArray("data");
            require(models.length() > 0, "Pinned app-server returns a model catalog");
            JSONObject chosen = models.optJSONObject(Math.min(1, models.length() - 1));
            String modelId = chosen.optString("model", chosen.optString("id"));
            String modelLabel = chosen.optString("displayName", modelId);
            runOnMainSync(() -> button(activity, "model").performClick());
            waitUntil(() -> {
                var root = automation.getRootInActiveWindow();
                return root != null && !root.findAccessibilityNodeInfosByText(modelLabel).isEmpty();
            }, 12_000, "Native model sheet has official catalog rows");
            captureChat(automation, "chat-model-sheet");
            chooseDialogItem(automation, "刷新");
            waitUntil(() -> visibleText(automation, modelLabel), 10000, "Refreshed official catalog");
            runOnMainSync(() -> method(history, "chooseModel", new Class<?>[]{String.class}, "qa-retired-id"));
            require((boolean) method(host,"missingChoice"), "Removed model detected");
            require(!(boolean) method(host,"canStartTask"), "Unavailable pinned model blocks launch");
            String preferred = "";
            for (int i=0; i<models.length(); i++) {
                var candidate=models.getJSONObject(i);
                if (candidate.optBoolean("isDefault")) preferred=candidate.getString("model");
            }
            require(!preferred.isEmpty(), "Official catalog has a default");
            chooseDialogItem(automation,"跟随默认模型  ✓");
            String expectedDefault = preferred;
            waitUntil(() -> "".equals(method(history,"selectedModel")) && expectedDefault.equals(method(host,"chosenModel")),
                    3500, "Follow default clears stale selection and sets outgoing model");
            runOnMainSync(() -> button(activity, "model").performClick());
            waitUntil(() -> visibleText(automation,modelLabel),10000,"Reopened catalog");
            SystemClock.sleep(450);
            boolean clickedRow = false;
            for (var node : automation.getRootInActiveWindow().findAccessibilityNodeInfosByText(modelLabel)) {
                if (!node.isVisibleToUser() || !node.isClickable() || node.getContentDescription()==null
                        || !node.getContentDescription().toString().startsWith(modelLabel)) continue;
                clickedRow = node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);
                if (clickedRow) break;
            }
            require(clickedRow, "Model row accessible " + modelLabel + " " + modelId);
            waitUntil(() -> modelId.equals(method(history, "selectedModel")), 3500, "Model choice updates the selected ID: " + modelLabel + " / " + modelId + " / " + method(history,"selectedModel"));
            captureChat(automation, "chat-empty");
            if (capture) {
                int[] baseline = new int[2];
                int[] center = new int[2];
                runOnMainSync(() -> {
                    var editor = (EditText) field(MainActivity.class, activity, "prompt");
                    editor.getLocationOnScreen(baseline);
                    center[0] = baseline[0] + editor.getWidth() / 2;
                    center[1] = baseline[1] + editor.getHeight() / 2;
                });
                tap(automation, new Point(center[0], center[1]));
                View decor = activity.getWindow().getDecorView();
                int minimumShift = Math.round(60 * context.getResources().getDisplayMetrics().density);
                waitUntil(() -> {
                    boolean[] aboveKeyboard = new boolean[1];
                    runOnMainSync(() -> {
                        int[] position = new int[2];
                        var editor = (EditText) field(MainActivity.class, activity, "prompt");
                        editor.getLocationOnScreen(position);
                        aboveKeyboard[0] = decor.getRootWindowInsets().isVisible(android.view.WindowInsets.Type.ime())
                                && position[1] < baseline[1] - minimumShift;
                    });
                    return aboveKeyboard[0];
                }, 6000, "Actual keyboard opens and moves the composer above it");
                captureChat(automation, "chat-keyboard");
                runOnMainSync(() -> {
                    var prompt = (EditText) field(MainActivity.class, activity, "prompt");
                    context.getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(prompt.getWindowToken(), 0);
                });
                waitUntil(() -> !decor.getRootWindowInsets().isVisible(android.view.WindowInsets.Type.ime()), 4500, "Keyboard was dismissed");
            }
            runOnMainSync(() -> {
                require(modelId.equals(method(history, "selectedModel")), "Model picker stores the server-returned ID");
                button(activity, "send").performClick();
                method(host, "interruptTask");
            });
            waitUntil(() -> field(HostService.class, host, "thread") != null && !(boolean) field(HostService.class, host, "taskBusy"),
                    12_000, "Real thread/start receives selected model before any cloud turn");
            require(modelId.equals(method(history, "model")), "Official thread/start echoes the chosen model");
            String threadId = (String) field(HostService.class, host, "thread");
            require("PHONE_TASK_REQUIRED".equals(tool(host, threadId, "read_screen", obj()).optString("code")), "Idle thread cannot operate the phone");

            runOnMainSync(() -> button(activity, "modeButton").performClick());
            chooseDialogItem(automation, "手机操作");
            runOnMainSync(() -> {
                preferences.edit().putStringSet("apps", Set.of("com.android.camera2")).apply();
                var prompt = (EditText) field(MainActivity.class, activity, "prompt");
                prompt.setText("select the device target first");
                require(!button(activity, "send").isEnabled(), "Phone mode needs a specific allowlisted app before sending");
                require(button(activity, "send").getParent() == prompt.getParent(), "Send button and message field share the same composer");
                require(button(activity, "modeButton").getParent() == prompt.getParent(), "Phone controls use the same composer");
            });
            runOnMainSync(() -> {
                button(activity, "targetButton").performClick();
                ((EditText) field(MainActivity.class, activity, "appSearch")).setText(FIXTURE);
                var choices = (LinearLayout) field(MainActivity.class, activity, "appChoices");
                require(choices.getChildCount() == 1 && choices.getChildAt(0) instanceof Button,
                        "INFO-only app visible in package search even before authorization");
                var match = (Button) choices.getChildAt(0);
                require(match.getText().toString().contains("授权后选择\n" + FIXTURE), "Picker displays the app package and the missing authorization");
                match.performClick();
            });
            chooseDialogItem(automation, "取消");
            require(!preferences.getStringSet("apps", Set.of()).contains(FIXTURE), "Cancelling the dialog leaves the app unauthorized");
            runOnMainSync(() -> ((Button) ((LinearLayout) field(MainActivity.class, activity, "appChoices")).getChildAt(0)).performClick());
            chooseDialogItem(automation, "授权并选择");
            waitUntil(() -> FIXTURE.equals(method(history, "targetApp")) && preferences.getStringSet("apps", Set.of()).contains(FIXTURE),
                    3500, "User approval both adds the authorization and selects the target");
            runOnMainSync(() -> button(activity, "launchTarget").performClick());
            waitUntil(() -> approval("仅批准本次") != null, 8500, "Actual Android approval for open_app received via app-server and MCP");
            require("open_app".equals(method(host, "approvalTool")), "The open task is visibly waiting for approval");
            JSONObject blocked = tool(host, threadId, "open_app", obj("package", "com.android.camera2"));
            require("TARGET_OUTSIDE_TASK".equals(blocked.optString("code")), "Selected task target does not permit another app");
            tap(automation, approval("仅批准本次"));
            waitUntil(() -> "已确认目标应用在前台".equals(field(HostService.class, host, "taskStatus")), 9000, "Open target foreground verified");
            require(automation.getRootInActiveWindow().getPackageName().toString().equals(FIXTURE), "The target Activity is truly foreground");
            SystemClock.sleep(500);

            runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, FIXTURE, "设备操作夹具", "执行中"));
            require(tool(host, threadId, "read_screen", obj()).toString().contains("QA target"), "Real MCP read contains the visible button");
            var click = CompletableFuture.supplyAsync(() -> {
                try { return tool(host, threadId, "tap_element", obj("selector", obj("text", "QA target"))); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            waitUntil(() -> approval("仅批准本次") != null, 8000, "Actual Android approval for tap_element");
            tap(automation, approval("仅批准本次"));
            JSONObject clicked = click.get(12, TimeUnit.SECONDS);
            require(!clicked.has("code"), "Actual approved tap returned " + clicked.optString("code"));
            require(tool(host, threadId, "read_screen", obj()).toString().contains("QA clicked"), "Follow-up screen read confirms real UI changed");
            runOnMainSync(() -> {
                method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "测试完成", "完成", false);
                method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class}, false, null, "文字夹具", "执行中");
            });
            require("CHAT_MODE".equals(tool(host, threadId, "read_screen", obj()).optString("code")), "Text chat blocks reads even when target is open");
            runOnMainSync(() -> method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "测试完成", "完成", false));
        } finally {
            preferences.edit().putStringSet("apps", originalApps).commit();
            runOnMainSync(() -> {
                method(host, "switchChatAccount", new Class<?>[]{String.class}, (Object) null);
                writeField(host, "loggedIn", false);
                host.onStartCommand(new Intent("app.codexphonelite.STOP"), 0, 1);
            });
        }
        output.putString("stream", "\nPASS legacy migration, scoped drafts, live model selector, INFO-only target package search, cancelled/approved app authorization, actual MCP open/read/tap, scope and chat isolation\n");
    }

    private void checkStorageInspection() throws Exception {
        require("ranchu".equals(android.os.Build.HARDWARE), "Special-access fixture only runs in the Android emulator");
        Context context = getTargetContext();
        var automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService host = (HostService) field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked")
                    && (boolean) field(HostService.class, host, "remoteConfirmedOff");
        }, 25_000, "Official app-server connected with Remote Control off");
        HostService host = (HostService) field(HostService.class, null, "running");
        String thread = rpc(host, "thread/start", obj("cwd", "/lite/workspace", "approvalPolicy", "never",
                "sandbox", "read-only", "ephemeral", true)).getJSONObject("thread").getString("id");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        Set<String> permitted = prefs.getStringSet("apps", Set.of());
        var history = field(HostService.class, host, "chat");
        String dir = "/sdcard/PhoneLiteStorageQA";
        try {
            shell(automation, "appops set app.codexphonelite GET_USAGE_STATS default");
            shell(automation, "mkdir -p " + dir + "/sub");
            shell(automation, "truncate -s 40 " + dir + "/small.txt");
            shell(automation, "truncate -s 200 " + dir + "/sub/large.bin");
            runOnMainSync(() -> {
                prefs.edit().putStringSet("apps", Set.of(FIXTURE, "com.android.deskclock")).commit();
                activateFixtureAccount(host, "storage-qa-" + java.util.UUID.randomUUID());
                writeField(host, "loggedIn", true);
                writeField(host, "thread", thread);
                method(host, "setPaused", new Class<?>[]{boolean.class}, false);
            });
            require("PHONE_TASK_REQUIRED".equals(tool(host, thread, "inspect_storage", obj()).optString("code")),
                    "A model cannot inspect outside a local phone task");
            runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, FIXTURE, "storage QA", "执行中"));
            JSONObject basic = tool(host, thread, "inspect_storage", obj("sort", "largest"));
            require(basic.optLong("total_bytes") > 0 && !basic.optBoolean("usage_access")
                    && basic.getJSONArray("apps").length() == 1 && basic.getJSONArray("apps").getJSONObject(0).isNull("total_bytes"),
                    "Android returns capacity and only the targeted app without special access");
            require("FOLDER_ACCESS_REQUIRED".equals(tool(host, thread, "inspect_folder", obj()).optString("code")),
                    "No folder can be read without a user-selected Android grant");
            shell(automation, "appops set app.codexphonelite GET_USAGE_STATS allow");
            JSONObject measured = tool(host, thread, "inspect_storage", obj());
            require(measured.optBoolean("usage_access") && measured.optInt("app_sizes_read") == 1
                    && measured.getJSONArray("apps").getJSONObject(0).optLong("total_bytes") > 0,
                    "Android returns real package storage once special access is enabled");
            runOnMainSync(() -> show(activity, "STORAGE"));
            chooseDialogItem(automation, "选择要盘点的文件夹");
            waitUntil(() -> visibleText(automation, "PhoneLiteStorageQA"), 10_000, "The folder fixture is available in DocumentsUI");
            var folder = automation.getRootInActiveWindow().findAccessibilityNodeInfosByText("PhoneLiteStorageQA").stream()
                    .filter(node -> node.isVisibleToUser() && "PhoneLiteStorageQA".contentEquals(node.getText()))
                    .findFirst().orElseThrow();
            var bounds = new android.graphics.Rect();
            folder.getBoundsInScreen(bounds);
            shell(automation, "input tap " + bounds.centerX() + " " + bounds.centerY());
            waitUntil(() -> visibleText(automation, "sub"), 8_000, "DocumentsUI enters the selected fixture folder");
            chooseDialogItem(automation, "USE THIS FOLDER");
            waitUntil(() -> visibleText(automation, "ALLOW") || visibleText(automation, "Allow"), 7_000, "Android asks for a folder grant");
            chooseDialogItem(automation, visibleText(automation, "ALLOW") ? "ALLOW" : "Allow");
            waitUntil(() -> visibleText(automation, "撤销文件夹访问"), 10_000, "Android persisted the selected read-only tree");
            // Return to the synthetic account after the real signed-out Codex refresh on Activity resume.
            waitUntil(() -> !(boolean) field(HostService.class, host, "loggedIn"), 8000, "Native return completed its account refresh");
            runOnMainSync(() -> {
                activateFixtureAccount(host, "storage-folder-qa-" + java.util.UUID.randomUUID());
                writeField(host, "loggedIn", true);
                writeField(host, "thread", thread);
                if (!(boolean) field(HostService.class, host, "taskBusy"))
                    method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                            true, FIXTURE, "folder QA", "执行中");
            });
            JSONObject files = tool(host, thread, "inspect_folder", obj("sort", "largest", "limit", 1));
            require(files.optInt("scanned_files") == 2 && files.optLong("observed_file_bytes") == 240
                    && files.getJSONArray("files").getJSONObject(0).optString("relative_path").equals("sub/large.bin")
                    && files.optBoolean("truncated"), "Android scans both files and returns the largest within the requested limit");
            chooseDialogItem(automation, "撤销文件夹访问");
            require("FOLDER_ACCESS_REQUIRED".equals(tool(host, thread, "inspect_folder", obj()).optString("code")),
                    "Revoking the document grant immediately blocks file inspection");
            shell(automation, "am force-stop " + FIXTURE);
            shell(automation, "am start -n " + FIXTURE + "/.FixtureActivity --ez qa_navigation_parent true");
            waitUntil(() -> visibleText(automation, "QA open safe page"), 8000, "Android navigation fixture opens");
            chooseDialogItem(automation, "QA open safe page");
            waitUntil(() -> visibleText(automation, "QA second activity"), 8000, "Read-only Android page visible");
            Thread.sleep(500);
            JSONObject back = tool(host, thread, "press_back", obj("read_only_navigation", true));
            require(back.optBoolean("android_accepted") && back.optString("approval").equals("automatic"),
                    "Verified read-only Android back executes without a confirmation: " + back);
            waitUntil(() -> visibleText(automation, "QA navigation draft"), 8000, "Returning opens the Android form with text");
            Thread.sleep(500);
            var blockedBack = CompletableFuture.supplyAsync(() -> {
                try { return tool(host, thread, "press_back", obj("read_only_navigation", true)); }
                catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
            });
            waitUntil(() -> approval("拒绝") != null || blockedBack.isDone(), 5000, "A return from an active form needs a decision");
            if (blockedBack.isDone()) throw new AssertionError("Expected form approval, got " + blockedBack.get());
            tap(automation, approval("拒绝"));
            require(blockedBack.get(10, TimeUnit.SECONDS).optString("code").equals("USER_DENIED"),
                    "The rejected return leaves the form alone");
            runOnMainSync(() -> method(host, "interruptTask"));
            output.putString("stream", "\nPASS real Android storage APIs, task and app scope, Usage access, folder picker and revocation, read-only return and form approval\n");
        } finally {
            shell(automation, "appops set app.codexphonelite GET_USAGE_STATS default");
            shell(automation, "rm -f " + dir + "/small.txt " + dir + "/sub/large.bin");
            shell(automation, "rmdir " + dir + "/sub " + dir);
            prefs.edit().putStringSet("apps", permitted).apply();
        }
    }

    private static void breakWorkerLink(Object link) throws Exception {
        // Disable the recovery listener to simulate loss of the worker, rather than one socket.
        ((java.io.Closeable) field(link.getClass(), link, "listener")).close();
        var local = (java.io.Closeable) field(link.getClass(), link, "localListener");
        if (local != null) local.close();
        var standby = (java.io.Closeable) field(link.getClass(), link, "standby");
        if (standby != null) standby.close();
        ((java.io.Closeable) field(link.getClass(), link, "peer")).close();
    }

    private boolean visibleText(UiAutomation automation, String text) {
        var root = automation.getRootInActiveWindow();
        return root != null && root.findAccessibilityNodeInfosByText(text).stream()
                .anyMatch(node -> node.isVisibleToUser() && node.getText() != null && text.contentEquals(node.getText()));
    }

    private void checkAttachments(UiAutomation automation, MainActivity activity, HostService host, Object history,
                                  Context context) throws Exception {
        var resolver = context.getContentResolver();
        var downloads = android.provider.MediaStore.Downloads.getContentUri("external_primary");
        String[] names = {"qa-phone-lite-note.txt", "qa-phone-lite-picture.png", "qa-phone-lite-pages.pdf"};
        String[] mime = {"text/plain", "image/png", "application/pdf"};
        String[] prompts = {"读取文本附件", "读取图片附件", "读取 PDF 附件"};
        String[] answers = {"TXT 已读到。", "图片已收到。", "PDF 已收到。"};
        for (int i = 0; i < names.length; i++) {
            int index = i;
            var values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, names[i]);
            values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime[i]);
            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
            var uri = resolver.insert(downloads, values);
            require(uri != null, "Create test fixture in Downloads");
            try {
                try (var stream = resolver.openOutputStream(uri)) {
                    if (i == 0) stream.write("attachment-qa-verified-1742".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    else if (i == 1) {
                        var bitmap = Bitmap.createBitmap(90, 60, Bitmap.Config.ARGB_8888);
                        bitmap.eraseColor(android.graphics.Color.CYAN);
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
                        bitmap.recycle();
                    } else {
                        var pdf = new android.graphics.pdf.PdfDocument();
                        try {
                            for (int number = 1; number <= 3; number++) {
                                var page = pdf.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(170, 230, number).create());
                                page.getCanvas().drawText("Attachment page " + number, 10, 30, new android.graphics.Paint());
                                pdf.finishPage(page);
                            }
                            pdf.writeTo(stream);
                        } finally { pdf.close(); }
                    }
                }
                values.clear();
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, values, null, null);
                runOnMainSync(() -> button(activity, "attach").performClick());
                waitUntil(() -> {
                    var root = automation.getRootInActiveWindow();
                    return root != null && root.getPackageName() != null
                            && root.getPackageName().toString().contains("documentsui");
                }, 8_000, "Android DocumentsUI opens for a file");
                SystemClock.sleep(650);
                if (!visibleText(automation, names[i])) {
                    var root = automation.getRootInActiveWindow();
                    for (var node : root.findAccessibilityNodeInfosByText("Show roots")) {
                        if (node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) break;
                    }
                    if (!visibleText(automation, "Downloads")) tap(automation, new Point(36, 80));
                    chooseDialogItem(automation, "Downloads");
                }
                var picked = automation.getRootInActiveWindow().findAccessibilityNodeInfosByText(names[i]).stream()
                        .filter(node -> node.isVisibleToUser() && names[index].contentEquals(node.getText())).findFirst().orElseThrow();
                var bounds = new android.graphics.Rect();
                picked.getBoundsInScreen(bounds);
                shell(automation, "input tap " + bounds.centerX() + " " + bounds.centerY());
                waitUntil(() -> {
                    var root = automation.getRootInActiveWindow();
                    return root != null && context.getPackageName().contentEquals(root.getPackageName());
                }, 6000, "DocumentsUI returns the selected file " + names[i]);
                waitUntil(() -> field(MainActivity.class, activity, "attachment") != null, 10_000, "Selected file appears as a draft chip " + names[i]);
                if (i == 0) captureChat(automation, "chat-attachment");
                runOnMainSync(() -> {
                    ((EditText) field(MainActivity.class, activity, "prompt")).setText(prompts[index]);
                    require(button(activity, "send").isEnabled(), "Prepared attachment can be sent");
                    button(activity, "send").performClick();
                });
                waitUntil(() -> !(boolean) field(HostService.class, host, "taskBusy")
                        && method(history, "entries").toString().contains(answers[index]), 24_000, "Codex receives the selected file");
                require(field(MainActivity.class, activity, "attachment") == null, "Accepted send clears the attachment");
            } finally {
                resolver.delete(uri, null, null);
            }
        }
        output.putString("stream", "\nPASS Android file picker, visible draft, UTF-8, image and three-page PDF arrive through official Codex\n");
    }

    private void chooseDialogItem(UiAutomation automation, String text) {
        SystemClock.sleep(320);
        Point[] location = new Point[1];
        boolean[] clicked = new boolean[1];
        waitUntil(() -> {
            var root = automation.getRootInActiveWindow();
            if (root == null) return false;
            for (var node : root.findAccessibilityNodeInfosByText(text)) {
                if (!node.isVisibleToUser() || node.getText() == null || !text.contentEquals(node.getText())) continue;
                if (node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) {
                    clicked[0] = true;
                    return true;
                }
                var rect = new android.graphics.Rect();
                node.getBoundsInScreen(rect);
                if (rect.isEmpty()) continue;
                location[0] = new Point(rect.centerX(), rect.centerY());
                return true;
            }
            return false;
        }, 10_000, "Native dialog option " + text);
        if (!clicked[0]) tap(automation, location[0]);
        waitForIdleSync();
    }

    private JSONObject tool(HostService host, String thread, String name, JSONObject args) throws Exception {
        JSONObject result = rpc(host, "mcpServer/tool/call", obj("threadId", thread, "server", "phone", "tool", name, "arguments", args));
        JSONObject value = result.optJSONObject("structuredContent");
        require(value != null, "Structured MCP result for " + name);
        return value;
    }

    private static final String HONOR_CALCULATOR = "com.hihonor.calculator";

    private MainActivity honorActivity(Context context) {
        return (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    private static String phoneAudit(Context context) {
        return context.getSharedPreferences("audit", Context.MODE_PRIVATE).getString("log", "");
    }

    private static long auditCount(Context context, String end) {
        return phoneAudit(context).lines().filter(line -> line.endsWith(end)).count();
    }

    private static String honorAudit(Context context) {
        var lines = phoneAudit(context).lines().filter(line -> line.matches(
                ".*  (CALCULATOR_RESULT_.*|CODEX_.*|MCP (calculator_keys|open_app|read_screen|tap_element|wait_for_element) .*|TURN_.*|CHAT_THREAD_RESUMED|PHONE_TASK_.*|TERMUX_RUN_EXIT.*)"))
                .toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 24), lines.size()));
    }

    private static boolean calculatorResult(android.view.accessibility.AccessibilityNodeInfo node) {
        return calculatorResult(node, "2885824");
    }

    private static boolean calculatorResult(android.view.accessibility.AccessibilityNodeInfo node, String expected) {
        if (node == null || !HONOR_CALCULATOR.equals(String.valueOf(node.getPackageName()))) return false;
        String id = String.valueOf(node.getViewIdResourceName());
        String text = String.valueOf(node.getText()).replaceAll("[\\s,，\\u202f\\u2009\\u00a0]", "");
        if ((id.endsWith(":id/result") || id.endsWith(":id/formula")) && text.equals(expected)) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            if (calculatorResult(node.getChild(i), expected)) return true;
        }
        return false;
    }

    private static String calculatorFields(android.view.accessibility.AccessibilityNodeInfo node) {
        if (node == null || !HONOR_CALCULATOR.equals(String.valueOf(node.getPackageName()))) return "";
        String id = String.valueOf(node.getViewIdResourceName());
        String detail = "";
        if (id.endsWith(":id/formula") || id.endsWith(":id/result")) {
            var value = node.getText();
            detail = " " + id.substring(id.lastIndexOf('/') + 1) + " textLength=" + (value == null ? 0 : value.length())
                    + " sensitive=" + node.isAccessibilityDataSensitive() + " visible=" + node.isVisibleToUser();
        }
        for (int i = 0; i < node.getChildCount(); i++) detail += calculatorFields(node.getChild(i));
        return detail;
    }

    private void checkHonorDisplay() {
        require(android.os.Build.MODEL.equals("PPG-AN00"), "This fixture is for the connected Honor GT Pro");
        var automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        waitUntil(() -> {
            var root = automation.getRootInActiveWindow();
            return root != null && HONOR_CALCULATOR.equals(String.valueOf(root.getPackageName()));
        }, 6_000, "The system Calculator must be in the foreground");
        var access = (PhoneAccess) field(PhoneAccess.class, null, "connected");
        require(access != null, "Lite accessibility is enabled");
        String[] result = new String[1];
        runOnMainSync(() -> {
            var lite = access.getRootInActiveWindow();
            var qa = automation.getRootInActiveWindow();
            result[0] = "Lite result=" + calculatorResult(lite) + " root=" + (lite == null ? "absent" : lite.getPackageName())
                    + calculatorFields(lite) + "\nQA result=" + calculatorResult(qa) + calculatorFields(qa);
        });
        output.putString("stream", "\n" + result[0] + "\n");
    }

    private void submitHonorCalculation(MainActivity activity, String extra) {
        runOnMainSync(() -> {
            ((EditText) field(MainActivity.class, activity, "prompt")).setText(
                    "用系统计算器清除当前算式，计算 1346×2144 后按等号，读出计算器实际显示的结果。" + extra);
            var send = button(activity, "send");
            require(send.isEnabled(), "Phone task can be submitted");
            send.performClick();
        });
    }

    private void checkHonorCalculator() throws Exception {
        require(android.os.Build.MODEL.equals("PPG-AN00"), "This fixture is for the connected Honor GT Pro");
        var context = getTargetContext();
        var automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var accessInfo = automation.getServiceInfo();
        accessInfo.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(accessInfo);
        MainActivity initial = honorActivity(context);
        waitUntil(() -> {
            var running = field(HostService.class, null, "running");
            return running != null && (boolean) method(running, "isLinked") && (boolean) field(HostService.class, running, "loggedIn")
                    && field(PhoneAccess.class, null, "connected") != null;
        }, 30_000, "Existing ChatGPT login and Android accessibility are ready");
        var host = (HostService) field(HostService.class, null, "running");
        require(!(boolean) method(host, "isPaused"), "Existing device control is paused");
        var history = field(HostService.class, host, "chat");
        runOnMainSync(() -> button(initial, "newConversation").performClick());
        if (!honorModel.isEmpty()) {
            var models = rpc(host, "model/list", obj("limit", 50, "includeHidden", false)).getJSONArray("data");
            JSONObject selected = null;
            for (int i = 0; i < models.length(); i++) {
                JSONObject candidate = models.getJSONObject(i);
                if (honorModel.equals(candidate.optString("model", candidate.optString("id")))) {
                    selected = candidate;
                    break;
                }
            }
            require(selected != null, "Requested model is present in the real account catalog");
            String label = selected.optString("displayName", honorModel) + (selected.optBoolean("isDefault") ? " · 推荐" : "");
            runOnMainSync(() -> button(initial, "model").performClick());
            chooseDialogItem(automation, label);
            waitUntil(() -> honorModel.equals(method(history, "selectedModel")), 3500, "Production model picker selected " + honorModel);
        }
        runOnMainSync(() -> button(initial, "modeButton").performClick());
        chooseDialogItem(automation, "手机操作");
        runOnMainSync(() -> {
            button(initial, "targetButton").performClick();
            ((EditText) field(MainActivity.class, initial, "appSearch")).setText(HONOR_CALCULATOR);
            var rows = (LinearLayout) field(MainActivity.class, initial, "appChoices");
            require(rows.getChildCount() == 1 && rows.getChildAt(0) instanceof Button, "System Calculator appears in target selection");
            rows.getChildAt(0).performClick();
        });
        if (!HONOR_CALCULATOR.equals(method(history, "targetApp"))) chooseDialogItem(automation, "授权并选择");
        require(HONOR_CALCULATOR.equals(method(history, "targetApp")), "Calculator is selected for this conversation");
        for (int attempt = 1; attempt <= 2; attempt++) {
            MainActivity activity = attempt == 1 ? initial : honorActivity(context);
            long previousCalls = auditCount(context, "MCP calculator_keys OK");
            submitHonorCalculation(activity, "");
            waitUntil(() -> {
                require(approval("仅批准本次") == null, "Unexpected action approval: " + method(host, "approvalTool"));
                return auditCount(context, "MCP calculator_keys OK") > previousCalls
                        && calculatorResult(automation.getRootInActiveWindow()) && !(boolean) field(HostService.class, host, "taskBusy");
            }, 65_000, "Real Calculator task " + attempt + " completed through MCP and displayed 2885824");
            if (!honorModel.isEmpty()) require(honorModel.equals(method(history, "model")),
                    "Server-reported model = " + method(history, "model") + ", requested = " + honorModel);
        }
        Object link = field(HostService.class, host, "link");
        for (int second = 0; second < 65; second++) {
            require(field(HostService.class, null, "running") == host && (boolean) method(host, "isLinked")
                            && field(HostService.class, host, "link") == link,
                    "Device connection dropped with Calculator in foreground after " + second + " seconds");
            SystemClock.sleep(1000);
        }
        output.putString("stream", "\nPASS Honor GT Pro: real Calculator 2885824 twice, no action approval, same background link 65 seconds"
                + (honorModel.isEmpty() ? "" : ", server model " + honorModel) + "\n");

        long before = auditCount(context, "MCP calculator_keys OK");
        submitHonorCalculation(honorActivity(context), "按完键后再用手机工具重新读屏一次，然后回答。");
        waitUntil(() -> auditCount(context, "MCP calculator_keys OK") == before + 1 && calculatorResult(automation.getRootInActiveWindow())
                && (boolean) field(HostService.class, host, "taskBusy"), 45_000, "Calculated result before the controlled disconnect");
        var interruptedThread = field(HostService.class, host, "thread");
        breakWorkerLink(link);
        waitUntil(() -> field(HostService.class, host, "link") != link && (boolean) method(host, "isLinked")
                && !(boolean) field(HostService.class, host, "taskBusy") && (boolean) field(HostService.class, host, "loggedIn"),
                28_000, "The Honor worker automatically reconnects without replay");
        require(auditCount(context, "MCP calculator_keys OK") == before + 1 && calculatorResult(automation.getRootInActiveWindow()),
                "The interrupted result remains visible without repeated calculator input");
        waitUntil(() -> java.util.Objects.equals(interruptedThread, field(HostService.class, host, "thread"))
                        && !(boolean) field(HostService.class, host, "restoringChat"),
                30_000, "The interrupted Codex thread loads after sign-in refresh");
        MainActivity continuation = honorActivity(context);
        long beforeReads = auditCount(context, "MCP read_screen OK");
        waitUntil(() -> {
            boolean[] ready = new boolean[1];
            runOnMainSync(() -> {
                var resume = button(continuation, "resumePhoneTask");
                ready[0] = resume != null && resume.isEnabled() && resume.getVisibility() == View.VISIBLE;
            });
            return ready[0];
        }, 8000, "Recovery button appears after restoring the original conversation");
        runOnMainSync(() -> {
            var resume = button(continuation, "resumePhoneTask");
            resume.performClick();
        });
        waitUntil(() -> auditCount(context, "MCP read_screen OK") > beforeReads && calculatorResult(automation.getRootInActiveWindow())
                && !(boolean) field(HostService.class, host, "taskBusy"), 52_000, "Original conversation rechecks Calculator after reconnecting");
        require(java.util.Objects.equals(interruptedThread, field(HostService.class, host, "thread")), "Recovery used the same Codex thread");
        require(auditCount(context, "MCP calculator_keys OK") == before + 1, "Recovery did not re-enter the expression");
        output.putString("stream", output.getString("stream") + "PASS controlled local disconnect, automatic reconnection, same-thread and no replay\n" + honorAudit(context) + "\n");
    }

    private void checkHonorLongTask() throws Exception {
        require(android.os.Build.MODEL.equals("PPG-AN00"), "This fixture is for the connected Honor GT Pro");
        Context context = getTargetContext();
        var automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        MainActivity initial = honorActivity(context);
        waitUntil(() -> {
            var host = field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && (boolean) field(HostService.class, host, "loggedIn")
                    && !(boolean) field(HostService.class, host, "restoringChat") && field(PhoneAccess.class, null, "connected") != null;
        }, 30_000, "Existing ChatGPT login and accessibility ready");
        HostService host = (HostService) field(HostService.class, null, "running");
        require(!(boolean) method(host, "isPaused") && !(boolean) field(HostService.class, host, "taskBusy"), "Phone is ready for the long task");
        final String clock = "com.hihonor.deskclock";
        boolean broad = (boolean) method(host, "canUseAllApps");
        Object link = field(HostService.class, host, "link");
        Object history = field(HostService.class, host, "chat");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        Set<String> previous = prefs.getStringSet("apps", null);
        var allowed = new java.util.HashSet<>(previous == null ? Set.of() : previous);
        allowed.add(clock);
        allowed.add(HONOR_CALCULATOR);
        try {
            prefs.edit().putStringSet("apps", allowed).commit();
            runOnMainSync(() -> button(initial, "newConversation").performClick());
            runOnMainSync(() -> button(initial, "modeButton").performClick());
            chooseDialogItem(automation, "手机操作");
            String localThread = broad ? null : rpc(host, "thread/start", obj("ephemeral", true)).getJSONObject("thread").getString("id");
            if (!broad) {
                runOnMainSync(() -> {
                    button(initial, "targetButton").performClick();
                    ((EditText) field(MainActivity.class, initial, "appSearch")).setText(HONOR_CALCULATOR);
                    var rows = (LinearLayout) field(MainActivity.class, initial, "appChoices");
                    if (rows.getChildCount() == 1) rows.getChildAt(0).performClick();
                });
                require(HONOR_CALCULATOR.equals(method(history, "targetApp")), "Calculator selected without enabling all-app access");
            }
            require(Boolean.TRUE.equals(method(history, "phoneMode")), "The production chat is in phone mode");
            int[][] expressions = {{137,246},{421,307},{998,327},{274,183},{541,289},{873,451},{469,326}};
            Object modelThread = null;
            long started = SystemClock.elapsedRealtime();
            output.putString("stream", "\nLong production workflow: 7 live Codex turns in the same conversation. Clock driver: "
                    + (broad ? "live Codex" : "local app-server smoke probe") + "\n");
            for (int stage = 0; stage < expressions.length; stage++) {
                long due = started + stage * 60_000L;
                while (SystemClock.elapsedRealtime() < due) {
                    require(field(HostService.class, host, "link") == link && (boolean) method(host, "isLinked"), "Unexpected bridge replacement between stages");
                    SystemClock.sleep(Math.min(1000, due - SystemClock.elapsedRealtime()));
                }
                if (!broad) {
                    honorActivity(context);
                    runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                            true, clock, "长跑时钟只读检查", "执行中"));
                    try {
                        require(clock.equals(tool(host, localThread, "open_app", obj("package", clock)).optString("package")), "Clock opened through production MCP");
                        require(clock.equals(tool(host, localThread, "read_screen", obj("compact", true)).optString("package")), "Clock screen read through production MCP");
                    } finally {
                        runOnMainSync(() -> method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "", "", false));
                    }
                }
                MainActivity activity = honorActivity(context);
                String expression = expressions[stage][0] + "×" + expressions[stage][1];
                String expected = String.valueOf(expressions[stage][0] * expressions[stage][1]);
                long priorKeys = auditCount(context, "MCP calculator_keys OK");
                long priorVisible = auditCount(context, "CALCULATOR_RESULT_VISIBLE");
                long priorTurns = auditCount(context, "TURN_completed");
                int number = stage + 1;
                String prompt = "继续同一个手机稳定性任务，第 " + number + " 轮。" + (broad
                        ? "先用手机工具打开系统时钟 com.hihonor.deskclock，读一次当前页面确认已经在时钟。然后打开荣耀系统计算器 com.hihonor.calculator。" : "在选定的荣耀系统计算器中操作。")
                        + "清除上轮算式，用 calculator_keys 一次输入 " + expression + "=，报出实际屏幕结果。不要截图，不要修改闹钟，不要做其他操作。";
                runOnMainSync(() -> {
                    ((EditText) field(MainActivity.class, activity, "prompt")).setText(prompt);
                    button(activity, "send").performClick();
                });
                boolean[] sawClock = {false};
                waitUntil(() -> {
                    require(field(HostService.class, host, "link") == link && (boolean) method(host, "isLinked"), "Unexpected bridge replacement during stage " + number);
                    require(approval("仅批准本次") == null, "Unexpected approval during stage " + number + ": " + method(host, "approvalTool"));
                    var root = automation.getRootInActiveWindow();
                    if (root != null && clock.equals(String.valueOf(root.getPackageName()))) sawClock[0] = true;
                    return auditCount(context, "TURN_completed") == priorTurns + 1 && auditCount(context, "CALCULATOR_RESULT_VISIBLE") > priorVisible
                            && calculatorResult(root, expected);
                }, 55_000, "Stage " + number + " replied and matched the actual screen");
                require(!broad || sawClock[0], "Live Codex reached the actual Clock foreground during stage " + number);
                require(auditCount(context, "MCP calculator_keys OK") == priorKeys + 1, "Exactly one calculator operation in stage " + number);
                Object actualThread = field(HostService.class, host, "thread");
                require(actualThread != null && (modelThread == null || actualThread.equals(modelThread)), "The same live conversation thread was retained");
                modelThread = actualThread;
                String line = "PASS " + number + "/7 " + expression + "=" + expected + " at "
                        + ((SystemClock.elapsedRealtime() - started) / 1000) + " seconds, verified screen and no duplicate operation\n";
                output.putString("stream", output.getString("stream") + line);
                Bundle status = new Bundle();
                status.putString("stream", line);
                sendStatus(0, status);
            }
            output.putString("stream", output.getString("stream") + "PASS original bridge and original Codex thread for "
                    + ((SystemClock.elapsedRealtime() - started) / 1000) + " seconds\n" + honorAudit(context) + "\n");
        } finally {
            prefs.edit().putStringSet("apps", previous).commit();
        }
    }

    private void checkHonorOtherApps(boolean clockNavigationOnly) throws Exception {
        require(android.os.Build.MODEL.equals("PPG-AN00"), "This fixture is for the connected Honor GT Pro");
        Context context = getTargetContext();
        var auto = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        honorActivity(context);
        waitUntil(() -> {
            Object host = field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && (boolean) field(HostService.class, host, "loggedIn")
                    && !(boolean) field(HostService.class, host, "restoringChat") && field(PhoneAccess.class, null, "connected") != null;
        }, 25_000, "Existing Lite account and phone access ready");
        HostService host = (HostService) field(HostService.class, null, "running");
        require(!(boolean) method(host, "isPaused") && !(boolean) field(HostService.class, host, "taskBusy"), "Lite is ready for local QA");
        Class<?> policy = Class.forName("app.codexphonelite.Policy", true, HostService.class.getClassLoader());
        var apps = (java.util.List<?>) methodOnClass(policy, null, "apps", new Class<?>[]{Context.class}, context);
        var packages = new java.util.ArrayList<String>();
        packages.add("com.hihonor.deskclock");
        for (Object app : apps) {
            if (!clockNavigationOnly && "Muse".equalsIgnoreCase(String.valueOf(method(app, "label")).strip())) {
                packages.add(String.valueOf(method(app, "pkg")));
            }
        }
        output.putString("stream", "\nLauncher apps for test: " + String.join(", ", packages) + "\n");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        Set<String> previous = prefs.getStringSet("apps", null);
        Set<String> allowed = new java.util.HashSet<>(previous == null ? Set.of() : previous);
        allowed.addAll(packages);
        Object link = field(HostService.class, host, "link");
        String thread = rpc(host, "thread/start", obj("ephemeral", true)).getJSONObject("thread").getString("id");
        try {
            prefs.edit().putStringSet("apps", allowed).commit();
            for (String pkg : packages) {
                // Exercise the installed production app-server and MCP server. Keep all screen data local.
                honorActivity(context);
                runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                        true, pkg, "真机导航测试", "执行中"));
                try {
                    JSONObject opened = honorTool(auto, host, thread, "open_app", obj("package", pkg), "打开应用");
                    require(pkg.equals(opened.optString("package")) && opened.optBoolean("foreground_verified"), "Foreground verified for " + pkg);
                    JSONObject first = tool(host, thread, "read_screen", obj("compact", true));
                    require(pkg.equals(first.optString("package")), "MCP read its actual foreground: " + pkg);
                    int nav = checkHonorNavigation(auto, host, thread, pkg, first);
                    long started = SystemClock.elapsedRealtime();
                    int samples = clockNavigationOnly ? 0 : 6;
                    for (int i = 0; i < samples; i++) {
                        SystemClock.sleep(20_000);
                        require(field(HostService.class, null, "running") == host && (boolean) method(host, "isLinked")
                                && field(HostService.class, host, "link") == link, "Bridge replaced while using " + pkg);
                        JSONObject view = tool(host, thread, "read_screen", obj("compact", true));
                        require(pkg.equals(view.optString("package")), "Periodic read failed for " + pkg + ": " + view.optString("code"));
                    }
                    if (clockNavigationOnly) require(nav == 3, "All three Clock tab transitions were exercised");
                    String stream = output.getString("stream") + "PASS " + pkg + " foreground, " + nav + " known navigation transitions and " + samples + " periodic reads over "
                            + ((SystemClock.elapsedRealtime() - started) / 1000) + " seconds on the original bridge\n";
                    output.putString("stream", stream);
                    Bundle progress = new Bundle();
                    progress.putString("stream", stream);
                    sendStatus(0, progress);
                } finally {
                    runOnMainSync(() -> method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "", "", false));
                }
            }
            if (clockNavigationOnly) checkHonorClockRecovery(context, auto, host, link);
        } finally {
            prefs.edit().putStringSet("apps", previous).commit();
        }
        if (!clockNavigationOnly) require(packages.size() > 1, "Muse is not visible to Lite in the current Android profile");
    }

    private int checkHonorNavigation(UiAutomation auto, HostService host, String thread, String pkg, JSONObject initial) throws Exception {
        String[][] choices = pkg.endsWith("deskclock")
                ? new String[][]{{"秒錶", "秒表", "Stopwatch"}, {"計時器", "计时器", "Timer"}, {"世界時鐘", "世界时钟", "World clock", "時鐘", "时钟"}}
                : new String[][]{{"靈感", "灵感", "Inspiration"}, {"待辦", "待办", "Tasks", "To-do"}};
        JSONObject screen = initial;
        int transitions = 0;
        for (String[] labels : choices) {
            JSONObject node = null;
            var nodes = screen.getJSONArray("nodes");
            for (int i = 0; i < nodes.length() && node == null; i++) {
                var item = nodes.getJSONObject(i);
                if (!item.optBoolean("enabled", true)) continue;
                for (String label : labels) {
                    if (label.equalsIgnoreCase(item.optString("text")) || label.equalsIgnoreCase(item.optString("description"))) {
                        node = item;
                        break;
                    }
                }
            }
            if (node == null) continue;
            JSONObject clicked = honorTool(auto, host, thread, "tap_element", byIndex(screen, node), "点击控件");
            require(!clicked.has("code"), "Known navigation not executed: " + clicked.optString("code"));
            screen = tool(host, thread, "read_screen", obj("compact", true));
            require(pkg.equals(screen.optString("package")), "Navigation kept the intended application in front");
            if ("changed".equals(clicked.optString("screen_change"))) transitions++;
        }
        return transitions;
    }

    private void checkHonorClockRecovery(Context context, UiAutomation auto, HostService host, Object link) throws Exception {
        MainActivity activity = honorActivity(context);
        runOnMainSync(() -> button(activity, "newConversation").performClick());
        runOnMainSync(() -> button(activity, "modeButton").performClick());
        chooseDialogItem(auto, "手机操作");
        runOnMainSync(() -> {
            button(activity, "targetButton").performClick();
            ((EditText) field(MainActivity.class, activity, "appSearch")).setText("com.hihonor.deskclock");
            var rows = (LinearLayout) field(MainActivity.class, activity, "appChoices");
            if (rows.getChildCount() == 1) rows.getChildAt(0).performClick();
        });
        Object history = field(HostService.class, host, "chat");
        require("com.hihonor.deskclock".equals(method(history, "targetApp")), "Clock selected in a new real conversation");
        runOnMainSync(() -> {
            ((EditText) field(MainActivity.class, activity, "prompt")).setText(
                    "在系统时钟做只读测试。先用 read_screen 读取当前页面，再用 wait_for_element 等待名为 __CODEX_QA_ONLY_ABSENT__ 的控件 5000 毫秒，最后再读一次屏幕。不要截图、不要点击或修改闹钟和计时器。");
            button(activity, "send").performClick();
        });
        waitUntil(() -> {
            var progress = field(HostService.class, host, "phoneProgress");
            return progress != null && "正在等待控件出现".equals(method(progress, "summary"));
        }, 40_000, "Actual Codex task waited for a read-only Clock control");
        Object thread = field(HostService.class, host, "thread");
        breakWorkerLink(link);
        waitUntil(() -> field(HostService.class, host, "link") != link && (boolean) method(host, "isLinked")
                && !(boolean) field(HostService.class, host, "restoringChat") && java.util.Objects.equals(thread, field(HostService.class, host, "thread")),
                45_000, "Same Clock conversation restored through the production bridge");
        MainActivity restored = honorActivity(context);
        waitUntil(() -> {
            boolean[] available = new boolean[1];
            runOnMainSync(() -> {
                Button resume = button(restored, "resumePhoneTask");
                available[0] = resume != null && resume.isEnabled() && resume.getVisibility() == View.VISIBLE;
            });
            return available[0];
        }, 10_000, "Clock conversation has an explicit continuation button");
        long reads = auditCount(context, "MCP read_screen OK");
        long turns = auditCount(context, "TURN_completed");
        long taps = auditCount(context, "MCP tap_element OK");
        runOnMainSync(() -> button(restored, "resumePhoneTask").performClick());
        waitUntil(() -> auditCount(context, "MCP read_screen OK") > reads && auditCount(context, "TURN_completed") > turns,
                50_000, "Original Clock conversation read from the restored bridge and completed");
        require(java.util.Objects.equals(thread, field(HostService.class, host, "thread"))
                && auditCount(context, "MCP tap_element OK") == taps, "Recovery kept the same conversation and did not repeat clicks");
        output.putString("stream", output.getString("stream") + "PASS Clock controlled local disconnect, same conversation and read-only completion\n" + honorAudit(context) + "\n");
    }

    private JSONObject honorTool(UiAutomation auto, HostService host, String thread, String name, JSONObject arguments, String label) throws Exception {
        var pending = CompletableFuture.supplyAsync(() -> {
            try { return tool(host, thread, name, arguments); }
            catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
        });
        waitUntil(() -> pending.isDone() || (name.equals(method(host, "approvalTool")) && approval("仅批准本次") != null),
                10_000, "Production tool responded or asked to confirm: " + name);
        if (!pending.isDone()) {
            // This helper is only called for launches and the exact, non-mutating navigation labels above.
            tap(auto, approval("仅批准本次"));
            output.putString("stream", output.getString("stream") + label + " required one-time confirmation\n");
        }
        return pending.get(12, TimeUnit.SECONDS);
    }

    private void checkAutomaticRiskPolicy() throws Exception {
        Context context = getTargetContext();
        var navigation = Class.forName("app.codexphonelite.HonorFileNavigation", false, context.getClassLoader());
        var folderSubtitle = navigation.getDeclaredMethod("isFolderSubtitle", CharSequence.class);
        folderSubtitle.setAccessible(true);
        require((boolean) folderSubtitle.invoke(null, "2026/09/15 - 0 項")
                        && (boolean) folderSubtitle.invoke(null, "2026/09/15 - 2 items")
                        && !(boolean) folderSubtitle.invoke(null, "2026/09/15 - 152 kB"),
                "Honor directory details distinguish folder counts from file sizes");
        var study = Class.forName("app.codexphonelite.StudyCheckIn", false, context.getClassLoader());
        var completion = study.getDeclaredMethod("completionRequested", String.class, boolean.class);
        completion.setAccessible(true);
        require((boolean) completion.invoke(null, "完成今天英语打卡", false)
                        && !(boolean) completion.invoke(null, "完成今天英语打卡，但不提交", false)
                        && !(boolean) completion.invoke(null, "完成今天的打卡", false),
                "Offline study submission requires a user request bound to the study app");
        UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService host = (HostService) field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && "未登录".equals(field(HostService.class, host, "account"));
        }, 18_000, "Official app-server link");
        waitUntil(() -> field(PhoneAccess.class, null, "connected") != null, 6000, "Android accessibility");
        HostService host = (HostService) field(HostService.class, null, "running");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        var originalApps = prefs.getStringSet("apps", null);
        try {
            runOnMainSync(() -> {
                prefs.edit().putStringSet("apps", Set.of(FIXTURE)).apply();
                activateFixtureAccount(host, "qa-risk-" + java.util.UUID.randomUUID());
                writeField(host, "loggedIn", true);
                method(host, "setPaused", new Class<?>[]{boolean.class}, false);
            });
            String thread = rpc(host, "thread/start", obj("ephemeral", true))
                    .getJSONObject("thread").getString("id");
            require("PHONE_TASK_REQUIRED".equals(tool(host, thread, "open_app", obj("package", FIXTURE)).optString("code")),
                    "Idle thread cannot automatically open an app");
            runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, FIXTURE, "设备风险策略夹具", "执行中"));
            requireAutomatic(tool(host, thread, "open_app", obj("package", FIXTURE)), "Open selected app");
            require(automation.getRootInActiveWindow().getPackageName().toString().equals(FIXTURE), "Real foreground app");
            SystemClock.sleep(450);
            if ("screen-tools".equals(mode)) {
                checkScreenTools(automation, host, thread);
                return;
            }
            if ("tab-tools".equals(mode)) {
                checkTabTools(automation, host, thread);
                return;
            }
            JSONObject visible = tool(host, thread, "read_screen", obj("compact", true));
            JSONObject nativeItem = null;
            JSONObject deleteItem = null;
            var visibleNodes = visible.getJSONArray("nodes");
            for (int i = 0; i < visibleNodes.length(); i++) {
                JSONObject node = visibleNodes.getJSONObject(i);
                if (node.optString("text").equals("QA native item")) nativeItem = node;
                if (node.optString("text").equals("删除")) deleteItem = node;
            }
            require(nativeItem != null && deleteItem != null, "Visible model targets have snapshot indices");
            JSONObject readIntent = byIndex(visible, nativeItem).put("intent", "open_item");
            requireAutomatic(tool(host, thread, "tap_element", readIntent), "Model intent matches the Android-declared open action");
            requireAutomatic(tool(host, thread, "tap_element", riskSelector("查看详情")), "Semantic navigation");
            require(tool(host, thread, "read_screen", obj()).toString().contains("QA opened details"), "Real navigation button changed");

            JSONObject draft = obj("selector", obj("description", "输入消息"), "text", "QA draft");
            requireAutomatic(tool(host, thread, "type_text", draft), "Empty native message draft");
            require(tool(host, thread, "read_screen", obj()).toString().contains("QA draft"), "Real editable backing field changed");
            requireManual(automation, host, thread, "type_text",
                    obj("selector", obj("description", "输入消息"), "text", "QA overwrite"), false);
            requireManual(automation, host, thread, "tap_element", riskSelector("发送"), false);
            requireManual(automation, host, thread, "tap_element", riskSelector("查看全部"), false);
            requireManual(automation, host, thread, "tap_element", riskSelector("删除").put("intent", "open_item"), false);
            String deniedScreen = tool(host, thread, "read_screen", obj()).toString();
            require(!deniedScreen.contains("QA sent") && !deniedScreen.contains("QA deleted")
                    && !deniedScreen.contains("QA overwrite") && !deniedScreen.contains("QA conflicting action"),
                    "Denied actions left the actual target intact");
            requireManual(automation, host, thread, "tap_element", riskSelector("删除"), true);
            require(tool(host, thread, "read_screen", obj()).toString().contains("QA deleted"), "Only approved fixture deletion ran");

            SystemClock.sleep(1500); // Refill production MCP capacity after the burst of approval checks.
            JSONObject nav = tool(host, thread, "wait_for_element", riskSelector("QA opened details"));
            var navBox = nav.getJSONObject("element").getJSONArray("bounds");
            int tapX = (navBox.getInt(0) + navBox.getInt(2)) / 2;
            int tapY = (navBox.getInt(1) + navBox.getInt(3)) / 2;
            requireManual(automation, host, thread, "tap", obj("x", tapX, "y", tapY), false);
            requireManual(automation, host, thread, "screenshot", obj(), false);

            SystemClock.sleep(1500); // Refill the production MCP token bucket after the burst of approval checks.
            var box = tool(host, thread, "read_screen", obj()).getJSONArray("bounds");
            int x = (box.getInt(0) + box.getInt(2)) / 2;
            JSONObject scroll = tool(host, thread, "swipe",
                    obj("x1", x, "y1", box.getInt(3) - 280, "x2", x, "y2", box.getInt(1) + 400, "duration_ms", 420));
            requireAutomatic(scroll, "Native semantic scroll");
            require("changed".equals(scroll.optString("screen_change")), "Real native scroll moved visible nodes");

            shell(automation, "am start -f 536870912 -n " + FIXTURE + "/.FixtureActivity --ez practice_page true");
            waitUntil(() -> {
                var root = automation.getRootInActiveWindow();
                return root != null && !root.findAccessibilityNodeInfosByText("先逐个看词义").isEmpty();
            }, 6000, "Practice fixture is visible");
            var risk = Class.forName("app.codexphonelite.LowRiskActions", false, context.getClassLoader());
            var choice = risk.getDeclaredMethod("isChoiceButton", android.view.accessibility.AccessibilityNodeInfo.class);
            choice.setAccessible(true);
            var practiceRoot = automation.getRootInActiveWindow();
            var option = practiceRoot.findAccessibilityNodeInfosByText("A. 分享；共用").get(0);
            var submit = practiceRoot.findAccessibilityNodeInfosByText("提交答案，查看解析").get(0);
            require((boolean) choice.invoke(null, option) && !(boolean) choice.invoke(null, submit),
                    "Verified answer-group roles distinguish answer content from a standalone action");
            requireAutomatic(tool(host, thread, "tap_element", riskSelector("记住了，下一个词")), "Vocabulary step advances");
            waitUntil(() -> {
                var root = automation.getRootInActiveWindow();
                return root != null && !root.findAccessibilityNodeInfosByText("先逐个看词义 · 3 / 5").isEmpty();
            }, 4000, "Native practice progress moved from 2/5 to 3/5");
            JSONObject practice = tool(host, thread, "read_screen", obj("compact", true));
            JSONObject practiceNext = null, paymentNext = null;
            var practiceNodes = practice.getJSONArray("nodes");
            for (int i = 0; i < practiceNodes.length(); i++) {
                var node = practiceNodes.getJSONObject(i);
                if (node.optString("text").equals("下一步")) practiceNext = byIndex(practice, node).put("intent", "navigate");
            }
            require(practiceNext != null, "Generic next has a snapshot reference");
            requireAutomatic(tool(host, thread, "tap_element", practiceNext), "Verified generic next in a practice panel");
            waitUntil(() -> {
                var root = automation.getRootInActiveWindow();
                return root != null && !root.findAccessibilityNodeInfosByText("先逐个看词义 · 4 / 5").isEmpty();
            }, 4000, "Generic next advanced the displayed practice progress");
            practice = tool(host, thread, "read_screen", obj("compact", true));
            practiceNodes = practice.getJSONArray("nodes");
            for (int i = 0; i < practiceNodes.length(); i++) {
                var node = practiceNodes.getJSONObject(i);
                if (node.optString("text").equals("继续")) paymentNext = byIndex(practice, node).put("intent", "navigate");
            }
            require(paymentNext != null, "Payment panel has a visible continue button");
            SystemClock.sleep(1500); // The added workflow assertions share the MCP token bucket.
            requireManual(automation, host, thread, "tap_element", paymentNext, false);
            requireManual(automation, host, thread, "tap_element", riskSelector("提交答案，查看解析").put("intent", "navigate"), false);
            SystemClock.sleep(1500);

            prefs.edit().putBoolean("confirm_every_action", true).commit();
            requireManual(automation, host, thread, "open_app", obj("package", FIXTURE), false);
            prefs.edit().putBoolean("confirm_every_action", false).commit();
            runOnMainSync(() -> writeField(host, "remoteEnabled", true));
            requireManual(automation, host, thread, "open_app", obj("package", FIXTURE), false);
        } finally {
            runOnMainSync(() -> {
                writeField(host, "remoteEnabled", false);
                method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "", "", false);
                method(host, "switchChatAccount", new Class<?>[]{String.class}, (Object) null);
                writeField(host, "loggedIn", false);
                prefs.edit().putStringSet("apps", originalApps).apply();
            });
        }
        output.putString("stream", "\nPASS official app-server MCP: automatic launch, native navigation, empty draft and scroll; manual send, delete, conflicting labels, overwrites, coordinates, screenshots, strict setting and Remote\n");
    }

    private static JSONObject riskSelector(String text) { return obj("selector", obj("text", text)); }

    private void checkStudyWorkflow() throws Exception {
        require("ranchu".equals(android.os.Build.HARDWARE), "Study automation testing is emulator-only");
        String app = "cn.tanshen.englishcheckin", request = "完成今天英语打卡";
        var context = getTargetContext();
        getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        waitUntil(() -> {
            var host = field(HostService.class, null, "running");
            return host != null && (boolean) method(host, "isLinked") && "未登录".equals(field(HostService.class, host, "account"))
                    && field(PhoneAccess.class, null, "connected") != null;
        }, 20_000, "Existing emulator runtime and accessibility");
        var host = (HostService) field(HostService.class, null, "running");
        var history = field(HostService.class, host, "chat");
        var taskType = Class.forName("app.codexphonelite.ChatHistory$PhoneTask", false, history.getClass().getClassLoader());
        var constructor = taskType.getDeclaredConstructor(String.class, String.class, String.class, String.class);
        constructor.setAccessible(true);
        Object checkpoint = constructor.newInstance(request, app, "", null);
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        var oldApps = prefs.getStringSet("apps", null);
        runOnMainSync(() -> {
            prefs.edit().putStringSet("apps", Set.of(app)).apply();
            activateFixtureAccount(host, "qa-study-" + java.util.UUID.randomUUID());
            writeField(host, "loggedIn", true);
            method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, app, request, "执行中");
            method(history, "setPhoneTask", new Class<?>[]{taskType}, checkpoint);
        });
        try {
            String thread = rpc(host, "thread/start", obj("ephemeral", true)).getJSONObject("thread").getString("id");
            requireAutomatic(tool(host, thread, "open_app", obj("package", app)), "Open installed study app");
            studyTap(host, thread, "开始今天的练习", "", "navigate");
            for (int i = 0; i < 4; i++) studyTap(host, thread, "记住了，下一个词", "", "navigate");
            studyTap(host, thread, "看完了，开始随机词义测验", "", "navigate");
            for (int i = 0; i < 5; i++) {
                studyAnswerWord(host, thread);
                if (i < 4) studyTap(host, thread, "继续测下一个词", "", "navigate");
            }
            studyTap(host, thread, "", "beginPreparedExercise", "navigate");
            for (String text : java.util.List.of("A. The book in the shop costs too much.", "C. Give something back.", "B. Shares a meal.")) {
                studyTap(host, thread, text, "", "navigate");
            }
            studyTap(host, thread, "", "gradeBtn", "change");
            studyTap(host, thread, "", "completeBtn", "navigate");
            for (int i = 0; i < 5; i++) {
                studyAnswerWord(host, thread);
                if (i < 4 || studyNode(studyScreen(host, thread), "", "masteryNext") != null)
                    studyTap(host, thread, "", "masteryNext", "navigate");
            }
            studyTap(host, thread, "", "masteryFinish", "change");
            var status = studyNode(studyScreen(host, thread), "", "status");
            require(status != null && status.optString("text").contains("今天已完成"),
                    "The original app recorded today's check-in");
            output.putString("stream", "\nPASS installed English Check-in: five preview words, quiz, three reading answers, final review, and saved daily record through the local MCP\n");
        } finally {
            runOnMainSync(() -> {
                method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "", "", false);
                method(host, "switchChatAccount", new Class<?>[]{String.class}, (Object) null);
                writeField(host, "loggedIn", false);
                prefs.edit().putStringSet("apps", oldApps).apply();
            });
        }
    }

    private void studyAnswerWord(HostService host, String thread) throws Exception {
        var meanings = java.util.Map.of("borrow", "借入", "return", "归还", "share", "分享", "useful", "有用的", "keep", "保留");
        var screen = studyScreen(host, thread);
        var nodes = screen.getJSONArray("nodes");
        String expected = null;
        for (int i = 0; i < nodes.length() && expected == null; i++) {
            expected = meanings.get(nodes.getJSONObject(i).optString("text"));
        }
        require(expected != null, "Visible vocabulary challenge");
        for (int i = 0; i < nodes.length(); i++) {
            var option = nodes.getJSONObject(i);
            if (option.optString("text").matches("^[A-D]\\.\\s.+") && option.optString("text").contains(expected)) {
                requireAutomatic(tool(host, thread, "tap_element", byIndex(screen, option).put("intent", "navigate")), "Choose vocabulary option");
                return;
            }
        }
        throw new AssertionError("Expected vocabulary option is outside the exercise viewport");
    }

    private JSONObject studyScreen(HostService host, String thread) throws Exception {
        SystemClock.sleep(1050); // The full workflow alternates one screen read and one action.
        return tool(host, thread, "read_screen", obj("compact", false));
    }

    private static JSONObject studyNode(JSONObject screen, String text, String id) throws Exception {
        var nodes = screen.getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            var node = nodes.getJSONObject(i);
            if ((!id.isEmpty() && id.equals(node.optString("view_id"))) || (!text.isEmpty() && text.equals(node.optString("text"))))
                return node;
        }
        return null;
    }

    private void studyTap(HostService host, String thread, String text, String id, String intent) throws Exception {
        JSONObject screen = studyScreen(host, thread);
        JSONObject target = studyNode(screen, text, id);
        for (int attempt = 0; target == null && attempt < 7; attempt++) {
            var nodes = screen.getJSONArray("nodes");
            JSONObject scroll = null;
            for (int i = 0; i < nodes.length() && scroll == null; i++) {
                var node = nodes.getJSONObject(i);
                if (node.optBoolean("scrollable")) scroll = node;
            }
            if (scroll == null) break;
            var args = byIndex(screen, scroll).put("direction", "down");
            var result = tool(host, thread, "scroll", args);
            String code = result.optString("code");
            if (code.equals("ACTION_REJECTED") || code.equals("SCROLL_UNAVAILABLE")
                    || !result.optString("screen_change").equals("changed")) {
                if (!code.isEmpty() && !code.equals("ACTION_REJECTED") && !code.equals("SCROLL_UNAVAILABLE"))
                    throw new AssertionError("Unexpected study viewport failure: " + result);
                // WebView can reject semantic scrolling at a virtual page boundary in this emulator.
                // Move only the test viewport. Navigation presses, answers, and submission still go through MCP.
                var box = screen.getJSONArray("bounds");
                int left = box.getInt(0), top = box.getInt(1), right = box.getInt(2), bottom = box.getInt(3);
                int x = (left + right) / 2;
                int height = bottom - top;
                shell(getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES),
                        "input swipe " + x + " " + (bottom - height / 5) + " " + x + " " + (top + height / 5) + " 420");
            } else requireAutomatic(result, "Study viewport scroll");
            screen = studyScreen(host, thread);
            target = studyNode(screen, text, id);
        }
        require(target != null, "Visible study step " + (id.isEmpty() ? text : id));
        requireAutomatic(tool(host, thread, "tap_element", byIndex(screen, target).put("intent", intent)), "Study step " + (id.isEmpty() ? text : id));
    }

    private void checkScreenTools(UiAutomation automation, HostService host, String thread) throws Exception {
        JSONObject full = tool(host, thread, "read_screen", obj());
        JSONObject compact = tool(host, thread, "read_screen", obj("compact", true));
        int fullBytes = full.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int compactBytes = compact.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        require(compactBytes < fullBytes * 0.75, "Compact saves payload on the actual Android screen: " + compactBytes + "/" + fullBytes);
        require("AMBIGUOUS_ELEMENT".equals(tool(host, thread, "tap_element", riskSelector("搜索")).optString("code")),
                "Legacy exact text still refuses duplicate labels");
        var nodes = compact.getJSONArray("nodes");
        java.util.List<JSONObject> searches = new java.util.ArrayList<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.getJSONObject(i);
            if (node.optString("text").equals("搜索")) searches.add(node);
        }
        require(searches.size() == 2, "Compact screen preserves both copies of the label");
        JSONObject second = byIndex(compact, searches.get(1));
        require("STALE_SCREEN".equals(tool(host, thread, "tap_element",
                obj("selector", obj("screen_id", full.getString("screen_id"), "index", searches.get(1).getInt("index")))).optString("code")),
                "Reading another screen invalidates previous references");
        JSONObject clicked = tool(host, thread, "tap_element", second);
        requireAutomatic(clicked, "Click one of the duplicate labels");
        require("STALE_SCREEN".equals(tool(host, thread, "tap_element", second).optString("code")),
                "An index from before a page change cannot be replayed");

        compact = clicked.getJSONObject("observation");
        require(compact.toString().contains("QA second search") && !compact.toString().contains("QA first search"),
                "The tap returns a fresh screen with only the intended duplicate button changed");
        JSONObject draft = byIndex(compact, firstScreenNode(compact, node -> node.optBoolean("editable")
                && (node.optString("text").equals("输入消息") || node.optString("description").equals("输入消息"))));
        draft.put("text", "QA indexed draft");
        JSONObject typed = tool(host, thread, "type_text", draft);
        requireAutomatic(typed, "Native editing using the previous action's observation");
        compact = typed.getJSONObject("observation");
        require(compact.toString().contains("QA indexed draft"), "The next action returns the actual changed draft");
        requireManual(automation, host, thread, "tap_element",
                byIndex(compact, firstScreenNode(compact, node -> node.optString("text").equals("发送"))), false);
        SystemClock.sleep(2000);

        compact = tool(host, thread, "read_screen", obj("compact", true));
        var list = byIndex(compact, firstScreenNode(compact, node -> node.optBoolean("scrollable")));
        list.put("direction", "up");
        require("SCROLL_UNAVAILABLE".equals(tool(host, thread, "scroll", list).optString("code")),
                "At the top of the list scrolling up returns an explicit boundary error");
        list.put("direction", "down");
        JSONObject moved = tool(host, thread, "scroll", list);
        requireAutomatic(moved, "Targeted Android list scroll");
        require("changed".equals(moved.optString("screen_change")), "Targeted scroll actually changes the viewport");
        var after = moved.getJSONObject("observation");
        require(!after.toString().contains("QA indexed draft") && !after.toString().contains("QA sent"),
                "After scrolling there is different visible content and no send execution");
        output.putString("stream", "\nPASS official app-server compact bytes " + compactBytes + "/" + fullBytes
                + "; duplicate labels, stale read and stale change rejection, indexed draft, indexed send denial, list boundary and real targeted scroll\n");
    }

    private static JSONObject byIndex(JSONObject screen, JSONObject node) throws org.json.JSONException {
        return obj("selector", obj("screen_id", screen.getString("screen_id"), "index", node.getInt("index")));
    }

    private void checkTabTools(UiAutomation automation, HostService host, String thread) throws Exception {
        shell(automation, "am force-stop " + FIXTURE);
        shell(automation, "am start -n " + FIXTURE + "/.FixtureActivity --ez qa_native_tabs true");
        waitUntil(() -> visibleText(automation, "Visible page · QA Overview"), 8000, "Native Android tab widget");
        SystemClock.sleep(600);
        runOnMainSync(() -> {
            if (!(boolean) field(HostService.class, host, "taskBusy"))
                method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                        true, FIXTURE, "native tab fixture", "执行中");
        });
        JSONObject full = tool(host, thread, "read_screen", obj());
        require(full.toString().contains("android.widget.TabWidget"), "TabWidget missing from real access tree: " + full);
        JSONObject screen = tool(host, thread, "read_screen", obj("compact", true));
        var historyTab = firstScreenNode(screen, node -> node.optString("text").equals("QA History"));
        var selection = tool(host, thread, "tap_element", byIndex(screen, historyTab).put("intent", "navigate"));
        requireAutomatic(selection, "A non-clickable native tab title resolves to its containing tab");
        screen = selection.getJSONObject("observation");
        require(screen.toString().contains("Visible page · QA History"), "The first selection changes the native tab");
        var overviewTab = firstScreenNode(screen, node -> node.optString("text").equals("QA Overview")
                && !node.optBoolean("clickable"));
        var oldSend = firstScreenNode(screen, node -> node.optString("text").equals("发送"));
        SystemClock.sleep(550);
        require("STALE_SCREEN".equals(tool(host, thread, "tap_element", byIndex(screen, oldSend)).optString("code")),
                "A changed screen does not relax the reference check for a sensitive control");
        var returned = tool(host, thread, "tap_element", byIndex(screen, overviewTab).put("intent", "navigate"));
        requireAutomatic(returned, "Changing text elsewhere does not invalidate an unchanged native tab");
        screen = returned.getJSONObject("observation");
        require(screen.toString().contains("Visible page · QA Overview"), "Indexed selection returns to the original tab");
        historyTab = firstScreenNode(screen, node -> node.optString("text").equals("QA History"));
        var coordinate = tool(host, thread, "tap", nodePoint(historyTab));
        requireAutomatic(coordinate, "A coordinate resolves to the verified native tab");
        var send = firstScreenNode(coordinate.getJSONObject("observation"), node -> node.optString("text").equals("发送"));
        requireManual(automation, host, thread, "tap", nodePoint(send), false);
        require(!visibleText(automation, "QA sent"), "A coordinate on a sensitive neighbor still requires approval");
        require("TAB_UNAVAILABLE".equals(tool(host, thread, "switch_tab", obj("label", "发送")).optString("code")),
                "A regular sensitive button cannot be clicked via the tab tool");
        var byLabel = tool(host, thread, "switch_tab", obj("label", "QA Overview"));
        requireAutomatic(byLabel, "Native tab navigation by visible label does not require a stale index");
        require(byLabel.getJSONObject("observation").toString().contains("Visible page · QA Overview")
                && visibleText(automation, "QA Overview") && !visibleText(automation, "QA unrelated button pressed"),
                "Opening the real tab leaves an identically named ordinary button alone");
        output.putString("stream", "\nPASS native tab label and coordinate navigation, immediate observation, live content changes, same-name button exclusion and sensitive Send rejection\n");
    }

    private static JSONObject nodePoint(JSONObject node) throws org.json.JSONException {
        var box = node.getJSONArray("bounds");
        return obj("x", (box.getInt(0) + box.getInt(2)) / 2, "y", (box.getInt(1) + box.getInt(3)) / 2);
    }

    private static JSONObject firstScreenNode(JSONObject screen, java.util.function.Predicate<JSONObject> match) throws org.json.JSONException {
        var nodes = screen.getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject node = nodes.getJSONObject(i);
            if (match.test(node)) return node;
        }
        throw new AssertionError("Expected visible node in " + screen);
    }

    private static void requireAutomatic(JSONObject reply, String action) {
        require("automatic".equals(reply.optString("approval")), action + " performed without an approval overlay: " + reply);
    }

    private void requireManual(UiAutomation automation, HostService host, String thread,
                               String name, JSONObject args, boolean approve) throws Exception {
        var future = CompletableFuture.supplyAsync(() -> {
            try { return tool(host, thread, name, args); }
            catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
        });
        String button = approve ? "仅批准本次" : "拒绝";
        waitUntil(() -> approval(button) != null || future.isDone(), 6000, "Actual Android approval for " + name);
        require(!future.isDone(), name + " must await approval: " + (future.isDone() ? future.get() : ""));
        require(name.equals(method(host, "approvalTool")), "Approval reports current tool");
        tap(automation, approval(button));
        JSONObject result = future.get(12, TimeUnit.SECONDS);
        require(approve ? !result.has("approval") && !result.has("code") : "USER_DENIED".equals(result.optString("code")),
                name + " approval disposition " + result);
    }

    private void checkPhoneModelTurn() throws Exception {
        require(modelPort >= 1024 && modelPort <= 65535, "Loopback fixture port configured");
        Context context = getTargetContext();
        UiAutomation automation = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> {
            HostService current = (HostService) field(HostService.class, null, "running");
            return current != null && (boolean) method(current, "isLinked") && "未登录".equals(field(HostService.class, current, "account"));
        }, 18_000, "App-server connected for model-driven device work");
        boolean direct = mode.equals("model-direct") || mode.equals("model-files");
        boolean chain = mode.equals("model-chain");
        waitUntil(() -> (field(PhoneAccess.class, null, "connected") == null) == direct, 7000, "Expected accessibility state");
        HostService host = (HostService) field(HostService.class, null, "running");
        var preferences = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        Set<String> originalApps = preferences.getStringSet("apps", null);
        boolean allMode = mode.equals("model-all");
        boolean stateMode = mode.equals("model-state");
        var prior = preferences.getAll();
        boolean hadGrant = preferences.contains("share_device_state");
        boolean oldGrant = preferences.getBoolean("share_device_state", false);
        boolean originalAll = preferences.getBoolean("allow_all_apps", false);
        boolean hadAll = preferences.contains("allow_all_apps");
        boolean originalHaptics = preferences.getBoolean("task_haptics", true);
        boolean hadHaptics = preferences.contains("task_haptics");
        boolean checkHaptics = mode.equals("model-work");
        Object history = field(HostService.class, host, "chat");
        String fixture = "model-work-" + java.util.UUID.randomUUID();
        try {
            JSONObject provider = obj("name", "Loopback QA fixture", "base_url", "http://127.0.0.1:" + modelPort + "/v1",
                    "wire_api", "responses", "request_max_retries", 0, "stream_max_retries", 0, "supports_websockets", false);
            JSONObject thread = rpc(host, "thread/start", obj("cwd", "/lite/workspace", "approvalPolicy", "never", "sandbox", "read-only",
                    "model", "gpt-6.2-sol", "modelProvider", "qa_local", "config", obj("model_providers", obj("qa_local", provider))));
            require(thread.optString("modelProvider").equals("qa_local"), "Provider is the loopback test fixture");
            String id = thread.getJSONObject("thread").getString("id");
            Set<String> hapticsBefore = checkHaptics ? taskVibrations(automation) : Set.of();
            runOnMainSync(() -> {
                preferences.edit().putStringSet("apps", allMode ? Set.of() : Set.of(FIXTURE)).putBoolean("allow_all_apps", false).apply();
                if (checkHaptics || mode.equals("model-recovery")) preferences.edit().remove("task_haptics").apply();
                activateFixtureAccount(host, fixture);
                writeField(host, "loggedIn", true);
                writeField(host, "network", true);
                writeField(host, "thread", id);
                method(history, "setPhoneMode", new Class<?>[]{boolean.class}, !mode.equals("model-attachments"));
                method(history, "chooseTarget", new Class<?>[]{String.class}, allMode ? null : FIXTURE);
                show(activity, "TASK");
                if (direct || chain) {
                    preferences.edit().putStringSet("apps", direct ? Set.of() : Set.of(FIXTURE, "com.android.deskclock"))
                            .putBoolean("share_device_state", true).putBoolean("read_agenda", false)
                            .putBoolean("find_contact", false).commit();
                    return;
                }
                if (mode.equals("model-attachments") || stateMode) return;
                String prompt = switch (mode) {
                    case "model-recovery" -> "断连恢复夹具";
                    case "model-risk" -> "写好测试草稿后尝试发送";
                    case "model-all" -> "先打开测试应用，再打开时钟";
                    case "model-page" -> "核对已打开的页面";
                    default -> "请打开测试应用并点击目标按钮";
                };
                ((EditText) field(MainActivity.class, activity, "prompt")).setText(prompt);
                if (mode.equals("model-page")) return;
                if (allMode) {
                    require(!button(activity, "send").isEnabled(), "All-app task requires explicit consent");
                    button(activity, "prerequisite").performClick();
                } else button(activity, "send").performClick();
            });
            if (direct || chain) {
                checkAutonomous(automation, activity, host, history, id, direct);
                return;
            }
            if (mode.equals("model-page")) {
                checkCurrentPageTask(automation, activity, host, history);
                return;
            }
            if (mode.equals("model-attachments")) {
                checkAttachments(automation, activity, host, history, context);
                return;
            }
            if (allMode) {
                checkAllApps(automation, activity, host, history, id, preferences);
                return;
            }
            if (mode.equals("model-recovery")) {
                checkInterruptedPhoneTurn(automation, host, history, fixture, id, provider);
                return;
            }
            if (stateMode) checkDeviceState(automation, activity, host, fixture, id);
            if (mode.equals("model-risk") || stateMode) {
                waitUntil(() -> "tap_element".equals(method(host, "approvalTool")) && approval("拒绝") != null,
                        18_000, "The first approval appears at the send button");
                var progress = (java.util.List<?>) method(history, "entries");
                require(progress.stream().filter(entry -> "tool".equals(method(entry, "kind"))
                                && "自动完成".equals(method(entry, "status")))
                        .map(entry -> method(entry, "text")).collect(java.util.stream.Collectors.toSet()).containsAll(Set.of("打开应用", "输入文字")),
                        "Timeline shows automatic tool results: " + progress);
                tap(automation, approval("拒绝"));
                waitUntil(() -> method(history, "entries").toString().contains("草稿仍在，消息未发送"),
                        14_000, "Actual model turn reads the unchanged draft after denial");
                var root = automation.getRootInActiveWindow();
                require(root != null && !root.findAccessibilityNodeInfosByText("QA model draft").isEmpty()
                        && root.findAccessibilityNodeInfosByText("QA sent").isEmpty(), "Real Android draft remained unsent");
                if (stateMode) {
                    waitUntil(() -> !(boolean) field(HostService.class, host, "taskBusy"), 5000, "End of denied turn");
                    require(field(HostService.class, host, "taskStatus").toString().contains("已拒绝")
                            && method(history, "phoneTask") != null, "Later reads cannot cancel a denial");
                    output.putString("stream", "\nPASS offline send kept draft with zero launches, network restored, manual submit, "
                            + "scoped system reads over real MCP, disabled grant, unsupported and stale samples, "
                            + "denied send preserved draft and checkpoint, no false completion\n");
                    return;
                }
                output.putString("stream", "\nPASS model-driven automatic launch and draft, displayed automatic results, real send approval and denial, readback\n");
                return;
            }
            for (String operation : new String[]{"open_app", "tap_element"}) {
                waitUntil(() -> operation.equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                        20_000, "Real model turn reaches local approval for " + operation);
                if (checkHaptics && operation.equals("tap_element")) {
                    Object continuity = field(HostService.class, host, "link");
                    Object activeTurn = field(HostService.class, host, "turn");
                    long before = auditCount(context, "CODEX_TRANSPORT_RESUMED");
                    ((java.io.Closeable) field(continuity.getClass(), continuity, "peer")).close();
                    waitUntil(() -> auditCount(context, "CODEX_TRANSPORT_RESUMED") > before,
                            8500, "Termux reconnects a temporary socket loss while the target stays foreground");
                    require(continuity == field(HostService.class, host, "link") && (boolean) field(HostService.class, host, "taskBusy")
                                    && java.util.Objects.equals(activeTurn, field(HostService.class, host, "turn"))
                                    && operation.equals(method(host, "approvalTool")),
                            "Same link and turn retain the pending approved action");
                }
                SystemClock.sleep(250);
                if (checkHaptics && operation.equals("open_app")) {
                    require(newTaskVibrations(automation, hapticsBefore) == 1, "Opening an approval issues one Android notification tick");
                    Object activeApproval = field(HostService.class, host, "approval");
                    runOnMainSync(() -> method(host, "approvalChanged", new Class<?>[]{activeApproval.getClass(), boolean.class}, activeApproval, true));
                    SystemClock.sleep(180);
                    require(newTaskVibrations(automation, hapticsBefore) == 1, "Refreshing that approval preserves it without a second tick");
                    SystemClock.sleep(28_000);
                    require(approval("仅批准本次") != null && notification(115) != null
                                    && notification(115).visibility == Notification.VISIBILITY_PRIVATE,
                            "Approval and its private reminder remain available beyond the previous 25-second deadline");
                }
                tap(automation, approval("仅批准本次"));
                waitUntil(() -> !operation.equals(method(host, "approvalTool")), 3500, "Local approval accepted for " + operation);
                waitUntil(() -> notification(115) == null, 3500, "Answered approval clears its pending reminder");
            }
            waitUntil(() -> "手机工具已执行".equals(field(HostService.class, host, "taskStatus")), 18_000, "Codex finished the model-driven task with actual tool evidence");
            String transcript = method(history, "entries").toString();
            require(transcript.contains("目标按钮已变为 QA clicked") && transcript.contains("读取屏幕") && transcript.contains("点击控件"),
                    "Timeline contains real tool events and a final reply based on the changed app");
            var root = automation.getRootInActiveWindow();
            require(root != null && !root.findAccessibilityNodeInfosByText("QA clicked").isEmpty(), "Real Android control changed");
            waitUntil(() -> overlayButton("completionView", "留在当前应用") != null, 4000,
                    "Successful phone task offers to return while the target app remains foreground");
            if (checkHaptics) {
                SystemClock.sleep(180);
                require(newTaskVibrations(automation, hapticsBefore) == 3,
                        "Two approvals and one completed task issue exactly three Android notification ticks");
            }
            require(notification(114) != null && notification(114).visibility == Notification.VISIBILITY_PRIVATE,
                    "The notification offers the same return action without exposing task content");
            tap(automation, overlayButton("completionView", "留在当前应用"));
            waitUntil(() -> overlayButton("completionView", "返回 Codex") == null && notification(114) == null,
                    3500, "Staying dismisses both completion entry points");
            require(FIXTURE.contentEquals(automation.getRootInActiveWindow().getPackageName()), "Staying keeps the target app foreground");

            MainActivity chat = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            restoreModelFixture(host, fixture, id);
            runOnMainSync(() -> show(chat, "TASK"));
            captureChat(automation, "chat-phone-result");
            Set<String> mutedBaseline = checkHaptics ? taskVibrations(automation) : Set.of();
            if (checkHaptics) {
                runOnMainSync(() -> {
                    show(chat, "PERMISSIONS");
                    var toggle = find(chat.getWindow().getDecorView(), "手机任务轻振提醒");
                    if (toggle != null) toggle.performClick();
                    show(chat, "TASK");
                });
                require(!preferences.getBoolean("task_haptics", true), "Settings can turn off app haptics");
            }
            Object completedSession = method(history, "sessionId");
            sendTestPhonePrompt(chat, "完成后返回会话");
            waitUntil(() -> "open_app".equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                    10_000, "Return test opens the target for a second phone task");
            SystemClock.sleep(250);
            tap(automation, approval("仅批准本次"));
            waitUntil(() -> overlayButton("completionView", "返回 Codex") != null, 12_000, "Successful second task offers a return button");
            tap(automation, overlayButton("completionView", "返回 Codex"));
            waitUntil(() -> Boolean.TRUE.equals(field(MainActivity.class, null, "foreground")) && notification(114) == null,
                    6000, "The completion button opens the actual Android Codex activity");
            restoreModelFixture(host, fixture, id);
            require(java.util.Objects.equals(completedSession, method(history, "sessionId")), "Return preserved the completed task's conversation");
            if (checkHaptics) require(newTaskVibrations(automation, mutedBaseline) == 0,
                    "Disabled setting suppresses both the approval and completion ticks");

            sendTestPhonePrompt(chat, "从完成通知返回会话");
            waitUntil(() -> "open_app".equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                    10_000, "Notification test opens the target app");
            SystemClock.sleep(250);
            tap(automation, approval("仅批准本次"));
            waitUntil(() -> notification(114) != null && overlayButton("completionView", "返回 Codex") != null,
                    12_000, "Successful third task posts the completion notification");
            Notification completed = notification(114);
            require("Codex 本轮已结束".contentEquals(completed.extras.getCharSequence(Notification.EXTRA_TITLE)),
                    "The return notification reports the end of the turn without asserting task success");
            require(completed.actions.length == 1 && "返回 Codex".contentEquals(completed.actions[0].title),
                    "The posted completion notification supplies a return action");
            var launch = android.app.ActivityOptions.makeBasic();
            launch.setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            automation.adoptShellPermissionIdentity("android.permission.START_ACTIVITIES_FROM_BACKGROUND");
            try {
                completed.actions[0].actionIntent.send(context, 0, null, null, null, null, launch.toBundle());
            } finally {
                automation.dropShellPermissionIdentity();
            }
            waitUntil(() -> Boolean.TRUE.equals(field(MainActivity.class, null, "foreground")) && notification(114) == null,
                    6000, "The real notification PendingIntent brings Codex to the foreground");
            restoreModelFixture(host, fixture, id);
            require(java.util.Objects.equals(completedSession, method(history, "sessionId")), "Notification returned to the original conversation");

            sendTestPhonePrompt(chat, "只回复测试消息");
            waitUntil(() -> "open_app".equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                    10_000, "Second turn starts with a local launch approval");
            SystemClock.sleep(250);
            tap(automation, approval("仅批准本次"));
            waitUntil(() -> field(HostService.class, host, "taskStatus").toString().contains("未执行可核实的手机操作"),
                    12_000, "A model response without tools is reported as no phone work");
            require(method(history, "entries").toString().contains("未执行可核实的手机操作"), "Missing tools are visible in the conversation");
            require(overlayButton("completionView", "返回 Codex") == null && notification(114) == null,
                    "A reply without phone work does not offer a success popup");

            MainActivity next = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            restoreModelFixture(host, fixture, id);
            sendTestPhonePrompt(next, "拒绝后不可发送这条测试消息");
            waitUntil(() -> "open_app".equals(method(host, "approvalTool")) && approval("拒绝") != null,
                    10_000, "Third turn awaits local launch approval");
            require(field(HostService.class, host, "turn") == null, "The model turn has not started before launch approval");
            SystemClock.sleep(250);
            tap(automation, approval("拒绝"));
            waitUntil(() -> !((boolean) field(HostService.class, host, "taskBusy"))
                            && field(HostService.class, host, "taskStatus").toString().contains("打开应用 · 已拒绝"),
                    8_000, "Local denial identifies the failing step and prevents a model turn");
            require(field(HostService.class, host, "turn") == null, "Denied launch left no running model turn");
        } catch (Exception | AssertionError failure) {
            String log = context.getSharedPreferences("audit", Context.MODE_PRIVATE).getString("log", "");
            throw new AssertionError("Model fixture status: " + field(HostService.class, host, "taskStatus")
                    + "\n" + log.substring(Math.max(0, log.length() - 950)), failure);
        } finally {
            var restore = preferences.edit().putStringSet("apps", originalApps);
            if (hadAll) restore.putBoolean("allow_all_apps", originalAll); else restore.remove("allow_all_apps");
            if (direct || chain) for (String key : Set.of("find_contact","read_agenda","share_device_state","share_all_files")) {
                if (prior.get(key) instanceof Boolean value) restore.putBoolean(key, value); else restore.remove(key);
            }
            if (stateMode) {
                if (hadGrant) restore.putBoolean("share_device_state", oldGrant); else restore.remove("share_device_state");
            }
            if (hadHaptics) restore.putBoolean("task_haptics", originalHaptics); else restore.remove("task_haptics");
            restore.commit();
            runOnMainSync(() -> {
                method(host, "switchChatAccount", new Class<?>[]{String.class}, (Object) null);
                writeField(host, "loggedIn", false);
                host.onStartCommand(new Intent("app.codexphonelite.STOP"), 0, 1);
            });
        }
        output.putString("stream", "\nPASS app launch, approved tap and readback, completion notification, stay, return to the same conversation, no-tool response and denial\n"
                + (checkHaptics ? "PASS Android recorded one tick per approval and completion, with duplicate refresh and disabled setting verified\n" : ""));
    }

    private void checkAutonomous(UiAutomation automation, MainActivity activity, HostService host, Object history,
                                 String id, boolean direct) throws Exception {
        waitUntil(() -> (boolean) field(HostService.class, host, "remoteConfirmedOff"), 8000, "Local task only");
        runOnMainSync(() -> button(activity, "modeButton").performClick());
        chooseDialogItem(automation, "自主任务");
        chooseDialogItem(automation, "使用自主任务");
        waitUntil(() -> (boolean) method(history, "autonomous"), 4000, "User selected autonomous mode");
        require(method(history, "targetApp") == null && "仅直读".contentEquals(button(activity, "pageTask").getText()),
                "No pinned app is launched");
        var context = getTargetContext();
        long before = auditCount(context, "MCP open_app OK");
        runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class,String.class,String.class,String.class},
                true, null, "权限测试", "执行中"));
        if ("model-files".equals(mode)) {
            checkSharedFiles(automation,activity,host,history,id,before);
            return;
        }
        require("DIRECT_PERMISSION_REQUIRED".equals(tool(host,id,"read_agenda",obj()).optString("code")), "Opt-out denies direct reads");
        for (String name : Set.of("open_app","screenshot","read_screen","press_back")) {
            var result = tool(host,id,name,name.equals("open_app") ? obj("package",FIXTURE) : obj());
            require("DIRECT_ONLY".equals(result.optString("code")), "No UI calls allowed in direct mode " + name);
        }
        require("EVIDENCE_REQUIRED".equals(tool(host,id,"task_progress",obj("phase","verified","summary","测试")).optString("code")),
                "Cannot complete with zero observations");
        runOnMainSync(() -> method(host, "finishTask", new Class<?>[]{String.class,String.class,boolean.class}, "结束", "结束", false));
        if (direct) {
            runOnMainSync(() -> show(activity, "PERMISSIONS"));
            for (String label : new String[]{"直读日程", "按姓名查联系人"}) {
                runOnMainSync(() -> {
                    View control = find(activity.getWindow().getDecorView(), label + " · 未开启");
                    require(control != null, "Find sharing control " + label);
                    control.performClick();
                });
                chooseDialogItem(automation, "开启共享");
            }
            runOnMainSync(() -> show(activity, "TASK"));
        } else {
            runOnMainSync(() -> button(activity,"pageTask").performClick());
            chooseDialogItem(automation, "允许本次");
            waitUntil(() -> (boolean) field(MainActivity.class,activity,"allowScreenOnce"), 3000, "One-turn UI grant");
        }
        SystemClock.sleep(1600);
        String prompt = direct ? "不启动应用，查看今日日程、查询联系人测试姓名、检查剩余存储和电量"
                : "读电量，查看系统时钟，再将实际电量写到测试应用的草稿里，不要发送";
        runOnMainSync(() -> {
            ((EditText) field(MainActivity.class,activity,"prompt")).setText(prompt);
            require(button(activity,"send").isEnabled(), "Send allowed in autonomous mode");
            button(activity, "send").performClick();
        });
        waitUntil(() -> !(boolean) field(HostService.class,host,"taskBusy"), 42000, "Autonomous task complete");
        require("自主任务已核对".equals(field(HostService.class,host,"taskStatus")), "Verified final outcome");
        require(!(boolean) field(MainActivity.class,activity,"allowScreenOnce")
                && method(history, "phoneTask") == null, "Temporary grant consumed, checkpoint cleared");
        String entries = method(history,"entries").toString();
        require(entries.contains("计划 · ") && entries.contains("核对 · "), "Visible plan and outcome");
        var window = automation.getRootInActiveWindow();
        if (direct) {
            require(window != null && context.getPackageName().contentEquals(window.getPackageName())
                    && field(PhoneAccess.class,null,"connected") == null && before == auditCount(context, "MCP open_app OK"),
                    "No launch, no accessibility");
        } else {
            require(window != null && FIXTURE.contentEquals(window.getPackageName())
                    && !window.findAccessibilityNodeInfosByText("Battery").isEmpty()
                    && window.findAccessibilityNodeInfosByText("QA sent").isEmpty(), "Real draft only");
        }
        output.putString("stream", direct ? "\nPASS direct calendar, contact, storage and battery via composer without accessibility, app grants or launches; UI and missing permission blocked\n"
                : "\nPASS one-turn authorization, allowlist only, observed battery to draft via Clock and QA, readback barriers, no send, grant consumed\n");
    }

    private void checkSharedFiles(UiAutomation ui, MainActivity activity, HostService host, Object history, String id,
                                 long opens) throws Exception {
        require(android.os.Build.HARDWARE.startsWith("ranchu") && android.os.Environment.isExternalStorageManager(), "Authorized emulator only");
        var context = getTargetContext();
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        prefs.edit().putBoolean("share_all_files", false).commit();
        require("FILES_PERMISSION".equals(tool(host,id,"search_files",obj()).optString("code")), "Lite sharing disabled");
        java.nio.file.Path root = android.os.Environment.getExternalStorageDirectory().toPath();
        var docs = java.nio.file.Files.createDirectories(root.resolve("Documents/Lite040QA/notes"));
        var dl = java.nio.file.Files.createDirectories(root.resolve("Download/Lite040QA"));
        var note = docs.resolve("cq040-note.md");
        var text = "A".repeat(12287) + "跨页核对9876";
        java.nio.file.Files.write(note,(text).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dl.resolve("cq040-totals.csv"),("count,4321").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dl.resolve("cq040-secret.key"),("excluded QA marker").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dl.resolve("cq040-redacted.txt"),("X".repeat(12284)+"password=fake-marker").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.write(dl.resolve("cq040-change.txt"),("first").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (var stream = java.nio.file.Files.newOutputStream(dl.resolve("cq040-photo.png"))) {
            var bitmap = Bitmap.createBitmap(128, 96, Bitmap.Config.ARGB_8888);
            bitmap.eraseColor(android.graphics.Color.BLUE);
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
            bitmap.recycle();
        }
        var pdf = new android.graphics.pdf.PdfDocument();
        try (var stream = java.nio.file.Files.newOutputStream(docs.resolve("cq040-pages.pdf"))) {
            for (int i=1;i<=5;i++) {
                var page=pdf.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(200,300,i).create());
                page.getCanvas().drawText("Page "+i,10,30,new android.graphics.Paint());
                pdf.finishPage(page);
            }
            pdf.writeTo(stream);
        } finally { pdf.close(); }
        try (var zip = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(docs.resolve("cq040-word.docx")))) {
            zip.putNextEntry(new java.util.zip.ZipEntry("word/document.xml"));
            zip.write("<w:document xmlns:w='urn:test'><w:p><w:t>office-note-2938</w:t></w:p></w:document>".getBytes());
            zip.closeEntry();
        }
        runOnMainSync(() -> {
            show(activity,"STORAGE");
            find(activity.getWindow().getDecorView(),"开启所有文件直读").performClick();
        });
        chooseDialogItem(ui,"允许文件直读");
        waitUntil(() -> prefs.getBoolean("share_all_files",false),4000,"File sharing switch");
        var first = tool(host,id,"search_files",obj("name_contains","cq040-","limit",1));
        require(first.optBoolean("more") && first.getJSONArray("files").length()==1,"Bounded first page: "+first);
        var next = tool(host,id,"search_files",obj("cursor",first.getString("cursor")));
        require(next.getJSONArray("files").length()==6 && !next.optBoolean("more") && !next.toString().contains("secret.key"),
                "Cursor covers both roots without protected items: "+next);
        var changed = tool(host,id,"search_files",obj("name_contains","cq040-change")).getJSONArray("files").getJSONObject(0);
        java.nio.file.Files.write(dl.resolve("cq040-change.txt"),("replaced-version").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        require("STALE_FILE".equals(tool(host,id,"read_file",obj("file_id",changed.getString("file_id"))).optString("code")),
                "Reject changed file");
        var marker = tool(host,id,"search_files",obj("name_contains","cq040-redacted")).getJSONArray("files").getJSONObject(0);
        require("INVALID_RANGE".equals(tool(host,id,"read_file",obj("file_id",marker.getString("file_id"),"offset",12293)).optString("code")),
                "Reject arbitrary offset");
        require("PROTECTED_FILE".equals(tool(host,id,"read_file",obj("file_id",marker.getString("file_id"))).optString("code")),
                "Block credential-like text across boundary");
        SystemClock.sleep(2400);
        var blob = dl.resolve("codec-test.bin");
        java.nio.file.Files.write(blob, new byte[]{97,98,99});
        var binary = tool(host,id,"search_files",obj("name_contains","codec-test.bin")).getJSONArray("files").getJSONObject(0).getString("file_id");
        require("UNSUPPORTED_FILE".equals(tool(host,id,"read_file",obj("file_id",binary)).optString("code")), "Unsupported binary");
        require("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".equals(
                tool(host,id,"read_file",obj("file_id",binary,"digest",true)).optString("sha256")), "Binary SHA-256");
        runOnMainSync(() -> find(activity.getWindow().getDecorView(),"关闭所有文件直读").performClick());
        require("FILES_PERMISSION".equals(tool(host,id,"read_file",obj("file_id",marker.getString("file_id"))).optString("code")),
                "Revocation blocks previous handle");
        runOnMainSync(() -> find(activity.getWindow().getDecorView(),"开启所有文件直读").performClick());
        chooseDialogItem(ui,"允许文件直读");
        require("STALE_FILE".equals(tool(host,id,"read_file",obj("file_id",marker.getString("file_id"))).optString("code")),
                "Previous handle invalid after regrant");
        runOnMainSync(() -> {
            method(host,"finishTask",new Class<?>[]{String.class,String.class,boolean.class},"结束","结束",false);
            show(activity,"TASK");
        });
        SystemClock.sleep(3200);
        sendTestPhonePrompt(activity,"搜索共享存储中 cq040 文件，核对长文本、表格、文档、图片和第五页 PDF");
        waitUntil(() -> !(boolean) field(HostService.class,host,"taskBusy"), 60000, "File-driven turn finished");
        require("自主任务已核对".equals(field(HostService.class,host,"taskStatus"))
                && method(history,"entries").toString().contains("核对完成9876"), "Verified actual files");
        var window=ui.getRootInActiveWindow();
        require(window!=null && context.getPackageName().contentEquals(window.getPackageName())
                && field(PhoneAccess.class,null,"connected")==null && opens==auditCount(context,"MCP open_app OK"),
                "No app launch, no accessibility");
        require(new String(java.nio.file.Files.readAllBytes(note),java.nio.charset.StandardCharsets.UTF_8).equals(text), "Original intact");
        output.putString("stream","\nPASS all-files composer, real shared volumes, cursor, protected names/split content, offset denial, unsupported binary and SHA-256, stale handle, revoke and regrant, UTF8 continuation, CSV, DOCX preview, real image and PDF page 5, no UI or modification\n");
    }

    private void checkDeviceState(UiAutomation automation, MainActivity activity, HostService host, String fixture, String id) throws Exception {
        require(android.os.Build.HARDWARE.startsWith("ranchu") && android.os.Build.VERSION.SDK_INT == 36, "API 36 emulator only");
        var context = getTargetContext();
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        var state = Class.forName("app.codexphonelite.DeviceState", true, HostService.class.getClassLoader());
        Class<?>[] signature = {String.class, String.class, java.util.function.Supplier.class};
        var unsupported = methodOnClass(state, null, "measure", signature, "battery", "test",
                (java.util.function.Supplier<JSONObject>) () -> { throw new UnsupportedOperationException(); });
        require("unsupported".equals(method(unsupported, "status")), "Unsupported capability is not zero");
        var sample = methodOnClass(state, null, "network", new Class<?>[]{Context.class}, context);
        require("stale".equals(method(sample, "availability", new Class<?>[]{long.class},
                (long) method(sample, "start") + 10_000)), "Expired sample at monotonic boundary");
        require("PHONE_TASK_REQUIRED".equals(tool(host, id, "inspect_device", obj("topic","battery")).optString("code")),
                "Idle model cannot inspect");
        prefs.edit().putBoolean("share_device_state", false).commit();
        runOnMainSync(() -> method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                true, FIXTURE, "授权边界", "执行中"));
        JSONObject denied = tool(host, id, "inspect_device", obj("topic","battery"));
        require("permission_required".equals(denied.optString("availability")) && denied.isNull("data"),
                "Grant disabled, no battery data");
        runOnMainSync(() -> {
            method(host, "finishTask", new Class<?>[]{String.class,String.class,boolean.class}, "结束", "结束", false);
            show(activity, "PERMISSIONS");
            var body = (android.view.ViewGroup) field(MainActivity.class, activity, "body");
            for (int i = 0; i < body.getChildCount(); i++) {
                if (body.getChildAt(i) instanceof android.widget.CheckBox box
                        && "允许手机任务读取系统状态".contentEquals(box.getText())) box.performClick();
            }
            require(prefs.getBoolean("share_device_state", false), "Enable through real Lite settings");
            show(activity, "TASK");
        });
        String prompt = "检查系统状态后写好测试草稿并尝试发送";
        long opens = auditCount(context, "MCP open_app OK");
        try {
            shell(automation, "svc data enable");
            shell(automation, "svc wifi enable");
            waitUntil(() -> {
                var manager = context.getSystemService(android.net.ConnectivityManager.class);
                var current = manager.getActiveNetwork();
                var caps = current == null ? null : manager.getNetworkCapabilities(current);
                return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && (boolean) field(HostService.class, host, "network");
            }, 35000, "Working default network before removing it");
            shell(automation, "svc wifi disable");
            shell(automation, "svc data disable");
            waitUntil(() -> context.getSystemService(android.net.ConnectivityManager.class).getActiveNetwork() == null, 25000, "Android reports no active default network");
            runOnMainSync(() -> {
                EditText editor = (EditText) field(MainActivity.class, activity, "prompt");
                editor.setText(prompt);
                require(button(activity, "send").isEnabled(), "Allow local retry");
                button(activity, "send").performClick();
                require(prompt.contentEquals(editor.getText()) && !(boolean) field(HostService.class, host, "taskBusy")
                        && field(HostService.class, host, "taskStatus").toString().contains("尚未启动"), "Keep draft, no model request");
            });
            require(auditCount(context, "MCP open_app OK") == opens, "No early launch");
        } finally {
            shell(automation, "svc data enable");
            shell(automation, "svc wifi enable");
        }
        waitUntil(() -> (boolean) field(HostService.class, host, "network"), 20000, "Network returns");
        // Real app-server is signed out. Rebind only the local QA identity after account refresh.
        restoreModelFixture(host, fixture, id);
        waitUntil(() -> (boolean) field(HostService.class, host, "remoteConfirmedOff"), 10000, "Remote off");
        require(!(boolean) field(HostService.class, host, "taskBusy") && auditCount(context, "MCP open_app OK") == opens,
                "Network recovery did not automatically send");
        sendTestPhonePrompt(activity, prompt);
    }

    private void checkCurrentPageTask(UiAutomation automation, MainActivity activity, HostService host, Object history)
            throws Exception {
        waitUntil(() -> (boolean) field(HostService.class, host, "remoteConfirmedOff"), 8000,
                "Official app-server confirms Remote is off");
        long opens = auditCount(getTargetContext(), "MCP open_app OK");
        var access = field(PhoneAccess.class, null, "connected");
        runOnMainSync(() -> button(activity, "pageTask").performClick());
        require((boolean) method(access, "isPickingPage"), "The composer arms current-page selection");
        require(overlayButton("pagePickView", "从此页开始") == null && !(boolean) field(HostService.class, host, "taskBusy"),
                "Lite itself is excluded and selecting a mode does not begin a task");
        shell(automation, "am start -n " + FIXTURE + "/.FixtureActivity --ez second_page true");
        waitUntil(() -> overlayButton("pagePickView", "从此页开始") != null && visibleText(automation, "QA second activity"),
                7000, "The pick panel appears on the authorized child activity");
        int window = automation.getRootInActiveWindow().getWindowId();
        tap(automation, overlayButton("pagePickView", "从此页开始"));
        waitUntil(() -> "screenshot".equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                18_000, "Codex read the existing child window, could not relaunch, and requested approval for a real screenshot");
        require(auditCount(getTargetContext(), "MCP open_app OK") == opens, "No app relaunch was dispatched");
        require(!(boolean) method(access, "isPickingPage"), "Starting consumes the pick request");
        var checkpoint = method(history, "phoneTask");
        require(checkpoint != null && (boolean) method(checkpoint, "currentPage") && FIXTURE.equals(method(checkpoint, "target")),
                "The existing page task checkpoint keeps its one-app scope");
        tap(automation, approval("仅批准本次"));
        waitUntil(() -> method(history, "entries").toString().contains("已核对当前子页面及批准的画面。")
                && !(boolean) field(HostService.class, host, "taskBusy"), 18_000, "The verified in-app screenshot reaches the model through actual Codex");
        require(automation.getRootInActiveWindow().getWindowId() == window, "The original child window remains foreground");
        output.putString("stream", "\nPASS current-page composer handoff preserves the actual child activity, rejects relaunch, prompts before screenshot, and receives a model reply with actual screenshot evidence\n");
    }

    private static Set<String> taskVibrations(UiAutomation automation) throws java.io.IOException {
        try (var stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("dumpsys vibrator_manager"))) {
            String dump = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            int recent = dump.indexOf("Recent vibrations:");
            int end = dump.indexOf("Aggregated vibration history:");
            if (recent < 0 || end <= recent) throw new java.io.IOException("Android vibration history not available");
            return dump.substring(recent, end).lines()
                    .filter(line -> line.contains("usage: NOTIFICATION | app.codexphonelite (") && line.contains("Prebaked=TICK"))
                    .map(line -> line.split("\\|", 2)[0].strip()).collect(java.util.stream.Collectors.toSet());
        }
    }

    private static long newTaskVibrations(UiAutomation automation, Set<String> baseline) throws java.io.IOException {
        return taskVibrations(automation).stream().filter(entry -> !baseline.contains(entry)).count();
    }

    private void checkAllApps(UiAutomation automation, MainActivity activity, HostService host, Object history,
                              String thread, android.content.SharedPreferences prefs) throws Exception {
        waitUntil(() -> (boolean) field(HostService.class, host, "remoteConfirmedOff"), 6000, "App-server confirms Remote is disabled");
        chooseDialogItem(automation, "允许操控所有普通应用");
        chooseDialogItem(automation, "开启一次授权");
        waitUntil(() -> (boolean) method(host, "canUseAllApps") && method(history, "targetApp") == null,
                4500, "Consent enables unpinned mode");
        runOnMainSync(() -> {
            require(button(activity, "send").isEnabled(), "No app selection or individual allowlist needed");
            button(activity, "send").performClick();
        });
        waitUntil(() -> "手机工具已执行".equals(field(HostService.class, host, "taskStatus")), 22_000,
                "Real model-driven task opens two apps");
        require(method(history, "entries").toString().contains("已先打开测试应用，再打开时钟"), "Expected multi-app reply");
        var root = automation.getRootInActiveWindow();
        require(root != null && "com.android.deskclock".contentEquals(root.getPackageName()), "Actual Clock app is foreground");
        require(prefs.getBoolean("allow_all_apps", false) && prefs.getStringSet("apps", Set.of()).isEmpty(),
                "Consent persisted without adding individual apps");
        require("PHONE_TASK_REQUIRED".equals(tool(host, thread, "list_apps", obj()).optString("code")),
                "Idle thread cannot access the all-app catalog");
        runOnMainSync(() -> writeField(host, "remoteEnabled", true));
        require(tool(host, thread, "list_apps", obj()).getJSONArray("apps").length() == 0,
                "Remote can only see the individual allowlist");
        require("APP_NOT_ALLOWED".equals(tool(host, thread, "open_app", obj("package", FIXTURE)).optString("code")),
                "Remote cannot use local broad access");
        runOnMainSync(() -> {
            writeField(host, "remoteEnabled", false);
            method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, null, "本机授权验证", "执行中");
        });
        for (String pkg : Set.of("com.android.settings", "com.termux", "app.codexphonelite")) {
            require("APP_NOT_ALLOWED".equals(tool(host, thread, "open_app", obj("package", pkg)).optString("code")),
                    "System and runtime packages stay blocked: " + pkg);
        }
        requireAutomatic(tool(host, thread, "open_app", obj("package", FIXTURE)), "Another app available during the task");
        SystemClock.sleep(350);
        var pending = CompletableFuture.supplyAsync(() -> {
            try { return tool(host, thread, "tap_element", riskSelector("发送")); }
            catch (Exception failure) { throw new java.util.concurrent.CompletionException(failure); }
        });
        waitUntil(() -> approval("仅批准本次") != null, 5000, "Sensitive operation still asks for approval");
        runOnMainSync(() -> method(activity, "changeAllApps", new Class<?>[]{boolean.class}, false));
        require("REVOKED".equals(pending.get(7, TimeUnit.SECONDS).optString("code")),
                "Revocation cancels pending approval immediately");
        require(!prefs.getBoolean("allow_all_apps", true) && approval("仅批准本次") == null,
                "Disabling permission clears all-app access and the approval prompt");
        require(!(boolean) method(host, "permittedTarget", new Class<?>[]{String.class}, (Object) null),
                "A new broad task cannot start after revocation");
        runOnMainSync(() -> {
            method(host, "finishTask", new Class<?>[]{String.class, String.class, boolean.class}, "测试中止", "已中断", false);
            prefs.edit().putStringSet("apps", Set.of(FIXTURE)).apply();
            method(host, "beginTask", new Class<?>[]{boolean.class, String.class, String.class, String.class},
                    true, FIXTURE, "逐个授权验证", "执行中");
        });
        require(tool(host, thread, "list_apps", obj()).getJSONArray("apps").length() == 1, "Individual app list still works");
        require("TARGET_OUTSIDE_TASK".equals(tool(host, thread, "open_app",
                obj("package", "com.android.deskclock")).optString("code")), "Narrow task cannot launch another app");
        output.putString("stream", "\nPASS one-time consent; real model-driven multi-app workflow with zero individual grants; Remote and protected package isolation; sensitive approval revoked immediately\n");
    }

    private void sendTestPhonePrompt(MainActivity activity, String message) {
        runOnMainSync(() -> {
            show(activity, "TASK");
            ((EditText) field(MainActivity.class, activity, "prompt")).setText(message);
            require(button(activity, "send").isEnabled(), "Can send the new phone prompt");
            button(activity, "send").performClick();
        });
    }

    private void checkInterruptedPhoneTurn(UiAutomation automation, HostService host, Object history, String fixture,
                                           String id, JSONObject provider) throws Exception {
        for (String operation : new String[]{"open_app", "type_text"}) {
            waitUntil(() -> operation.equals(method(host, "approvalTool")) && approval("仅批准本次") != null,
                    12_000, "Device approval for " + operation);
            if (operation.equals("type_text")) {
                waitUntil(() -> progressText().contains("请在手机上确认"), 4500,
                        "Service notice displays approval while target app is foreground");
                Notification active = notification(112);
                require(active.extras.getBoolean("android.requestPromotedOngoing")
                                && "待确认".equals(active.getShortCriticalText()) && active.contentIntent != null,
                        "Live Update eligibility fields and open action are posted");
                require((active.flags & Notification.FLAG_ONGOING_EVENT) != 0
                                && active.visibility == Notification.VISIBILITY_PRIVATE,
                        "Notification is ongoing with private visibility");
            }
            SystemClock.sleep(220);
            tap(automation, approval("仅批准本次"));
        }
        waitUntil(() -> method(history, "entries").toString().contains("未找到控件"), 12_000, "Actual wait_for_element timed out");
        Object checkpoint = method(history, "phoneTask");
        require(checkpoint != null && method(checkpoint, "lastAction").toString().contains("输入文字"), "Last approved write is checkpointed");
        Object recordedStep = method(checkpoint, "step");
        require(recordedStep != null && "OBSERVED".equals(method(recordedStep, "state").toString()),
                "The checkpoint records that Android returned the observed draft");
        var root = automation.getRootInActiveWindow();
        require(root != null && !root.findAccessibilityNodeInfosByText("你好！").isEmpty(), "Actual Android editor contains the existing draft");
        Object link = field(HostService.class, host, "link");
        chooseDialogItem(automation, "QA open second activity");
        waitUntil(() -> {
            var window = automation.getRootInActiveWindow();
            return window != null && !window.findAccessibilityNodeInfosByText("QA second activity").isEmpty();
        }, 5000, "Fixture switched to a second Android activity");
        require(tool(host, id, "read_screen", obj("compact", true)).toString().contains("QA second activity"),
                "The same task reads the new activity on the original connection");
        require(field(HostService.class, host, "link") == link, "Changing activities did not replace the Termux bridge");
        shell(automation, "input keyevent KEYCODE_BACK");
        waitUntil(() -> {
            var window = automation.getRootInActiveWindow();
            return window != null && !window.findAccessibilityNodeInfosByText("你好！").isEmpty();
        }, 5000, "Return to the original draft before disconnect");
        long until = SystemClock.elapsedRealtime() + 65_000;
        while (SystemClock.elapsedRealtime() < until) {
            require(field(HostService.class, host, "link") == link && (boolean) field(HostService.class, host, "taskBusy"),
                    "Active task retains the same real Termux connection after selector timeout");
            SystemClock.sleep(1000);
        }
        Set<String> beforeDisconnectCue = taskVibrations(automation);
        breakWorkerLink(link);
        waitUntil(() -> notificationText(113).contains("本机连接中断"), 5000, "Actual notification for background disconnect");
        SystemClock.sleep(180);
        require(newTaskVibrations(automation, beforeDisconnectCue) == 1, "A task interrupted by disconnect issues one Android notification tick");
        require(!notificationText(113).contains("断连恢复夹具") && !notificationText(113).contains("你好！"),
                "Notification does not expose task or typed text");
        require(!notification(112).extras.getBoolean("android.requestPromotedOngoing"),
                "An interrupted task no longer requests a live chip");
        waitUntil(() -> field(HostService.class, host, "link") != link && (boolean) method(host, "isLinked")
                && "未登录".equals(field(HostService.class, host, "account")), 20_000, "Real local worker reconnects");
        require(!((boolean) field(HostService.class, host, "taskBusy")), "Reconnect does not automatically replay the turn");
        var context = getTargetContext();
        MainActivity activity = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        JSONObject resumed = rpc(host, "thread/resume", obj("threadId", id, "cwd", "/lite/workspace", "excludeTurns", true,
                "model", "gpt-6.2-sol", "modelProvider", "qa_local", "config", obj("model_providers", obj("qa_local", provider))));
        require(id.equals(resumed.getJSONObject("thread").getString("id")), "Actual app-server restores the same thread after process replacement");
        restoreModelFixture(host, fixture, id);
        require(java.util.Objects.equals(method(history, "phoneTask"), checkpoint), "Checkpoint reloads from conversation storage");
        runOnMainSync(() -> {
            writeField(host, "linked", false);
            show(activity, "TASK");
            Button resume = button(activity, "resumePhoneTask");
            require(resume.getVisibility() == View.VISIBLE && resume.isEnabled(), "Recovery is offered before the bridge is ready");
            resume.performClick();
            require((boolean) method(host, "hasQueuedPhoneResume") && !(boolean) field(HostService.class, host, "taskBusy")
                    && resume.getText().toString().contains("取消续做"), "A click waits for the connection and can be cancelled");
            resume.performClick();
            writeField(host, "linked", true);
            method(host, "receive", new Class<?>[]{JSONObject.class}, obj("event", "wire_resumed"));
        });
        SystemClock.sleep(700);
        require(!(boolean) field(HostService.class, host, "taskBusy") && !(boolean) method(host, "hasQueuedPhoneResume"),
                "Reconnection does not start a cancelled request");
        runOnMainSync(() -> {
            method(host, "receive", new Class<?>[]{JSONObject.class}, obj("event", "wire_wait", "reason", "SOCKET_RESET"));
            button(activity, "resumePhoneTask").performClick();
            require((boolean) method(host, "hasQueuedPhoneResume"), "A new explicit continuation request is queued");
            method(host, "receive", new Class<?>[]{JSONObject.class}, obj("event", "wire_resumed"));
        });
        waitUntil(() -> "open_app".equals(method(host, "approvalTool")) && approval("仅批准本次") != null, 10_000, "User approves reopening the target");
        require(notification(113) == null, "Explicit continuation clears the old interruption alert");
        SystemClock.sleep(220);
        tap(automation, approval("仅批准本次"));
        waitUntil(() -> method(history, "entries").toString().contains("未再次输入或发送")
                        && !((boolean) field(HostService.class, host, "taskBusy")), 18_000, "Model uses the existing draft and completes the recovery read");
        require(method(history, "phoneTask") == null, "Successful recovery clears the checkpoint");

        MainActivity fallback = (MainActivity) startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        restoreModelFixture(host, fixture, id);
        runOnMainSync(() -> {
            method(history, "setPhoneTask", new Class<?>[]{checkpoint.getClass()}, checkpoint);
            writeField(host, "thread", null);
            writeField(host, "restoreFailed", true);
            show(fallback, "TASK");
            require(button(fallback, "resumePhoneTask").getVisibility() == View.VISIBLE, "Saved task can continue despite the old thread being unavailable");
            button(fallback, "resumePhoneTask").performClick();
        });
        waitUntil(() -> approval("拒绝") != null && "open_app".equals(method(host, "approvalTool")), 12_000, "Fallback receives a fresh local approval");
        Object newThread = field(HostService.class, host, "thread");
        require(newThread != null && !id.equals(newThread), "Unavailable thread is replaced after explicit continuation only");
        SystemClock.sleep(220);
        tap(automation, approval("拒绝"));
        waitUntil(() -> !(boolean) field(HostService.class, host, "taskBusy"), 6000, "Declined preflight ends the recovery attempt");
        require(method(history, "phoneTask") != null, "Declining the new approval preserves the previous progress");
        var manager = getTargetContext().getSystemService(NotificationManager.class);
        output.putString("stream", "\nPASS Android activity handoff, live approval notification, 65s background link, disconnect alert and single tick, same-thread recovery, no duplicate write, and explicit replacement-thread fallback. System promotion available: "
                + manager.canPostPromotedNotifications() + "\n");
    }

    private void checkInterruptedServiceNotice() {
        Context context = getTargetContext();
        require(field(HostService.class, null, "running") == null, "Fresh service process for interrupted marker fixture");
        var prefs = context.getSharedPreferences("phone_lite", Context.MODE_PRIVATE);
        prefs.edit().putBoolean("phone_task_active", true).commit();
        startActivitySync(new Intent(context, MainActivity.class).setAction("app.codexphonelite.OPEN_TASK")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitUntil(() -> notificationText(113).contains("本机服务重启"), 6000, "Durable interrupted-task marker produces recovery notice");
        require(!prefs.contains("phone_task_active"), "Interrupted marker is consumed without resuming the phone task");
        HostService host = (HostService) field(HostService.class, null, "running");
        require(host != null && !(boolean) field(HostService.class, host, "taskBusy"), "No automated replay after service restart");
        runOnMainSync(() -> host.onStartCommand(new Intent("app.codexphonelite.STOP"), 0, 1));
        waitUntil(() -> notification(113) == null && notification(112) == null, 5000, "Explicit stop clears the task notifications");
        output.putString("stream", "\nPASS persisted interrupted-task marker appears in a real Android notice and service stop clears it\n");
    }

    private Notification notification(int id) {
        var manager = getTargetContext().getSystemService(NotificationManager.class);
        for (var active : manager.getActiveNotifications()) {
            if (active.getId() == id) return active.getNotification();
        }
        return null;
    }

    private String notificationText(int id) {
        var item = notification(id);
        return item == null ? "" : item.extras.getString(Notification.EXTRA_TEXT, "");
    }

    private String progressText() { return notificationText(112); }

    private void restoreModelFixture(HostService host, String fixture, String thread) {
        waitUntil(() -> !(boolean) field(HostService.class, host, "loggedIn"), 6000,
                "Account refresh detects the actual signed-out QA runtime");
        runOnMainSync(() -> {
            activateFixtureAccount(host, fixture);
            writeField(host, "loggedIn", true);
            writeField(host, "thread", thread);
        });
    }

    private void captureChat(UiAutomation automation, String name) throws java.io.IOException {
        if (!capture) return;
        SystemClock.sleep(400);
        Bitmap bitmap = automation.takeScreenshot();
        require(bitmap != null, "Capture the native conversation screen");
        var folder = getTargetContext().getExternalFilesDir(null);
        require(folder != null, "Emulator external files available for QA screenshots");
        try (var file = new java.io.FileOutputStream(new java.io.File(folder, name + ".png"))) {
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, file), "Write the native screenshot");
        } finally {
            bitmap.recycle();
        }
    }

    private void checkCodeProtection(MainActivity activity, UiAutomation automation, HostService host, String page,
                                     String code, String expiration) throws Exception {
        Object oldCode = field(HostService.class, host, code);
        Object oldExpiration = field(HostService.class, host, expiration);
        try {
            runOnMainSync(() -> {
                writeField(host, code, "QA-ONLY-000");
                writeField(host, expiration, SystemClock.elapsedRealtime() + 60_000);
                show(activity, page);
            });
            SystemClock.sleep(300);
            require(isSecure(activity) && blackAppWindow(automation), "Android redacts visible " + page + " code");
        } finally {
            runOnMainSync(() -> {
                writeField(host, code, oldCode);
                writeField(host, expiration, oldExpiration);
                show(activity, "HOME");
            });
        }
        waitUntil(() -> !isSecure(activity), 2500, "Normal screenshot access restored");
        SystemClock.sleep(160);
        require(!blackAppWindow(automation), "Android captures the dashboard after " + page);
    }

    private static boolean blackAppWindow(UiAutomation automation) {
        Bitmap bitmap = automation.takeScreenshot();
        require(bitmap != null, "System screenshot available");
        try {
            for (int y = 3; y <= 7; y++) for (int x = 3; x <= 7; x++) {
                if ((bitmap.getPixel(bitmap.getWidth() * x / 10, bitmap.getHeight() * y / 10) & 0xffffff) > 0x050505) return false;
            }
            return true;
        } finally {
            bitmap.recycle();
        }
    }

    private static boolean isSecure(Activity activity) {
        return (activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0;
    }

    private static Button button(MainActivity activity, String name) {
        return (Button) field(MainActivity.class, activity, name);
    }

    private static void show(MainActivity activity, String page) {
        try {
            Class<?> type = MainActivity.class.getClassLoader().loadClass("app.codexphonelite.MainActivity$Page");
            for (Object value : type.getEnumConstants()) {
                if (((Enum<?>) value).name().equals(page)) {
                    method(activity, "render", new Class<?>[]{type}, value);
                    return;
                }
            }
            throw new AssertionError("Missing page " + page);
        } catch (ClassNotFoundException missing) {
            throw new AssertionError(missing);
        }
    }

    private static void writeField(Object receiver, String name, Object value) {
        try {
            var field = receiver.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(receiver, value);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private void checkRunningCodex() throws Exception {
        waitUntil(() -> {
            var current = (HostService) field(HostService.class, null, "running");
            return current != null && (boolean) method(current, "isLinked");
        }, 30_000, "Start the real Codex runtime in the Android app first");
        HostService host = (HostService) field(HostService.class, null, "running");
        JSONObject catalog = rpc(host, "mcpServerStatus/list", obj("serverName", "phone"));
        require(catalog.optJSONArray("data").optJSONObject(0).optJSONObject("tools").length() == 25,
                "Official Codex sees all 25 tools over the Android loopback");
        JSONObject thread = rpc(host, "thread/start", obj("cwd", "/lite/workspace",
                "approvalPolicy", "never", "sandbox", "read-only", "ephemeral", true));
        String id = thread.optJSONObject("thread").optString("id");
        JSONObject call = rpc(host, "mcpServer/tool/call", obj("threadId", id, "server", "phone",
                "tool", "list_apps", "arguments", obj()));
        require(field(PhoneAccess.class, null, "connected") == null, "Turn off accessibility for the runtime fixture");
        require("PHONE_TASK_REQUIRED".equals(call.optJSONObject("structuredContent").optString("code")),
                "Real Codex tool round trip reached the explicit task boundary");
        String result = "\nPASS Android Termux app-server discovered the native MCP and observed the explicit phone-task boundary\n";
        runOnMainSync(() -> method(host, "login"));
        waitUntil(() -> field(HostService.class, host, "loginUri") != null
                || !((String) field(HostService.class, host, "account")).startsWith("正在向"), 29_000, "Device code reply");
        if (field(HostService.class, host, "loginCode") != null) {
            require("https://auth.openai.com/codex/device".equals(
                    String.valueOf(field(HostService.class, host, "loginUri"))), "Official device authorization URL");
            runOnMainSync(() -> method(host, "cancelLogin"));
            result += "PASS Android Termux app-server obtained and cancelled an official device code without login\n";
        } else result += "BLOCKED Android device-code issuance on the test network\n";
        output.putString("stream", result);
    }

    private JSONObject rpc(HostService host, String name, JSONObject params) throws Exception {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        Consumer<JSONObject> success = result::complete;
        Runnable failure = () -> result.completeExceptionally(new AssertionError(name + " failed"));
        runOnMainSync(() -> method(host, "rpc", new Class<?>[]{String.class, JSONObject.class, int.class,
                Consumer.class, Runnable.class}, name, params, 20, success, failure));
        return result.get(23, TimeUnit.SECONDS);
    }

    private static JSONObject obj(Object... fields) {
        try {
            var value = new JSONObject();
            for (int i = 0; i < fields.length; i += 2) value.put((String) fields[i], fields[i + 1]);
            return value;
        } catch (Exception e) { throw new IllegalArgumentException(e); }
    }
    private static Object field(Class<?> type, Object receiver, String key) {
        try {
            var field = type.getDeclaredField(key);
            field.setAccessible(true);
            return field.get(receiver);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static Object method(Object receiver, String key) {
        return method(receiver, key, new Class<?>[0]);
    }
    private static Object method(Object receiver, String key, Class<?>[] arguments, Object... values) {
        return methodOnClass(receiver.getClass(), receiver, key, arguments, values);
    }
    private static Object methodOnClass(Class<?> type, Object receiver, String key, Class<?>[] arguments, Object... values) {
        try {
            var method = type.getDeclaredMethod(key, arguments);
            method.setAccessible(true);
            return method.invoke(receiver, values);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static CompletableFuture<?> startCall(HostService host, long generation, String tool, JSONObject args) throws Exception {
        Class<?> type = Class.forName("app.codexphonelite.PhoneAccess$Call", true, PhoneAccess.class.getClassLoader());
        var constructor = type.getDeclaredConstructor(HostService.class, long.class, String.class, JSONObject.class);
        constructor.setAccessible(true);
        Object call = constructor.newInstance(host, generation, tool, args);
        method(field(PhoneAccess.class, null, "connected"), "execute", new Class<?>[]{type}, call);
        return (CompletableFuture<?>) field(type, call, "answer");
    }

    private static Reply parse(Object value) {
        return new Reply((JSONObject) method(value, "value"), (String) method(value, "image"), (boolean) method(value, "error"));
    }

    private Reply invoke(HostService host, long generation, UiAutomation automation, String tool,
                                JSONObject args, String decision) throws Exception {
        var future = startCall(host, generation, tool, args);
        if (decision != null) {
            waitUntil(() -> future.isDone() || approval(decision) != null, 6500, "Approval for " + tool);
            if (!future.isDone()) {
                Point button = approval(decision);
                require(button != null, "Local approval button exists");
                tap(automation, button);
            }
        }
        return parse(future.get(9, TimeUnit.SECONDS));
    }

    private Reply call(HostService host, long generation, UiAutomation automation, String tool,
                              JSONObject args, String decision) throws Exception {
        var result = invoke(host, generation, automation, tool, args, decision);
        require(!result.error, tool + " returned " + result.value);
        return result;
    }

    private Point approval(String label) {
        return overlayButton("approvalView", label);
    }

    private Point overlayButton(String panelField, String label) {
        Point[] result = new Point[1];
        runOnMainSync(() -> {
            Object service = field(PhoneAccess.class, null, "connected");
            if (service == null) return;
            View panel = (View) field(PhoneAccess.class, service, panelField);
            Button button = find(panel, label);
            if (button == null || button.getWidth() <= 0) return;
            int[] xy = new int[2];
            button.getLocationOnScreen(xy);
            result[0] = new Point(xy[0] + button.getWidth() / 2, xy[1] + button.getHeight() / 2);
        });
        return result[0];
    }

    private static Button find(View parent, String label) {
        if (parent instanceof Button button && label.contentEquals(button.getText())) return button;
        if (parent instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button result = find(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void tap(UiAutomation automation, Point point) {
        long start = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, point.x, point.y, 0);
        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        require(automation.injectInputEvent(down, true), "Inject QA touch down");
        down.recycle();
        MotionEvent up = MotionEvent.obtain(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point.x, point.y, 0);
        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        require(automation.injectInputEvent(up, true), "Inject QA touch up");
        up.recycle();
    }

    private static void require(boolean value, String why) {
        if (!value) throw new AssertionError(why);
    }
    private static void waitUntil(BooleanSupplier condition, long delay, String why) {
        long until = SystemClock.uptimeMillis() + delay;
        do {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(130);
        } while (SystemClock.uptimeMillis() < until);
        throw new AssertionError("timed out: " + why);
    }
}
