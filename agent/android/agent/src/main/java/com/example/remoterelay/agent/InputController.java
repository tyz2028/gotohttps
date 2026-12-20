package com.example.remoterelay.agent;

import android.accessibilityservice.AccessibilityService;
import android.view.KeyEvent;

import org.json.JSONObject;

/** 输入映射：优先用无障碍手势（低延迟），无无障碍时用 Shizuku input，按键/文本走 Shizuku。 */
final class InputController {
    private float downX = -1f, downY = -1f, lastX = -1f, lastY = -1f;
    private boolean pressed = false;

    void handleMouse(JSONObject p) {
        String action = p.optString("action", "");
        float x = (float) p.optDouble("x", 0);
        float y = (float) p.optDouble("y", 0);
        if ("down".equals(action)) {
            downX = x;
            downY = y;
            lastX = x;
            lastY = y;
            pressed = true;
        } else if ("move".equals(action)) {
            if (pressed) {
                lastX = x;
                lastY = y;
            }
        } else if ("up".equals(action)) {
            float sx = pressed ? downX : x;
            float sy = pressed ? downY : y;
            float ex = x, ey = y;
            pressed = false;
            float dx = ex - sx, dy = ey - sy;
            double dist = Math.hypot(dx, dy);
            if (dist > 20) {
                swipe(sx, sy, ex, ey, 120);
            } else {
                tap(x, y);
            }
        } else if ("scroll".equals(action)) {
            int delta = p.optInt("delta", 0);
            if (delta == 0) return;
            float cx = x > 0 ? x : 540f;
            float cy = y > 0 ? y : 1200f;
            float span = Math.min(700f, Math.max(200f, Math.abs(delta) * 0.8f));
            if (delta > 0) swipe(cx, cy + span / 2, cx, cy - span / 2, 160);
            else swipe(cx, cy - span / 2, cx, cy + span / 2, 160);
        }
    }

    void handleKey(JSONObject p) {
        String action = p.optString("action", "down");
        if (!"down".equals(action)) return;
        String key = p.optString("key", "");
        String code = p.optString("code", "");
        String mapped = mapKey(code, key);
        if (mapped != null) {
            keyEvent(mapped);
            return;
        }
        if (key.length() == 1) {
            inputText(key);
            return;
        }
        // 常见控制字符兜底
        if ("Enter".equals(key)) keyEvent("KEYCODE_ENTER");
        else if ("Backspace".equals(key)) keyEvent("KEYCODE_DEL");
        else if ("Tab".equals(key)) keyEvent("KEYCODE_TAB");
        else if ("Delete".equals(key)) keyEvent("KEYCODE_FORWARD_DEL");
        else if ("Escape".equals(key)) keyEvent("KEYCODE_ESCAPE");
        else if (" ".equals(key)) keyEvent("KEYCODE_SPACE");
    }

    private String mapKey(String code, String key) {
        if (code != null) {
            switch (code) {
                case "Enter": return "KEYCODE_ENTER";
                case "Backspace": return "KEYCODE_DEL";
                case "Tab": return "KEYCODE_TAB";
                case "Delete": return "KEYCODE_FORWARD_DEL";
                case "Escape": return "KEYCODE_ESCAPE";
                case "Space": return "KEYCODE_SPACE";
                case "ArrowUp": return "KEYCODE_DPAD_UP";
                case "ArrowDown": return "KEYCODE_DPAD_DOWN";
                case "ArrowLeft": return "KEYCODE_DPAD_LEFT";
                case "ArrowRight": return "KEYCODE_DPAD_RIGHT";
                case "Home": return "KEYCODE_MOVE_HOME";
                case "End": return "KEYCODE_MOVE_END";
                case "PageUp": return "KEYCODE_PAGE_UP";
                case "PageDown": return "KEYCODE_PAGE_DOWN";
                case "Insert": return "KEYCODE_INSERT";
                case "ShiftLeft": return "KEYCODE_SHIFT_LEFT";
                case "ShiftRight": return "KEYCODE_SHIFT_RIGHT";
                case "ControlLeft": return "KEYCODE_CTRL_LEFT";
                case "ControlRight": return "KEYCODE_CTRL_RIGHT";
                case "AltLeft": return "KEYCODE_ALT_LEFT";
                case "AltRight": return "KEYCODE_ALT_RIGHT";
                case "CapsLock": return "KEYCODE_CAPS_LOCK";
                case "F1": return "KEYCODE_F1";
                case "F2": return "KEYCODE_F2";
                case "F3": return "KEYCODE_F3";
                case "F4": return "KEYCODE_F4";
                case "F5": return "KEYCODE_F5";
                case "F6": return "KEYCODE_F6";
                case "F7": return "KEYCODE_F7";
                case "F8": return "KEYCODE_F8";
                case "F9": return "KEYCODE_F9";
                case "F10": return "KEYCODE_F10";
                case "F11": return "KEYCODE_F11";
                case "F12": return "KEYCODE_F12";
                default: break;
            }
        }
        if ("Backspace".equals(key)) return "KEYCODE_DEL";
        if ("Enter".equals(key)) return "KEYCODE_ENTER";
        if ("Tab".equals(key)) return "KEYCODE_TAB";
        if ("Delete".equals(key)) return "KEYCODE_FORWARD_DEL";
        if ("Escape".equals(key)) return "KEYCODE_ESCAPE";
        return null;
    }

    boolean tap(float x, float y) {
        RelayAccessibilityService a = RelayAccessibilityService.get();
        if (a != null) return a.tap(x, y);
        if (ShizukuUtils.authorized()) {
            ShizukuUtils.run("input tap " + Math.round(x) + " " + Math.round(y));
            return true;
        }
        return false;
    }

    boolean swipe(float x1, float y1, float x2, float y2, long ms) {
        RelayAccessibilityService a = RelayAccessibilityService.get();
        if (a != null) return a.swipe(x1, y1, x2, y2, ms);
        if (ShizukuUtils.authorized()) {
            ShizukuUtils.run("input swipe " + Math.round(x1) + " " + Math.round(y1)
                    + " " + Math.round(x2) + " " + Math.round(y2) + " " + ms);
            return true;
        }
        return false;
    }

    void keyEvent(String keycode) {
        // 系统导航键优先无障碍全局动作
        RelayAccessibilityService a = RelayAccessibilityService.get();
        if (a != null) {
            if ("KEYCODE_BACK".equals(keycode)) {
                a.globalAction(AccessibilityService.GLOBAL_ACTION_BACK);
                return;
            }
            if ("KEYCODE_HOME".equals(keycode)) {
                a.globalAction(AccessibilityService.GLOBAL_ACTION_HOME);
                return;
            }
            if ("KEYCODE_APP_SWITCH".equals(keycode)) {
                a.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
                return;
            }
        }
        if (ShizukuUtils.authorized()) {
            ShizukuUtils.run("input keyevent " + keycode);
        }
    }

    void inputText(String text) {
        if (!ShizukuUtils.authorized()) return;
        String v = text.replace(" ", "%s");
        ShizukuUtils.run("input text " + ShizukuUtils.shellQuote(v));
    }

    static String keyEventName(String key) {
        if (key == null) return "";
        return key;
    }

    // 保留：用 Android KeyEvent 状态不影响逻辑
    static int androidKeyCode(int vk) { return KeyEvent.KEYCODE_UNKNOWN; }
}
