package com.zun.th095;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.KeyEvent;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * One-to-one bindings from Android physical key codes (volume buttons,
 * keyboard keys, gamepad buttons delivered as key events) to TH15's native
 * input bits. Gameplay itself stays in libmain; Java only translates captured
 * hardware key down/up events and persists the chosen assignment.
 */
final class HardwareKeys {
    /** Same order as UiText.hardwareActions. */
    static final int[] ACTION_MASKS = {
            0x00001, // Shot (Z)
            0x00002, // Bomb (X)
            0x00008, // Focus (Shift)
            0x00100, // Pause / Back (Esc)
            0x00010, // Up
            0x00020, // Down
            0x00040, // Left
            0x00080, // Right
            0x80000, // Confirm (Enter)
            0x00200  // Skip dialogue (Ctrl)
    };
    private static final String PREFS = "port";
    private static final String KEY = "hardware_bindings";

    private final SharedPreferences prefs;
    private final LinkedHashMap<Integer, Integer> bindings = new LinkedHashMap<>();

    HardwareKeys(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        reload();
    }

    void reload() {
        bindings.clear();
        String raw = prefs.getString(KEY, "");
        if (raw == null || raw.isEmpty()) return;
        for (String part : raw.split(",")) {
            int colon = part.indexOf(':');
            if (colon <= 0) continue;
            try {
                int key = Integer.parseInt(part.substring(0, colon));
                int mask = Integer.parseInt(part.substring(colon + 1));
                if (isBindable(key) && isValidAction(mask)) bindings.put(key, mask);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    static boolean isValidAction(int mask) {
        for (int candidate : ACTION_MASKS) if (candidate == mask) return true;
        return false;
    }

    /** Reserve navigation/power keys; volume, keyboard and gamepad buttons are allowed. */
    static boolean isBindable(int keyCode) {
        if (keyCode <= 0) return false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_APP_SWITCH:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_MENU:
                return false;
            default:
                return true;
        }
    }

    int actionFor(int keyCode) {
        Integer action = bindings.get(keyCode);
        return action == null ? 0 : action;
    }

    int keyForAction(int actionMask) {
        for (Map.Entry<Integer, Integer> entry : bindings.entrySet()) {
            if (entry.getValue() == actionMask) return entry.getKey();
        }
        return 0;
    }

    int maskForHeld(Set<Integer> heldCodes) {
        int mask = 0;
        for (int code : heldCodes) mask |= actionFor(code);
        return mask;
    }

    /** Replaces both the action's old key and this key's old action. */
    void bind(int keyCode, int actionMask) {
        if (!isBindable(keyCode) || !isValidAction(actionMask)) return;
        Iterator<Map.Entry<Integer, Integer>> entries = bindings.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<Integer, Integer> entry = entries.next();
            if (entry.getKey() == keyCode || entry.getValue() == actionMask) entries.remove();
        }
        bindings.put(keyCode, actionMask);
        save();
    }

    void clear() {
        bindings.clear();
        save();
    }

    private void save() {
        StringBuilder encoded = new StringBuilder();
        for (Map.Entry<Integer, Integer> entry : bindings.entrySet()) {
            if (encoded.length() > 0) encoded.append(',');
            encoded.append(entry.getKey()).append(':').append(entry.getValue());
        }
        prefs.edit().putString(KEY, encoded.toString()).apply();
    }

    /** Human-readable Android physical-key name, without KEYCODE_ prefix. */
    static String keyName(int keyCode) {
        String name = KeyEvent.keyCodeToString(keyCode);
        if (name == null) return Integer.toString(keyCode);
        if (name.startsWith("KEYCODE_")) name = name.substring("KEYCODE_".length());
        return name.replace('_', ' ');
    }
}

