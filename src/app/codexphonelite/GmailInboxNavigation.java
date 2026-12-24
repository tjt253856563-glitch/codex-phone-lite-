package app.codexphonelite;

import android.content.Context;
import android.content.pm.PackageManager;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.HexFormat;
import java.util.Set;

/** Recognize the message-opening action on Google's signed native Gmail list. */
final class GmailInboxNavigation {
    static final String PACKAGE = "com.google.android.gm";
    private static final String ID = PACKAGE + ":id/";
    private static final String CONTENT = ID + "viewified_conversation_item_view";
    private static final Set<String> MESSAGE_CONTENT = Set.of(
            ID + "senders", ID + "subject", ID + "snippet", ID + "date", CONTENT);
    private static final byte[] SIGNER = HexFormat.of().parseHex(
            "7ce83c1b71f3d572fed04c8d40c5cb10ff75e6d87d9df6fbd53f0468c2905053");
    private static final byte[] PREVIOUS_SIGNER = HexFormat.of().parseHex(
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83");

    static boolean trusted(Context context) {
        var manager = context.getPackageManager();
        return manager.hasSigningCertificate(PACKAGE, SIGNER, PackageManager.CERT_INPUT_SHA256)
                || manager.hasSigningCertificate(PACKAGE, PREVIOUS_SIGNER, PackageManager.CERT_INPUT_SHA256);
    }

    static AccessibilityNodeInfo openMessage(AccessibilityNodeInfo selected) {
        if (!PACKAGE.equals(String.valueOf(selected.getPackageName()))) return null;
        var row = selected;
        if (!insideThreadList(row)) {
            String id = selected.getViewIdResourceName();
            if (id == null || !MESSAGE_CONTENT.contains(id) || selected.isClickable() || selected.isEditable()) return null;
            var content = CONTENT.equals(id) ? selected : selected.getParent();
            if (content == null || !CONTENT.equals(content.getViewIdResourceName())) return null;
            row = content.getParent();
            if (row == null || !insideThreadList(row)) return null;
        }
        if (!PACKAGE.equals(String.valueOf(row.getPackageName())) || row.getWindowId() != selected.getWindowId()
                || !row.isVisibleToUser() || !row.isEnabled() || !row.isClickable() || row.isEditable()
                || row.isCheckable() || LowRiskActions.riskyPath(row, true)
                || row.findAccessibilityNodeInfosByViewId(CONTENT).size() != 1
                || row.findAccessibilityNodeInfosByViewId(ID + "subject").size() != 1
                || row.findAccessibilityNodeInfosByViewId(ID + "senders").size() != 1) return null;
        return row;
    }

    private static boolean insideThreadList(AccessibilityNodeInfo row) {
        var parent = row.getParent();
        return parent != null && (ID + "thread_list_view").equals(parent.getViewIdResourceName());
    }

    private GmailInboxNavigation() {}
}
