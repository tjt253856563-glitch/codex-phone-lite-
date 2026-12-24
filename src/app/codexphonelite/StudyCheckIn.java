package app.codexphonelite;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.accessibility.AccessibilityNodeInfo;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Native actions verified against the signed offline study app's visible exercise. */
final class StudyCheckIn {
    static final String PACKAGE = "cn.tanshen.englishcheckin";
    private static final byte[] SIGNER = HexFormat.of().parseHex(
            "40480a8ee4c31e095f2afe3b1114a09a40815e89395158216dba99d980804fd6");
    private static final Pattern COMPLETE_REQUEST = Pattern.compile(
            "(?:完成|做完|打完).{0,16}(?:英语打卡|今日打卡|今天的打卡|打卡)");
    private static final Pattern LIMIT_REQUEST = Pattern.compile(
            "(?:不要|不必|无需|不用|不|别|先别)\\s*(?:提交|完成|打卡)|只(?:看|读|预习|复习)");
    private static final Pattern CHOICE = Pattern.compile("^[A-D][.、]\\s+.+$");
    private static final Pattern STUDY_ADVANCE = Pattern.compile(
            "^(?:记住了[, ]*下一个词|上一个词[, ]*再看一眼|看完了[, ]*开始随机词义测验|继续测下一个词)$");
    private static final Pattern REVIEW_ADVANCE = Pattern.compile(
            "^(?:下一项|继续复习|记住了[, ]*(?:继续[; ]*这个词稍后再测|重新测这项))$");
    private static final Pattern READING_NAVIGATION = Pattern.compile(
            "^(?:看题目\\s*↗?|回第\\s*[1-9][0-9]?\\s*题|定位原文\\s*·\\s*第\\s*[1-9][0-9]?\\s*段(?:\\s*·\\s*.+)?)$");

    static boolean trusted(Context context) {
        return context.getPackageManager().hasSigningCertificate(PACKAGE, SIGNER, PackageManager.CERT_INPUT_SHA256)
                && context.getPackageManager().checkPermission("android.permission.INTERNET", PACKAGE) == PackageManager.PERMISSION_DENIED;
    }

    static boolean completionRequested(String request, boolean pinned) {
        return request != null && (pinned || request.contains("英语打卡"))
                && COMPLETE_REQUEST.matcher(request).find() && !LIMIT_REQUEST.matcher(request).find();
    }

    static AccessibilityNodeInfo target(AccessibilityNodeInfo selected, boolean complete, String intent) {
        if (!PACKAGE.equals(String.valueOf(selected.getPackageName())) || !selected.isVisibleToUser()
                || !selected.isEnabled() || selected.isEditable()) return null;
        String label = normalized(selected.getText());
        if (label.isEmpty()) label = normalized(selected.getContentDescription());
        String id = String.valueOf(selected.getViewIdResourceName());
        if (complete && selected.isClickable()) {
            if ("gradeBtn".equals(id) && label.equals("提交答案,查看解析") && hasAncestor(selected, "exercise")) return selected;
            if ("masteryFinish".equals(id) && label.equals("全部过关,完成今日打卡") && hasAncestor(selected, "masteryPage"))
                return selected;
        }
        if ("change".equals(intent)) return null;
        // The label on a verified quiz choice is answer content, not an action like Share or Save.
        if ((hasAncestor(selected, "preparationBody") || hasAncestor(selected, "masteryTask"))
                && LowRiskActions.isChoiceButton(selected)) return selected;
        if (hasAncestor(selected, "questions")) {
            if (radio(selected)) return selected;
            var answer = CHOICE.matcher(label).matches() ? optionRadio(selected.getParent()) : optionRadio(selected);
            if (answer != null) return answer;
        }
        if (LowRiskActions.riskyPath(selected, true)) return null;
        if (selected.isClickable() && !selected.isLongClickable()) {
            if (STUDY_ADVANCE.matcher(label).matches() && hasAncestor(selected, "preparationButtons")) return selected;
            if ("beginPreparedExercise".equals(id) && label.equals("单词全部过关,开始做题")
                    && hasAncestor(selected, "preparationButtons")) return selected;
            if ("completeBtn".equals(id) && label.equals("开始错题与词义闯关") && hasAncestor(selected, "exercise")) return selected;
            if ("masteryNext".equals(id) && REVIEW_ADVANCE.matcher(label).matches() && hasAncestor(selected, "masteryPage"))
                return selected;
            if ("masteryFinish".equals(id) && label.equals("今日已打卡,返回首页") && hasAncestor(selected, "masteryPage"))
                return selected;
            if (READING_NAVIGATION.matcher(label).matches() && hasAncestor(selected, "exercise")) return selected;
        }
        return null;
    }

    private static AccessibilityNodeInfo optionRadio(AccessibilityNodeInfo row) {
        AccessibilityNodeInfo choice = null;
        boolean option = false;
        for (int i = 0; row != null && i < row.getChildCount(); i++) {
            var child = row.getChild(i);
            if (child == null || !child.isVisibleToUser()) continue;
            if (!radio(child)) {
                option |= CHOICE.matcher(normalized(child.getText())).matches();
                continue;
            }
            if (choice != null) return null;
            choice = child;
        }
        return option ? choice : null;
    }

    private static boolean radio(AccessibilityNodeInfo node) {
        return node != null && "android.widget.RadioButton".equals(String.valueOf(node.getClassName()))
                && node.isVisibleToUser() && node.isEnabled() && node.isClickable() && node.isCheckable()
                && PACKAGE.equals(String.valueOf(node.getPackageName()));
    }

    private static boolean hasAncestor(AccessibilityNodeInfo node, String id) {
        for (var parent = node.getParent(); parent != null && parent.getWindowId() == node.getWindowId()
                && PACKAGE.equals(String.valueOf(parent.getPackageName())); parent = parent.getParent()) {
            if (id.equals(parent.getViewIdResourceName())) return true;
        }
        return false;
    }

    private static String normalized(CharSequence text) {
        return text == null || text.length() > 300 ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
    }

    private StudyCheckIn() {}
}
