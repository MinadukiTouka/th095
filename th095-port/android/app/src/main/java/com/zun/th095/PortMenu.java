package com.zun.th095;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * TH08-style in-game port menu with a small physical-key rebinding panel.
 *
 * The menu is a regular Android view over the SDL surface. It does not belong
 * to the game's own pause menu: the native loop is paused separately through
 * the Listener, so opening it can never feed a synthetic ESC into the game.
 */
public final class PortMenu {
    public interface Listener {
        void setPhysicalAction(int action, boolean down);
        void clearPhysicalInput();
        void setPortMenuPaused(boolean paused);
        void tapEsc();
        void beginTouchEditor();
        void touchButtonsChanged();
    }

    public static final int ACTION_UP = 0;
    public static final int ACTION_DOWN = 1;
    public static final int ACTION_LEFT = 2;
    public static final int ACTION_RIGHT = 3;
    public static final int ACTION_PHOTO = 4;
    public static final int ACTION_AIM = 5;
    public static final int ACTION_FOCUS = 6;
    public static final int ACTION_MENU = 7;
    public static final int ACTION_SKIP = 8;
    private static final int ACTION_COUNT = 9;

    private static final String PREFS = "port";
    private static final String KEY_ENABLED = "th095_physical_enabled";
    private static final String KEY_MAP = "th095_physical_map";
    private static final String KEY_TOUCH_ENABLED = "th095_touch_enabled";
    private static final long MENU_LONG_PRESS_MS = 600;

    private static final int[] ACTION_NAMES = {
        R.string.port_menu_action_up,
        R.string.port_menu_action_down,
        R.string.port_menu_action_left,
        R.string.port_menu_action_right,
        R.string.port_menu_action_photo,
        R.string.port_menu_action_aim,
        R.string.port_menu_action_focus,
        R.string.port_menu_action_esc,
        R.string.port_menu_action_skip,
    };

    private final Activity activity;
    private final ViewGroup parent;
    private final View gameOverlay;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<Integer, Integer> mapping = new LinkedHashMap<Integer, Integer>();

    private FrameLayout root;
    private LinearLayout panel;
    private boolean open;
    private boolean physicalEnabled;
    private boolean touchEnabled;
    private boolean showingPhysical;
    private boolean showingTouch;
    private int capturingAction = -1;

    private boolean menuKeyDown;
    private boolean menuTriggered;
    private int menuKeyCode = -1;
    private int swallowUpKey = -1;

    private final Runnable menuHold = new Runnable() {
        @Override public void run() {
            if (menuKeyDown && !open) {
                menuTriggered = true;
                swallowUpKey = menuKeyCode;
                show();
            }
        }
    };

    public PortMenu(Activity activity, ViewGroup parent, View gameOverlay,
                    Listener listener) {
        this.activity = activity;
        this.parent = parent;
        this.gameOverlay = gameOverlay;
        this.listener = listener;
        this.prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.physicalEnabled = prefs.getBoolean(KEY_ENABLED, false);
        this.touchEnabled = prefs.getBoolean(KEY_TOUCH_ENABLED, false);
        loadMapping();
    }

    public boolean isOpen() {
        return open;
    }

    /** Called from the on-screen Esc button's long-click listener. */
    public void showFromTouch() {
        if (!open) show();
    }

    public void show() {
        if (open) return;
        open = true;
        capturingAction = -1;
        ensureUi();
        showMainPanel();
        root.setVisibility(View.VISIBLE);
        root.bringToFront();
        root.requestFocus();
        if (gameOverlay != null) {
            gameOverlay.setVisibility(View.INVISIBLE);
        }
        listener.setPortMenuPaused(true);
        listener.clearPhysicalInput();
    }

    /** Hide the menu surface without resuming: used while the touch editor is open. */
    public void hideForEditor() {
        if (!open) return;
        open = false;
        capturingAction = -1;
        handler.removeCallbacks(menuHold);
        menuKeyDown = false;
        menuTriggered = false;
        menuKeyCode = -1;
        swallowUpKey = -1;
        if (root != null) root.setVisibility(View.GONE);
    }

    /** Return from the touch editor straight to the touch settings panel. */
    public void showTouchPanel() {
        if (!open) {
            open = true;
            ensureUi();
            root.setVisibility(View.VISIBLE);
            root.bringToFront();
            root.requestFocus();
            if (gameOverlay != null) gameOverlay.setVisibility(View.INVISIBLE);
        }
        showTouchPanelInternal();
    }

    public void hide() {
        if (!open) return;
        open = false;
        capturingAction = -1;
        handler.removeCallbacks(menuHold);
        menuKeyDown = false;
        menuTriggered = false;
        menuKeyCode = -1;
        swallowUpKey = -1;
        if (root != null) root.setVisibility(View.GONE);
        if (gameOverlay != null) gameOverlay.setVisibility(View.VISIBLE);
        listener.clearPhysicalInput();
        listener.setPortMenuPaused(false);
    }

    /**
     * Returns true when the event belongs to the menu / physical mapping and
     * must not reach SDLActivity.
     */
    public boolean handleKeyEvent(KeyEvent event) {
        final int code = event.getKeyCode();
        final int action = event.getAction();

        if (capturingAction >= 0) {
            if (action == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    capturingAction = -1;
                    showPhysicalPanel();
                } else if (code != KeyEvent.KEYCODE_VOLUME_UP &&
                           code != KeyEvent.KEYCODE_VOLUME_DOWN &&
                           code != KeyEvent.KEYCODE_VOLUME_MUTE) {
                    int bound = capturingAction;
                    capturingAction = -1;
                    bindKey(bound, code);
                    showPhysicalPanel();
                }
            }
            return true;
        }

        if (open) {
            if (swallowUpKey == code && action == KeyEvent.ACTION_UP) {
                swallowUpKey = -1;
                return true;
            }
            if ((code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) &&
                action == KeyEvent.ACTION_UP) {
                hide();
            }
            return true;
        }

        if (code == KeyEvent.KEYCODE_BACK) return false;
        if (code == KeyEvent.KEYCODE_ESCAPE) return handleMenuKey(event);

        if (!physicalEnabled) return false;
        final Integer mapped = mapping.get(code);
        if (mapped == null) return false;
        final int mappedAction = mapped;
        if (mappedAction == ACTION_MENU) return handleMenuKey(event);
        if (action == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) listener.setPhysicalAction(mappedAction, true);
            return true;
        }
        if (action == KeyEvent.ACTION_UP) {
            listener.setPhysicalAction(mappedAction, false);
            return true;
        }
        return true;
    }

    private boolean handleMenuKey(KeyEvent event) {
        final int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (event.getRepeatCount() == 0) {
                menuKeyDown = true;
                menuTriggered = false;
                menuKeyCode = code;
                handler.removeCallbacks(menuHold);
                handler.postDelayed(menuHold, MENU_LONG_PRESS_MS);
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            handler.removeCallbacks(menuHold);
            final boolean wasTriggered = menuTriggered;
            menuKeyDown = false;
            menuTriggered = false;
            menuKeyCode = -1;
            if (!wasTriggered && !open) listener.tapEsc();
            return true;
        }
        return true;
    }

    private void bindKey(int action, int keyCode) {
        for (Iterator<Map.Entry<Integer, Integer>> it = mapping.entrySet().iterator();
             it.hasNext(); ) {
            Map.Entry<Integer, Integer> entry = it.next();
            if (entry.getValue() == action || entry.getKey() == keyCode) it.remove();
        }
        mapping.put(keyCode, action);
        saveMapping();
        Toast.makeText(activity,
            activity.getString(R.string.port_menu_bound_toast,
                activity.getString(ACTION_NAMES[action]), keyName(keyCode)),
            Toast.LENGTH_SHORT).show();
    }

    private void loadMapping() {
        mapping.clear();
        if (prefs.contains(KEY_MAP)) {
            String value = prefs.getString(KEY_MAP, "");
            if (value != null) {
                for (String pair : value.split(";")) {
                    int colon = pair.indexOf(':');
                    if (colon <= 0) continue;
                    try {
                        int key = Integer.parseInt(pair.substring(0, colon));
                        int action = Integer.parseInt(pair.substring(colon + 1));
                        if (action >= 0 && action < ACTION_COUNT && key > 0) {
                            mapping.put(key, action);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } else {
            mapping.putAll(defaultMapping());
        }
    }

    private static LinkedHashMap<Integer, Integer> defaultMapping() {
        LinkedHashMap<Integer, Integer> map = new LinkedHashMap<Integer, Integer>();
        map.put(KeyEvent.KEYCODE_DPAD_UP, ACTION_UP);
        map.put(KeyEvent.KEYCODE_DPAD_DOWN, ACTION_DOWN);
        map.put(KeyEvent.KEYCODE_DPAD_LEFT, ACTION_LEFT);
        map.put(KeyEvent.KEYCODE_DPAD_RIGHT, ACTION_RIGHT);
        map.put(KeyEvent.KEYCODE_BUTTON_A, ACTION_PHOTO);
        map.put(KeyEvent.KEYCODE_BUTTON_B, ACTION_AIM);
        map.put(KeyEvent.KEYCODE_BUTTON_L1, ACTION_FOCUS);
        map.put(KeyEvent.KEYCODE_BUTTON_X, ACTION_MENU);
        map.put(KeyEvent.KEYCODE_BUTTON_Y, ACTION_SKIP);
        map.put(KeyEvent.KEYCODE_BUTTON_START, ACTION_MENU);
        map.put(KeyEvent.KEYCODE_BUTTON_SELECT, ACTION_MENU);
        return map;
    }

    private void saveMapping() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, Integer> entry : mapping.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(entry.getKey()).append(':').append(entry.getValue());
        }
        prefs.edit().putString(KEY_MAP, out.toString()).apply();
    }

    private void ensureUi() {
        if (root != null) return;
        root = new FrameLayout(activity);
        root.setClickable(true);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.setBackgroundColor(0x99000000);
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
            }
        });
        RelativeLayout.LayoutParams rootParams = new RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT);
        parent.addView(root, rootParams);

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        int screenWidth = activity.getResources().getDisplayMetrics().widthPixels;
        int side = Math.max(dp(12), (screenWidth - dp(300)) / 2);
        scroll.setPadding(side, dp(14), side, dp(14));
        root.addView(scroll, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(12), dp(10), dp(12), dp(10));
        panel.setBackground(card());
        scroll.addView(panel, new ScrollView.LayoutParams(
            ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        root.setVisibility(View.GONE);
    }

    private void clearPanel() {
        panel.removeAllViews();
    }

    private void showMainPanel() {
        if (panel == null) return;
        clearPanel();
        showingPhysical = false;
        showingTouch = false;
        capturingAction = -1;
        addTitle(activity.getString(R.string.port_menu_title), 18f);
        addLabel(activity.getString(R.string.port_menu_paused), 11f, 0xff9a9aa8);

        Button resume = makeButton(activity.getString(R.string.port_menu_resume));
        resume.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        resume.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { hide(); }
        });
        addButton(resume);

        Button touch = makeButton(activity.getString(R.string.port_menu_touch));
        touch.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showTouchPanelInternal(); }
        });
        addButton(touch);

        Button physical = makeButton(activity.getString(R.string.port_menu_physical));
        physical.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showPhysicalPanel(); }
        });
        addButton(physical);

        CheckBox enable = makeEnableBox();
        addView(enable);
        addLabel(activity.getString(R.string.port_menu_physical_desc), 11f, 0xff8f8f9c);

        addSpacer(6);
        addLabel(activity.getString(R.string.port_menu_controller_format,
            controllerName()), 11f, 0xff9a9aa8);
        addLabel(activity.getString(R.string.port_menu_version_format,
            BuildConfig.VERSION_NAME), 10f, 0xff777783);
    }

    private void showTouchPanelInternal() {
        if (panel == null) return;
        clearPanel();
        showingTouch = true;
        showingPhysical = false;
        capturingAction = -1;
        addTitle(activity.getString(R.string.port_menu_touch_title), 17f);
        addLabel(activity.getString(R.string.port_menu_touch_desc), 11f, 0xff9a9aa8);
        CheckBox enable = makeTouchEnableBox();
        addView(enable);
        Button edit = makeButton(activity.getString(R.string.port_menu_touch_edit));
        edit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { listener.beginTouchEditor(); }
        });
        addButton(edit);
        Button back = makeButton(activity.getString(R.string.port_menu_back));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showMainPanel(); }
        });
        addButton(back);
    }

    private void showPhysicalPanel() {
        if (panel == null) return;
        clearPanel();
        showingPhysical = true;
        showingTouch = false;
        addTitle(activity.getString(R.string.port_menu_physical_title), 17f);
        addLabel(capturingAction >= 0
            ? activity.getString(R.string.port_menu_capture_title)
            : activity.getString(R.string.port_menu_physical_desc), 11f,
            capturingAction >= 0 ? 0xffffcc66 : 0xff9a9aa8);
        if (capturingAction >= 0) {
            addLabel(activity.getString(R.string.port_menu_capture_hint), 10f, 0xff8f8f9c);
        }

        CheckBox enable = makeEnableBox();
        addView(enable);

        for (int action = 0; action < ACTION_COUNT; ++action) {
            final int selected = action;
            Button row = makeButton(activity.getString(ACTION_NAMES[action]) + ": " +
                keyNames(action));
            row.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    capturingAction = selected;
                    showPhysicalPanel();
                }
            });
            addButton(row);
        }

        Button reset = makeButton(activity.getString(R.string.port_menu_reset_defaults));
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                mapping.clear();
                mapping.putAll(defaultMapping());
                saveMapping();
                capturingAction = -1;
                showPhysicalPanel();
            }
        });
        addButton(reset);

        Button back = makeButton(activity.getString(R.string.port_menu_back));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                capturingAction = -1;
                showMainPanel();
            }
        });
        addButton(back);
    }

    private CheckBox makeEnableBox() {
        CheckBox box = new CheckBox(activity);
        box.setText(R.string.port_menu_enable_physical);
        box.setTextColor(0xffeeeeee);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        box.setChecked(physicalEnabled);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CheckBox b = (CheckBox) v;
                physicalEnabled = b.isChecked();
                prefs.edit().putBoolean(KEY_ENABLED, physicalEnabled).apply();
                if (!physicalEnabled) listener.clearPhysicalInput();
                if (panel != null) {
                    if (showingPhysical) showPhysicalPanel();
                    else showMainPanel();
                }
            }
        });
        return box;
    }

    private CheckBox makeTouchEnableBox() {
        CheckBox box = new CheckBox(activity);
        box.setText(R.string.port_menu_enable_touch);
        box.setTextColor(0xffeeeeee);
        box.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        box.setChecked(touchEnabled);
        box.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CheckBox b = (CheckBox) v;
                touchEnabled = b.isChecked();
                prefs.edit().putBoolean(KEY_TOUCH_ENABLED, touchEnabled).apply();
                listener.touchButtonsChanged();
                if (showingTouch) showTouchPanelInternal();
                else showMainPanel();
            }
        });
        return box;
    }

    private Button makeButton(String text) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        button.setTextColor(0xffeeeeee);
        button.setBackground(cardButton());
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        return button;
    }

    private void addButton(Button button) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        params.topMargin = dp(4);
        panel.addView(button, params);
    }

    private void addView(View view) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(8);
        panel.addView(view, params);
    }

    private void addSpacer(int heightDp) {
        View spacer = new View(activity);
        panel.addView(spacer, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    private void addTitle(String text, float sizeSp) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(0xffeeeeee);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, dp(4), 0, dp(2));
        panel.addView(view, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void addLabel(String text, float sizeSp, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, dp(2), 0, dp(2));
        panel.addView(view, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private String keyNames(int action) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<Integer, Integer> entry : mapping.entrySet()) {
            if (entry.getValue() != action) continue;
            if (out.length() > 0) out.append(", ");
            out.append(keyName(entry.getKey()));
        }
        return out.length() == 0
            ? activity.getString(R.string.port_menu_unbound) : out.toString();
    }

    private static String keyName(int keyCode) {
        switch (keyCode) {
        case KeyEvent.KEYCODE_BUTTON_A: return "A";
        case KeyEvent.KEYCODE_BUTTON_B: return "B";
        case KeyEvent.KEYCODE_BUTTON_X: return "X";
        case KeyEvent.KEYCODE_BUTTON_Y: return "Y";
        case KeyEvent.KEYCODE_BUTTON_L1: return "LB";
        case KeyEvent.KEYCODE_BUTTON_R1: return "RB";
        case KeyEvent.KEYCODE_BUTTON_L2: return "LT";
        case KeyEvent.KEYCODE_BUTTON_R2: return "RT";
        case KeyEvent.KEYCODE_BUTTON_THUMBL: return "L3";
        case KeyEvent.KEYCODE_BUTTON_THUMBR: return "R3";
        case KeyEvent.KEYCODE_BUTTON_START: return "START";
        case KeyEvent.KEYCODE_BUTTON_SELECT: return "SELECT";
        case KeyEvent.KEYCODE_BUTTON_MODE: return "MODE";
        case KeyEvent.KEYCODE_DPAD_UP: return "DPAD_UP";
        case KeyEvent.KEYCODE_DPAD_DOWN: return "DPAD_DOWN";
        case KeyEvent.KEYCODE_DPAD_LEFT: return "DPAD_LEFT";
        case KeyEvent.KEYCODE_DPAD_RIGHT: return "DPAD_RIGHT";
        case KeyEvent.KEYCODE_DPAD_CENTER: return "DPAD_CENTER";
        case KeyEvent.KEYCODE_ESCAPE: return "ESC";
        case KeyEvent.KEYCODE_ENTER: return "ENTER";
        case KeyEvent.KEYCODE_SPACE: return "SPACE";
        case KeyEvent.KEYCODE_SHIFT_LEFT:
        case KeyEvent.KEYCODE_SHIFT_RIGHT: return "SHIFT";
        case KeyEvent.KEYCODE_CTRL_LEFT:
        case KeyEvent.KEYCODE_CTRL_RIGHT: return "CTRL";
        case KeyEvent.KEYCODE_DEL: return "DEL";
        case KeyEvent.KEYCODE_FORWARD_DEL: return "DEL";
        default:
            String name = KeyEvent.keyCodeToString(keyCode);
            if (name != null && name.startsWith("KEYCODE_"))
                name = name.substring("KEYCODE_".length());
            return name == null ? Integer.toString(keyCode) : name;
        }
    }

    private String controllerName() {
        try {
            int[] ids = InputDevice.getDeviceIds();
            for (int id : ids) {
                InputDevice device = InputDevice.getDevice(id);
                if (device == null) continue;
                int sources = device.getSources();
                if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                    (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) {
                    return device.getName();
                }
            }
        } catch (Throwable ignored) {
        }
        return activity.getString(R.string.port_menu_no_controller);
    }

    private GradientDrawable card() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xff20202a);
        drawable.setCornerRadius(dp(10));
        drawable.setStroke(Math.max(1, dp(1)), 0xff444450);
        return drawable;
    }

    private GradientDrawable cardButton() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xff343442);
        drawable.setCornerRadius(dp(7));
        drawable.setStroke(Math.max(1, dp(1)), 0xff50505e);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
