package app.codexphonelite;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Only the native read-only controls identified in Honor's system file manager. */
final class HonorFileNavigation {
    static final String PACKAGE = "com.hihonor.filemanager";
    private static final String ID = PACKAGE + ":id/";
    private static final Set<String> SORT_LABELS = Set.of(
            "名称", "名稱", "时间", "時間", "大小", "类型", "類型", "标签", "標籤",
            "name", "time", "date", "size", "type", "tag", "tags");
    private static final Set<String> STORAGE_LABELS = Set.of("我的手机", "我的手機", "my phone");
    private static final Pattern FOLDER_COUNT = Pattern.compile(
            "(?:^|[\\s·–-])[0-9]+\\s*(?:项|項|个项目|個項目|items?)\\s*$", Pattern.CASE_INSENSITIVE);

    static AccessibilityNodeInfo target(AccessibilityNodeInfo selected, boolean sortPopup) {
        if (LowRiskActions.riskyPath(selected, true)) return null;
        var sort = sortOption(selected);
        if (sort != null || sortPopup) return sort;
        var parent = selected.getParent();
        if (parent != null && (ID + "ll_navigator_path_title").equals(parent.getViewIdResourceName())
                && clickable(selected, selected) && !selected.isLongClickable() && selected.getText() != null
                && STORAGE_LABELS.contains(selected.getText().toString().strip().toLowerCase(Locale.ROOT))) return selected;
        for (var node = selected; node != null && belongsTo(node, selected); node = node.getParent()) {
            String id = node.getViewIdResourceName();
            if ((ID + "sort_arrow_lyt").equals(id) && clickable(node, selected) && !node.isLongClickable()
                    && child(node, "sort_arrow") != null) return node;
            if (((ID + "sort_layout_content").equals(id) || (ID + "sort_layout").equals(id))
                    && clickable(node, selected) && !node.isLongClickable() && sortLabel(node)) return node;
            if ((ID + "layout_file_detail").equals(id)) {
                var subtitle = child(node, "file_subinfo");
                return clickable(node, selected) && child(node, "file_name") != null
                        && child(node, "list_dict_open") != null && subtitle != null
                        && isFolderSubtitle(subtitle.getText()) ? node : null;
            }
        }
        return null;
    }

    static boolean isFolderSubtitle(CharSequence subtitle) {
        return subtitle != null && subtitle.length() <= 120 && FOLDER_COUNT.matcher(subtitle).find();
    }

    private static boolean sortLabel(AccessibilityNodeInfo node) {
        var caption = child(node, "sort_tv");
        if (caption == null || caption.getText() == null) return false;
        String text = caption.getText().toString().strip().toLowerCase(Locale.ROOT);
        return (text.startsWith("按") && text.endsWith("排序")) || text.startsWith("sort by ");
    }

    private static AccessibilityNodeInfo sortOption(AccessibilityNodeInfo selected) {
        for (var row = selected; row != null && belongsTo(row, selected); row = row.getParent()) {
            if (!clickable(row, selected) || row.isLongClickable()) continue;
            var list = row.getParent();
            if (list == null || !"android.widget.ListView".contentEquals(list.getClassName())
                    || list.getChildCount() != 5 || child(row, "itemTextView") == null) return null;
            var labels = new HashSet<String>();
            for (int i = 0; i < list.getChildCount(); i++) {
                var candidate = list.getChild(i);
                if (candidate == null || !clickable(candidate, selected) || candidate.isLongClickable()) return null;
                var title = child(candidate, "itemTextView");
                if (title == null || title.getText() == null) return null;
                String label = title.getText().toString().strip().toLowerCase(Locale.ROOT);
                if (!SORT_LABELS.contains(label) || !labels.add(label) || LowRiskActions.riskyPath(title, true)) return null;
            }
            return row;
        }
        return null;
    }

    private static AccessibilityNodeInfo child(AccessibilityNodeInfo parent, String id) {
        var found = parent.findAccessibilityNodeInfosByViewId(ID + id);
        if (found.size() != 1) return null;
        var node = found.get(0);
        return node.isVisibleToUser() && belongsTo(node, parent) ? node : null;
    }

    private static boolean clickable(AccessibilityNodeInfo node, AccessibilityNodeInfo selected) {
        return belongsTo(node, selected) && node.isVisibleToUser() && node.isEnabled() && node.isClickable() && !node.isEditable();
    }

    private static boolean belongsTo(AccessibilityNodeInfo node, AccessibilityNodeInfo selected) {
        return node.getWindowId() == selected.getWindowId() && PACKAGE.equals(String.valueOf(node.getPackageName()));
    }

    private HonorFileNavigation() {}
}
