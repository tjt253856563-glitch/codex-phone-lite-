package app.codexphonelite;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;
import app.codexphonelite.Mcp.Reply;

public final class PhoneAccess extends AccessibilityService {
    static volatile PhoneAccess connected;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private LinearLayout approvalView;
    private LinearLayout completionView;
    private int completionWindowId;
    private LinearLayout pagePickView;
    private PagePick pagePick;
    private CurrentPage shownPage;
    private Call pending;
    private Call mutation;
    private ScreenSnapshot snapshot;

    static final class Problem extends RuntimeException {
        final String code;
        Problem(String code, String detail) { super(detail); this.code = code; }
    }

    static final class Call {
        final HostService host;
        final long generation;
        final String tool;
        final JSONObject args;
        final CompletableFuture<Reply> answer = new CompletableFuture<>();
        final long entered = SystemClock.uptimeMillis();
        boolean automatic;
        AccessibilityNodeInfo plannedTab;
        ChatHistory.PhoneStep step;

        Call(HostService host, long generation, String tool, JSONObject args) {
            this.host = host;
            this.generation = generation;
            this.tool = tool;
            this.args = args;
        }

        boolean live() { return !answer.isDone() && host.valid(generation); }
        void beforeAction(String pkg) {
            if (!live()) throw new Problem("STOPPED", "Phone control is inactive.");
            step = host.recordDispatchedAction(this, pkg);
            if (!live()) throw new Problem("STOPPED", "Phone control is inactive.");
        }

        synchronized void finish(Reply reply) {
            if (answer.isDone()) return;
            if (!reply.error() && automatic) J.put(reply.value(), "approval", "automatic");
            if (step != null && Looper.myLooper() == Looper.getMainLooper() && live())
                host.recordActionResult(this, reply);
            answer.complete(reply);
        }
    }

    private record Viewport(AccessibilityNodeInfo root, String pkg, int id, int layer, Rect bounds) {}
    private record Item(AccessibilityNodeInfo node, int depth) {}
    private record Tree(List<Item> items, boolean truncated) {}
    private record Anchor(String pkg, int id, Rect bounds, String signature) {}
    private record ScreenSnapshot(String id, long generation, Anchor anchor, Tree tree, BitSet exposed) {}
    private record NodeAction(AccessibilityNodeInfo node, int action, boolean tab) {
        NodeAction(AccessibilityNodeInfo node, int action) { this(node, action, false); }
    }
    private record LaunchSample(int windowId, Rect bounds) {}
    record CurrentPage(String pkg, int windowId) {}
    private record PagePick(Predicate<String> allowed, java.util.function.Consumer<CurrentPage> selected) {}

    @Override public void onServiceConnected() { connected = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (completionView == null && pagePick == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        if (completionView != null && !completionWindowCurrent()) closeTaskCompletion();
        if (pagePick != null) updatePagePick();
    }
    @Override public void onInterrupt() {
        // Android is stopping accessibility feedback. This service emits no audible or haptic feedback.
    }
    @Override public boolean onUnbind(Intent intent) {
        connected = null;
        cancel("ACCESS_DISABLED");
        return super.onUnbind(intent);
    }
    @Override public void onDestroy() {
        if (connected == this) connected = null;
        cancel("ACCESS_DISABLED");
        encoder.shutdown();
        super.onDestroy();
    }

    void cancel(String code) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> cancel(code)); return; }
        closeTaskCompletion();
        cancelPagePick();
        snapshot = null;
        if (pending != null) dismiss();
        if (mutation != null) {
            mutation.finish(Reply.fail(code, "The operation was interrupted. Re-read the current screen."));
            mutation = null;
        }
    }

    void execute(Call call) {
        main.post(() -> guarded(call, () -> {
            if (call.tool.equals("wait_for_element")) { waitFor(call, null); return; }
            if (ToolSpecs.isReadOnly(call.tool)) { read(call); return; }
            if (mutation != null && !mutation.answer.isDone()) {
                throw new Problem("BUSY", "A phone operation is already awaiting approval or completion.");
            }
            Viewport view = call.tool.equals("open_app") ? null : viewport(call);
            Tree tree = view == null ? null : inspected(view);
            String details = describe(call, view, tree);
            Anchor anchor = view == null ? null : anchor(view, tree);
            if (!call.live()) return;
            String pkg = view == null ? call.args.optString("package") : view.pkg;
            boolean canAutomate = call.host.canAutomate(pkg);
            NodeAction ordinary = canAutomate && view != null ? automaticAction(call, view, tree) : null;
            if (canAutomate && (view == null || call.tool.equals("calculator_keys")
                    || automaticReturn(call, view, tree) || ordinary != null)) {
                call.automatic = true;
                if (ordinary != null && ordinary.tab) call.plannedTab = ordinary.node;
                claimMutation(call);
                act(call, anchor);
            } else {
                Audit.add(this, "MCP_APPROVAL " + call.tool + " "
                        + (!canAutomate ? "MANUAL_POLICY" : tree != null && tree.truncated ? "INCOMPLETE_SCREEN" : "CONTROL_REQUIRES_REVIEW"));
                requestApproval(call, anchor, details);
            }
        }));
    }

    private void guarded(Call call, Runnable task) {
        if (!call.live() || connected != this) {
            call.finish(Reply.fail("STOPPED", "Phone control is inactive."));
            return;
        }
        try {
            if (!Policy.awake(this)) throw new Problem("DEVICE_LOCKED", "Unlock the device first.");
            task.run();
        } catch (Problem problem) {
            call.finish(Reply.fail(problem.code, problem.getMessage()));
        } catch (RuntimeException failure) {
            call.finish(Reply.fail("ANDROID_ERROR", "Android rejected the operation or the window changed."));
        }
    }

    private Viewport viewport(Call call) {
        if (approvalView != null) throw new Problem("BUSY", "An approval is pending on the phone.");
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) throw new Problem("NO_WINDOW", "No active accessible window.");
        String pkg = str(root.getPackageName(), 180);
        if (!call.host.appAllowed(pkg)) throw new Problem("APP_NOT_ALLOWED", "The active app is outside the allowed scope.");
        if (!call.host.targetAllowed(pkg)) throw new Problem("TARGET_OUTSIDE_TASK", "The active app is outside this task's scope.");
        return applicationViewport(root, pkg);
    }

    private Viewport applicationViewport(AccessibilityNodeInfo root, String pkg) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getId() != root.getWindowId() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                    || window.getDisplayId() != android.view.Display.DEFAULT_DISPLAY || window.isInPictureInPictureMode()) continue;
            Rect bounds = new Rect();
            window.getBoundsInScreen(bounds);
            if (bounds.isEmpty()) break;
            return new Viewport(root, pkg, window.getId(), window.getLayer(), bounds);
        }
        throw new Problem("PROTECTED_WINDOW", "The active window is outside the supported application viewport.");
    }

    boolean isPickingPage() { return pagePick != null; }

    void refreshPagePick() {
        if (pagePick != null) main.postDelayed(this::updatePagePick, 240);
    }

    void pickPage(Predicate<String> allowed, java.util.function.Consumer<CurrentPage> selected) {
        cancelPagePick();
        closeTaskCompletion();
        var request = new PagePick(allowed, selected);
        pagePick = request;
        updatePagePick();
        main.postDelayed(() -> {
            if (pagePick == request) cancelPagePick();
        }, 60_000);
    }

    private CurrentPage activePage(Predicate<String> allowed) {
        if (MainActivity.foreground || approvalView != null || !Policy.awake(this)) return null;
        var root = getRootInActiveWindow();
        if (root == null) return null;
        String pkg = str(root.getPackageName(), 180);
        if (!allowed.test(pkg)) return null;
        var view = applicationViewport(root, pkg);
        return new CurrentPage(pkg, view.id);
    }

    boolean isCurrentPage(CurrentPage page) {
        try { return page.equals(activePage(page.pkg::equals)); }
        catch (RuntimeException unavailable) { return false; }
    }

    private void updatePagePick() {
        var request = pagePick;
        if (request == null) return;
        try {
            CurrentPage current = activePage(request.allowed);
            if (java.util.Objects.equals(current, shownPage)) return;
            closePagePickPanel();
            if (current == null) return;
            WorkTheme theme = WorkTheme.current(this);
            LinearLayout panel = taskPanel(theme, "Codex · 使用这个页面");
            Button cancel = new Button(this);
            Button start = new Button(this);
            theme.styleButton(cancel, false);
            theme.styleButton(start, true);
            cancel.setText("取消");
            start.setText("从此页开始");
            start.setFilterTouchesWhenObscured(true);
            cancel.setOnClickListener(v -> cancelPagePick());
            start.setOnClickListener(v -> {
                if (pagePick != request || pagePickView != panel || !isCurrentPage(current)) return;
                cancelPagePick();
                request.selected.accept(current);
            });
            addPanelButtons(panel, cancel, start);
            addTaskPanel(panel, "Codex Phone Lite current page", false);
            pagePickView = panel;
            shownPage = current;
        } catch (RuntimeException unavailable) {
            closePagePickPanel();
        }
    }

    void cancelPagePick() {
        pagePick = null;
        closePagePickPanel();
    }

    private void closePagePickPanel() {
        var panel = pagePickView;
        pagePickView = null;
        shownPage = null;
        if (panel != null) removeTaskPanel(panel);
    }

    private Tree inspected(Viewport view) {
        List<Item> items = new ArrayList<>();
        ArrayDeque<Item> queue = new ArrayDeque<>();
        queue.add(new Item(view.root, 0));
        boolean sensitive = false;
        boolean truncated = false;
        while (!queue.isEmpty()) {
            if (items.size() == ToolSpecs.MAX_NODES) { truncated = true; break; }
            Item item = queue.remove();
            var node = item.node;
            if (!view.pkg.equals(str(node.getPackageName(), 180)) || !node.isVisibleToUser()) continue;
            if (sensitive(node)) sensitive = true;
            items.add(item);
            int childCount = node.getChildCount();
            if (item.depth >= 24) {
                truncated |= childCount > 0;
                continue;
            }
            for (int i = 0; i < childCount; i++) {
                if (queue.size() + items.size() >= ToolSpecs.MAX_NODES) { truncated = true; break; }
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) queue.add(new Item(child, item.depth + 1));
            }
        }
        if (sensitive) throw new Problem("SENSITIVE_WINDOW", "The current app exposes a password or sensitive field.");
        return new Tree(items, truncated);
    }

    private static boolean sensitive(AccessibilityNodeInfo node) {
        int type = node.getInputType();
        int kind = type & android.text.InputType.TYPE_MASK_CLASS;
        int variation = type & android.text.InputType.TYPE_MASK_VARIATION;
        return node.isPassword() || node.isAccessibilityDataSensitive()
                || (kind == 1 && (variation == 128 || variation == 144 || variation == 224))
                || (kind == 2 && variation == 16);
    }

    private static JSONObject nodeInfo(Item item) {
        AccessibilityNodeInfo node = item.node;
        return J.obj("depth", item.depth, "text", str(node.getText(), 180), "description",
                str(node.getContentDescription(), 180), "view_id", str(node.getViewIdResourceName(), 180),
                "class_name", str(node.getClassName(), 180), "bounds", bounds(rect(node)),
                "clickable", node.isClickable(), "editable", node.isEditable(), "enabled", node.isEnabled(),
                "focused", node.isFocused(), "checked", node.isChecked(), "selected", node.isSelected(),
                "scrollable", node.isScrollable(), "hint", str(node.getHintText(), 180),
                "showing_hint", node.isShowingHintText());
    }

    private static JSONArray nodes(Tree tree) {
        JSONArray data = new JSONArray();
        for (Item item : tree.items) data.put(nodeInfo(item));
        return data;
    }

    private static boolean informative(AccessibilityNodeInfo node) {
        return nonempty(node.getText()) || nonempty(node.getContentDescription()) || nonempty(node.getHintText())
                || node.isClickable() || node.isEditable() || node.isScrollable() || node.isCheckable() || node.isLongClickable();
    }

    private static boolean nonempty(CharSequence value) { return value != null && value.length() > 0; }

    private static JSONObject compactNode(Item item) {
        var node = item.node;
        JSONObject data = J.obj("depth", item.depth, "bounds", bounds(rect(node)));
        String text = str(node.getText(), 180);
        String description = str(node.getContentDescription(), 180);
        String hint = str(node.getHintText(), 180);
        if (!text.isEmpty()) J.put(data, "text", text);
        if (!description.isEmpty() && !description.equals(text)) J.put(data, "description", description);
        if (!hint.isEmpty() && !hint.equals(text) && !hint.equals(description)) J.put(data, "hint", hint);
        if (node.isShowingHintText()) J.put(data, "showing_hint", true);
        if (node.isClickable()) J.put(data, "clickable", true);
        if (node.isEditable()) J.put(data, "editable", true);
        if (node.isScrollable()) J.put(data, "scrollable", true);
        if (node.isLongClickable()) J.put(data, "long_clickable", true);
        if (node.isCheckable()) J.put(data, "checked", node.isChecked());
        if (node.isFocused()) J.put(data, "focused", true);
        if (node.isSelected()) J.put(data, "selected", true);
        if (!node.isEnabled()) J.put(data, "enabled", false);
        return data;
    }

    private static JSONArray screenNodes(Tree tree, boolean compact) {
        JSONArray displayed = new JSONArray();
        for (int index = 0; index < tree.items.size(); index++) {
            Item item = tree.items.get(index);
            if (compact && !informative(item.node)) continue;
            JSONObject value = compact ? compactNode(item) : nodeInfo(item);
            J.put(value, "index", index);
            displayed.put(value);
        }
        return displayed;
    }

    private static String str(CharSequence value, int max) {
        return value == null ? "" : value.subSequence(0, Math.min(max, value.length())).toString();
    }

    private static Rect rect(AccessibilityNodeInfo node) {
        Rect result = new Rect();
        node.getBoundsInScreen(result);
        return result;
    }

    private static JSONArray bounds(Rect box) { return J.arr(box.left, box.top, box.right, box.bottom); }

    private static Anchor anchor(Viewport view, Tree tree) {
        return new Anchor(view.pkg, view.id, view.bounds, nodes(tree).toString());
    }

    private static Item matching(Tree tree, JSONObject selector, boolean editable) {
        Item match = null;
        for (Item item : tree.items) {
            var node = item.node;
            if (editable && (!node.isEditable() || !node.isEnabled())) continue;
            if (selector == null ? !node.isFocused() : !matches(node, selector)) continue;
            if (match != null) throw new Problem("AMBIGUOUS_ELEMENT", "Add another exact selector attribute.");
            match = item;
        }
        return match;
    }

    private static boolean matches(AccessibilityNodeInfo node, JSONObject selector) {
        return equal(selector, "text", node.getText()) && equal(selector, "description", node.getContentDescription())
                && equal(selector, "view_id", node.getViewIdResourceName()) && equal(selector, "class_name", node.getClassName());
    }

    private static boolean equal(JSONObject selector, String name, CharSequence actual) {
        return !selector.has(name) || (actual != null && selector.optString(name).contentEquals(actual));
    }

    private Item requireMatch(Call call, Viewport view, Tree tree, boolean editable) {
        JSONObject selector = call.args.optJSONObject("selector");
        Item item = selector != null && selector.has("screen_id")
                ? fromSnapshot(call, view, tree, selector) : matching(tree, selector, editable);
        if (item != null && editable && (!item.node.isEditable() || !item.node.isEnabled())) item = null;
        if (item == null) throw new Problem("ELEMENT_NOT_FOUND", "The target is no longer present or editable.");
        return item;
    }

    private Item fromSnapshot(Call call, Viewport view, Tree tree, JSONObject selector) {
        ScreenSnapshot previous = snapshot;
        int index = selector.optInt("index", -1);
        if (previous == null || previous.generation != call.generation || !previous.id.equals(selector.optString("screen_id"))
                || !previous.anchor.pkg.equals(view.pkg) || previous.anchor.id != view.id || !previous.anchor.bounds.equals(view.bounds)) {
            throw new Problem("STALE_SCREEN", "This screen reference is no longer current. Read the screen again.");
        }
        if (index < 0 || index >= previous.tree.items.size() || !previous.exposed.get(index)) {
            throw new Problem("ELEMENT_NOT_FOUND", "The index was not present in that screen.");
        }
        var before = previous.tree.items.get(index).node;
        if (previous.anchor.equals(anchor(view, tree)) && index < tree.items.size()) {
            var item = tree.items.get(index);
            if (item.node.equals(before)) return item;
        }
        var sameTab = stableTabReference(call, view, tree, before);
        if (sameTab != null) return sameTab;
        throw new Problem("STALE_SCREEN", "The referenced control or screen changed. Read it again.");
    }

    private Item stableTabReference(Call call, Viewport view, Tree tree, AccessibilityNodeInfo previous) {
        if (!call.tool.equals("tap_element") || !call.args.optString("intent").equals("navigate")
                || !call.host.canAutomate(view.pkg) || tree.truncated || hasUnderlyingAppWindow(view)) return null;
        String label = str(previous.getText(), 180);
        String description = str(previous.getContentDescription(), 180);
        if (label.isBlank() && description.isBlank()) return null;
        for (var item : tree.items) {
            var node = item.node;
            if (!node.equals(previous)) continue;
            if (!label.equals(str(node.getText(), 180)) || !description.equals(str(node.getContentDescription(), 180))
                    || !rect(previous).equals(rect(node))) return null;
            return honorReadOnlyTab(view, node) != null || standardTab(view, node) != null ? item : null;
        }
        return null;
    }

    private void read(Call call) {
        Viewport view;
        try { view = viewport(call); }
        catch (Problem unavailable) {
            // An activity handoff can temporarily leave no app window. Retry the read, never a write.
            if (!call.tool.equals("read_screen") || !unavailable.code.equals("NO_WINDOW")
                    || SystemClock.uptimeMillis() - call.entered >= 1400) throw unavailable;
            main.postDelayed(() -> guarded(call, () -> read(call)), 150);
            return;
        }
        if (call.tool.equals("get_current_app")) {
            call.finish(Reply.ok("package", view.pkg, "window_id", view.id)); return;
        }
        call.finish(screenResult(call, view, inspected(view), call.args.optBoolean("compact")));
    }

    private Reply screenResult(Call call, Viewport view, Tree tree, boolean compact) {
        return screenResult(call, view, tree, compact, Integer.MAX_VALUE);
    }

    private Reply screenResult(Call call, Viewport view, Tree tree, boolean compact, int budget) {
        String id = J.token().substring(0, 32);
        JSONArray displayed = J.arr();
        BitSet exposed = new BitSet();
        boolean truncated = tree.truncated;
        JSONArray candidates = screenNodes(tree, compact);
        for (int i = 0; i < candidates.length(); i++) {
            JSONObject node = candidates.optJSONObject(i);
            int length = node.toString().length() + 1;
            if (length > budget) { truncated = true; break; }
            exposed.set(node.optInt("index"));
            displayed.put(node);
            budget -= length;
        }
        snapshot = new ScreenSnapshot(id, call.generation, anchor(view, tree), tree, exposed);
        Reply reply = Reply.ok("package", view.pkg, "window_id", view.id, "bounds", bounds(view.bounds),
                "screen_id", id, "nodes", displayed, "truncated", truncated);
        if (!tree.truncated && CalculatorKeys.supported(this, view.pkg)) {
            JSONObject display = calculatorDisplay(call, view, tree);
            if (display.length() > 0) J.put(reply.value(), "calculator_display", display);
        }
        return reply;
    }

    private JSONObject calculatorDisplay(Call call, Viewport view, Tree tree) {
        JSONObject display = new JSONObject();
        for (Item item : tree.items) readCalculatorField(display, view.pkg, item.node);
        if (!"com.hihonor.calculator".equals(view.pkg) || display.has("formula") || !call.live()) return display;

        // Honor's visible formula can be absent from the normal accessibility tree.
        var service = getServiceInfo();
        int original = service.flags;
        try {
            service.flags |= AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
            setServiceInfo(service);
            clearCache();
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getWindowId() == view.id && view.pkg.contentEquals(root.getPackageName()) && call.live()) {
                for (var node : root.findAccessibilityNodeInfosByViewId(view.pkg + ":id/formula")) {
                    if (node.isVisibleToUser() && !sensitive(node) && view.bounds.contains(rect(node))) {
                        readCalculatorField(display, view.pkg, node);
                    }
                }
            }
        } finally {
            service.flags = original;
            setServiceInfo(service);
            clearCache();
        }
        return display;
    }

    private static void readCalculatorField(JSONObject display, String pkg, AccessibilityNodeInfo node) {
        String id = str(node.getViewIdResourceName(), 180);
        String text = str(node.getText(), 120).strip();
        if (id.equals(pkg + ":id/formula") && !text.isEmpty()) J.put(display, "formula", text);
        if (id.equals(pkg + ":id/result") || id.equals(pkg + ":id/result_final")) {
            if (text.isEmpty()) text = str(node.getContentDescription(), 120).strip();
            if (CalculatorKeys.isNumberOnDisplay(text)) J.put(display, "result", text);
        }
    }

    private void waitFor(Call call, String initialPackage) {
        Viewport view = viewport(call);
        if (initialPackage != null && !initialPackage.equals(view.pkg)) {
            throw new Problem("STALE_SCREEN", "The foreground app changed while waiting.");
        }
        Tree tree = inspected(view);
        Item item = matching(tree, call.args.optJSONObject("selector"), false);
        if (item != null) {
            call.finish(Reply.ok("package", view.pkg, "window_id", view.id, "element", nodeInfo(item))); return;
        }
        if (SystemClock.uptimeMillis() - call.entered >= call.args.optInt("timeout_ms", 3000)) {
            call.finish(Reply.fail("ELEMENT_TIMEOUT", "No matching visible element before the deadline.")); return;
        }
        main.postDelayed(() -> guarded(call, () -> waitFor(call, view.pkg)), 150);
    }

    private String describe(Call call, Viewport view, Tree tree) {
        JSONObject a = call.args;
        if (view == null) {
            String pkg = a.optString("package");
            requireLaunch(call, pkg);
            try {
                var packages = getPackageManager();
                var app = packages.getApplicationInfo(pkg, 0);
                return "打开「" + Policy.displayLabel(packages.getApplicationLabel(app).toString()) + "」\n" + pkg;
            } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
                return "打开应用\n" + pkg;
            }
        }
        String action = switch (call.tool) {
            case "tap_element" -> "点击控件\n" + label(requireMatch(call, view, tree, false).node);
            case "switch_tab" -> {
                call.plannedTab = requireTab(view, tree, a.optString("label"));
                yield "切换标签\n" + visible(a.optString("label"));
            }
            case "type_text" -> "在「" + label(requireMatch(call, view, tree, true).node) + "」替换为\n" + visible(a.optString("text"));
            case "calculator_keys" -> {
                String sequence = requireCalculation(call, view, tree);
                yield (sequence.startsWith("C") ? "清空计算器当前算式并输入\n" : "在计算器输入\n")
                        + (sequence.startsWith("C") ? sequence.substring(1) : sequence);
            }
            case "scroll" -> {
                var list = requireScroll(call, view, tree).node;
                String heading = label(list);
                yield (a.optString("direction").equals("down") ? "向下滚动列表" : "向上滚动列表")
                        + (heading.isEmpty() ? "" : "\n" + heading);
            }
            case "tap", "long_press" -> {
                Rect path = gestureArea(view, a.optInt("x"), a.optInt("y"), a.optInt("x"), a.optInt("y"));
                yield (call.tool.equals("tap") ? "点击" : "长按") + "  " + path.left + ", " + path.top
                        + "\n" + labelAt(tree, path.left, path.top);
            }
            case "swipe" -> {
                gestureArea(view, a.optInt("x1"), a.optInt("y1"), a.optInt("x2"), a.optInt("y2"));
                yield "滑动  " + a.optInt("x1") + ", " + a.optInt("y1") + " → "
                        + a.optInt("x2") + ", " + a.optInt("y2");
            }
            case "screenshot" -> "截取当前应用窗口，并把图片交给本次 Codex 会话";
            case "press_back" -> "执行 Android 返回";
            case "press_home" -> "回到 Android 桌面";
            default -> throw new Problem("UNKNOWN_TOOL", "Unknown tool.");
        };
        return view.pkg + "\n" + action;
    }

    private static String labelAt(Tree tree, int x, int y) {
        String found = "";
        for (Item item : tree.items) {
            if (rect(item.node).contains(x, y)) {
                String candidate = label(item.node);
                if (!candidate.isEmpty()) found = candidate;
            }
        }
        return found;
    }

    private static String label(AccessibilityNodeInfo node) {
        for (CharSequence value : new CharSequence[]{node.getText(), node.getContentDescription(), node.getViewIdResourceName()}) {
            if (value != null && value.length() > 0) return visible(str(value, 180));
        }
        return "";
    }

    private static String visible(String value) {
        return value.replaceAll("[\\p{Cf}\\p{Cc}&&[^\\n\\t]]", "�");
    }

    private Intent requireLaunch(Call call, String pkg) {
        if (!call.host.appAllowed(pkg)) throw new Problem("APP_NOT_ALLOWED", "The target app is outside the allowed scope.");
        if (!call.host.targetAllowed(pkg)) throw new Problem("TARGET_OUTSIDE_TASK", "The target app is outside this task's scope.");
        Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null || launch.getComponent() == null || !pkg.equals(launch.getComponent().getPackageName())) {
            throw new Problem("APP_NOT_LAUNCHABLE", "The target app has no launcher activity.");
        }
        launch.removeFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private Rect safeDisplayArea() {
        var metrics = getSystemService(WindowManager.class).getMaximumWindowMetrics();
        var insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.mandatorySystemGestures());
        Rect display = new Rect(metrics.getBounds());
        display.inset(insets.left, insets.top, insets.right, insets.bottom);
        return display;
    }

    private Rect gestureArea(Viewport view, int x1, int y1, int x2, int y2) {
        Rect area = new Rect(Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2) + 1, Math.max(y1, y2) + 1);
        if (!view.bounds.contains(area) || !safeDisplayArea().contains(area)) {
            throw new Problem("OUTSIDE_VIEWPORT", "Gesture would enter the system bars or leave the active app.");
        }
        requireUnobscured(view, area);
        return area;
    }

    private void requireUnobscured(Viewport view, Rect area) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getId() == view.id || window.getLayer() <= view.layer) continue;
            Rect cover = new Rect();
            window.getBoundsInScreen(cover);
            if (Rect.intersects(cover, area)) throw new Problem("OBSCURED", "The target is covered by another window.");
        }
    }

    private void requireVisibleClickTarget(Viewport view, Rect bounds) {
        Rect visible = new Rect(bounds);
        if (!visible.intersect(view.bounds) || !visible.intersect(safeDisplayArea())) {
            throw new Problem("OUTSIDE_VIEWPORT", "The native control has no visible area inside the active app.");
        }
        // Accessibility ACTION_CLICK addresses this node. Its bounds may extend beneath a system bar.
        gestureArea(view, visible.centerX(), visible.centerY(), visible.centerX(), visible.centerY());
    }

    private void requireVisibleTabTarget(Viewport view, Rect bounds) {
        Rect visible = new Rect(bounds);
        if (!visible.intersect(view.bounds)
                || !visible.intersect(getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds())) {
            throw new Problem("OUTSIDE_VIEWPORT", "The native tab is outside the active application viewport.");
        }
        int x = visible.centerX(), y = visible.centerY();
        // The identified node receives ACTION_CLICK. Gesture insets apply only to synthesized touch.
        requireUnobscured(view, new Rect(x, y, x + 1, y + 1));
    }

    private NodeAction automaticAction(Call call, Viewport view, Tree tree) {
        if (tree.truncated) return null;
        boolean nested = hasUnderlyingAppWindow(view);
        boolean tap = call.tool.equals("tap_element") || call.tool.equals("tap");
        if (nested && !(tap && HonorFileNavigation.PACKAGE.equals(view.pkg) && samePackageUnderlay(view))) return null;
        JSONObject args = call.args;
        return switch (call.tool) {
            case "switch_tab" -> new NodeAction(requireTab(view, tree, args.optString("label")),
                    AccessibilityNodeInfo.ACTION_CLICK, true);
            case "tap_element" -> {
                String intent = args.optString("intent");
                var node = requireMatch(call, view, tree, false).node;
                if (!nested && StudyCheckIn.PACKAGE.equals(view.pkg) && StudyCheckIn.trusted(this)) {
                    var study = StudyCheckIn.target(node, call.host.studyCompletionRequested(), intent);
                    if (study != null) yield new NodeAction(study, AccessibilityNodeInfo.ACTION_CLICK);
                }
                if (intent.equals("change")) yield null;
                var navigation = knownReadNavigation(view, node, nested);
                if (navigation != null) yield new NodeAction(navigation, AccessibilityNodeInfo.ACTION_CLICK);
                if (nested) yield null;
                var tab = honorReadOnlyTab(view, node);
                if (tab != null) yield new NodeAction(tab, AccessibilityNodeInfo.ACTION_CLICK, true);
                if (args.optJSONObject("selector").has("screen_id") && intent.equals("navigate")) {
                    var standard = standardTab(view, node);
                    if (standard != null) yield new NodeAction(standard, AccessibilityNodeInfo.ACTION_CLICK, true);
                    standard = labeledNavigation(view, node);
                    if (standard != null) yield new NodeAction(standard, AccessibilityNodeInfo.ACTION_CLICK);
                }
                boolean verifiedIntent = args.optJSONObject("selector").has("screen_id")
                        && LowRiskActions.declaredNavigation(node, intent);
                boolean practiceStep = LowRiskActions.practiceNavigation(node,
                        intent.equals("navigate") && args.optJSONObject("selector").has("screen_id"));
                yield node.isClickable() && node.isEnabled() && (LowRiskActions.isNavigation(node)
                        || verifiedIntent || practiceStep || (CalculatorKeys.supported(this, view.pkg) && CalculatorKeys.key(node) != 0))
                        ? new NodeAction(node, AccessibilityNodeInfo.ACTION_CLICK) : null;
            }
            case "type_text" -> {
                var node = requireMatch(call, view, tree, true).node;
                yield LowRiskActions.isEmptyDraft(node, args.optString("text"))
                        ? new NodeAction(node, AccessibilityNodeInfo.ACTION_SET_TEXT) : null;
            }
            case "swipe" -> scrollAction(view, tree, args);
            case "tap" -> {
                int x = args.optInt("x"), y = args.optInt("y");
                var selected = deepestAt(tree, x, y);
                if (!nested && StudyCheckIn.PACKAGE.equals(view.pkg) && StudyCheckIn.trusted(this)) {
                    var study = selected == null ? null
                            : StudyCheckIn.target(selected, call.host.studyCompletionRequested(), "");
                    yield study == null ? null : new NodeAction(study, AccessibilityNodeInfo.ACTION_CLICK);
                }
                if (HonorFileNavigation.PACKAGE.equals(view.pkg) || GmailInboxNavigation.PACKAGE.equals(view.pkg)) {
                    var navigation = selected == null ? null : knownReadNavigation(view, selected, nested);
                    yield navigation == null ? null : new NodeAction(navigation, AccessibilityNodeInfo.ACTION_CLICK);
                }
                if (!nested && selected != null) {
                    var tab = honorReadOnlyTab(view, selected);
                    if (tab == null) tab = standardTab(view, selected);
                    if (tab != null && rect(tab).contains(x, y))
                        yield new NodeAction(tab, AccessibilityNodeInfo.ACTION_CLICK, true);
                }
                if (!CalculatorKeys.supported(this, view.pkg)) yield null;
                AccessibilityNodeInfo key = null;
                for (Item item : tree.items) {
                    var node = item.node;
                    if (!node.isEnabled() || !rect(node).contains(x, y) || CalculatorKeys.key(node) == 0) continue;
                    if (key != null) { key = null; break; }
                    key = node;
                }
                yield key == null ? null : new NodeAction(key, AccessibilityNodeInfo.ACTION_CLICK);
            }
            case "scroll" -> {
                NodeAction action = requireScroll(call, view, tree);
                yield LowRiskActions.riskyPath(action.node, true) ? null : action;
            }
            default -> null;
        };
    }

    private boolean automaticReturn(Call call, Viewport view, Tree tree) {
        if (!(call.tool.equals("press_back") || call.tool.equals("press_home")) || !call.args.optBoolean("read_only_navigation")
                || tree.truncated || hasUnderlyingAppWindow(view)) return false;
        for (Item item : tree.items) {
            var node = item.node;
            if (node.isVisibleToUser() && (node.isEditable() || sensitive(node))) return false;
        }
        return true;
    }

    private static AccessibilityNodeInfo labeledNavigation(Viewport view, AccessibilityNodeInfo leaf) {
        if (leaf.isClickable() || !LowRiskActions.isNavigation(leaf) || leaf.getChildCount() != 0) return null;
        var parent = leaf.getParent();
        if (!simpleNavigationItem(view, parent) || parent.getChildCount() != 1 || !rect(parent).contains(rect(leaf))) return null;
        return parent;
    }

    private static AccessibilityNodeInfo standardTab(Viewport view, AccessibilityNodeInfo node) {
        for (int depth = 0; node != null && depth < 3; depth++, node = node.getParent()) {
            if (LowRiskActions.riskyPath(node, true)) return null;
            if (!simpleNavigationItem(view, node)) continue;
            var bar = node.getParent();
            if (bar == null || !"android.widget.TabWidget".contentEquals(bar.getClassName())) continue;
            if (bar.getChildCount() < 2 || bar.getChildCount() > 8) return null;
            boolean hasSelection = false;
            for (int index = 0; index < bar.getChildCount(); index++) {
                var item = bar.getChild(index);
                if (!simpleNavigationItem(view, item)) return null;
                hasSelection |= item.isSelected();
            }
            return hasSelection ? node : null;
        }
        return null;
    }

    private AccessibilityNodeInfo requireTab(Viewport view, Tree tree, String label) {
        if (label.isBlank() || tree.truncated || hasUnderlyingAppWindow(view))
            throw new Problem("TAB_UNAVAILABLE", "No complete native tab bar is visible.");
        AccessibilityNodeInfo result = null;
        for (Item item : tree.items) {
            var node = item.node;
            if (!label.strip().equalsIgnoreCase(str(node.getText(), 180).strip())
                    && !label.strip().equalsIgnoreCase(str(node.getContentDescription(), 180).strip())) continue;
            var tab = honorReadOnlyTab(view, node);
            if (tab == null) tab = standardTab(view, node);
            if (tab == null) continue;
            if (result != null && !result.equals(tab))
                throw new Problem("AMBIGUOUS_ELEMENT", "More than one verified tab has that label.");
            result = tab;
        }
        if (result == null) throw new Problem("TAB_UNAVAILABLE", "No verified tab has that visible label.");
        return result;
    }

    private static boolean simpleNavigationItem(Viewport view, AccessibilityNodeInfo node) {
        return node != null && view.pkg.contentEquals(node.getPackageName()) && node.getWindowId() == view.id
                && node.isVisibleToUser() && node.isEnabled() && node.isClickable() && !node.isEditable()
                && !node.isCheckable() && !node.isLongClickable() && !LowRiskActions.riskyPath(node, true);
    }

    private AccessibilityNodeInfo knownReadNavigation(Viewport view, AccessibilityNodeInfo node, boolean nested) {
        if (HonorFileNavigation.PACKAGE.equals(view.pkg) && Policy.installedSystemApp(this, view.pkg)) {
            var nativeTarget = HonorFileNavigation.target(node, nested);
            return nativeTarget != null || nested ? nativeTarget : honorReadOnlyTab(view, node);
        }
        if (GmailInboxNavigation.PACKAGE.equals(view.pkg) && !nested && GmailInboxNavigation.trusted(this)) {
            return GmailInboxNavigation.openMessage(node);
        }
        return null;
    }

    private static AccessibilityNodeInfo deepestAt(Tree tree, int x, int y) {
        Item hit = null;
        boolean ambiguous = false;
        for (Item item : tree.items) {
            if (!rect(item.node).contains(x, y)) continue;
            if (hit == null || item.depth > hit.depth) {
                hit = item;
                ambiguous = false;
            } else if (item.depth == hit.depth && !item.node.equals(hit.node)) ambiguous = true;
        }
        return hit == null || ambiguous || !hit.node.isEnabled() ? null : hit.node;
    }

    private AccessibilityNodeInfo honorReadOnlyTab(Viewport view, AccessibilityNodeInfo origin) {
        boolean clock = "com.hihonor.deskclock".equals(view.pkg);
        boolean files = "com.hihonor.filemanager".equals(view.pkg);
        if ((!clock && !files) || !Policy.installedSystemApp(this, view.pkg)) return null;
        String idPrefix = view.pkg + ":id/";
        String labelId = idPrefix + "content";
        Rect originBounds = rect(origin);
        var node = origin;
        for (int depth = 0; node != null && depth < 4; depth++, node = node.getParent()) {
            if (node.getWindowId() != view.id || !view.pkg.contentEquals(node.getPackageName())
                    || LowRiskActions.riskyPath(node, true)) return null;
            var matches = labelId.equals(node.getViewIdResourceName()) ? List.of(node)
                    : node.findAccessibilityNodeInfosByViewId(labelId);
            if (matches.size() != 1) continue;
            var tab = honorTabFromLabel(view, matches.get(0), idPrefix, clock);
            if (tab != null && !originBounds.isEmpty() && rect(tab).contains(originBounds)) return tab;
        }
        return null;
    }

    private AccessibilityNodeInfo honorTabFromLabel(Viewport view, AccessibilityNodeInfo label, String idPrefix, boolean clock) {
        if (!(idPrefix + "content").equals(label.getViewIdResourceName()) || LowRiskActions.riskyPath(label, true)
                || !(clock ? LowRiskActions.isClockTabLabel(label.getText()) : LowRiskActions.isFileTabLabel(label.getText()))) return null;
        var tab = label.getParent();
        if (tab != null && (idPrefix + "container").equals(tab.getViewIdResourceName())) tab = tab.getParent();
        if (tab == null || !tab.isVisibleToUser() || !tab.isClickable() || !tab.isEnabled() || tab.isLongClickable()
                || tab.getWindowId() != view.id || !view.pkg.contentEquals(tab.getPackageName())) return null;
        var bar = tab.getParent();
        if (bar == null || bar.getChildCount() > ToolSpecs.MAX_NODES) return null;
        int expected = clock ? 4 : 2;
        String barId = str(bar.getViewIdResourceName(), 180);
        if (barId.equals(idPrefix + (clock ? "tabs" : "bottom_tab")))
            return bar.getChildCount() == expected ? tab : null;
        if (!barId.isEmpty()) return null;
        // With unimportant containers omitted, Honor may expose the four tabs beside the app's other root children.
        Rect tabBounds = rect(tab);
        if (tabBounds.top < view.bounds.top + view.bounds.height() * 3 / 4) return null;
        var labels = new java.util.HashSet<String>();
        var row = new ArrayList<Rect>();
        int selected = 0;
        for (int i = 0; i < bar.getChildCount(); i++) {
            var sibling = bar.getChild(i);
            if (sibling == null || !sibling.isVisibleToUser()) continue;
            Rect other = rect(sibling);
            if (other.top != tabBounds.top || other.bottom != tabBounds.bottom) continue;
            if (!simpleNavigationItem(view, sibling)) return null;
            var found = sibling.findAccessibilityNodeInfosByViewId(idPrefix + "content");
            if (found.size() != 1) return null;
            var text = found.get(0).getText();
            if (!(clock ? LowRiskActions.isClockTabLabel(text) : LowRiskActions.isFileTabLabel(text))
                    || !labels.add(str(text, 120))) return null;
            row.add(other);
            if (sibling.isSelected()) selected++;
        }
        if (row.size() != expected || (clock && selected != 1)) return null;
        row.sort(java.util.Comparator.comparingInt(item -> item.left));
        int edge = view.bounds.left;
        for (Rect box : row) {
            if (box.isEmpty() || Math.abs(box.left - edge) > 2) return null;
            edge = box.right;
        }
        return Math.abs(edge - view.bounds.right) <= 2 ? tab : null;
    }

    private boolean hasUnderlyingAppWindow(Viewport view) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || window.getDisplayId() != android.view.Display.DEFAULT_DISPLAY
                    || window.getLayer() >= view.layer) continue;
            var bounds = new Rect();
            window.getBoundsInScreen(bounds);
            if (bounds.contains(view.bounds) && !bounds.equals(view.bounds)) return true;
        }
        return false;
    }

    private boolean samePackageUnderlay(Viewport view) {
        boolean found = false;
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || window.getDisplayId() != android.view.Display.DEFAULT_DISPLAY
                    || window.getLayer() >= view.layer) continue;
            var bounds = new Rect();
            window.getBoundsInScreen(bounds);
            if (!bounds.contains(view.bounds) || bounds.equals(view.bounds)) continue;
            var root = window.getRoot();
            if (root == null || !view.pkg.contentEquals(root.getPackageName())) return false;
            found = true;
        }
        return found;
    }

    private NodeAction scrollAction(Viewport view, Tree tree, JSONObject args) {
        int x1 = args.optInt("x1"), y1 = args.optInt("y1"), x2 = args.optInt("x2"), y2 = args.optInt("y2");
        int distance = Math.abs(y2 - y1);
        if (distance < dp(48) || Math.abs(x2 - x1) * 3 > distance) return null;
        Rect path = gestureArea(view, x1, y1, x2, y2);
        boolean forward = y2 < y1;
        NodeAction match = null;
        int depth = -1;
        boolean ambiguous = false;
        for (Item item : tree.items) {
            var node = item.node;
            if (!node.isScrollable() || !node.isEnabled() || !rect(node).contains(path) || item.depth < depth
                    || LowRiskActions.riskyPath(node, true)) continue;
            int action = verticalScroll(node, forward);
            if (action == 0) continue;
            ambiguous = item.depth == depth;
            match = new NodeAction(node, action);
            depth = item.depth;
        }
        return ambiguous ? null : match;
    }

    private NodeAction requireScroll(Call call, Viewport view, Tree tree) {
        var node = requireMatch(call, view, tree, false).node;
        int action = verticalScroll(node, call.args.optString("direction").equals("down"));
        if (action == 0) throw new Problem("SCROLL_UNAVAILABLE", "The selected list cannot scroll in that direction.");
        Rect box = rect(node);
        if (!box.intersect(view.bounds)) throw new Problem("OUTSIDE_VIEWPORT", "The list is outside the active window.");
        gestureArea(view, box.centerX(), box.centerY(), box.centerX(), box.centerY());
        return new NodeAction(node, action);
    }

    private static int verticalScroll(AccessibilityNodeInfo node, boolean forward) {
        if (!node.isScrollable() || !node.isEnabled()) return 0;
        int directional = (forward ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
                : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP).getId();
        if (hasAction(node, directional)) return directional;
        String name = str(node.getClassName(), 180);
        if (!name.equals("android.widget.ScrollView") && !name.equals("android.widget.ListView")) return 0;
        int fallback = forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
        return hasAction(node, fallback) ? fallback : 0;
    }

    private static boolean hasAction(AccessibilityNodeInfo node, int id) {
        return node.getActionList().stream().anyMatch(action -> action.getId() == id);
    }

    private void claimMutation(Call call) {
        mutation = call;
        call.answer.whenComplete((r, e) -> main.post(() -> {
            if (pending == call) dismiss();
            if (mutation == call) mutation = null;
        }));
    }

    private void requestApproval(Call call, Anchor anchor, String details) {
        WorkTheme theme = WorkTheme.current(this);
        LinearLayout panel = taskPanel(theme, "Codex 等待确认 · 60 秒内有效");
        ScrollView scroll = new ScrollView(this);
        TextView preview = new TextView(this);
        preview.setText(details);
        preview.setTextColor(theme.text());
        preview.setTextSize(15);
        preview.setPadding(0, dp(8), 0, dp(8));
        scroll.addView(preview);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, dp(details.length() > 180 ? 160 : 94)));
        Button reject = new Button(this);
        theme.styleButton(reject, false);
        reject.setText("拒绝");
        Button approve = new Button(this);
        theme.styleButton(approve, true);
        approve.setText("仅批准本次");
        addPanelButtons(panel, reject, approve);
        reject.setOnClickListener(v -> {
            if (pending != call) return;
            dismiss();
            call.finish(Reply.fail("USER_DENIED", "The user declined the action."));
        });
        approve.setOnClickListener(v -> {
            if (pending != call) return;
            dismiss();
            main.postDelayed(() -> guarded(call, () -> act(call, anchor)), 220);
        });
        addTaskPanel(panel, "Codex Phone Lite approval", true);
        approvalView = panel;
        pending = call;
        call.host.approvalChanged(call, true);
        claimMutation(call);
        main.postDelayed(() -> {
            if (pending != call) return;
            dismiss();
            call.finish(Reply.fail("APPROVAL_TIMEOUT", "Approval expired."));
        }, 60_000);
    }

    void showTaskCompletion(Predicate<String> allowed, Runnable stayInApp) {
        if (approvalView != null || completionView != null || MainActivity.foreground || !Policy.awake(this)) return;
        var root = getRootInActiveWindow();
        if (root == null) return;
        String pkg = str(root.getPackageName(), 180);
        if (!allowed.test(pkg)) return;
        try {
            Viewport view = applicationViewport(root, pkg);
            if (hasUnderlyingAppWindow(view)) return;
            inspected(view);
            WorkTheme theme = WorkTheme.current(this);
            LinearLayout panel = taskPanel(theme, "Codex 本轮已结束");
            Button stay = new Button(this);
            Button open = new Button(this);
            theme.styleButton(stay, false);
            theme.styleButton(open, true);
            stay.setText("留在当前应用");
            open.setText("返回 Codex");
            stay.setFilterTouchesWhenObscured(true);
            open.setFilterTouchesWhenObscured(true);
            addPanelButtons(panel, stay, open);
            stay.setOnClickListener(v -> {
                if (completionView != panel) return;
                closeTaskCompletion();
                stayInApp.run();
            });
            open.setOnClickListener(v -> {
                if (completionView != panel) return;
                try {
                    if (completionWindowCurrent()) startActivity(TaskNotifications.taskIntent(this));
                } catch (RuntimeException ignored) {
                    // The notification still opens the conversation if the device rejects the activity start.
                } finally {
                    closeTaskCompletion();
                }
            });
            addTaskPanel(panel, "Codex Phone Lite task ended", false);
            completionView = panel;
            completionWindowId = view.id;
            main.postDelayed(() -> {
                if (completionView == panel) closeTaskCompletion();
            }, 25_000);
        } catch (RuntimeException unavailable) {
            // Android may suppress accessibility overlays on protected windows. The notification remains available.
        }
    }

    void closeTaskCompletion() {
        LinearLayout panel = completionView;
        completionView = null;
        if (panel != null) removeTaskPanel(panel);
    }

    private boolean completionWindowCurrent() {
        var root = getRootInActiveWindow();
        return Policy.awake(this) && root != null && root.getWindowId() == completionWindowId;
    }

    private LinearLayout taskPanel(WorkTheme theme, String heading) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), dp(12));
        panel.setBackground(WorkTheme.shape(this, theme.elevated(), 0, theme.border()));
        TextView title = new TextView(this);
        title.setText(heading);
        title.setTextSize(18);
        title.setTextColor(theme.text());
        panel.addView(title);
        return panel;
    }

    private void addPanelButtons(LinearLayout panel, Button secondary, Button primary) {
        LinearLayout buttons = new LinearLayout(this);
        panel.addView(buttons);
        buttons.addView(secondary, new LinearLayout.LayoutParams(0, -2, 1));
        var layout = new LinearLayout.LayoutParams(0, -2, 1);
        layout.setMarginStart(dp(8));
        buttons.addView(primary, layout);
    }

    private void addTaskPanel(LinearLayout panel, String windowTitle, boolean secure) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(-1, -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | (secure ? WindowManager.LayoutParams.FLAG_SECURE : 0),
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP;
        params.setTitle(windowTitle);
        getSystemService(WindowManager.class).addView(panel, params);
    }

    private void removeTaskPanel(LinearLayout panel) {
        try { getSystemService(WindowManager.class).removeViewImmediate(panel); }
        catch (IllegalArgumentException ignored) {}
    }

    private void dismiss() {
        if (approvalView != null) removeTaskPanel(approvalView);
        if (pending != null) pending.host.approvalChanged(pending, false);
        pending = null;
        approvalView = null;
    }

    private void act(Call call, Anchor before) {
        JSONObject a = call.args;
        if (before == null) {
            String pkg = a.optString("package");
            if (call.automatic && !call.host.canAutomate(pkg)) throw new Problem("REVOKED", "Automatic control changed.");
            Intent launch = requireLaunch(call, pkg);
            if (foregroundSample(call, pkg) == null) {
                call.beforeAction(pkg);
                startActivity(launch);
            }
            observeLaunch(call, pkg, SystemClock.uptimeMillis() + 6200, null, 0);
            return;
        }
        Viewport view = viewport(call);
        Tree tree = inspected(view);
        boolean sameScreen = before.equals(anchor(view, tree));
        boolean verifyTabAgain = !sameScreen && call.plannedTab != null && before.pkg.equals(view.pkg)
                && before.id == view.id && before.bounds.equals(view.bounds);
        if (!sameScreen && !verifyTabAgain) {
            throw new Problem("STALE_SCREEN", "The foreground window or contents changed. Read the screen again.");
        }
        if (!call.live()) return;
        if (call.tool.equals("calculator_keys")) {
            if (call.automatic && !call.host.canAutomate(view.pkg)) throw new Problem("REVOKED", "Automatic control changed.");
            String sequence = requireCalculation(call, view, tree);
            call.beforeAction(view.pkg);
            calculateNext(call, before, sequence, 0);
            return;
        }
        if (call.automatic) {
            if (call.host.canAutomate(view.pkg) && automaticReturn(call, view, tree)) {
                call.beforeAction(view.pkg);
                completeAction(call, before, performGlobalAction(call.tool.equals("press_back") ? GLOBAL_ACTION_BACK : GLOBAL_ACTION_HOME));
                return;
            }
            NodeAction action = call.host.canAutomate(view.pkg) ? automaticAction(call, view, tree) : null;
            if (action == null) throw new Problem("STALE_SCREEN", "Read the screen again before continuing.");
            if (verifyTabAgain && (!action.tab || !action.node.equals(call.plannedTab)
                    || !rect(action.node).equals(rect(call.plannedTab))))
                throw new Problem("STALE_SCREEN", "The tab changed before it could be selected.");
            Rect box = rect(action.node);
            if (box.isEmpty()) throw new Problem("OUTSIDE_VIEWPORT", "Control bounds are empty.");
            if (action.tab) {
                requireVisibleTabTarget(view, box);
            } else if (call.tool.equals("tap_element") || call.tool.equals("tap")) {
                requireVisibleClickTarget(view, box);
                if (call.tool.equals("tap")) {
                    int x = a.optInt("x"), y = a.optInt("y");
                    gestureArea(view, x, y, x, y);
                }
            } else if (!call.tool.equals("swipe") && !call.tool.equals("scroll")) {
                gestureArea(view, box.centerX(), box.centerY(), box.centerX(), box.centerY());
            }
            call.beforeAction(view.pkg);
            boolean accepted = call.tool.equals("type_text") ? replaceText(action.node, a.optString("text"))
                    : action.node.performAction(action.action);
            completeAction(call, before, accepted);
            return;
        }
        switch (call.tool) {
            case "screenshot" -> capture(call, before, view);
            case "switch_tab" -> {
                var tab = requireTab(view, tree, a.optString("label"));
                if (!tab.equals(call.plannedTab) || !rect(tab).equals(rect(call.plannedTab)))
                    throw new Problem("STALE_SCREEN", "The tab changed before it could be selected.");
                requireVisibleTabTarget(view, rect(tab));
                call.beforeAction(view.pkg);
                completeAction(call, before, tab.performAction(AccessibilityNodeInfo.ACTION_CLICK));
            }
            case "tap", "long_press" -> gesture(call, view, before, a.optInt("x"), a.optInt("y"),
                    a.optInt("x"), a.optInt("y"), call.tool.equals("tap") ? 70 : 620);
            case "swipe" -> gesture(call, view, before, a.optInt("x1"), a.optInt("y1"),
                    a.optInt("x2"), a.optInt("y2"), a.optInt("duration_ms", 320));
            case "scroll" -> {
                NodeAction action = requireScroll(call, view, tree);
                call.beforeAction(view.pkg);
                completeAction(call, before, action.node.performAction(action.action));
            }
            case "tap_element" -> {
                AccessibilityNodeInfo node = requireMatch(call, view, tree, false).node;
                for (int i = 0; node != null && i < 10; i++, node = node.getParent()) {
                    if (!view.pkg.equals(str(node.getPackageName(), 180)) || node.getWindowId() != view.id || sensitive(node)) break;
                    Rect box = rect(node);
                    if (!node.isVisibleToUser() || !node.isClickable() || !node.isEnabled() || box.isEmpty()) continue;
                    requireVisibleClickTarget(view, box);
                    call.beforeAction(view.pkg);
                    completeAction(call, before, node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                    return;
                }
                throw new Problem("NOT_CLICKABLE", "No clickable control or matching clickable ancestor.");
            }
            case "type_text" -> {
                var node = requireMatch(call, view, tree, true).node;
                Rect box = rect(node);
                gestureArea(view, box.centerX(), box.centerY(), box.centerX(), box.centerY());
                call.beforeAction(view.pkg);
                completeAction(call, before, replaceText(node, a.optString("text")));
            }
            case "press_back", "press_home" -> {
                call.beforeAction(view.pkg);
                completeAction(call, before, performGlobalAction(call.tool.equals("press_back") ? GLOBAL_ACTION_BACK : GLOBAL_ACTION_HOME));
            }
            default -> throw new Problem("UNKNOWN_TOOL", "Unknown tool.");
        }
    }

    private static boolean replaceText(AccessibilityNodeInfo node, String text) {
        var arguments = new android.os.Bundle();
        arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments);
    }

    private String requireCalculation(Call call, Viewport view, Tree tree) {
        if (!CalculatorKeys.supported(this, view.pkg) || tree.truncated || hasUnderlyingAppWindow(view)) {
            throw new Problem("CALCULATOR_UNAVAILABLE", "Open a supported system Calculator with its keypad visible.");
        }
        String sequence = CalculatorKeys.sequence(call.args.optString("expression"));
        if (sequence == null) throw new Problem("INVALID_EXPRESSION", "Use a short sequence of digits and arithmetic operators.");
        if (call.args.optBoolean("reset")) sequence = "C" + sequence;
        for (int key : sequence.chars().distinct().toArray()) calculatorKey(view, tree, (char) key, false);
        return sequence;
    }

    private AccessibilityNodeInfo calculatorKey(Viewport view, Tree tree, char key, boolean requireEnabled) {
        AccessibilityNodeInfo match = null;
        for (Item item : tree.items) {
            var node = item.node;
            if ((requireEnabled && !node.isEnabled()) || CalculatorKeys.key(node) != key) continue;
            if (match != null) throw new Problem("CALCULATOR_KEY_UNAVAILABLE", "The calculator key appears more than once.");
            match = node;
        }
        if (match == null) throw new Problem("CALCULATOR_KEY_UNAVAILABLE", "A required calculator key is not currently available.");
        Rect box = rect(match);
        if (box.isEmpty()) throw new Problem("OUTSIDE_VIEWPORT", "The calculator key has no visible bounds.");
        gestureArea(view, box.centerX(), box.centerY(), box.centerX(), box.centerY());
        return match;
    }

    private void calculateNext(Call call, Anchor before, String sequence, int offset) {
        guarded(call, () -> {
            Viewport view = viewport(call);
            if (!view.pkg.equals(before.pkg) || view.id != before.id || !view.bounds.equals(before.bounds)
                    || (call.automatic && !call.host.canAutomate(view.pkg))) {
                throw new Problem("STALE_SCREEN", "The calculator changed during input. Read the current display before continuing.");
            }
            Tree tree = inspected(view);
            if (tree.truncated || hasUnderlyingAppWindow(view)) {
                throw new Problem("OBSCURED", "The calculator keypad is no longer completely available.");
            }
            if (offset == sequence.length()) {
                Reply reply = screenResult(call, view, tree, true);
                JSONObject display = reply.value().optJSONObject("calculator_display");
                if (sequence.endsWith("=") && display != null && !display.has("result")
                        && CalculatorKeys.isNumberOnDisplay(display.optString("formula"))) {
                    // Honor moves the visible answer into its formula field after the equal key.
                    J.put(display, "result", display.optString("formula"));
                    J.put(display, "result_source", "formula_after_equals");
                }
                if (sequence.endsWith("=")) {
                    Audit.add(this, display != null && display.has("result")
                            ? "CALCULATOR_RESULT_VISIBLE" : "CALCULATOR_RESULT_UNAVAILABLE");
                }
                J.put(reply.value(), "keys_applied", offset);
                J.put(reply.value(), "screen_change", before.equals(anchor(view, tree)) ? "unchanged" : "changed");
                call.finish(reply);
                return;
            }
            if (!calculatorKey(view, tree, sequence.charAt(offset), true).performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                throw new Problem("ACTION_REJECTED", "A calculator key was rejected. Read the current display before continuing.");
            }
            main.postDelayed(() -> calculateNext(call, before, sequence, offset + 1),
                    offset + 1 == sequence.length() ? 220L : 100L);
        });
    }

    private LaunchSample foregroundSample(Call call, String pkg) {
        try {
            Viewport view = viewport(call);
            Rect display = getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
            if (pkg.equals(view.pkg) && display.contains(view.bounds)) {
                return new LaunchSample(view.id, view.bounds);
            }
        } catch (Problem unavailable) {
            // Android can expose the new root before reporting the interactive window.
        }
        return null;
    }

    private void observeLaunch(Call call, String pkg, long until, LaunchSample previous, int repeated) {
        guarded(call, () -> {
            LaunchSample current = foregroundSample(call, pkg);
            int stable = current != null && current.equals(previous) ? repeated + 1 : 0;
            if (stable >= 2) {
                Reply reply = Reply.ok("package", pkg, "foreground_verified", true);
                try {
                    Viewport view = viewport(call);
                    if (!pkg.equals(view.pkg) || current.windowId != view.id)
                        throw new Problem("STALE_SCREEN", "The foreground changed again.");
                    J.put(reply.value(), "observation", screenResult(call, view, inspected(view), true, 9000).value());
                } catch (Problem unavailable) {
                    J.put(reply.value(), "observation_error", unavailable.code);
                }
                call.finish(reply);
                return;
            }
            if (SystemClock.uptimeMillis() >= until) {
                call.finish(Reply.fail("LAUNCH_NOT_OBSERVED", "Android did not bring the target app to the foreground."));
            } else {
                main.postDelayed(() -> observeLaunch(call, pkg, until, current, stable), 160);
            }
        });
    }

    private void completeAction(Call call, Anchor before, boolean accepted) {
        if (!accepted) {
            call.finish(Reply.fail("ACTION_REJECTED", "Android or the target control rejected the action.")); return;
        }
        observeChange(call, before, SystemClock.uptimeMillis() + 1050);
    }

    private void observeChange(Call call, Anchor before, long until) {
        main.postDelayed(() -> guarded(call, () -> {
            String change;
            var result = Reply.ok("android_accepted", true);
            try {
                Viewport view = viewport(call);
                Tree tree = inspected(view);
                change = before.equals(anchor(view, tree)) ? "unchanged" : "changed";
                if (change.equals("unchanged") && SystemClock.uptimeMillis() < until) {
                    observeChange(call, before, until);
                    return;
                }
                J.put(result.value(), "observation", screenResult(call, view, tree, true, 9000).value());
            } catch (Problem unavailable) {
                if (unavailable.code.equals("NO_WINDOW") && SystemClock.uptimeMillis() < until) {
                    observeChange(call, before, until);
                    return;
                }
                change = switch (unavailable.code) {
                    case "APP_NOT_ALLOWED" -> "left_allowlisted_window";
                    case "TARGET_OUTSIDE_TASK" -> "left_target_app";
                    default -> "unobservable";
                };
                J.put(result.value(), "observation_error", unavailable.code);
            }
            J.put(result.value(), "screen_change", change);
            call.finish(result);
        }), 130);
    }

    private void gesture(Call call, Viewport view, Anchor before, int x1, int y1, int x2, int y2, int ms) {
        gestureArea(view, x1, y1, x2, y2);
        Path path = new Path();
        path.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) path.lineTo(x2, y2);
        GestureDescription gesture = new GestureDescription.Builder().setDisplayId(android.view.Display.DEFAULT_DISPLAY)
                .addStroke(new GestureDescription.StrokeDescription(path, 0, ms)).build();
        call.beforeAction(view.pkg);
        if (!dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription value) { completeAction(call, before, true); }
            @Override public void onCancelled(GestureDescription value) {
                call.finish(Reply.fail("GESTURE_CANCELLED", "Android cancelled the gesture."));
            }
        }, main)) call.finish(Reply.fail("GESTURE_REJECTED", "Android did not dispatch the gesture."));
    }

    private void capture(Call call, Anchor before, Viewport view) {
        takeScreenshotOfWindow(view.id, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onFailure(int code) {
                call.finish(Reply.fail("SCREENSHOT_" + code, "Android disallowed or could not capture this window."));
            }
            @Override public void onSuccess(ScreenshotResult screenshot) {
                var hardware = screenshot.getHardwareBuffer();
                try {
                    guarded(call, () -> {
                        Viewport current = viewport(call);
                        if (!before.equals(anchor(current, inspected(current)))) {
                            throw new Problem("STALE_SCREEN", "The window changed during capture.");
                        }
                        Bitmap bitmap = Bitmap.wrapHardwareBuffer(hardware, screenshot.getColorSpace());
                        if (bitmap == null) throw new Problem("SCREENSHOT_FORMAT", "Android returned an unsupported format.");
                        Bitmap copy;
                        try { copy = bitmap.copy(Bitmap.Config.ARGB_8888, false); }
                        finally { bitmap.recycle(); }
                        if (copy == null) throw new Problem("SCREENSHOT_FORMAT", "Could not copy Android screenshot.");
                        try { encoder.execute(() -> encode(call, view, copy)); }
                        catch (RuntimeException failure) { copy.recycle(); throw failure; }
                    });
                } finally {
                    hardware.close();
                }
            }
        });
    }

    private void encode(Call call, Viewport view, Bitmap source) {
        Bitmap bitmap = source;
        try {
            double scale = Math.min(1d, 960d / Math.max(source.getWidth(), source.getHeight()));
            if (scale < 1) bitmap = Bitmap.createScaledBitmap(source, (int) (source.getWidth() * scale),
                    (int) (source.getHeight() * scale), true);
            var stream = new ByteArrayOutputStream();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 76, stream)) {
                call.finish(Reply.fail("ENCODE_FAILED", "Could not encode the screenshot.")); return;
            }
            if (call.live() && connected == this && Policy.awake(this)) {
                call.finish(new Reply(J.obj("package", view.pkg, "bounds", bounds(view.bounds), "width", bitmap.getWidth(),
                        "height", bitmap.getHeight()), Base64.getEncoder().encodeToString(stream.toByteArray()), false));
            } else call.finish(Reply.fail("STOPPED", "Capture was revoked."));
        } catch (RuntimeException failure) {
            call.finish(Reply.fail("ENCODE_FAILED", "Could not encode the screenshot."));
        } finally {
            if (bitmap != source) bitmap.recycle();
            source.recycle();
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
