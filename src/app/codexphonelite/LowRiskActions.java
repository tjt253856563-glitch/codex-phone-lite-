package app.codexphonelite;

import android.text.InputType;
import android.view.accessibility.AccessibilityNodeInfo;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Allow only positive matches from the actual accessibility node, never a model-supplied risk label. */
final class LowRiskActions {
    private static final Set<String> NAVIGATION = Set.of(
            "details", "view details", "show more", "show less", "expand", "collapse", "search", "next page", "previous page",
            "详情", "查看详情", "查看全部", "展开", "收起", "搜索", "查找", "上一页", "下一页", "詳細", "查看詳情", "搜尋", "上一頁", "下一頁");
    private static final Set<String> CLOCK_TABS = Set.of("闹钟", "鬧鐘", "世界时钟", "世界時鐘", "秒表", "秒錶", "计时器", "計時器",
            "alarm", "alarms", "world clock", "stopwatch", "timer");
    private static final Set<String> FILE_TABS = Set.of("最近", "浏览", "瀏覽", "recents", "recent", "browse");
    private static final Pattern SENSITIVE = Pattern.compile(
            "删|刪|移除|清空|清除|抹除|永久|恢复出厂|恢復原廠|付款|支付|购买|購買|结算|結算|转账|轉帳|汇款|退款|银行卡|銀行卡|密碼|密码|验证码|驗證碼|权限|權限|授权|授權|账号|帳號|账户|帳戶|登录|登入|注销|註銷|"
            + "delete|erase|remove|wipe|factory.?reset|checkout|payment|purchase|transfer|bank.?card|password|passcode|verification|permission|authori[sz]e|account|sign.?in|log.?in|refund");
    private static final Pattern COMMIT = Pattern.compile(
            "发送|發送|送出|发布|發佈|发表|發表|提交|确认|確認|同意|允许|允許|安装|安裝|保存|儲存|分享|移動|移动|重命名|重新命名|封存|歸檔|归档|回复|回覆|轉寄|转发|"
            + "send|publish|submit|confirm|accept|allow|install|share|archive|rename|(?:^|[^a-z])(?:save|move|forward|reply)(?:$|[^a-z])");
    private static final Pattern OPEN_ITEM = Pattern.compile(
            "^(?:open|view|read) (?:this )?(?:folder|item|message|email|conversation|article|details)"
                    + "|(?:打开|開啟|查看|閱讀|阅读)(?:文件夹|資料夾|项目|項目|邮件|郵件|对话|對話|文章|详情|詳細資料)$");
    private static final Pattern SORT = Pattern.compile(
            "^(?:sort(?: by (?:date|name|size|time|type))?|ascending|descending|排序|排序方式|升序|降序|递增|递减|遞增|遞減|按(?:日期|时间|時間|名称|名稱|大小|类型|類型)排序)$");
    private static final Pattern PRACTICE_START = Pattern.compile(
            "^(?:开始今天的练习|開始今天的練習|继续未完成练习|繼續未完成練習)(?:\\s*\\(\\d+\\s*/\\s*\\d+\\s*[题題]\\))?$");
    private static final Pattern PRACTICE_STEP = Pattern.compile(
            "^(?:(?:记住了|記住了)[, ]*|(?:继续测|繼續測))?(?:下一个词|下一個詞|下一题|下一題|next word|next question)$"
                    + "|^(?:上一个词(?:[, ]*再看一眼)?|上一個詞(?:[, ]*再看一眼)?|上一题|上一題|previous word|previous question"
                    + "|看完了[, ]*开始随机词义测验|看完了[, ]*開始隨機詞義測驗)$");
    private static final Set<String> AMBIGUOUS_STEP = Set.of("下一步", "下一项", "下一項", "next", "next step", "continue", "继续", "繼續");
    private static final Pattern LEARNING_CONTEXT = Pattern.compile(
            "练习|練習|复习|複習|詞義|词义|测验|測驗|测词|測詞|quiz|practice|lesson|exercise|flashcard|vocabulary");
    private static final Pattern PROGRESS = Pattern.compile("(?:^|[^0-9])([0-9]{1,3})\\s*/\\s*([0-9]{1,3})(?![0-9])");
    private static final Pattern CHOICE_LABEL = Pattern.compile("^([a-d])[.、]\\s+.+$");
    private static final Pattern DRAFT_HINT = Pattern.compile(
            "^(?:搜索.*|搜尋.*|查找.*|输入消息.*|輸入訊息.*|发消息给.*|發訊息給.*|发送消息.*|發送訊息.*|给.{1,40}发消息"
            + "|search(?: .{1,100})?|(?:type|write|enter|send) (?:a |your )?message(?: .{1,80})?|message (?:input|composer))$");

    private LowRiskActions() {}

    static boolean isClockTabLabel(CharSequence label) { return CLOCK_TABS.contains(normalize(label)); }
    static boolean isFileTabLabel(CharSequence label) { return FILE_TABS.contains(normalize(label)); }

    static boolean isNavigation(AccessibilityNodeInfo node) {
        return !node.isCheckable() && !node.isEditable() && !node.isLongClickable()
                && (NAVIGATION.contains(normalize(node.getText())) || NAVIGATION.contains(normalize(node.getContentDescription())))
                && !riskyPath(node, true);
    }

    static boolean declaredNavigation(AccessibilityNodeInfo node, String intent) {
        if (!node.isEnabled() || !node.isClickable() || node.isEditable() || node.isCheckable()
                || node.isLongClickable() || riskyPath(node, true)) return false;
        for (var action : node.getActionList()) {
            if (action.getId() != AccessibilityNodeInfo.ACTION_CLICK) continue;
            String label = normalize(action.getLabel());
            return switch (intent) {
                case "navigate" -> NAVIGATION.contains(label);
                case "open_item" -> OPEN_ITEM.matcher(label).matches();
                case "sort" -> SORT.matcher(label).matches();
                default -> false;
            };
        }
        return false;
    }

    static boolean practiceNavigation(AccessibilityNodeInfo node, boolean explicitNavigation) {
        if (!isOrdinaryButton(node) || riskyPath(node, true)) return false;
        String label = normalize(node.getText());
        if (label.isEmpty()) label = normalize(node.getContentDescription());
        if (PRACTICE_START.matcher(label).matches()) return true;
        boolean specific = PRACTICE_STEP.matcher(label).matches();
        if (!specific && !(explicitNavigation && AMBIGUOUS_STEP.contains(label))) return false;
        for (var parent = node.getParent(); parent != null; parent = parent.getParent()) {
            if ("android.webkit.WebView".equals(String.valueOf(parent.getClassName())) || parent.getParent() == null) break;
            int evidence = practiceEvidence(parent, node, specific);
            if (evidence != 0) return evidence > 0;
        }
        return false;
    }

    static boolean isChoiceButton(AccessibilityNodeInfo node) {
        if (!isOrdinaryButton(node)) return false;
        var label = CHOICE_LABEL.matcher(normalize(node.getText()));
        var group = node.getParent();
        if (!label.matches() || group == null || group.getChildCount() > 32) return false;
        int choices = 0;
        for (int i = 0; i < group.getChildCount(); i++) {
            var child = group.getChild(i);
            if (child == null || !child.isVisibleToUser() || !child.isClickable()) continue;
            var siblingLabel = CHOICE_LABEL.matcher(normalize(child.getText()));
            if (!isOrdinaryButton(child) || !siblingLabel.matches() || child.getWindowId() != node.getWindowId()
                    || !String.valueOf(node.getPackageName()).equals(String.valueOf(child.getPackageName()))) return false;
            int bit = 1 << (siblingLabel.group(1).charAt(0) - 'a');
            if ((choices & bit) != 0) return false;
            choices |= bit;
        }
        return Integer.bitCount(choices) >= 2;
    }

    private static boolean isOrdinaryButton(AccessibilityNodeInfo node) {
        return "android.widget.Button".equals(String.valueOf(node.getClassName())) && node.isEnabled()
                && node.isClickable() && !node.isEditable() && !node.isCheckable() && !node.isLongClickable();
    }

    private static int practiceEvidence(AccessibilityNodeInfo panel, AccessibilityNodeInfo target, boolean specific) {
        // Negative evidence stops the search instead of letting a larger ancestor override it.
        var pending = new ArrayDeque<AccessibilityNodeInfo>();
        pending.add(panel);
        boolean learning = false, progress = false;
        for (int visited = 0; !pending.isEmpty(); visited++) {
            if (visited + pending.size() > 48) return -1;
            var node = pending.remove();
            if (!node.isVisibleToUser() || node.getWindowId() != target.getWindowId()
                    || !String.valueOf(target.getPackageName()).equals(String.valueOf(node.getPackageName()))) continue;
            if (matchesRisk(node.getText(), true) || matchesRisk(node.getContentDescription(), true)
                    || matchesRisk(node.getViewIdResourceName(), true) || node.isEditable()) return -1;
            if (!node.isClickable()) {
                String text = normalize(node.getText());
                learning |= LEARNING_CONTEXT.matcher(text).find();
                var counter = PROGRESS.matcher(text);
                if (counter.find()) {
                    int current = Integer.parseInt(counter.group(1)), total = Integer.parseInt(counter.group(2));
                    progress |= total > 0 && (specific ? current <= total : current < total);
                }
            }
            for (int i = 0; i < node.getChildCount(); i++) {
                var child = node.getChild(i);
                if (child != null) pending.add(child);
            }
        }
        return learning && progress ? 1 : 0;
    }

    static boolean isEmptyDraft(AccessibilityNodeInfo node, String text) {
        int type = node.getInputType();
        if (!node.isEditable() || (type & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT
                || (!node.isShowingHintText() && node.getText() != null && node.getText().length() > 0)
                || text.codePoints().anyMatch(p -> Character.isISOControl(p) || Character.getType(p) == Character.LINE_SEPARATOR
                        || Character.getType(p) == Character.PARAGRAPH_SEPARATOR)) return false;
        return !riskyPath(node, false) && (draftHint(node.getHintText()) || draftHint(node.getContentDescription())
                || (node.isShowingHintText() && draftHint(node.getText())));
    }

    private static boolean draftHint(CharSequence value) { return DRAFT_HINT.matcher(normalize(value)).matches(); }

    static boolean riskyPath(AccessibilityNodeInfo node, boolean click) {
        for (int depth = 0; node != null && depth < 25; node = node.getParent(), depth++) {
            if (matchesRisk(node.getViewIdResourceName(), click) || matchesRisk(node.getContentDescription(), click)
                    || matchesRisk(node.getHintText(), click) || (!node.isEditable() && matchesRisk(node.getText(), click))) return true;
        }
        return node != null;
    }

    private static boolean matchesRisk(CharSequence value, boolean click) {
        if (value == null) return false;
        if (value.length() > 512) return true;
        String text = normalize(value);
        return SENSITIVE.matcher(text).find() || (click && COMMIT.matcher(text).find());
    }

    private static String normalize(CharSequence value) {
        return value == null || value.length() > 512 ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).strip();
    }
}
