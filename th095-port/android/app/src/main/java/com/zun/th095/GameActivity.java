package com.zun.th095;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * SDL2 game surface with the same touch overlay as the TH10 Android port.
 * SDLActivity loads libmain.so and calls its SDL_main on the SDL thread; the
 * game itself owns the 640x480 GLES3 renderer and all game logic.
 *
 * "≡" and round "Esc" both send Escape/Back and sit in the dominant hand's
 * corner. Touch shoot/focus and the dominant-hand black-bar Bomb are handled
 * in android-host/AndroidMain.cpp, matching TH10's control scheme.
 */
public class GameActivity extends SDLActivity {
    private static final int MENU_PAGE_MAIN = 0, MENU_PAGE_HARDWARE = 1, MENU_PAGE_TOUCH = 2;
    private static final String PREFS = "port";
    private static final String KEY_LEFT_HANDED = "th095_left_handed";
    private static final String KEY_CHEAT_MOVE = "th095_cheat_move";
    private static final String KEY_PATCH_LANGUAGE = "th095_patch_language";
    private static final String KEY_TEXT_ENCODING = "th095_text_encoding";
    // Exact egui 0.37 Visuals::dark() values used by TH08 portmenu.rs.
    private static final int EGUI_WINDOW = 0xFF1B1B1B;   // Color32::from_gray(27)
    private static final int EGUI_BORDER = 0xFF3C3C3C;   // window_stroke gray(60)
    private static final int EGUI_TEXT = 0xFF8C8C8C;     // noninteractive.fg gray(140)
    private static final int EGUI_WEAK = 0xFF545454;     // text * weak_text_alpha 0.6
    private static final int EGUI_STRONG = 0xFFFFFFFF;   // active.fg
    private static final int EGUI_BUTTON = 0xFF323232;   // inactive.weak_bg_fill gray(50)
    private static final int EGUI_BUTTON_HOVER = 0xFF404040; // hovered.weak_bg_fill gray(64)
    private static final int EGUI_BUTTON_ACTIVE = 0xFF282828; // active.weak_bg_fill gray(40)
    private static final int EGUI_BUTTON_TEXT = 0xFFD7D7D7; // inactive.fg gray(215)
    private static final int EGUI_BUTTON_HOVER_TEXT = 0xFFF5F5F5; // hovered.fg gray(245)
    private static final int EGUI_BUTTON_STROKE = 0xFF969696; // hovered.bg_stroke gray(150)
    private LinearLayout overlay;
    private HardwareKeys hardwareKeys;
    private final Set<Integer> hardwareHeld = new HashSet<>();
    private TouchButtons touchButtons;
    private TouchButtonOverlay touchOverlay;
    private boolean touchEditing;
    private LinearLayout touchEditPanel;
    private TextView touchEditStatus;
    private View portMenuView;
    private int portMenuPage = MENU_PAGE_MAIN;
    private boolean portMenuActive;
    private int captureAction;
    private View capturePanel;
    private int swallowedHardwareKey;
    private boolean returningToLauncher;

    private static native void nativeTapEsc();
    private static native void nativeSetHandedness(int leftHanded);
    private static native void nativeSetCheatMove(int enabled);
    private static native void nativeSetPatchLanguage(String code);
    private static native void nativeSetTextEncoding(String encoding);
    private static native void nativeSetHardwareActions(int mask);
    private static native void nativeSetOverlayActions(int mask);
    private static native void nativeSetTouchGesturesEnabled(boolean enabled);
    private static native void nativeSetPortMenuActive(boolean active);

    private static void tapEsc() {
        try {
            nativeTapEsc();
        } catch (Throwable ignored) {
        }
    }

    private void pushHandedness() {
        try {
            nativeSetHandedness(isLeftHanded() ? 1 : 0);
        } catch (Throwable ignored) {
        }
    }

    private void pushCheatMove() {
        try {
            nativeSetCheatMove(isCheatMove() ? 1 : 0);
        } catch (Throwable ignored) {
        }
    }

    private void pushPatchLanguage() {
        try {
            String code = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_PATCH_LANGUAGE, "");
            nativeSetPatchLanguage(code == null ? "" : code);
        } catch (Throwable ignored) {
        }
    }

    private void pushTextEncoding() {
        try {
            String encoding = getSharedPreferences(PREFS, MODE_PRIVATE)
                .getString(KEY_TEXT_ENCODING, "cp932");
            nativeSetTextEncoding(encoding == null ? "cp932" : encoding);
        } catch (Throwable ignored) {
        }
    }

    private boolean isLeftHanded() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_LEFT_HANDED, false);
    }

    private boolean isCheatMove() {
        return getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_CHEAT_MOVE, false);
    }

    @Override
    protected void attachBaseContext(Context base) {
        String code = base.getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString("th095_ui_language", "system");
        if (code == null || code.isEmpty() || code.equals("system")) {
            super.attachBaseContext(base);
            return;
        }
        Locale locale = new Locale(code);
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        configuration.setLocale(locale);
        super.attachBaseContext(base.createConfigurationContext(configuration));
    }

    @Override
    public void finish() {
        if (!returningToLauncher) {
            returningToLauncher = true;
            try {
                Intent intent = new Intent(this, LauncherActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP |
                                Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
        super.finish();
    }

    private void pushOverlayMask(int mask) {
        try {
            nativeSetOverlayActions(mask);
        } catch (Throwable ignored) {
        }
    }

    /** Original TH15 touch gestures run alone unless the screen buttons are off
     * or the user explicitly opted into running both schemes together. */
    private void pushTouchGestureMode() {
        boolean legacy = touchButtons == null || !touchButtons.isEnabled()
                || touchButtons.bothSchemesEnabled();
        try {
            nativeSetTouchGesturesEnabled(legacy);
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        pushHandedness();
        pushCheatMove();
        pushPatchLanguage();
        pushTextEncoding();
        hardwareKeys = new HardwareKeys(this);
        touchButtons = new TouchButtons(this);
        pushTouchGestureMode();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        addOverlay();
        requestDisplayRefreshRate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushHandedness();
        pushCheatMove();
        pushPatchLanguage();
        pushTextEncoding();
        if (hardwareKeys != null) hardwareKeys.reload();
        if (touchButtons != null) touchButtons.reload();
        pushTouchGestureMode();
        placeOverlay();
        syncTouchOverlay();
        requestDisplayRefreshRate();
    }

    @Override
    public void onBackPressed() {
        if (touchEditing) {
            finishTouchLayoutEdit();
            return;
        }
        if (captureAction != 0) {
            cancelCapture();
            return;
        }
        if (portMenuActive) {
            handlePortMenuBack();
            return;
        }
        tapEsc();
    }

    @Override
    protected void onPause() {
        closePortMenu();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            clearHardwareState();
            releaseTouchState();
        }
    }

    /**
     * Physical keys are captured before SDL sees them. Mapped volume/keyboard/
     * gamepad buttons become native game action bits and are consumed here;
     * unmapped keys (including normal volume control) keep their system path.
     * Esc is only Esc (no long-press menu). Only the dedicated Menu key opens
     * the port menu: Android KEYCODE_MENU here, the on-screen ≡ button directly.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        final int code = event.getKeyCode();
        final int action = event.getAction();
        if (captureAction != 0) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (HardwareKeys.isBindable(code)) {
                    final int wanted = captureAction;
                    hardwareKeys.bind(code, wanted);
                    swallowedHardwareKey = code;
                    finishCapture();
                } else if (code == KeyEvent.KEYCODE_ESCAPE || code == KeyEvent.KEYCODE_BACK) {
                    swallowedHardwareKey = code;
                    cancelCapture();
                }
            }
            return true;
        }
        if (swallowedHardwareKey == code) {
            if (action == KeyEvent.ACTION_UP) swallowedHardwareKey = 0;
            return true;
        }
        if (code == KeyEvent.KEYCODE_MENU) {
            if (action == KeyEvent.ACTION_UP) {
                if (portMenuActive) handlePortMenuBack();
                else openPortMenu();
            }
            return true;
        }
        if (portMenuActive) {
            if (code == KeyEvent.KEYCODE_ESCAPE) {
                if (action == KeyEvent.ACTION_UP) handlePortMenuBack();
                return true;
            }
            if (hardwareKeys != null && hardwareKeys.actionFor(code) != 0) return true;
            return super.dispatchKeyEvent(event);
        }
        if (code == KeyEvent.KEYCODE_ESCAPE) {
            if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) tapEsc();
            return true;
        }
        if (hardwareKeys != null) {
            final int mapped = hardwareKeys.actionFor(code);
            if (mapped != 0) {
                if (action == KeyEvent.ACTION_DOWN) hardwareHeld.add(code);
                else if (action == KeyEvent.ACTION_UP) hardwareHeld.remove(code);
                pushHardwareMask();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private UiText menuText() {
        return UiText.forContext(this);
    }

    private void setPortMenuActive(boolean active) {
        if (portMenuActive == active) return;
        portMenuActive = active;
        if (active) {
            clearHardwareState();
            releaseTouchState();
            if (overlay != null) overlay.setVisibility(View.GONE);
        } else {
            clearHardwareState();
            if (touchEditing && touchButtons != null) touchButtons.save();
            touchEditing = false;
            if (touchOverlay != null) touchOverlay.setEditMode(false);
            removeTouchEditorPanel();
            releaseTouchState();
            if (overlay != null) overlay.setVisibility(View.VISIBLE);
        }
        syncTouchOverlay();
        try {
            nativeSetPortMenuActive(active);
        } catch (Throwable ignored) {
        }
    }

    /** Hide the optional overlay in menus, unless it is the live layout editor. */
    private void syncTouchOverlay() {
        if (touchOverlay == null) return;
        touchOverlay.setEditMode(touchEditing && portMenuActive);
        boolean visible = (touchEditing && portMenuActive)
                || (!portMenuActive && touchButtons != null && touchButtons.isEnabled());
        touchOverlay.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) touchOverlay.releaseTouches();
        touchOverlay.invalidate();
    }

    private void releaseTouchState() {
        if (touchOverlay != null) touchOverlay.releaseTouches();
        pushOverlayMask(0);
    }

    private void removePortMenuView() {
        if (portMenuView == null) return;
        ViewGroup parent = (ViewGroup) portMenuView.getParent();
        if (parent != null) parent.removeView(portMenuView);
        portMenuView = null;
    }

    private float eguiScale() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return Math.max(0.5f, Math.min(m.widthPixels / 640f, m.heightPixels / 480f));
    }

    private int eguiPx(float points) { return Math.round(points * eguiScale()); }

    /**
     * ecolor/egui 0.37 DefaultStyle for an enabled button:
     * inactive weak_bg_fill gray(50), hovered gray(64)+stroke gray(150),
     * active gray(40)+white 1pt stroke, radius 6pt. "Strong" only changes
     * text to white; other button text is gray(215). No pink accent here.
     */
    private Drawable menuButtonBackground() {
        float radius = 6f * eguiScale();
        GradientDrawable normal = new GradientDrawable();
        normal.setColor(EGUI_BUTTON);
        normal.setCornerRadius(radius);
        normal.setStroke(0, 0x00000000);
        GradientDrawable hover = new GradientDrawable();
        hover.setColor(EGUI_BUTTON_HOVER);
        hover.setCornerRadius(radius);
        hover.setStroke(Math.max(1, eguiPx(1f)), EGUI_BUTTON_STROKE);
        GradientDrawable active = new GradientDrawable();
        active.setColor(EGUI_BUTTON_ACTIVE);
        active.setCornerRadius(radius);
        active.setStroke(Math.max(1,eguiPx(1f)), EGUI_STRONG);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, active);
        states.addState(new int[]{android.R.attr.state_focused}, hover);
        states.addState(new int[]{}, normal);
        return states;
    }

    /** egui Label at a source-level point size, in its normal gray-140 text color. */
    private void addMenuLabel(LinearLayout panel, String value, float points, int color,
                              int gravity, float topPoints) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, points * eguiScale());
        label.setTextColor(color);
        label.setGravity(gravity);
        label.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = eguiPx(topPoints);
        panel.addView(label, lp);
    }

    /** egui::Button: content-sized, 13pt text, 8x2pt padding, minimum 20pt high. */
    private Button addMenuButton(LinearLayout panel, String label, boolean strong, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * eguiScale());
        button.setTextColor(new android.content.res.ColorStateList(
                new int[][]{ {android.R.attr.state_pressed}, {android.R.attr.state_focused}, {} },
                new int[]{EGUI_STRONG, EGUI_BUTTON_HOVER_TEXT, strong ? EGUI_STRONG : EGUI_BUTTON_TEXT}));
        button.setTypeface(android.graphics.Typeface.DEFAULT);
        button.setGravity(Gravity.CENTER);
        button.setIncludeFontPadding(false);
        button.setPadding(eguiPx(8f), eguiPx(2f), eguiPx(8f), eguiPx(2f));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(eguiPx(20f));
        button.setMinimumHeight(eguiPx(20f));
        button.setElevation(0f);
        button.setBackground(menuButtonBackground());
        button.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        button.setLayoutParams(lp);
        panel.addView(button);
        return button;
    }

    private void addMenuSpacer(LinearLayout panel, float points) {
        View spacer = new View(this);
        panel.addView(spacer, new LinearLayout.LayoutParams(1, eguiPx(points)));
    }

    /**
     * TH08 portmenu.rs builds an egui::Area anchored CENTER_CENTER on a black
     * alpha-150 dim, containing Frame::popup + inner_margin(16), then
     * ui.vertical_centered. The popup uses egui's stock dark visuals, measured
     * here in egui points against TH08's 640x480 zoom basis rather than looking
     * like the pink touch-control painter used elsewhere in TH08.
     */
    private void showPortMenuPage(int page) {
        portMenuPage = page;
        removePortMenuView();
        final UiText t = menuText();
        final float scale = eguiScale();
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x96000000); // Color32::from_black_alpha(150)
        scrim.setClickable(true);
        scrim.setOnClickListener(v -> { });
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(eguiPx(16f), eguiPx(16f), eguiPx(16f), eguiPx(16f));
        GradientDrawable background = new GradientDrawable();
        background.setColor(EGUI_WINDOW);
        background.setCornerRadius(6f * scale);
        background.setStroke(Math.max(1, eguiPx(1f)), EGUI_BORDER);
        panel.setBackground(background);
        panel.setElevation(eguiPx(8f));
        scroll.setClipChildren(false);
        scroll.addView(panel, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        float logicalWidth = page == MENU_PAGE_MAIN ? 210f : 310f;
        int panelWidth = Math.min(Math.round(logicalWidth * scale),
                getResources().getDisplayMetrics().widthPixels - eguiPx(16f));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                panelWidth, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        scrim.addView(scroll, lp);

        if (page == MENU_PAGE_MAIN) populateMainMenu(panel, t);
        else if (page == MENU_PAGE_HARDWARE) populateHardwareMenu(panel, t);
        else populateTouchMenu(panel, t);

        portMenuView = scrim;
        mLayout.addView(scrim, new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        scrim.bringToFront();
    }

    private void populateMainMenu(LinearLayout panel, UiText t) {
        // TH08 menu_ui: heading / add_space4 / weak paused / add_space12 /
        // strong "  resume  " / add_space4 / feature button(s) / add_space4 /
        // small weak key-back hint / ... / small weak version line.
        addMenuLabel(panel, t.portMenuTitle, 18f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.portPaused, 13f, EGUI_WEAK, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 12f);
        addMenuButton(panel, "  " + t.resumeGame + "  ", true, this::closePortMenu);
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.hardwareMenu, false, this::showHardwareBindingsDialog);
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.touchMenu, false, this::showTouchSettingsDialog);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.portFooter, 9f, EGUI_WEAK, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 8f);
        addMenuLabel(panel, "v1.1.2 (release)", 9f, EGUI_WEAK, Gravity.CENTER, 0f);
    }

    private void populateHardwareMenu(LinearLayout panel, UiText t) {
        addMenuLabel(panel, t.hardwareTitle, 18f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.hardwareHelp, 13f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 12f);
        for (int i = 0; i < HardwareKeys.ACTION_MASKS.length; i++) {
            final int action = HardwareKeys.ACTION_MASKS[i];
            int keyCode = hardwareKeys.keyForAction(action);
            String keyName = keyCode == 0 ? t.unboundKey : HardwareKeys.keyName(keyCode);
            addMenuButton(panel, t.hardwareActions[i] + "  ·  " + keyName,
                    false, () -> beginCapture(action));
            addMenuSpacer(panel, 3f);
        }
        addMenuSpacer(panel, 7f);
        addMenuButton(panel, t.clearBindings, false, () -> {
            hardwareKeys.clear();
            clearHardwareState();
            showHardwareBindingsDialog();
        });
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.menuBack, false, this::showPortMainMenu);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.portFooter, 9f, EGUI_WEAK, Gravity.CENTER, 0f);
    }

    private void populateTouchMenu(LinearLayout panel, UiText t) {
        final boolean on = touchButtons.isEnabled();
        final boolean both = touchButtons.bothSchemesEnabled();
        addMenuLabel(panel, t.touchTitle, 18f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.touchHelp, 13f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 12f);
        addMenuButton(panel, t.touchTitle + ": " + (on ? t.touchEnabled : t.touchDisabled), on,
                () -> {
                    touchButtons.setEnabled(!on);
                    touchButtons.save();
                    pushTouchGestureMode();
                    syncTouchOverlay();
                    showTouchSettingsDialog();
                });
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.touchBothModes + ": " + (both ? t.touchEnabled : t.touchDisabled), both,
                () -> {
                    touchButtons.setBothSchemesEnabled(!both);
                    touchButtons.save();
                    pushTouchGestureMode();
                    syncTouchOverlay();
                    showTouchSettingsDialog();
                });
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.touchEdit, false, this::beginTouchLayoutEdit);
        addMenuSpacer(panel, 4f);
        addMenuButton(panel, t.touchReset, false, () -> {
            touchButtons.resetLayout();
            touchButtons.save();
            syncTouchOverlay();
            showTouchSettingsDialog();
        });
        addMenuSpacer(panel, 12f);
        for (int i = 0; i < TouchButtons.COUNT; i++) {
            final int index = i;
            String state = touchButtons.control(i).visible ? t.touchShown : t.touchHidden;
            addMenuButton(panel, t.touchActions[i] + "  ·  " + state, false,
                    () -> {
                        touchButtons.toggleVisible(index);
                        touchButtons.save();
                        syncTouchOverlay();
                        showTouchSettingsDialog();
                    });
            addMenuSpacer(panel, 3f);
        }
        addMenuSpacer(panel, 7f);
        addMenuButton(panel, t.menuBack, false, this::showPortMainMenu);
        addMenuSpacer(panel, 4f);
        addMenuLabel(panel, t.portFooter, 9f, EGUI_WEAK, Gravity.CENTER, 0f);
    }

    private void handlePortMenuBack() {
        if (touchEditing) {
            finishTouchLayoutEdit();
            return;
        }
        if (captureAction != 0) {
            cancelCapture();
            return;
        }
        if (portMenuPage != MENU_PAGE_MAIN) {
            showPortMainMenu();
            return;
        }
        closePortMenu();
    }

    /** TH08-style suspended overlay: native host stops stepping while Java owns this menu. */
    private void openPortMenu() {
        if (portMenuActive || isFinishing()) return;
        setPortMenuActive(true);
        showPortMainMenu();
    }

    private void showPortMainMenu() { showPortMenuPage(MENU_PAGE_MAIN); }
    private void showHardwareBindingsDialog() { showPortMenuPage(MENU_PAGE_HARDWARE); }
    private void showTouchSettingsDialog() { showPortMenuPage(MENU_PAGE_TOUCH); }

    private void beginCapture(int actionMask) {
        removePortMenuView();
        captureAction = actionMask;
        final UiText t = menuText();
        int index = 0;
        while (index < HardwareKeys.ACTION_MASKS.length
                && HardwareKeys.ACTION_MASKS[index] != actionMask) index++;
        String actionName = index < t.hardwareActions.length
                ? t.hardwareActions[index] : Integer.toString(actionMask);
        showCapturePanel(String.format(Locale.ROOT, t.capturePrompt, actionName));
    }

    private void showCapturePanel(String prompt) {
        removeCapturePanel();
        final UiText t = menuText();
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x96000000);
        scrim.setClickable(true);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(eguiPx(16f), eguiPx(16f), eguiPx(16f), eguiPx(16f));
        GradientDrawable background = new GradientDrawable();
        background.setColor(EGUI_WINDOW);
        background.setCornerRadius(6f * eguiScale());
        background.setStroke(Math.max(1, eguiPx(1f)), EGUI_BORDER);
        panel.setBackground(background);
        addMenuLabel(panel, prompt, 13f, EGUI_TEXT, Gravity.CENTER, 0f);
        addMenuSpacer(panel, 12f);
        addMenuButton(panel, t.cancel, false, this::cancelCapture);
        int width = Math.min(eguiPx(250f),
                getResources().getDisplayMetrics().widthPixels - eguiPx(16f));
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
                width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        scrim.addView(panel, panelParams);
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT);
        mLayout.addView(scrim, params);
        scrim.bringToFront();
        scrim.setFocusable(true);
        scrim.setFocusableInTouchMode(true);
        scrim.requestFocus();
        capturePanel = scrim;
    }

    private void removeCapturePanel() {
        if (capturePanel == null) return;
        ViewGroup parent = (ViewGroup) capturePanel.getParent();
        if (parent != null) parent.removeView(capturePanel);
        capturePanel = null;
    }

    private void finishCapture() {
        captureAction = 0;
        removeCapturePanel();
        showHardwareBindingsDialog();
    }

    private void cancelCapture() {
        captureAction = 0;
        removeCapturePanel();
        showHardwareBindingsDialog();
    }

    private void closePortMenu() {
        captureAction = 0;
        removeCapturePanel();
        if (touchEditing && touchButtons != null) touchButtons.save();
        touchEditing = false;
        if (touchOverlay != null) touchOverlay.setEditMode(false);
        removeTouchEditorPanel();
        removePortMenuView();
        setPortMenuActive(false);
        syncTouchOverlay();
    }

    private void clearHardwareState() {
        hardwareHeld.clear();
        try {
            nativeSetHardwareActions(0);
        } catch (Throwable ignored) {
        }
    }

    private void pushHardwareMask() {
        try {
            nativeSetHardwareActions(hardwareKeys == null ? 0 : hardwareKeys.maskForHeld(hardwareHeld));
        } catch (Throwable ignored) {
        }
    }

    private void beginTouchLayoutEdit() {
        if (touchEditing) return;
        removePortMenuView();
        touchEditing = true;
        showTouchEditorPanel();
        syncTouchOverlay();
        updateTouchEditorStatus();
    }

    private void finishTouchLayoutEdit() {
        if (!touchEditing) return;
        touchEditing = false;
        touchButtons.save();
        if (touchOverlay != null) touchOverlay.setEditMode(false);
        removeTouchEditorPanel();
        syncTouchOverlay();
        showTouchSettingsDialog();
    }

    /** Top floating editor toolbar. It never sends input bits; only edits layout. */
    private void showTouchEditorPanel() {
        if (touchEditPanel != null) return;
        final UiText t = menuText();
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(eguiPx(8f), eguiPx(6f), eguiPx(8f), eguiPx(8f));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(EGUI_WINDOW);
        bg.setCornerRadius(6f * eguiScale());
        bg.setStroke(Math.max(1, eguiPx(1f)), EGUI_BORDER);
        panel.setBackground(bg);
        panel.setElevation(eguiPx(8f));
        touchEditStatus = new TextView(this);
        touchEditStatus.setTextColor(EGUI_TEXT);
        touchEditStatus.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * eguiScale());
        touchEditStatus.setGravity(Gravity.CENTER);
        touchEditStatus.setIncludeFontPadding(false);
        touchEditStatus.setPadding(eguiPx(4f), 0, eguiPx(4f), 0);
        panel.addView(touchEditStatus, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView help = new TextView(this);
        help.setText(t.touchHint);
        help.setTextColor(EGUI_TEXT);
        help.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * eguiScale());
        help.setGravity(Gravity.CENTER);
        help.setIncludeFontPadding(false);
        help.setPadding(eguiPx(6f), eguiPx(4f), eguiPx(6f), eguiPx(4f));
        help.setMaxWidth(eguiPx(320f));
        panel.addView(help, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER);
        tools.addView(editorButton(t.touchSmaller, () -> adjustTouchButton(0)));
        tools.addView(editorButton(t.touchLarger, () -> adjustTouchButton(1)));
        tools.addView(editorButton(t.touchToggle, () -> adjustTouchButton(2)));
        tools.addView(editorButton(t.touchLessOpaque, () -> adjustTouchButton(3)));
        tools.addView(editorButton(t.touchMoreOpaque, () -> adjustTouchButton(4)));
        tools.addView(editorButton(t.touchDone, this::finishTouchLayoutEdit));
        panel.addView(tools, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
        params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        params.addRule(RelativeLayout.CENTER_HORIZONTAL);
        params.setMargins(eguiPx(8f), eguiPx(8f), eguiPx(8f), eguiPx(8f));
        mLayout.addView(panel, params);
        panel.bringToFront();
        touchEditPanel = panel;
    }

    private Button editorButton(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f * eguiScale());
        b.setTextColor(EGUI_BUTTON_TEXT);
        b.setTypeface(android.graphics.Typeface.DEFAULT);
        b.setIncludeFontPadding(false);
        b.setPadding(eguiPx(8f), eguiPx(2f), eguiPx(8f), eguiPx(2f));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(eguiPx(20f));
        b.setMinimumHeight(eguiPx(20f));
        b.setElevation(0f);
        b.setBackground(menuButtonBackground());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(eguiPx(4f), eguiPx(1f), eguiPx(4f), eguiPx(1f));
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void adjustTouchButton(int operation) {
        int index = touchOverlay == null ? -1 : touchOverlay.selectedIndex();
        if (index < 0 || index >= TouchButtons.COUNT) return;
        int width = touchOverlay.getWidth(), height = touchOverlay.getHeight();
        float density = getResources().getDisplayMetrics().density;
        switch (operation) {
            case 0: touchButtons.resizeBy(index, -TouchButtons.SIZE_STEP_DP, density, width, height); break;
            case 1: touchButtons.resizeBy(index, TouchButtons.SIZE_STEP_DP, density, width, height); break;
            case 2: touchButtons.toggleVisible(index); break;
            case 3: touchButtons.opacityBy(index, -TouchButtons.OPACITY_STEP); break;
            case 4: touchButtons.opacityBy(index, TouchButtons.OPACITY_STEP); break;
            default: return;
        }
        touchButtons.save();
        touchOverlay.invalidate();
        updateTouchEditorStatus();
    }

    private void updateTouchEditorStatus() {
        if (touchEditStatus == null || touchOverlay == null) return;
        final UiText t = menuText();
        int index = touchOverlay.selectedIndex();
        if (index < 0 || index >= TouchButtons.COUNT) {
            touchEditStatus.setText(t.touchHint);
            return;
        }
        TouchButtons.Control c = touchButtons.control(index);
        touchEditStatus.setText(String.format(Locale.ROOT, t.touchSelectedFormat,
                t.touchActions[index], Math.round(c.diameterDp), Math.round(c.opacity * 100f),
                c.visible ? t.touchShown : t.touchHidden));
    }

    private void removeTouchEditorPanel() {
        if (touchEditPanel == null) return;
        ViewGroup parent = (ViewGroup) touchEditPanel.getParent();
        if (parent != null) parent.removeView(touchEditPanel);
        touchEditPanel = null;
        touchEditStatus = null;
    }

    /** Called from native libmain.so on the SDL thread. */
    public void showErrorAndFinish(final String message) {
        runOnUiThread(() -> {
            Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show();
            // Keep the activity up briefly so the error toast can actually be
            // read before Android closes the game surface.
            new Handler(Looper.getMainLooper()).postDelayed(this::finish, 2500);
        });
    }

    /** Called from native libmain.so after the game loop returns. */
    public void requestFinish() {
        runOnUiThread(this::finish);
    }

    private void addOverlay() {
        if (mLayout == null) return;
        touchOverlay = new TouchButtonOverlay(this, touchButtons);
        touchOverlay.setListener(new TouchButtonOverlay.Listener() {
            @Override public void onTouchActionMask(int mask) { pushOverlayMask(mask); }
            @Override public void onSelectionChanged(int index) { updateTouchEditorStatus(); }
            @Override public void onLayoutChanged() {
                touchButtons.save();
                updateTouchEditorStatus();
            }
        });
        touchOverlay.setVisibility(View.GONE);
        mLayout.addView(touchOverlay, new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.HORIZONTAL);

        // Same two controls as TH10: the thin ≡ and the round outlined "Esc".
        Button esc = overlayButton("\u2261");
        Button escRound = roundEscButton();
        bindMenuButton(esc);
        bindEscButton(escRound);
        overlay.addView(esc);
        overlay.addView(escRound);

        mLayout.addView(overlay, overlayParams());
        overlay.bringToFront();
        pushHandedness();
        pushCheatMove();
    }

    /** Round Esc sends Esc only. Long press has no special meaning. */
    private void bindEscButton(Button button) {
        button.setOnClickListener(v -> tapEsc());
    }

    /** The dedicated ≡ menu key opens the paused port menu on a normal tap. */
    private void bindMenuButton(Button button) {
        button.setOnClickListener(v -> {
            if (!portMenuActive) openPortMenu();
        });
    }

    /** Put the overlay in the top corner of the non-dominant hand (TH10 layout). */
    private void placeOverlay() {
        if (overlay == null) return;
        overlay.setLayoutParams(overlayParams());
        overlay.bringToFront();
    }

    private RelativeLayout.LayoutParams overlayParams() {
        int margin = dp(6);
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT, RelativeLayout.LayoutParams.WRAP_CONTENT);
        params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        params.addRule(isLeftHanded()
                ? RelativeLayout.ALIGN_PARENT_RIGHT
                : RelativeLayout.ALIGN_PARENT_LEFT);
        params.setMargins(margin, margin, margin, margin);
        return params;
    }

    private Button overlayButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        b.setTextColor(0xCCFFFFFF);
        b.setBackgroundColor(0x00000000);
        b.setAlpha(0.55f);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(44), dp(40));
        lp.rightMargin = dp(2);
        b.setLayoutParams(lp);
        return b;
    }

    /** Round outlined button with the word "Esc" inside, same action as Escape. */
    private Button roundEscButton() {
        Button b = new Button(this);
        b.setText("Esc");
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTextColor(0xE6FFFFFF);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x40000000);
        circle.setStroke(Math.max(1, dp(2)), 0xCCFFFFFF);
        b.setBackground(circle);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setGravity(Gravity.CENTER);
        int size = dp(56);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    /**
     * The game logic is a fixed 60 Hz clock. Ask the panel for a 60 Hz mode so
     * a 90/120 Hz display does not present frames in a 1-2-1 pattern. This is
     * copied from the proven TH10 Android host; failures are harmless.
     */
    private void requestDisplayRefreshRate() {
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            android.view.Display display = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode best = null;
            for (android.view.Display.Mode mode : display.getSupportedModes()) {
                if (Math.abs(mode.getRefreshRate() - 60f) <= 1f) {
                    if (best == null || mode.getModeId() < best.getModeId()) best = mode;
                }
            }
            if (best != null) {
                WindowManager.LayoutParams params = getWindow().getAttributes();
                if (params.preferredDisplayModeId != best.getModeId()) {
                    params.preferredDisplayModeId = best.getModeId();
                    getWindow().setAttributes(params);
                }
            }
        } catch (Throwable ignored) {
        }
        if (Build.VERSION.SDK_INT < 30) return;
        for (final long delay : new long[]{600, 2000}) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    Surface surface = (mSurface != null) ? mSurface.getHolder().getSurface() : null;
                    if (surface != null && surface.isValid()) {
                        if (Build.VERSION.SDK_INT >= 31) {
                            surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                                    Surface.CHANGE_FRAME_RATE_ALWAYS);
                        } else {
                            surface.setFrameRate(60f, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }, delay);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
