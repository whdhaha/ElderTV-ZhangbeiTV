package com.eldertv.launcher;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * 无人值守安装：仅在系统安装器弹窗出现时自动点击「安装 / 确定 / 继续」。
 * 不读取、不上传任何屏幕内容，也不需要长辈操作。
 * 该权限在覆盖安装（同签名）后会保留，只需首次开启一次。
 */
public class AutoInstallService extends AccessibilityService {

    private static long lastClickAt = 0;

    @Override
    protected void onServiceConnected() {
        AccessibilityServiceInfo info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        info.notificationTimeout = 100;
        setServiceInfo(info);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;

        CharSequence pkg = event.getPackageName();
        if (pkg == null) return;
        String p = pkg.toString();
        // 只处理系统安装器，避免误点其他应用的「确定」
        if (!p.contains("packageinstaller") && !p.contains("permissioncontroller")) return;

        long now = System.currentTimeMillis();
        if (now - lastClickAt < 600) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        if (clickConfirm(root)) lastClickAt = now;
    }

    private boolean clickConfirm(AccessibilityNodeInfo node) {
        if (node == null) return false;
        String text = node.getText() == null ? "" : node.getText().toString().trim();
        String desc = node.getContentDescription() == null ? "" : node.getContentDescription().toString().trim();
        String s = text.isEmpty() ? desc : text;

        boolean match = s.equals("安装") || s.equals("确定") || s.equals("继续")
                || s.equals("始终允许") || s.equals("允许")
                || s.equalsIgnoreCase("Install") || s.equalsIgnoreCase("OK")
                || s.equalsIgnoreCase("Continue") || s.equalsIgnoreCase("Done");
        if (match && node.isClickable() && node.isEnabled()) {
            return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }
        // 有些安装器按钮本身不可点击，点击事件挂在父容器上
        if (match && !node.isClickable()) {
            AccessibilityNodeInfo parent = node.getParent();
            if (parent != null && parent.isClickable() && parent.isEnabled()) {
                return parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            if (clickConfirm(node.getChild(i))) return true;
        }
        return false;
    }

    @Override
    public void onInterrupt() { }

    /** 当前是否已开启无人值守安装权限 */
    public static boolean isEnabled(android.content.Context ctx) {
        try {
            String flat = android.provider.Settings.Secure.getString(
                    ctx.getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (flat == null) return false;
            String self = ctx.getPackageName() + "/" + AutoInstallService.class.getName();
            for (String part : flat.split(":")) {
                if (self.equals(part) || part.equalsIgnoreCase(self)) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }
}
