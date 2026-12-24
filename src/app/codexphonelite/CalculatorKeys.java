package app.codexphonelite;

import android.content.Context;
import android.view.accessibility.AccessibilityNodeInfo;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class CalculatorKeys {
    private static final Set<String> PACKAGES = Set.of("com.hihonor.calculator", "com.huawei.calculator",
            "com.android.calculator2", "com.google.android.calculator");
    private static final Set<String> CLEAR_IDS = Set.of("clr", "clear", "clear_all", "ac", "op_clr", "btn_clear", "btn_clr",
            "btn_ac", "key_clear", "key_clr", "key_ac");
    private static final Pattern EXPRESSION = Pattern.compile("[0-9]+(?:\\.[0-9]+)?(?:[+*/-][0-9]+(?:\\.[0-9]+)?){0,8}=?");
    private static final Pattern DISPLAY_NUMBER = Pattern.compile("[+−-]?[0-9.,'’ ]+[0-9](?:[eE][+−-]?[0-9]+)?|[+−-]?[0-9]");

    static boolean supported(Context context, String pkg) {
        return PACKAGES.contains(pkg) && Policy.installedSystemApp(context, pkg);
    }

    static String sequence(String expression) {
        String value = normalize(expression).replace(" ", "");
        return value.length() <= 32 && EXPRESSION.matcher(value).matches() ? value : null;
    }

    static boolean isNumberOnDisplay(String visible) {
        return DISPLAY_NUMBER.matcher(Normalizer.normalize(visible, Normalizer.Form.NFKC).strip()).matches();
    }

    static char key(AccessibilityNodeInfo node) {
        if (!node.isClickable() || node.isEditable() || node.isCheckable() || node.isLongClickable()) return 0;
        char text = label(node.getText()), description = label(node.getContentDescription());
        if (text != 0 && description != 0 && text != description) return 0;
        char key = text != 0 ? text : description;
        if (key == 'C') {
            String id = normalize(node.getViewIdResourceName());
            return CLEAR_IDS.contains(id.substring(id.lastIndexOf('/') + 1))
                    && !LowRiskActions.riskyPath(node.getParent(), true) ? key : 0;
        }
        return key != 0 && !LowRiskActions.riskyPath(node, true) ? key : 0;
    }

    static char label(CharSequence raw) {
        return switch (normalize(raw)) {
            case "0" -> '0';
            case "1" -> '1';
            case "2" -> '2';
            case "3" -> '3';
            case "4" -> '4';
            case "5" -> '5';
            case "6" -> '6';
            case "7" -> '7';
            case "8" -> '8';
            case "9" -> '9';
            case ".", "decimal", "decimal point", "小数点", "小數點" -> '.';
            case "+", "plus", "add", "加", "加号", "加號" -> '+';
            case "-", "minus", "subtract", "减", "減", "减号", "減號" -> '-';
            case "*", "times", "multiply", "乘", "乘号", "乘號" -> '*';
            case "/", "divide", "division", "除", "除以", "除号", "除號" -> '/';
            case "=", "equals", "equal", "等于", "等於", "等号", "等號" -> '=';
            case "ac", "c", "clear", "clear all", "清除", "清空", "全部清除" -> 'C';
            default -> 0;
        };
    }

    private static String normalize(CharSequence value) {
        return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).strip().replace('×', '*').replace('÷', '/').replace('−', '-');
    }

    private CalculatorKeys() {}
}
