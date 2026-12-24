package app.codexphonelite;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import static app.codexphonelite.ChatIconButton.Icon.*;

public final class MainActivity extends Activity {
    static boolean foreground;
    private static final int PICK_ATTACHMENT = 612;
    private static final int PICK_INSPECTION_FOLDER = 613;
    private static final String TERMUX_ONE_LINE = """
            mkdir -p ~/.termux && touch ~/.termux/termux.properties && sed -i '/^[[:space:]]*allow-external-apps[[:space:]]*=/d' ~/.termux/termux.properties && printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties && termux-reload-settings && printf '\\n配置已保存，请返回 Codex Phone Lite。\\n'
            """.strip();
    private enum Page { HOME, SETUP, ACCOUNT, REMOTE, TASK, PERMISSIONS, APPS, STORAGE, LOG }
    private Page page = Page.HOME;
    private final ArrayDeque<Page> backStack = new ArrayDeque<>();
    private final OnBackInvokedCallback backCallback = this::navigateBack;
    private boolean backRegistered, hostStartPending;
    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private TextView codex, account, mcp, access, remote, info, output;
    private Button start, stop, emergency, pair, browser, install, configureTermux;
    private Button workButton, conversations, newConversation, modeButton, targetButton, launchTarget, pageTask, prerequisite, resumePhoneTask;
    private ChatIconButton send;
    private ChatIconButton attach;
    private LinearLayout attachmentBar;
    private TextView attachmentName;
    private ChatAttachment attachment;
    private String pickingFor;
    private boolean readingAttachment;
    private boolean returningFromAttachmentPicker;
    private Object attachmentRead;
    private TextView model, waitingApproval, emptyTitle;
    private LinearLayout emptyChat, targetControls;
    private ChatTimeline timeline;
    private LinearLayout restoreActions;
    private Button termuxBackup;
    private TextView setupGuide;
    private EditText prompt, appSearch;
    private LinearLayout appChoices;
    private List<Policy.App> installedApps;
    private String draft = "";
    private String draftSession = "anonymous";
    private final HashMap<String, String> drafts = new HashMap<>();
    private record DraftState(String session, String text, HashMap<String, String> drafts, ChatAttachment attachment) {}
    private boolean allowScreenOnce, pendingAllFiles;
    private boolean resumed, startAfterInstall, returnAfterLogin, verifyTermuxOnReturn, verifyPermissionOnReturn, secureRequested;
    private long secureRevision;
    private String pendingTermuxMode;
    private boolean checkingUpdates;
    private boolean upgradeOnOpen;
    private String latestVersion = "";
    private WorkTheme theme;
    private Termux.Installation termux;

    private final Runnable refresh = new Runnable() {
        public void run() {
            if (page == Page.SETUP) TermuxResult.poll(MainActivity.this);
            var host = HostService.running;
            if (host != null) {
                if (page == Page.TASK) host.continueWhenReady();
                else host.cancelQueuedPhoneResume();
            }
            update();
            main.postDelayed(this, 450);
        }
    };

    @Override public void onCreate(Bundle saved) {
        theme = WorkTheme.current(this);
        setTheme(theme.dark() ? R.style.AppThemeDark : R.style.AppTheme);
        super.onCreate(saved);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        termux = Termux.installation(this);
        if (saved != null) {
            page = Page.valueOf(saved.getString("page", Page.HOME.name()));
            startAfterInstall = saved.getBoolean("startAfterInstall");
            returnAfterLogin = saved.getBoolean("returnAfterLogin");
            verifyTermuxOnReturn = saved.getBoolean("verifyTermuxOnReturn");
            verifyPermissionOnReturn = saved.getBoolean("verifyPermissionOnReturn");
            pendingTermuxMode = saved.getString("pendingTermuxMode");
            pickingFor = saved.getString("pickingFor");
            var previous = saved.getStringArrayList("backStack");
            if (previous != null) {
                for (String entry : previous) backStack.addLast(Page.valueOf(entry));
            } else if (page != Page.HOME) {
                backStack.addLast(Page.HOME);
                if (page == Page.APPS && saved.getBoolean("returnToTaskAfterApps")) backStack.addLast(Page.TASK);
            }
        } else if (TaskNotifications.OPEN_TASK.equals(getIntent().getAction()) || canConnect()) {
            backStack.addLast(Page.HOME);
            page = Page.TASK;
        }
        if (getLastNonConfigurationInstance() instanceof DraftState retained) {
            draftSession = retained.session;
            draft = retained.text;
            drafts.putAll(retained.drafts);
            attachment = retained.attachment;
        }
        if (saved == null && termuxAvailable() && Termux.permitted(this) && HostService.running == null
                && "0.172.0".equals(Policy.prefs(this).getString("runtime", "")) && hasBundledCore()
                && !externalSetupRequired() && !HostService.EXPECTED_VERSION.equals(Policy.prefs(this).getString("upgrade_attempt", ""))) {
            backStack.clear();
            backStack.addLast(Page.HOME);
            backStack.addLast(Page.TASK);
            page = Page.SETUP;
            startAfterInstall = true;
            upgradeOnOpen = !TermuxResult.isInitializing(this);
        }
        render(page);
    }

    private boolean hasBundledCore() {
        String name = android.os.Build.SUPPORTED_ABIS[0].equals("arm64-v8a") ? "aarch64" : "x86_64";
        try (var asset = getAssets().open("codex-" + name + "-unknown-linux-musl.zst")) { return true; }
        catch (IOException absent) { return false; }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page", page.name());
        state.putBoolean("startAfterInstall", startAfterInstall);
        state.putBoolean("returnAfterLogin", returnAfterLogin);
        state.putBoolean("verifyTermuxOnReturn", verifyTermuxOnReturn);
        state.putBoolean("verifyPermissionOnReturn", verifyPermissionOnReturn);
        state.putString("pendingTermuxMode", pendingTermuxMode);
        state.putString("pickingFor", pickingFor);
        var previous = new ArrayList<String>();
        for (Page entry : backStack) previous.add(entry.name());
        state.putStringArrayList("backStack", previous);
    }

    @Override public Object onRetainNonConfigurationInstance() { return new DraftState(draftSession, draft, drafts, attachment); }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        foreground = true;
        if (PhoneAccess.connected != null) PhoneAccess.connected.refreshPagePick();
        installedApps = null;
        termux = Termux.installation(this);
        var prefs = Policy.prefs(this);
        if (termuxAvailable() && Termux.permitted(this) && prefs.contains("termux_denied_install")) {
            prefs.edit().remove("termux_denied_install").apply();
        }
        if (page == Page.APPS) filterApps();
        if (pendingAllFiles) {
            pendingAllFiles = false;
            if (android.os.Environment.isExternalStorageManager()) shareFiles(true);
            else toast("未授予所有文件访问权限，仍可使用已选文件夹。");
        }
        if (page == Page.STORAGE) render(Page.STORAGE);
        if (page == Page.PERMISSIONS) render(Page.PERMISSIONS);
        if (page == Page.SETUP && verifyTermuxOnReturn) {
            verifyTermuxOnReturn = false;
            if (termuxAvailable() && Termux.permitted(this)) {
                startAfterInstall = true;
                prepare("init");
            }
        }
        if (page == Page.SETUP && verifyPermissionOnReturn) {
            verifyPermissionOnReturn = false;
            if (termuxAvailable() && Termux.permitted(this)) continueSetup();
        }
        main.removeCallbacks(refresh);
        main.post(refresh);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        if (upgradeOnOpen) {
            upgradeOnOpen = false;
            if (page == Page.SETUP && !runtimeReady() && !TermuxResult.isInitializing(this)) {
                Policy.prefs(this).edit().putString("upgrade_attempt", HostService.EXPECTED_VERSION).apply();
                prepare("init");
            }
        }
        boolean pickerReturn = returningFromAttachmentPicker;
        returningFromAttachmentPicker = false;
        var host = HostService.running;
        if (pickerReturn && host != null && host.isLinked()) return;
        connectOnEntry();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        var host = HostService.running;
        if (hasFocus && resumed && host != null && host.waitingForForegroundRetry()) connectOnEntry();
    }

    @Override protected void onPause() {
        allowScreenOnce = false;
        resumed = false;
        foreground = false;
        if (PhoneAccess.connected != null) PhoneAccess.connected.refreshPagePick();
        var host = HostService.running;
        if (host != null) host.cancelQueuedPhoneResume();
        main.removeCallbacks(refresh);
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (TaskNotifications.OPEN_TASK.equals(intent.getAction()) && page != Page.TASK) {
            backStack.clear();
            backStack.addLast(Page.HOME);
            render(Page.TASK);
        }
    }

    @Override protected void onDestroy() {
        if (backRegistered) getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        super.onDestroy();
    }

    private void navigateBack() {
        Page previous = backStack.pollLast();
        render(previous == null ? Page.HOME : previous);
    }

    private void navigate(Page destination) {
        if (destination == page) return;
        backStack.addLast(page);
        render(destination);
    }

    private boolean choosingTaskApp() { return page == Page.APPS && backStack.peekLast() == Page.TASK && !ChatHistory.get(this).autonomous(); }

    private void updateBackNavigation() {
        boolean canGoBack = page != Page.HOME || !backStack.isEmpty();
        if (canGoBack == backRegistered) return;
        if (canGoBack) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        else getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
        backRegistered = canGoBack;
    }

    private void render(Page next) {
        if (page == Page.SETUP && next != Page.SETUP) {
            startAfterInstall = verifyTermuxOnReturn = verifyPermissionOnReturn = false;
        }
        if (page == Page.ACCOUNT && next != Page.ACCOUNT) returnAfterLogin = false;
        page = next;
        updateBackNavigation();
        codex = account = mcp = access = remote = info = output = setupGuide = null;
        send = null;
        attach = null;
        attachmentBar = null;
        attachmentName = null;
        start = stop = emergency = pair = browser = install = configureTermux = prerequisite = null;
        conversations = newConversation = modeButton = targetButton = launchTarget = pageTask = resumePhoneTask = null;
        model = waitingApproval = emptyTitle = null;
        emptyChat = targetControls = null;
        timeline = null;
        restoreActions = null;
        termuxBackup = null;
        prompt = appSearch = null;
        appChoices = null;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(theme.background());
        root.setOnApplyWindowInsetsListener((v, window) -> {
            var i = window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
            v.setPadding(i.left, i.top, i.right, i.bottom);
            return WindowInsets.CONSUMED;
        });
        body = new LinearLayout(this) {
            @Override protected void onMeasure(int width, int height) {
                int maxWidth = Math.min(View.MeasureSpec.getSize(width), dp(760));
                super.onMeasure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.EXACTLY), height);
            }
        };
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(20), dp(20), dp(28));
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setMinimumHeight(dp(60));
        toolbar.setPadding(dp(next == Page.TASK ? 8 : 20), dp(4), dp(next == Page.TASK ? 8 : 20), dp(4));
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, -2));
        if (next == Page.HOME) {
            toolbar.addView(brandMark(), new LinearLayout.LayoutParams(dp(36), dp(36)));
            TextView brand = label("Codex Phone Lite", 21, theme.text());
            brand.setPaddingRelative(dp(10), 0, 0, 0);
            brand.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            brand.setAccessibilityHeading(true);
            toolbar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
            toolbarButton(toolbar, "设置", () -> navigate(Page.PERMISSIONS));
        } else if (next == Page.TASK) {
            chatToolbar(toolbar);
        } else {
            toolbarButton(toolbar, "‹  返回", this::navigateBack);
        }
        View divider = new View(this);
        divider.setBackgroundColor(theme.border());
        root.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        if (next == Page.TASK) {
            body.setFocusableInTouchMode(true);
            var frame = new FrameLayout(this);
            frame.addView(body, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
            root.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        } else {
            scroll.addView(body, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_HORIZONTAL));
            root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        setContentView(root);
        switch (next) {
            case HOME -> home();
            case SETUP -> setup();
            case ACCOUNT -> account();
            case REMOTE -> remote();
            case TASK -> task();
            case PERMISSIONS -> permissions();
            case APPS -> apps();
            case STORAGE -> storageSettings();
            case LOG -> logs();
        }
        if (next == Page.TASK) body.requestFocus();
        update();
    }

    private void chatToolbar(LinearLayout toolbar) {
        conversations = chatIcon(toolbar, SESSIONS, "会话", theme.text(), false, this::showConversations);
        var middle = new FrameLayout(this);
        middle.setPaddingRelative(dp(4), 0, dp(4), 0);
        Button picker = compactButton("Codex", theme.chatAccent(), theme.chatSurface(), this::showModels);
        picker.setTextSize(14);
        picker.setPaddingRelative(dp(12), 0, dp(12), 0);
        picker.setGravity(Gravity.CENTER);
        middle.addView(picker, new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        toolbar.addView(middle, new LinearLayout.LayoutParams(0, -1, 1));
        model = picker;
        newConversation = chatIcon(toolbar, NEW, "新建会话", theme.text(), false, () -> openConversation(null));
        emergency = chatIcon(toolbar, SHIELD, "紧急停止", theme.danger(), false, () -> stopHost(true));
    }

    private ImageView brandMark() {
        var view = new ImageView(this);
        view.setImageResource(R.drawable.icon);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private void home() {
        start = button(body, "", true, this::takeNextStep);
        LinearLayout controls = new LinearLayout(this);
        body.addView(controls);
        stop = button(controls, "停止服务", false, () -> stopHost(false));
        addEmergency(controls);
        gap(12);
        codex = row("Codex 运行状态", () -> navigate(Page.TASK));
        account = row("ChatGPT 登录", () -> navigate(Page.ACCOUNT));
        mcp = row("本机 MCP", null);
        access = row("无障碍权限", () -> navigate(Page.PERMISSIONS));
        remote = row("Remote Control", () -> navigate(Page.REMOTE));
        gap(8);
        button(body, "初始化运行环境", false, () -> navigate(Page.SETUP));
        button(body, "查看日志", false, () -> navigate(Page.LOG));
    }

    private void addEmergency(LinearLayout target) {
        emergency = button(target, "紧急停止", false, () -> stopHost(true));
        emergency.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{theme.secondary(), theme.danger()}));
    }

    private void setup() {
        title("运行环境");
        setupGuide = label("", 16, theme.secondary());
        body.addView(setupGuide);
        gap(16);
        info = label("", 14, theme.secondary());
        body.addView(info);
        gap(8);
        install = button(body, "", true, this::continueSetup);
        configureTermux = button(body, "复制命令并打开 Termux", false, this::configureTermux);
        termuxBackup = button(body, "打开 Termux 备份说明", false, () -> openUrl(Uri.parse(Termux.BACKUP_GUIDE)));
        LinearLayout details = new LinearLayout(this);
        details.setOrientation(LinearLayout.VERTICAL);
        details.setVisibility(View.GONE);
        Button more = button(body, "版本与诊断", false, () ->
                details.setVisibility(details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        more.setContentDescription("展开或收起版本与诊断");
        body.addView(details);
        button(details, "检测已安装版本", false, () -> prepare("probe"));
        button(details, "检查 OpenAI 官方版本", false, this::checkUpdates);
        button(details, "打开官方发布页", false, () ->
                openUrl(Uri.parse("https://github.com/openai/codex/releases/latest")));
    }

    private void account() {
        title("ChatGPT 登录");
        paragraph("在 ChatGPT 网页的「设置 → 安全性」中允许设备码登录。手机 App 找不到这个开关时，可以在浏览器地址栏手动打开 chatgpt.com。开启后回到 Lite 请求新设备码，再在 OpenAI 验证页输入。");
        info = label("", 20, theme.text());
        body.addView(info);
        gap(12);
        button(body, "请求官方设备码", true, () -> withHost(HostService::login));
        browser = button(body, "打开 OpenAI 官方验证页", false, () -> {
            var host = HostService.running;
            if (host != null && host.loginUri != null) openUrl(host.loginUri);
        });
        button(body, "取消本次登录", false, () -> withHost(HostService::cancelLogin));
        button(body, "刷新登录状态", false, () -> withHost(HostService::refreshAccount));
        button(body, "退出 ChatGPT", false, () -> new AlertDialog.Builder(this)
                .setTitle("退出 ChatGPT").setMessage("清除此运行环境中 Codex 的登录状态。")
                .setNegativeButton("取消", null).setPositiveButton("退出", (d, w) -> withHost(HostService::logout)).show());
    }

    private void remote() {
        title("Remote Control（实验性）");
        paragraph("通过官方 Codex app-server 注册执行环境。OpenAI 的移动端指南以电脑作为主机，荣耀手机作为主机尚未验证。日常可直接在 Lite 中使用本机任务。");
        info = label("", 16, theme.text());
        body.addView(info);
        gap(12);
        button(body, "启用官方 Remote", true, () -> new AlertDialog.Builder(this)
                .setTitle("启用 Remote Control").setMessage("此操作让此 Codex 运行环境通过 OpenAI 官方中继可发现。连接仅在服务运行期间有效。手机操作仍需在此设备逐次确认。")
                .setNegativeButton("取消", null).setPositiveButton("启用", (d, w) -> withHost(host -> host.setRemote(true))).show());
        pair = button(body, "生成官方配对码", false, () -> withHost(HostService::pair));
        button(body, "断开 Remote", false, () -> withHost(host -> host.setRemote(false)));
        button(body, "打开本地任务", false, () -> navigate(Page.TASK));
    }

    private void task() {
        body.setPadding(dp(16), dp(4), dp(16), dp(10));
        info = label("", 13, theme.secondary());
        info.setPadding(dp(4), dp(4), dp(4), dp(4));
        info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(info);
        var conversation = new FrameLayout(this);
        timeline = new ChatTimeline(this, theme);
        conversation.addView(timeline, new FrameLayout.LayoutParams(-1, -1));
        emptyChat = new LinearLayout(this);
        emptyChat.setOrientation(LinearLayout.VERTICAL);
        emptyChat.setGravity(Gravity.CENTER);
        emptyChat.addView(brandMark(), new LinearLayout.LayoutParams(dp(56), dp(56)));
        emptyTitle = label("今天想聊些什么？", 26, theme.text());
        emptyTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        emptyTitle.setAccessibilityHeading(true);
        emptyTitle.setGravity(Gravity.CENTER);
        var titleLayout = new LinearLayout.LayoutParams(-1, -2);
        titleLayout.topMargin = dp(14);
        emptyChat.addView(emptyTitle, titleLayout);
        conversation.addView(emptyChat, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        body.addView(conversation, new LinearLayout.LayoutParams(-1, 0, 1));
        waitingApproval = label("", 13, theme.chatAccent());
        waitingApproval.setPadding(dp(10), dp(6), dp(10), dp(6));
        waitingApproval.setBackground(WorkTheme.shape(this, theme.chatSurface(), 10, 0));
        waitingApproval.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var approvalLayout = new LinearLayout.LayoutParams(-1, -2);
        approvalLayout.bottomMargin = dp(4);
        body.addView(waitingApproval, approvalLayout);
        restoreActions = new LinearLayout(this);
        body.addView(restoreActions);
        restoreActions.addView(compactButton("重试恢复  ›", theme.chatAccent(), 0, () -> withHost(HostService::restoreChat)));
        resumePhoneTask = compactButton("检查页面并继续上次任务  ›", theme.chatAccent(), theme.chatSurface(), () -> {
            var host = HostService.running;
            if (host == null) toast("Codex 服务尚未启动");
            else if (host.hasQueuedPhoneResume()) host.cancelQueuedPhoneResume();
            else if (!host.continuePhoneTask(allowScreenOnce)) {
                var saved = ChatHistory.get(this).phoneTask();
                toast(saved != null && saved.currentPage() ? "请等连接恢复后，再选择当前页面。" : "请检查当前会话和手机操作权限。");
            } else if (PhoneAccess.connected != null && PhoneAccess.connected.isPickingPage()) showPagePickHint();
            allowScreenOnce = false;
            update();
        });
        resumePhoneTask.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        body.addView(resumePhoneTask, new LinearLayout.LayoutParams(-1, -2));
        prerequisite = compactButton("", theme.chatAccent(), 0,
                () -> takeStep(taskStep(HostService.running), HostService.running));
        prerequisite.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        body.addView(prerequisite, new LinearLayout.LayoutParams(-1, -2));
        targetControls = new LinearLayout(this);
        targetControls.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(targetControls);
        targetButton = compactButton("选择目标应用", theme.chatAccent(), 0, this::showTargets);
        targetButton.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        targetControls.addView(targetButton, new LinearLayout.LayoutParams(0, -2, 1));
        launchTarget = compactButton("打开  ↗", theme.secondary(), 0, () -> withHost(host -> {
            if (!host.openTargetNow()) toast("目标暂时无法打开，请检查授权和服务状态。");
        }));
        launchTarget.setContentDescription("打开目标应用");
        targetControls.addView(launchTarget, new LinearLayout.LayoutParams(-2, -2));
        workButton=compactButton("工作区",theme.chatAccent(),theme.chatSurface(),this::showWorkspace);
        workButton.setFilterTouchesWhenObscured(true);
        targetControls.addView(workButton,new LinearLayout.LayoutParams(-2,-2));
        pageTask = compactButton("查看当前页", theme.chatAccent(), theme.chatSurface(), () -> {
            if (ChatHistory.get(this).autonomous()) {
                if (allowScreenOnce) { allowScreenOnce = false; update(); return; }
                var owner = ChatHistory.get(this).owner();
                var session = ChatHistory.get(this).sessionId();
                var dialog = new AlertDialog.Builder(this).setTitle("本次允许操作界面？")
                        .setMessage("仅下一次发送或续做时，允许在直读不足的情况下打开、读取并操作已授权应用。发送、删除等操作仍需确认。")
                        .setNegativeButton("保持仅直读", null).setPositiveButton("允许本次", (d, w) -> {
                            var chat = ChatHistory.get(this);
                            if (chat.autonomous() && chatSettingsAvailable() && java.util.Objects.equals(owner, chat.owner())
                                    && java.util.Objects.equals(session, chat.sessionId())) { allowScreenOnce = true; update(); }
                        }).create();
                dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
                dialog.show();
                return;
            }
            var access = PhoneAccess.connected;
            if (access != null && access.isPickingPage()) access.cancelPagePick();
            else {
                var host = HostService.running;
                String request = draft.isBlank() ? "查看当前页面，说明可见内容、主要功能入口和实际核实到的操作流程。只做查看和浏览。" : draft.strip();
                if (host != null && host.pickTaskPage(request)) showPagePickHint();
                else toast("当前页面分析需要连接 Codex、开启无障碍并关闭 Remote Control。");
            }
            update();
        });
        pageTask.setFilterTouchesWhenObscured(true);
        targetControls.addView(pageTask, new LinearLayout.LayoutParams(-2, -2));

        var composerSurface = new LinearLayout(this);
        composerSurface.setOrientation(LinearLayout.VERTICAL);
        composerSurface.setPadding(dp(4), dp(4), dp(4), dp(4));
        composerSurface.setBackground(WorkTheme.shape(this, theme.elevated(), 24, theme.border()));
        body.addView(composerSurface, new LinearLayout.LayoutParams(-1, -2));
        attachmentBar = new LinearLayout(this);
        attachmentBar.setGravity(Gravity.CENTER_VERTICAL);
        attachmentBar.setPaddingRelative(dp(12), 0, dp(2), 0);
        attachmentBar.setBackground(WorkTheme.shape(this, theme.chatSurface(), 15, 0));
        var attachmentLayout = new LinearLayout.LayoutParams(-1, -2);
        attachmentLayout.setMargins(dp(6), dp(4), dp(6), dp(3));
        composerSurface.addView(attachmentBar, attachmentLayout);
        attachmentName = label("", 13, theme.chatAccent());
        attachmentName.setSingleLine(true);
        attachmentName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        attachmentName.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        attachmentBar.addView(attachmentName, new LinearLayout.LayoutParams(0, -2, 1));
        chatIcon(attachmentBar, REMOVE, "移除附件", theme.chatAccent(), false, () -> {
            attachment = null;
            pickingFor = null;
            readingAttachment = false;
            update();
        });

        var composer = new LinearLayout(this);
        composer.setGravity(Gravity.BOTTOM);
        composerSurface.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        modeButton = chatIcon(composer, PHONE, "消息模式", theme.chatAccent(), false, this::showTaskModes);
        attach = chatIcon(composer, ATTACH, "选择文件", theme.secondary(), false, this::pickAttachment);
        prompt = new EditText(this);
        prompt.setMinLines(1);
        prompt.setMaxLines(4);
        prompt.setHint("发消息给 Codex");
        styleEditor(prompt);
        prompt.setBackground(null);
        prompt.setPaddingRelative(dp(2), dp(11), dp(4), dp(11));
        prompt.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        prompt.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        prompt.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3000)});
        prompt.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        syncDraft(ChatHistory.get(this));
        prompt.setText(draft);
        onTextChanged(prompt, () -> { draft = prompt.getText().toString(); update(); });
        composer.addView(prompt, new LinearLayout.LayoutParams(0, -2, 1));
        send = chatIcon(composer, SEND, "发送", theme.chatAccent(), true, () -> {
            var host = HostService.running;
            if (host != null && host.taskBusy) { host.interruptTask(); update(); return; }
            Next step = taskStep(host);
            if (step != Next.TASK) { takeStep(step, host); return; }
            if (host.missingChoice()) {
                toast("所选模型已不在列表，草稿已保留");
                showModels();
                return;
            }
            if (host.sendFromComposer(draft.strip(), attachment, allowScreenOnce)) {
                allowScreenOnce = false;
                attachment = null;
                prompt.setText("");
                getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .hideSoftInputFromWindow(prompt.getWindowToken(), 0);
            } else if (ChatHistory.get(this).phoneMode() && !host.route.canTry()) {
                toast(host.route.label + "，草稿已保留，尚未发送");
            }
            update();
        });
    }

    private boolean inWorkspace(String key) {
        var h=ChatHistory.get(this);
        return !isDestroyed() && !isFinishing() && h.autonomous() && key.equals(Workshop.pref(h.owner(),h.sessionId()))
                && chatSettingsAvailable();
    }
    private void showWorkspace() {
        var h=ChatHistory.get(this);
        String owner=h.owner(), session=h.sessionId();
        String key=Workshop.pref(owner,session);
        if(!inWorkspace(key))return;
        int grant=Policy.prefs(this).getInt(key,0);
        var panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22),dp(12),dp(22),dp(10));
        var enabled=new CheckBox(this);
        enabled.setText("允许本会话运行 Python 和制作文件");
        enabled.setChecked(grant>0);
        var web=new CheckBox(this);
        web.setText("允许按我的要求检索和读取公开网页");
        web.setChecked(grant==2);
        web.setEnabled(enabled.isChecked());
        enabled.setOnCheckedChangeListener((v,on)->{web.setEnabled(on);if(!on)web.setChecked(false);});
        for(var box:List.of(enabled,web)){
            box.setFilterTouchesWhenObscured(true);
            box.setMinHeight(dp(48));
            panel.addView(box);
        }
        panel.addView(label("脚本在隔离进程中处理本次输入。作品只保存在此对话，不会改动原件。联网会向搜索服务或网站发送你指定的关键词或网址。内容可能进入 OpenAI 会话。",13,theme.secondary()));
        var caption=label("本机作品",17,theme.text());
        caption.setPadding(0,dp(16),0,dp(6));
        panel.addView(caption);
        var scroll=new ScrollView(this);
        scroll.addView(panel);
        var sheet=new AlertDialog.Builder(this).setTitle("工作区").setView(scroll).setNegativeButton("关闭",null)
                .setPositiveButton("保存设置",(d,w)->{
                    if(!inWorkspace(key))return;
                    Policy.prefs(this).edit().putInt(key,enabled.isChecked()?(web.isChecked()?2:1):0).apply();
                    if(HostService.running!=null)HostService.running.policyChanged();
                    update();
                }).create();
        sheet.setOnShowListener(d->sheet.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
        sheet.show();
        new Thread(()->{
            try{
                var docs=Workshop.docs(this,owner,session);
                var items=docs.list();
                main.post(()->{
                    if(!sheet.isShowing()||!inWorkspace(key))return;
                    if(items.isEmpty())panel.addView(label("还没有作品。试试「用 Python 统计成绩，生成 Excel」。",14,theme.secondary()));
                    for(var item:items){
                        String when=android.text.format.DateFormat.format("MM-dd HH:mm:ss",item.optLong("time")).toString();
                        var b=button(panel,item.optString("name")+"\n"+item.optString("group")+" · "+when,false,
                                ()->{sheet.dismiss();previewDocument(docs,item.optString("id"),key);});
                        b.setSingleLine(false);
                        b.setMaxLines(3);
                    }
                });
            }catch(Exception error){main.post(()->toast("工作区暂时无法读取"));}
        },"workspace-list").start();
    }

    private void previewDocument(Documents docs,String id,String key) {
        new Thread(()->{
            try{
                var doc=docs.load(id);
                String text=doc.getString("content");
                main.post(()->{
                    if(!inWorkspace(key))return;
                    var dialog=new AlertDialog.Builder(this).setTitle(doc.optString("name"))
                            .setMessage("内容校验通过 · "+doc.optInt("bytes")+" 字节\n\n"+text.substring(0,Math.min(4000,text.length()))
                                    +(text.length()>4000?"\n…仅显示前 4000 字符":""))
                            .setNegativeButton("返回",(d,w)->showWorkspace())
                            .setNeutralButton("移除此版",(d,w)->confirmRemove(docs,id,key))
                            .setPositiveButton("保存到下载",(d,w)->{if(inWorkspace(key))exportDocument(doc);}).create();
                    dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
                    dialog.show();
                });
            }catch(Exception corrupt){main.post(()->toast("内容校验失败，未导出"));}
        },"workspace-preview").start();
    }
    private void confirmRemove(Documents docs,String id,String key){
        var dialog=new AlertDialog.Builder(this).setTitle("移除工作区中的这个版本？")
                .setMessage("只移除此版本，不能撤销。其他版本和已导出的文件会保留。")
                .setNegativeButton("取消",null).setPositiveButton("确认移除",(d,w)->{
                    if(!inWorkspace(key))return;
                    try{docs.remove(id);showWorkspace();}catch(Exception e){toast("未移除");}
                }).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
        dialog.show();
    }
    private void exportDocument(org.json.JSONObject doc){
        new Thread(()->{
            Uri pending=null;
            var resolver=getContentResolver();
            try{
                byte[] output=Documents.bytes(doc);
                var values=new android.content.ContentValues();
                values.put("_display_name",doc.getString("name"));
                values.put("mime_type",Documents.mime(doc.getString("name")));
                values.put("relative_path","Download/CodexPhoneLite/");
                values.put("is_pending",1);
                pending=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);
                if(pending==null)throw new IOException();
                try(var stream=resolver.openOutputStream(pending)){stream.write(output);}
                try(var input=resolver.openInputStream(pending)){
                    if(!doc.getString("sha256").equals(Documents.hash(input.readNBytes(output.length+1))))throw new IOException();
                }
                values.clear();
                values.put("is_pending",0);
                if(resolver.update(pending,values,null,null)!=1)throw new IOException();
                pending=null;
                main.post(()->toast("已校验并保存到 Download/CodexPhoneLite"));
            }catch(Exception unavailable){
                if(pending!=null)try{resolver.delete(pending,null,null);}catch(Exception ignored){}
                main.post(()->toast("未能完成导出，工作区原件还在"));
            }
        },"workspace-export").start();
    }

    private void showPagePickHint() {
        if (prompt != null) getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(prompt.getWindowToken(), 0);
        toast("切到目标页面，打开小程序后点顶部的「从此页开始」。60 秒内有效。");
    }

    private void syncDraft(ChatHistory chat) {
        String key = chat.sessionId() == null ? "anonymous" : chat.owner() + "/" + chat.sessionId();
        if (key.equals(draftSession)) return;
        allowScreenOnce = false;
        attachment = null;
        readingAttachment = false;
        if (!key.equals(pickingFor)) pickingFor = null;
        if (draft.isEmpty()) drafts.remove(draftSession); else drafts.put(draftSession, draft);
        boolean firstLogin = draftSession.equals("anonymous");
        draftSession = key;
        draft = drafts.getOrDefault(key, "");
        if (firstLogin && draft.isEmpty()) {
            draft = drafts.getOrDefault("anonymous", "");
            drafts.remove("anonymous");
        }
        if (prompt != null) prompt.setText(draft);
    }

    private void pickAttachment() {
        if (readingAttachment || pickingFor != null) return;
        pickingFor = draftSession;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(intent, PICK_ATTACHMENT); }
        catch (android.content.ActivityNotFoundException unavailable) {
            pickingFor = null;
            toast("系统文件选择器不可用。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_INSPECTION_FOLDER) {
            if (result == RESULT_OK && data != null) {
                try {
                    StorageInspection.chooseFolder(this, data.getData(), data.getFlags());
                    var host = HostService.running;
                    if (host != null) host.policyChanged();
                    if (page == Page.STORAGE) render(Page.STORAGE);
                } catch (RuntimeException unavailable) { toast("请选择本机存储内的文件夹。"); }
            }
            return;
        }
        if (request != PICK_ATTACHMENT) return;
        returningFromAttachmentPicker = true;
        String owner = pickingFor;
        pickingFor = null;
        Uri uri = data == null ? null : data.getData();
        if (owner == null || !owner.equals(draftSession) || result != RESULT_OK || uri == null) return;
        readingAttachment = true;
        Object transaction = new Object();
        attachmentRead = transaction;
        update();
        new Thread(() -> {
            ChatAttachment selected = null;
            String problem = null;
            try { selected = ChatAttachment.read(this, uri); }
            catch (ChatAttachment.Unreadable error) { problem = error.getMessage(); }
            catch (IOException | RuntimeException unavailable) { problem = "文件无法打开，可能已移动或受保护。"; }
            ChatAttachment loaded = selected;
            String message = problem;
            main.post(() -> {
                if (isDestroyed() || attachmentRead != transaction || !readingAttachment || !owner.equals(draftSession)) return;
                readingAttachment = false;
                if (loaded != null) attachment = loaded;
                else toast(message == null ? "文件读取失败。" : message);
                update();
            });
        }, "chat-attachment").start();
    }

    private void showConversations() {
        ChatHistory history = ChatHistory.get(this);
        String owner = history.owner();
        var dialog = new Dialog(this);
        var panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(16), dp(16), dp(10));
        panel.setBackground(WorkTheme.shape(this, theme.elevated(), 20, theme.border()));
        var header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(header);
        TextView title = label("会话", 22, theme.text());
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        title.setPaddingRelative(dp(8), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        chatIcon(header, SESSIONS, "关闭会话列表", theme.secondary(), false, dialog::dismiss);

        ScrollView scroll = new ScrollView(this);
        var list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        for (var session : history.sessions()) {
            boolean current = session.id().equals(history.sessionId());
            Button choice = compactButton(session.title(), current ? theme.chatAccent() : theme.text(),
                    current ? theme.chatSurface() : 0, () -> {
                dialog.dismiss();
                if (java.util.Objects.equals(owner, history.owner())) openConversation(session.id());
            });
            choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            choice.setSelected(current);
            list.addView(choice, new LinearLayout.LayoutParams(-1, -2));
        }
        Button settings = compactButton("运行与设置  ›", theme.secondary(), 0, () -> {
            dialog.dismiss();
            navigate(Page.HOME);
        });
        settings.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        panel.addView(settings, new LinearLayout.LayoutParams(-1, -2));
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(true);
        var window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.START | Gravity.TOP);
        window.setDimAmount(0.35f);
        window.setWindowAnimations(0);
        dialog.show();
        var bounds = getWindowManager().getCurrentWindowMetrics().getBounds();
        window.setLayout(Math.min(dp(328), Math.round(bounds.width() * .86f)), -1);
    }

    private void openConversation(String id) {
        var host = HostService.running;
        var history = ChatHistory.get(this);
        if (host != null && host.taskBusy) { toast("请先停止当前任务"); return; }
        boolean changed = host != null ? host.openConversation(id)
                : id == null ? history.createSession() : history.selectSession(id);
        if (changed) render(Page.TASK);
    }

    private void showModels() {
        var host = HostService.running;
        var history = ChatHistory.get(this);
        if (host == null || !host.isLinked() || !host.loggedIn || host.taskBusy || history.sessionId() == null) return;
        String owner = history.owner();
        String session = history.sessionId();
        var dialog = new Dialog(this);
        var sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(20), dp(16), dp(20), dp(16));
        sheet.setBackground(WorkTheme.shape(this, theme.elevated(), 28, theme.border()));
        var header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        var title = label("选择模型", 23, theme.text());
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setAccessibilityHeading(true);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(compactButton("刷新", theme.chatAccent(), theme.chatSurface(), () -> {
            dialog.dismiss();
            showModels();
        }));
        chatIcon(header, REMOVE, "关闭模型选择", theme.secondary(), false, dialog::dismiss);
        sheet.addView(header);
        var choices = new LinearLayout(this);
        choices.setOrientation(LinearLayout.VERTICAL);
        var scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(choices);
        sheet.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        choices.addView(label("正在读取可用模型…", 15, theme.secondary()),
                new LinearLayout.LayoutParams(-1, dp(76)));
        dialog.setContentView(sheet);
        var window = dialog.getWindow();
        if (window == null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        sheet.setOnApplyWindowInsetsListener((view, insets) -> {
            int bottom = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
            view.setPadding(dp(20), dp(16), dp(20), dp(16) + bottom);
            return insets;
        });
        dialog.show();
        window.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels, dp(560)), -2);
        Runnable failure = () -> {
            if (!dialog.isShowing() || isFinishing() || isDestroyed()) return;
            choices.removeAllViews();
            choices.addView(compactButton("重新读取模型  ↻", theme.chatAccent(), theme.chatSurface(), () -> {
                dialog.dismiss();
                showModels();
            }), new LinearLayout.LayoutParams(-1, -2));
        };
        main.postDelayed(failure, 19_000);
        dialog.setOnDismissListener(ignored -> main.removeCallbacks(failure));
        host.fetchModels(options -> {
            if (!dialog.isShowing() || isFinishing() || isDestroyed()) return;
            main.removeCallbacks(failure);
            if (options.isEmpty()) { failure.run(); return; }
            if (!owner.equals(history.owner()) || !session.equals(history.sessionId()) || host.taskBusy) { dialog.dismiss(); return; }
            String current = history.selectedModel();
            choices.removeAllViews();
            var source = label("Codex " + HostService.EXPECTED_VERSION + "  ·  " + options.size()
                    + " 个可选模型  ·  " + new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT)
                    .format(new java.util.Date()) + " 读取", 13, theme.secondary());
            source.setPadding(0, dp(8), 0, dp(10));
            choices.addView(source);
            if (host.missingChoice()) choices.addView(label("原选择 " + current + " 已不在列表。请选择后再发送，草稿已保留。", 14, theme.text()));
            var recommended = options.stream().filter(HostService.ModelOption::recommended).findFirst();
            if (recommended.isPresent()) {
                var follow = compactButton("跟随默认模型" + (current.isEmpty() ? "  ✓" : ""), theme.chatAccent(), theme.chatSurface(), () -> {
                    if (HostService.running == host && host.isLinked() && host.loggedIn && !host.taskBusy
                            && owner.equals(history.owner()) && session.equals(history.sessionId())) {
                        history.chooseModel("");
                        update();
                    }
                    dialog.dismiss();
                });
                follow.setFilterTouchesWhenObscured(true);
                follow.setMinimumHeight(dp(48));
                choices.addView(follow, new LinearLayout.LayoutParams(-1,-2));
            }
            for (var option : options) {
                boolean selected = option.id().equals(current);
                var row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(62));
                row.setPaddingRelative(dp(14), dp(9), dp(14), dp(9));
                row.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.border()),
                        WorkTheme.shape(this, selected ? theme.chatSurface() : theme.elevated(), 16, 0), null));
                var copy = new LinearLayout(this);
                copy.setOrientation(LinearLayout.VERTICAL);
                TextView name = label(safeLabel(option.label()), 16, selected ? theme.chatAccent() : theme.text());
                name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                copy.addView(name);
                String description = option.description().strip();
                if (!description.isEmpty() || option.recommended()) {
                    String details = (option.recommended() ? "默认模型" + (description.isEmpty() ? "" : " · ") : "") + description;
                    var detail = label(details.substring(0, Math.min(details.length(), 260)), 13, theme.secondary());
                    detail.setMaxLines(2);
                    detail.setEllipsize(TextUtils.TruncateAt.END);
                    copy.addView(detail);
                }
                row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
                if (selected) row.addView(label("✓", 20, theme.chatAccent()));
                row.setFocusable(true);
                row.setFilterTouchesWhenObscured(true);
                row.setContentDescription(name.getText() + (option.recommended() ? "，默认模型" : "") + (selected ? "，已选中" : ""));
                row.setOnClickListener(tapped -> {
                    if (HostService.running == host && host.isLinked() && host.loggedIn && owner.equals(history.owner()) && session.equals(history.sessionId()) && !host.taskBusy) {
                        history.chooseModel(option.id());
                        update();
                    }
                    dialog.dismiss();
                });
                var layout = new LinearLayout.LayoutParams(-1, -2);
                layout.topMargin = dp(4);
                choices.addView(row, layout);
            }
            scroll.post(() -> {
                if (!dialog.isShowing()) return;
                int maximum = getResources().getDisplayMetrics().heightPixels / 2;
                if (choices.getHeight() > maximum) {
                    var layout = (LinearLayout.LayoutParams) scroll.getLayoutParams();
                    layout.height = maximum;
                    scroll.setLayoutParams(layout);
                }
            });
        }, failure);
    }

    private void showTaskModes() {
        var history = ChatHistory.get(this);
        String owner = history.owner();
        String session = history.sessionId();
        var host = HostService.running;
        var builder = new AlertDialog.Builder(this).setTitle("消息模式")
                .setNegativeButton("关闭", null);
        if (host != null && host.taskBusy) builder.setMessage("当前任务正在运行。暂停会撤销待批准的手机操作。");
        else if (session == null) builder.setMessage("连接 ChatGPT 后可切换消息模式。");
        else builder.setSingleChoiceItems(new String[]{"聊天", "手机操作", "自主任务"}, history.autonomous() ? 2 : history.phoneMode() ? 1 : 0, (dialog, which) -> {
                    dialog.dismiss();
                    if (!chatSettingsAvailable() || !java.util.Objects.equals(owner, history.owner()) || !session.equals(history.sessionId())) return;
                    allowScreenOnce = false;
                    if (which == 2 && !history.autonomous()) {
                        var consent = new AlertDialog.Builder(this).setTitle("自主任务")
                                .setMessage("默认仅直读，不打开应用。Codex 可组合使用已授权的系统数据、日历、联系人查询和文件信息。结果可能进入本次 OpenAI 会话。\n\n点「工作区」可在当前对话启用 Python、文档制作及公开网页查询。\n\n确实需要跨应用操作时，点「仅直读」单独允许本次使用界面。")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("使用自主任务", (d, w) -> {
                                    if (chatSettingsAvailable() && java.util.Objects.equals(owner, history.owner())
                                            && java.util.Objects.equals(session, history.sessionId())) {
                                        history.setMode(true, true);
                                        update();
                                    }
                                }).create();
                        consent.setOnShowListener(d -> consent.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
                        consent.show();
                        return;
                    }
                    history.setMode(which != 0, which == 2);
                    update();
                });
        if (host == null || !host.taskBusy)
            builder.setPositiveButton("存储与文件盘点", (dialog, which) -> navigate(Page.STORAGE));
        if (host != null && host.isLinked()) builder.setNeutralButton(host.isPaused() ? "恢复操控" : "暂停操控", (dialog, which) -> {
            if (HostService.running == host) host.setPaused(!host.isPaused());
            update();
        });
        builder.show();
    }

    private boolean chatSettingsAvailable() {
        var host = HostService.running;
        return ChatHistory.get(this).sessionId() != null && (host == null || !host.taskBusy);
    }

    private void showTargets() {
        if (chatSettingsAvailable()) openAppsForTask();
    }

    private void openAppsForTask() {
        installedApps = null;
        navigate(Page.APPS);
    }

    private void directPermission(String tool, String label, int code) {
        boolean on = DirectData.enabled(this, tool);
        var toggle = button(body, label + (on ? " · 已开启" : " · 未开启"), false, () -> {
            if (DirectData.enabled(this, tool)) {
                setDirectPermission(tool, false);
                return;
            }
            var dialog = new AlertDialog.Builder(this).setTitle(label)
                    .setMessage((code == 83 ? "仅返回可见日历的标题、起止时间和全天标记。" : "仅按姓名查询显示名和是否有号码，不返回电话号码。")
                            + "仅供你发起的自主任务使用，结果可能进入本次 OpenAI 会话。可随时在这里关闭共享。")
                    .setNegativeButton("取消", null).setPositiveButton("开启共享", (d, w) -> {
                        String permission = DirectData.permission(tool);
                        if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
                            setDirectPermission(tool, true);
                        else requestPermissions(new String[]{permission}, code);
                    }).create();
            dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
            dialog.show();
        });
        toggle.setFilterTouchesWhenObscured(true);
    }

    private void setDirectPermission(String tool, boolean enabled) {
        Policy.prefs(this).edit().putBoolean(tool, enabled).commit();
        if (HostService.running != null) HostService.running.policyChanged();
        if (page == Page.PERMISSIONS) render(Page.PERMISSIONS);
    }

    private void permissions() {
        title("设置");
        String preference = Policy.prefs(this).getString("theme", "system");
        String[] labels = {"跟随系统", "浅色", "深色"};
        int selected = "dark".equals(preference) ? 2 : "light".equals(preference) ? 1 : 0;
        button(body, "外观 · " + labels[selected], false, () -> new AlertDialog.Builder(this)
                .setTitle("外观").setSingleChoiceItems(labels, selected, (dialog, choice) -> {
                    dialog.dismiss();
                    if (choice != selected) {
                        Policy.prefs(this).edit().putString("theme", new String[]{"system", "light", "dark"}[choice]).apply();
                        recreate();
                    }
                }).setNegativeButton("取消", null).show());
        gap(16);
        paragraph("无障碍可读取已授权的页面，页面内容可能进入本次 OpenAI 会话。手机会自动处理明确的低风险操作。删除、发送消息、付款、账号权限、截图和无法识别的操作仍要批准。");
        addAllAppsButton();
        CheckBox confirm = new CheckBox(this);
        confirm.setMinHeight(dp(48));
        confirm.setText("所有写操作都先确认");
        confirm.setChecked(!Policy.automaticLowRisk(this));
        body.addView(confirm);
        confirm.setOnCheckedChangeListener((v, checked) -> {
            Policy.prefs(this).edit().putBoolean("confirm_every_action", checked).apply();
            var current = HostService.running;
            if (current != null) current.policyChanged();
        });
        button(body, "打开 Android 无障碍设置", true, () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button(body, "通知与实时进度", false, this::notificationSettings);
        CheckBox shareState = new CheckBox(this);
        shareState.setMinHeight(dp(48));
        shareState.setText("允许手机任务读取系统状态");
        shareState.setFilterTouchesWhenObscured(true);
        shareState.setChecked(DeviceState.shared(this));
        body.addView(shareState);
        shareState.setOnCheckedChangeListener((v, enabled) -> {
            Policy.prefs(this).edit().putBoolean(DeviceState.GRANT, enabled).apply();
            var current = HostService.running;
            if (current != null && !enabled) current.policyChanged();
        });
        paragraph("仅本机手机任务可按需查询网络、电量、内存、存储、系统版本、Lite 连接及已授权前台应用。结果会进入本次 OpenAI 会话。关闭后仍在本机检查联网条件。");
        directPermission(DirectData.AGENDA, "直读日程", 83);
        directPermission(DirectData.CONTACT, "按姓名查联系人", 84);
        button(body, "存储与文件盘点", false, () -> navigate(Page.STORAGE));
        CheckBox taskHaptics = new CheckBox(this);
        taskHaptics.setMinHeight(dp(48));
        taskHaptics.setText("手机任务轻振提醒");
        taskHaptics.setChecked(Policy.taskHaptics(this));
        body.addView(taskHaptics);
        taskHaptics.setOnCheckedChangeListener((v, checked) ->
                Policy.prefs(this).edit().putBoolean("task_haptics", checked).apply());
        paragraph("系统静音可能拦截轻振。待确认时也会显示面板和通知。");
        button(body, "切换应用时掉线？检查后台运行", false, this::backgroundHelp);
        var host = HostService.running;
        if (host != null) {
            CheckBox pause = new CheckBox(this);
            pause.setMinHeight(dp(48));
            pause.setText("暂停手机操控");
            pause.setChecked(host.isPaused());
            body.addView(pause);
            pause.setOnCheckedChangeListener((v, checked) -> {
                if (HostService.running != null) HostService.running.setPaused(checked);
            });
        }
        CheckBox boot = new CheckBox(this);
        boot.setMinHeight(dp(48));
        boot.setText("手机重启后预备连接，打开应用时自动接通");
        boot.setChecked(Policy.prefs(this).getBoolean("boot", false));
        body.addView(boot);
        boot.setOnCheckedChangeListener((v, checked) -> Policy.prefs(this).edit().putBoolean("boot", checked).apply());
        button(body, "管理允许操控的应用", false, () -> navigate(Page.APPS));
    }

    private void shareFiles(boolean on) {
        Policy.prefs(this).edit().putBoolean(SharedFiles.PREF,on).commit();
        if (HostService.running != null) HostService.running.policyChanged();
        if (page == Page.STORAGE) render(Page.STORAGE);
    }

    private void fileAccessSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException unavailable) {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); }
            catch (RuntimeException blocked) {
                pendingAllFiles = false;
                toast("请在 Android 设置中搜索「所有文件访问权限」。");
            }
        }
    }

    private void fileSharing() {
        if (SharedFiles.enabled(this)) { shareFiles(false); return; }
        var dialog = new AlertDialog.Builder(this).setTitle("开启所有文件直读？")
                .setMessage("本机自主任务可以在共享存储和已挂载的存储卡中搜索，读取相关文件内容、图片和 PDF。文件名和内容可能进入 OpenAI 对话。\n\nAndroid 的所有文件访问权限包含写入能力。Lite 的文件工具只读，不提供修改或删除。请先移出不希望共享的敏感文件。")
                .setNegativeButton("取消", null).setPositiveButton("允许文件直读", (d, w) -> {
                    if (android.os.Environment.isExternalStorageManager()) shareFiles(true);
                    else { pendingAllFiles = true; fileAccessSettings(); }
                }).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
        dialog.show();
    }

    private void storageSettings() {
        title("存储与文件盘点");
        boolean shared = SharedFiles.enabled(this);
        paragraph("自主任务 · 所有文件直读" + (shared ? "已开启" : "未开启")
                + "。可直接搜索共享存储，按需读取文本、文档和图片，无需打开文件管理器。");
        button(body, shared ? "关闭所有文件直读" : "开启所有文件直读", !shared,
                this::fileSharing).setFilterTouchesWhenObscured(true);
        if (android.os.Environment.isExternalStorageManager())
            button(body, "管理 Android 所有文件权限", false, this::fileAccessSettings);
        paragraph("关闭直读会立即停止文件工具访问。要撤销系统权限，请进入上方系统设置。应用私有目录及凭据文件不在读取范围。");
        gap(16);
        paragraph("手机操作模式可以直接读取存储容量和授权应用清单。应用占用及最近使用需要 Android 的使用情况访问。查询结果可能进入本次 OpenAI 会话。");
        boolean usage = StorageInspection.usageAllowed(this);
        button(body, usage ? "使用情况访问 · 已开启" : "打开使用情况访问设置", false, () -> {
            try { startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
            catch (android.content.ActivityNotFoundException unavailable) { toast("请在系统设置中搜索「使用情况访问」。"); }
        });
        gap(12);
        paragraph("也可单独授权一个文件夹，仅盘点文件名、大小和修改时间。此授权与所有文件直读分别管理。");
        boolean selected = StorageInspection.folder(this) != null;
        button(body, selected ? "更换授权文件夹" : "选择要盘点的文件夹", false, () -> {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                            android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:"))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            try { startActivityForResult(intent, PICK_INSPECTION_FOLDER); }
            catch (android.content.ActivityNotFoundException unavailable) { toast("系统文件选择器不可用。"); }
        });
        if (selected) button(body, "撤销文件夹访问", false, () -> {
            StorageInspection.forgetFolder(this);
            var host = HostService.running;
            if (host != null) host.policyChanged();
            render(Page.STORAGE);
        });
    }

    private void notificationSettings() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !Policy.prefs(this).getBoolean("asked_task_notifications", false)) {
            Policy.prefs(this).edit().putBoolean("asked_task_notifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 82);
            return;
        }
        new AlertDialog.Builder(this).setTitle("通知与实时进度")
                .setMessage("任务运行时可在通知栏查看步骤和确认提示。若系统支持实时更新，会显示在状态栏。请在系统通知设置中允许通知和可用的实时更新选项。")
                .setPositiveButton("打开通知设置", (dialog, which) ->
                        startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName())))
                .setNegativeButton("关闭", null).show();
    }

    private void backgroundHelp() {
        new AlertDialog.Builder(this).setTitle("检查后台运行")
                .setMessage("切到目标应用后，Lite 和 Termux 都需要在后台运行。荣耀手机可在系统设置搜索「应用启动管理」，分别为两者关闭自动管理，再开启「允许后台活动」。已出现后台启动限制时，点中断通知回到 Lite 重新接通。")
                .setPositiveButton("Termux 应用信息", (dialog, which) -> applicationSettings(Termux.PKG))
                .setNeutralButton("Lite 应用信息", (dialog, which) -> applicationSettings(getPackageName()))
                .setNegativeButton("关闭", null).show();
    }

    private void applicationSettings(String pkg) {
        try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))); }
        catch (android.content.ActivityNotFoundException unavailable) { toast("请在系统设置搜索「应用启动管理」。"); }
    }

    private void apps() {
        title(choosingTaskApp() ? "选择目标应用" : "允许操控的应用");
        addAllAppsButton();
        if (choosingTaskApp() && allAppsAvailable()) {
            button(body, "让 Codex 按任务选择应用", true, this::chooseAnyApp);
        }
        info = label("", 14, theme.secondary());
        body.addView(info);
        appSearch = new EditText(this);
        appSearch.setSingleLine(true);
        appSearch.setHint("搜索应用名称或包名");
        styleEditor(appSearch);
        appSearch.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        onTextChanged(appSearch, this::filterApps);
        body.addView(appSearch);
        appChoices = new LinearLayout(this);
        appChoices.setOrientation(LinearLayout.VERTICAL);
        body.addView(appChoices);
        filterApps();
    }

    private void addAllAppsButton() {
        boolean enabled = Policy.allApps(this);
        Button all = button(body, enabled ? "关闭所有应用授权" : "允许操控所有普通应用",
                false, () -> {
                    if (Policy.allApps(this)) {
                        changeAllApps(false);
                        return;
                    }
                    var dialog = new AlertDialog.Builder(this).setTitle("允许操控所有普通应用")
                            .setMessage("你发起本机手机任务时，Codex 可以打开、读取和操作当前 Android 空间中的可启动应用。已授权的页面内容可能进入本次 OpenAI 会话。发送、删除、付款、修改权限等仍需你确认。系统设置和受保护界面仍由 Android 管理。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("开启一次授权", (d, w) -> changeAllApps(true)).create();
                    dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true));
                    dialog.show();
                });
        all.setFilterTouchesWhenObscured(true);
    }

    private boolean allAppsAvailable() {
        var host = HostService.running;
        return host != null && host.canUseAllApps();
    }

    private void changeAllApps(boolean enabled) {
        Policy.prefs(this).edit().putBoolean("allow_all_apps", enabled).commit();
        var host = HostService.running;
        if (host != null) host.appScopeChanged();
        var history = ChatHistory.get(this);
        if (enabled && allAppsAvailable() && chatSettingsAvailable() && history.phoneMode() && !history.autonomous()) {
            if (choosingTaskApp()) { chooseAnyApp(); return; }
            if (history.phoneTask() == null) history.chooseTarget(null);
        }
        render(page);
    }

    private void chooseAnyApp() {
        if (!chatSettingsAvailable() || !allAppsAvailable()) return;
        ChatHistory.get(this).chooseTarget(null);
        navigateBack();
    }

    private List<Policy.App> installedApps() {
        if (installedApps == null) installedApps = Policy.apps(this);
        return installedApps;
    }

    private long allowedAppCount(Set<String> allowed) {
        if (allowed.isEmpty()) return 0;
        return installedApps().stream().filter(app -> allowed.contains(app.pkg())).count();
    }

    private void filterApps() {
        String query = appSearch.getText().toString().strip().toLowerCase(Locale.ROOT);
        Set<String> allowed = Policy.allowlist(this);
        boolean global = allAppsAvailable();
        set(info, global ? (choosingTaskApp() ? "可直接选择任一普通应用" : "已开启所有普通应用授权。下方保留逐个授权清单。")
                : "已单独授权 " + allowedAppCount(allowed) + " 个应用");
        appChoices.removeAllViews();
        var apps = installedApps().stream().filter(app -> app.label().toLowerCase(Locale.ROOT).contains(query)
                        || app.pkg().toLowerCase(Locale.ROOT).contains(query))
                .sorted(java.util.Comparator.comparing(app -> !allowed.contains(app.pkg())))
                .collect(java.util.stream.Collectors.toList());
        for (Policy.App app : apps) {
            if (choosingTaskApp()) {
                boolean authorized = global || allowed.contains(app.pkg());
                boolean current = app.pkg().equals(ChatHistory.get(this).targetApp());
                String status = current && authorized ? " · 当前目标" : authorized ? "" : " · 授权后选择";
                Button choice = compactButton(safeLabel(app.label()) + status + "\n" + app.pkg(),
                        authorized ? theme.text() : theme.secondary(), current ? theme.chatSurface() : 0,
                        () -> pickTarget(app));
                choice.setSingleLine(false);
                choice.setMaxLines(2);
                choice.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                appChoices.addView(choice, new LinearLayout.LayoutParams(-1, -2));
                continue;
            }
            CheckBox choice = new CheckBox(this);
            choice.setMinHeight(dp(48));
            choice.setText(safeLabel(app.label()) + "\n" + app.pkg());
            choice.setChecked(allowed.contains(app.pkg()));
            choice.setFilterTouchesWhenObscured(true);
            appChoices.addView(choice);
            choice.setOnCheckedChangeListener((v, checked) -> {
                Set<String> list = new HashSet<>(Policy.allowlist(this));
                if (checked) list.add(app.pkg()); else list.remove(app.pkg());
                Policy.prefs(this).edit().putStringSet("apps", list).commit();
                if (HostService.running != null) HostService.running.policyChanged();
                if (!global) set(info, "已单独授权 " + allowedAppCount(list) + " 个应用");
            });
        }
        if (apps.isEmpty()) appChoices.addView(label(query.isEmpty() ? "当前空间没有可选的应用" : "当前空间找不到匹配的应用", 14, theme.secondary()));
    }

    private void pickTarget(Policy.App app) {
        if (!chatSettingsAvailable()) return;
        var history = ChatHistory.get(this);
        String owner = history.owner();
        String session = history.sessionId();
        boolean global = allAppsAvailable();
        Runnable select = () -> {
            if (!chatSettingsAvailable() || !owner.equals(history.owner()) || !session.equals(history.sessionId())) return;
            if (getPackageManager().getLaunchIntentForPackage(app.pkg()) == null) {
                toast("Android 未提供这个应用的启动入口。请刷新列表。");
                return;
            }
            Set<String> allowed = Policy.allowlist(this);
            if (!global && allowed.add(app.pkg())) {
                Policy.prefs(this).edit().putStringSet("apps", allowed).apply();
                withHost(HostService::policyChanged);
            }
            history.chooseTarget(app.pkg());
            navigateBack();
        };
        if (global || Policy.allowed(this, app.pkg())) select.run();
        else new AlertDialog.Builder(this).setTitle("授权「" + safeLabel(app.label()) + "」")
                .setMessage(app.pkg() + "\n\n手机任务可读取这个应用的页面并自动执行可识别的低风险操作。发送消息等重要操作仍需你确认。")
                .setNegativeButton("取消", null).setPositiveButton("授权并选择", (dialog, button) -> select.run()).show();
    }

    private static void onTextChanged(EditText field, Runnable action) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { action.run(); }
        });
    }

    private static String safeLabel(String name) { return Policy.displayLabel(name); }

    private void logs() {
        title("日志");
        paragraph("保留最近的生命周期、错误类别和工具结果状态。");
        button(body, "复制运行诊断", false, () -> {
            String log = Audit.read(this);
            if (log.isEmpty()) { toast("暂无运行诊断"); return; }
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Codex Phone Lite 运行诊断", log));
            toast("运行诊断已复制");
        });
        button(body, "清空日志", false, () ->
                getSharedPreferences("audit", MODE_PRIVATE).edit().remove("log").apply());
        output = label("", 13, theme.secondary());
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextIsSelectable(true);
        body.addView(output);
    }

    private void configureTermux() {
        if (!termuxAvailable() || !Termux.permitted(this)) { update(); return; }
        var open = getPackageManager().getLaunchIntentForPackage(Termux.PKG);
        if (open == null) { toast("请先安装 Termux"); return; }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Termux 设置", TERMUX_ONE_LINE));
        try {
            startActivity(open);
            verifyTermuxOnReturn = true;
            toast("在 Termux 粘贴并执行一次，返回后会自动继续安装。");
        } catch (RuntimeException unavailable) { toast("命令已复制。请手动打开 Termux 后粘贴执行。"); }
    }

    private void continueSetup() {
        if (!termuxAvailable()) { openUrl(Uri.parse(Termux.RELEASES)); return; }
        if (needsPermissionSettings()) {
            openPermissionSettings();
            return;
        }
        if (Termux.permitted(this) && externalSetupRequired()) { configureTermux(); return; }
        if (runtimeReady() && Termux.permitted(this)) { goHomeAndStart(); return; }
        startAfterInstall = true;
        prepare("init");
    }

    private boolean runtimeReady() {
        return HostService.EXPECTED_VERSION.equals(Policy.prefs(this).getString("runtime", ""));
    }

    private boolean externalSetupRequired() {
        return "external".equals(Policy.prefs(this).getString("setup_stage", ""));
    }

    private boolean termuxAvailable() { return termux != null && termux.supportsCommands(); }

    private boolean needsPermissionSettings() {
        return termuxAvailable() && !Termux.permitted(this)
                && Policy.prefs(this).getLong("termux_denied_install", -1) == termux.installedAt()
                && !shouldShowRequestPermissionRationale(Termux.PERMISSION);
    }

    private void openPermissionSettings() {
        Intent settings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(settings);
            verifyPermissionOnReturn = true;
        } catch (RuntimeException unavailable) { toast("请在系统设置中打开 Codex Phone Lite 的应用权限。"); }
    }

    private void goHomeAndStart() {
        startAfterInstall = false;
        navigateBack();
        connectOnEntry();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] result) {
        super.onRequestPermissionsResult(request, permissions, result);
        if (request == 83 || request == 84) {
            boolean granted = result.length > 0 && result[0] == PackageManager.PERMISSION_GRANTED;
            setDirectPermission(request == 83 ? DirectData.AGENDA : DirectData.CONTACT, granted);
            if (!granted) toast("未授权。需要时可在 Android 应用权限中开启。");
            return;
        }
        if (request == 82 && result.length > 0 && result[0] == PackageManager.PERMISSION_GRANTED) {
            var host = HostService.running;
            if (host != null) host.refreshNotifications();
        }
        if (request != 81) return;
        String mode = pendingTermuxMode;
        pendingTermuxMode = null;
        if (mode == null) return;
        if (Termux.permitted(this)) {
            Policy.prefs(this).edit().remove("termux_denied_install").apply();
            main.post(() -> prepare(mode));
        } else {
            startAfterInstall = false;
            if (result.length != 0 && termuxAvailable())
                Policy.prefs(this).edit().putLong("termux_denied_install", termux.installedAt()).apply();
        }
        update();
    }

    private void prepare(String mode) {
        if (!termuxAvailable()) { toast("请先安装支持接入的 Termux"); return; }
        if (!Termux.permitted(this)) {
            if (needsPermissionSettings()) { openPermissionSettings(); return; }
            pendingTermuxMode = mode;
            requestPermissions(new String[]{Termux.PERMISSION}, 81);
            return;
        }
        if ("init".equals(mode) && HostService.running != null) {
            toast("请先停止服务，再安装或修复运行环境。"); return;
        }
        if (TermuxResult.isInitializing(this)) {
            toast("初始化正在运行"); return;
        }
        try {
            long attempt = mode.equals("init") ? TermuxResult.beginInit(this) : -1;
            Policy.prefs(this).edit().putString("setup_result", mode.equals("init") ? "正在等待 Termux 开始安装" : "正在检测")
                    .remove("setup_stage").apply();
            Termux.dispatch(this, mode, "0", "", attempt);
        } catch (IOException | RuntimeException error) {
            if (mode.equals("init")) { TermuxResult.endInit(this); startAfterInstall = false; }
            Policy.prefs(this).edit().putString("setup_result", "Termux 未能启动。请检查应用接入权限后重试。").apply();
            Audit.add(this, "TERMUX_SETUP_DISPATCH_FAILED");
            toast("Termux 无法启动。请核对应用版本、权限和设置。");
        }
    }

    private enum Next { SETUP, RECONNECT, OPEN_TERMUX, WAIT, LOGIN, ACCESS, ALLOWLIST, RESUME, TARGET, LOCAL, TASK }

    private boolean canConnect() {
        return runtimeReady() && termuxAvailable() && Termux.permitted(this) && !TermuxResult.isInitializing(this);
    }

    private Next nextStep(HostService host) {
        if (!runtimeReady() || !termuxAvailable() || !Termux.permitted(this)) return Next.SETUP;
        if (host == null) return hostStartPending || !resumed ? Next.WAIT : Next.RECONNECT;
        if (!host.isLinked()) return host.isStarting() ? Next.WAIT : Termux.stopped(this) ? Next.OPEN_TERMUX : Next.RECONNECT;
        if (host.account.equals("检查中")) return Next.WAIT;
        if (!host.loggedIn) return Next.LOGIN;
        return Next.TASK;
    }

    private Next taskStep(HostService host) {
        Next connection = nextStep(host);
        if (connection != Next.TASK) return connection;
        var history = ChatHistory.get(this);
        if (!history.phoneMode()) return Next.TASK;
        if (history.autonomous()) {
            if (host.isPaused()) return Next.RESUME;
            return host.localTaskReady() ? Next.TASK : Next.LOCAL;
        }
        if (PhoneAccess.connected == null) return Next.ACCESS;
        Set<String> allowed = Policy.allowlist(this);
        String target = history.targetApp();
        boolean all = host.canUseAllApps();
        if ((!all && allowedAppCount(allowed) == 0)
                || (target != null && ((!all && !allowed.contains(target))
                || installedApps().stream().noneMatch(app -> target.equals(app.pkg()))))) return Next.ALLOWLIST;
        if (host.isPaused()) return Next.RESUME;
        return target == null && !all ? Next.TARGET : Next.TASK;
    }

    private void takeNextStep() {
        HostService host = HostService.running;
        takeStep(nextStep(host), host);
    }

    private void takeStep(Next step, HostService host) {
        switch (step) {
            case SETUP -> navigate(Page.SETUP);
            case RECONNECT -> connectOnEntry();
            case OPEN_TERMUX -> {
                Intent open = getPackageManager().getLaunchIntentForPackage(Termux.PKG);
                try {
                    if (open == null) toast("请从桌面打开 Termux，然后返回本应用。");
                    else startActivity(open);
                } catch (RuntimeException unavailable) { toast("请从桌面打开 Termux，然后返回本应用。"); }
            }
            case WAIT -> {}
            case LOGIN -> {
                returnAfterLogin = true;
                navigate(Page.ACCOUNT);
                host.login();
            }
            case ACCESS -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            case ALLOWLIST -> openAppsForTask();
            case RESUME -> host.setPaused(false);
            case LOCAL -> navigate(Page.REMOTE);
            case TARGET -> showTargets();
            case TASK -> navigate(Page.TASK);
        }
    }

    private static String stepLabel(Next step) {
        return switch (step) {
            case SETUP -> "配置运行环境";
            case RECONNECT -> "重新连接";
            case OPEN_TERMUX -> "打开 Termux 后返回";
            case WAIT -> "正在连接 Codex";
            case LOGIN -> "连接 ChatGPT";
            case ACCESS -> "开启无障碍权限";
            case ALLOWLIST -> "选择允许操控的应用";
            case RESUME -> "恢复手机操控";
            case LOCAL -> "自主任务需要关闭 Remote";
            case TARGET -> "选择目标应用";
            case TASK -> "进入对话";
        };
    }

    private void connectOnEntry() {
        if (!canConnect()) return;
        var host = HostService.running;
        if (host != null) {
            hostStartPending = false;
            host.onVisible();
            update();
            return;
        }
        if (hostStartPending) return;
        hostStartPending = true;
        try {
            startForegroundService(new Intent(this, HostService.class).setAction(HostService.START));
            main.postDelayed(() -> {
                if (!hostStartPending) return;
                hostStartPending = false;
                update();
            }, 4000);
        } catch (RuntimeException error) {
            hostStartPending = false;
            Audit.add(this, "ANDROID_HOST_START_REJECTED");
            toast("Android 暂时未能连接本机服务。");
        }
        update();
    }

    private void stopHost(boolean danger) {
        if (HostService.running != null) {
            startService(new Intent(this, HostService.class).setAction(danger ? HostService.EMERGENCY : HostService.STOP));
        } else if (danger) {
            Policy.prefs(this).edit().putBoolean("boot", false).apply();
        }
    }

    private void withHost(java.util.function.Consumer<HostService> action) {
        var host = HostService.running;
        if (host == null || !host.isLinked()) { toast("Codex 尚未连接"); return; }
        action.accept(host);
        update();
    }

    private void openUrl(Uri url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE)); }
        catch (RuntimeException error) { toast("没有可用浏览器"); }
    }

    private void checkUpdates() {
        if (checkingUpdates) return;
        checkingUpdates = true;
        latestVersion = "正在检查官方发布";
        new Thread(() -> {
            String result;
            javax.net.ssl.HttpsURLConnection connection = null;
            try {
                var url = new java.net.URL("https://api.github.com/repos/openai/codex/releases/latest");
                connection = (javax.net.ssl.HttpsURLConnection) url.openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(7000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "Codex-Phone-Lite/0.6.0");
                if (connection.getResponseCode() != 200) throw new IOException("Release status unavailable");
                try (var input = connection.getInputStream()) {
                    byte[] response = input.readNBytes(1024 * 1024 + 1);
                    if (response.length > 1024 * 1024) throw new IOException("Release metadata exceeds limit");
                    String tag = new org.json.JSONObject(J.utf8(response)).optString("tag_name");
                    if (!tag.matches("rust-v[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IOException("Unknown release tag");
                    result = "官方稳定版 " + tag.substring(6) + (HostService.EXPECTED_VERSION.equals(tag.substring(6)) ? " · 与此版本一致" : " · 请检查 Lite 更新");
                }
            } catch (Exception unavailable) {
                result = "检查官方版本失败，请在联网后重试";
            } finally {
                if (connection != null) connection.disconnect();
            }
            String status = result;
            main.post(() -> {
                checkingUpdates = false;
                latestVersion = status;
                update();
            });
        }, "codex-release-check").start();
    }

    private void update() {
        var host = HostService.running;
        if (host != null) hostStartPending = false;
        long now = SystemClock.elapsedRealtime();
        boolean activeCode = page == Page.ACCOUNT && host != null && host.loginCode != null && host.loginUntil > now;
        boolean activePair = page == Page.REMOTE && host != null && host.pairCode != null && host.pairUntil > now;
        updateScreenshotPolicy(activeCode || activePair);
        switch (page) {
            case HOME -> {
                set(codex, (host == null ? "已停止" : host.state) + "  ›");
                set(account, (host == null ? "启动后检测" : host.account) + "  ›");
                set(mcp, host == null || !host.isMcpUp() ? "已停止" : host.isPaused() ? "监听中 · 操控暂停" : "仅本机回环");
                set(access, (PhoneAccess.connected == null ? "未开启" : "已开启") + "  ›");
                set(remote, (host == null ? "关闭" : host.remote) + "  ›");
                Next step = nextStep(host);
                set(start, stepLabel(step));
                start.setEnabled(step != Next.WAIT);
                stop.setEnabled(host != null);
            }
            case SETUP -> updateSetup();
            case ACCOUNT -> {
                if (resumed && returnAfterLogin && host != null && host.loggedIn) {
                    if (backStack.peekLast() == Page.TASK) navigateBack();
                    else render(Page.TASK);
                    return;
                }
                set(info, host == null ? "请先启动服务" : activeCode ? host.account + "\n" + host.loginCode : host.account);
                browser.setEnabled(activeCode);
            }
            case REMOTE -> {
                set(info, host == null ? "请先启动服务" : host.remote + "\n" + host.remoteDetails
                        + (activePair ? "\n\n" + host.pairCode : ""));
                pair.setEnabled(host != null && host.remoteEnabled && host.remote.equals("已连接 OpenAI 中继"));
            }
            case TASK -> {
                ChatHistory history = ChatHistory.get(this);
                syncDraft(history);
                if (host != null && host.consumeSubmittedPageDraft(draft.strip())) prompt.setText("");
                Next step = taskStep(host);
                boolean busy = host != null && host.taskBusy;
                boolean stopping = host != null && host.isTaskInterruptPending();
                String selected = host != null && host.loggedIn ? host.nextModel() : history.selectedModel();
                String reported = history.model();
                boolean modelChanged = !selected.isEmpty() && !reported.isEmpty() && !reported.equals(selected);
                String status = "";
                if (busy || step == Next.WAIT || (host != null && host.restoringChat)) {
                    status = host == null ? "正在连接 Codex" : host.isLinked()
                            ? (host.restoringChat || busy ? host.taskStatus : host.account) : host.state;
                }
                else if (host != null && host.loggedIn && history.phoneMode() && host.route != DeviceState.Route.READY)
                    status = host.route.label + (host.route.canTry() ? "，可手动尝试发送" : "，恢复后请重新发送");
                else if (host != null && host.loggedIn && !host.network) status = "网络不可用，等待连接";
                int workAccess=Policy.prefs(this).getInt(Workshop.pref(history.owner(),history.sessionId()),0);
                if (history.autonomous() && !busy && step == Next.TASK && status.isEmpty() && workAccess!=0)
                    status=workAccess==2?"本会话可计算、生成文件和联网查询":"本会话可计算和生成文件 · 联网关闭";
                if (history.autonomous() && !busy && step == Next.TASK && status.isEmpty())
                    status = allowScreenOnce ? "本次允许操作已授权应用" : "不打开应用 · 点「仅直读」可允许本次使用界面";
                if (host != null && host.reconnectingWire) status = "正在恢复本机连接 · 保留当前任务";
                if (host != null && host.loggedIn && !busy && host.missingChoice()) status = "所选模型已不在列表 · 点击上方模型重新选择";
                else if (modelChanged) status += (status.isEmpty() ? "" : "  ·  ") + (busy ? "当前模型 " : "上次上报 ") + reported;
                set(info, status);
                info.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
                String shown = selected.isEmpty() ? reported : selected;
                boolean modelAvailable = host != null && host.isLinked() && !host.reconnectingWire && host.loggedIn && !busy && history.sessionId() != null;
                set(model, (shown.isEmpty() ? "Codex" : shown) + (modelAvailable ? "  ▾" : ""));
                model.setContentDescription(shown.isEmpty() ? "选择模型" : "选择模型，当前选择 " + shown);
                model.setEnabled(modelAvailable);
                conversations.setContentDescription("选择会话，当前 " + history.sessionTitle());
                boolean canEdit = history.sessionId() != null && !busy;
                newConversation.setEnabled(canEdit);
                targetButton.setEnabled(canEdit);
                modeButton.setEnabled(history.sessionId() != null || (host != null && host.isLinked()));
                modeButton.setContentDescription(history.autonomous() ? "消息模式，当前自主任务" : history.phoneMode() ? "消息模式，当前手机操作" : "消息模式，当前聊天");
                String target = history.targetApp();
                boolean needsRestore = host != null && (host.restoringChat || host.restoreFailed);
                boolean selectedTarget = history.phoneMode() && target != null;
                boolean broadTask = history.phoneMode() && target == null && host != null && host.canUseAllApps();
                var access = PhoneAccess.connected;
                boolean pickingPage = access != null && access.isPickingPage();
                boolean showPageTask = history.phoneMode() && !history.autonomous() && !busy && !readingAttachment && attachment == null
                        && (pickingPage || step == Next.TASK || step == Next.TARGET);
                targetControls.setVisibility(history.phoneMode() && (step == Next.TARGET || step == Next.TASK || busy)
                        ? View.VISIBLE : View.GONE);
                launchTarget.setVisibility(selectedTarget && !busy && !needsRestore && step == Next.TASK && draft.isBlank()
                        && !pickingPage ? View.VISIBLE : View.GONE);
                workButton.setVisibility(history.autonomous()?View.VISIBLE:View.GONE);
                workButton.setEnabled(canEdit);
                set(workButton,workAccess==0?"工作区":"工作区 ✓");
                pageTask.setVisibility((showPageTask || (history.autonomous() && !busy && host != null && !host.hasQueuedPhoneResume())) ? View.VISIBLE : View.GONE);
                set(pageTask, history.autonomous() ? (allowScreenOnce ? "本次可用界面" : workAccess==0?"仅直读":"不操作界面") : pickingPage ? "取消选页" : "查看当前页");
                if (history.phoneMode()) {
                    String label = target == null ? broadTask ? "手机操作 · 所有普通应用" : "选择目标应用"
                            : "手机操作 · " + installedApps().stream().filter(app -> target.equals(app.pkg()))
                            .map(app -> safeLabel(app.label())).findFirst().orElse("重新选择目标应用");
                    if (history.autonomous()) {
                        label = "自主任务";
                    }
                    set(targetButton, label + "  ⌄");
                    targetButton.setContentDescription(target == null ? label : "选择目标应用，当前 " + label + "，" + target);
                }
                timeline.update(history);
                set(emptyTitle, history.autonomous() ? "交给我什么任务？" : history.phoneMode() ? "想在手机上做什么？" : "今天想聊些什么？");
                emptyChat.setVisibility(timeline.getCount() == 0 ? View.VISIBLE : View.GONE);
                String hint = history.autonomous() ? "描述目标，我来选择工具" : history.phoneMode() ? "描述要完成的操作" : "发消息给 Codex";
                if (!hint.contentEquals(prompt.getHint())) prompt.setHint(hint);
                String tool = host == null ? null : host.approvalTool();
                if (tool != null) set(waitingApproval, ToolSpecs.label(tool) + " · 等待你在手机上确认");
                waitingApproval.setVisibility(tool == null ? View.GONE : View.VISIBLE);
                restoreActions.setVisibility(host != null && host.restoreFailed ? View.VISIBLE : View.GONE);
                boolean queued = host != null && host.hasQueuedPhoneResume();
                resumePhoneTask.setVisibility(host != null && (queued || host.canRequestPhoneResume()) ? View.VISIBLE : View.GONE);
                set(resumePhoneTask, queued ? host.resumeWait() + "，点此取消续做"
                        : history.autonomous() ? "核对进度并继续自主任务  ›" : "检查页面并继续上次任务  ›");
                boolean needsStep = !busy && !needsRestore && step != Next.TARGET && step != Next.WAIT && step != Next.TASK;
                prerequisite.setVisibility(needsStep ? View.VISIBLE : View.GONE);
                if (needsStep) set(prerequisite, stepLabel(step) + "  ›");
                send.show(busy ? STOP : SEND, busy ? stopping ? "正在中止" : "停止任务" : "发送");
                attach.setEnabled(!busy && !readingAttachment && history.sessionId() != null);
                attachmentBar.setVisibility(attachment != null || readingAttachment ? View.VISIBLE : View.GONE);
                set(attachmentName, readingAttachment ? "正在读取文件…" : attachment == null ? "" : attachment.name());
                send.setEnabled(busy ? !stopping : !readingAttachment && !needsRestore && step == Next.TASK && (history.phoneMode() || host.network) && !queued && !host.reconnectingWire
                        && history.owner() != null && (!draft.isBlank() || attachment != null));
            }
            case LOG -> set(output, Audit.read(this).isEmpty() ? "暂无日志" : Audit.read(this));
            case PERMISSIONS, APPS, STORAGE -> {}
        }
        if (emergency != null) emergency.setEnabled(host != null || Policy.prefs(this).getBoolean("boot", false));
    }

    private void updateSetup() {
        var prefs = Policy.prefs(this);
        boolean initializing = TermuxResult.isInitializing(this);
        boolean supported = termuxAvailable();
        boolean permitted = supported && Termux.permitted(this);
        if (resumed && startAfterInstall && !initializing && runtimeReady() && permitted && !prefs.contains("setup_stage")) {
            goHomeAndStart();
            return;
        }
        boolean settings = needsPermissionSettings();
        boolean config = permitted && externalSetupRequired();
        String guide;
        String action;
        if (!supported) {
            guide = termux == null ? "安装支持应用接入的 Termux。安装后先打开一次，等终端出现，再回到这里。"
                    : "当前 Termux 无法接入。请确认它已启用。Google Play 版缺少所需权限，如需换用 GitHub 或 F-Droid 版，先备份 Termux 文件。";
            action = termux == null ? "下载兼容的 Termux" : "查看兼容的 Termux";
        } else if (!permitted) {
            guide = settings ? "在 Codex Phone Lite 的应用信息中打开「权限 → 其他权限」，允许「在 Termux 环境中运行命令」，然后返回这里。"
                    : "点击下方按钮，在 Android 弹窗中允许 Codex Phone Lite 在 Termux 环境中运行命令。";
            action = settings ? "打开 Codex Phone Lite 权限设置" : "授权并安装";
        } else if (config) {
            guide = "打开 Termux 后，长按终端空白处，点「粘贴」，再按回车。看到「配置已保存」后，用最近任务切回本应用，安装会自动继续。";
            action = "复制命令并打开 Termux";
        } else if (runtimeReady() && !initializing) {
            guide = "Codex 运行环境已就绪。启动服务后，按首页提示连接 ChatGPT。";
            action = "启动服务";
        } else {
            guide = "将校验官方 Codex " + HostService.EXPECTED_VERSION + "。优先使用安装包内的核心，缺少时下载约 85 MiB。保留原有登录和对话。";
            action = initializing ? "正在安装" : "安装运行环境";
        }
        set(setupGuide, guide);
        String status = termux == null ? "尚未安装 Termux" : "Termux " + termux.version();
        if (permitted) status += "\nCodex " + prefs.getString("runtime", "未检测") + " · " + TermuxResult.progress(this);
        set(info, status + (latestVersion.isEmpty() ? "" : "\n" + latestVersion));
        set(install, action);
        install.setEnabled(!initializing);
        termuxBackup.setVisibility(termux != null && !supported ? View.VISIBLE : View.GONE);
        configureTermux.setVisibility(permitted && !runtimeReady() && !initializing && !config ? View.VISIBLE : View.GONE);
    }

    private void updateScreenshotPolicy(boolean secure) {
        if (secureRequested == secure) return;
        secureRequested = secure;
        long revision = ++secureRevision;
        if (secure) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            // Leave the previous sensitive frame protected while the new content is drawn.
            View decor = getWindow().getDecorView();
            decor.postOnAnimation(() -> decor.postOnAnimation(() -> {
                if (revision == secureRevision) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }));
        }
    }

    private static void set(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private TextView row(String title, Runnable action) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setMinimumHeight(dp(64));
        tile.setPadding(0, dp(8), 0, dp(8));
        body.addView(tile, new LinearLayout.LayoutParams(-1, -2));
        tile.addView(label(title, 16, theme.text()));
        TextView value = label("", 14, theme.secondary());
        tile.addView(value);
        if (action != null) {
            tile.setFocusable(true);
            tile.setOnClickListener(v -> action.run());
            tile.setForeground(new RippleDrawable(ColorStateList.valueOf(theme.border()), null,
                    WorkTheme.shape(this, android.graphics.Color.WHITE, 10, 0)));
        }
        View divider = new View(this);
        divider.setBackgroundColor(theme.border());
        body.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        return value;
    }

    private Button button(LinearLayout target, String text, boolean primary, Runnable action) {
        Button view = new Button(this);
        theme.styleButton(view, primary);
        view.setText(text);
        view.setOnClickListener(v -> action.run());
        boolean horizontal = target.getOrientation() == LinearLayout.HORIZONTAL;
        var params = new LinearLayout.LayoutParams(horizontal ? 0 : -1, -2, horizontal ? 1f : 0f);
        if (horizontal && target.getChildCount() > 0) params.setMarginStart(dp(8));
        params.bottomMargin = dp(8);
        target.addView(view, params);
        return view;
    }

    private void toolbarButton(LinearLayout toolbar, String text, Runnable action) {
        Button view = new Button(this);
        theme.styleButton(view, false);
        view.setText(text);
        view.setOnClickListener(v -> action.run());
        toolbar.addView(view, new LinearLayout.LayoutParams(-2, -2));
    }

    private Button compactButton(String text, int textColor, int fill, Runnable action) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPaddingRelative(dp(10), dp(4), dp(10), dp(4));
        view.setTextColor(new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{theme.secondary(), textColor}));
        view.setStateListAnimator(null);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.border()), WorkTheme.shape(this, fill, 14, 0),
                WorkTheme.shape(this, Color.WHITE, 14, 0)));
        view.setFilterTouchesWhenObscured(true);
        view.setOnClickListener(v -> action.run());
        view.setText(text);
        return view;
    }

    private ChatIconButton chatIcon(LinearLayout target, ChatIconButton.Icon icon, String role, int color, boolean filled, Runnable action) {
        var button = new ChatIconButton(this, theme, icon, color, filled);
        button.show(icon, role);
        if (icon != SEND) button.setTooltipText(role);
        button.setOnClickListener(v -> action.run());
        target.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return button;
    }

    private void styleEditor(EditText view) {
        view.setTextColor(theme.text());
        view.setHintTextColor(theme.secondary());
        view.setTextSize(16);
        view.setMinHeight(dp(48));
        view.setBackground(WorkTheme.shape(this, theme.editor(), 22, theme.border()));
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
    }

    private void title(String value) {
        TextView text = label(value, 27, theme.text());
        text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setAccessibilityHeading(true);
        body.addView(text);
        gap(8);
    }

    private void paragraph(String value) {
        body.addView(label(value, 16, theme.secondary()));
        gap(12);
    }

    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setLineSpacing(dp(4), 1f);
        return text;
    }

    private void gap(int size) { body.addView(new View(this), new LinearLayout.LayoutParams(1, dp(size))); }
    private int dp(int value) { return WorkTheme.dp(this, value); }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show(); }
}
