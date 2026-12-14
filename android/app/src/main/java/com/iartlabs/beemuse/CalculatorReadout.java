package com.iartlabs.beemuse;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/** A zero-to-digit probe reads the same display before and after a gesture. */
final class CalculatorReadout {
    private static final String[] DISPLAY_IDS = {"result", "formula", "result_final", "display"};
    final String viewId;
    final String digit;

    private CalculatorReadout(String viewId, String digit) {
        this.viewId = viewId;
        this.digit = digit;
    }

    static CalculatorReadout before(AccessibilityNodeInfo root, DeviceActions action) {
        if (!action.type.equals("label") || !action.argument.matches("[1-9]")) return null;
        CalculatorReadout candidate = null;
        for (String name : DISPLAY_IDS) {
            String id = root.getPackageName() + ":id/" + name;
            if (!shows(root, id, "0")) continue;
            if (candidate != null) return null;
            candidate = new CalculatorReadout(id, action.argument);
        }
        return candidate;
    }

    boolean confirmed(AccessibilityNodeInfo root) {
        return shows(root, viewId, digit);
    }

    private static boolean shows(AccessibilityNodeInfo root, String id, String value) {
        List<AccessibilityNodeInfo> matches = root.findAccessibilityNodeInfosByViewId(id);
        if (matches.size() != 1) return false;
        AccessibilityNodeInfo node = matches.get(0);
        return node.refresh() && node.isVisibleToUser() && !node.isPassword() && !node.isClickable()
                && !node.isEditable() && node.getText() != null && value.contentEquals(node.getText())
                && !String.valueOf(node.getClassName()).endsWith("Button");
    }
}
