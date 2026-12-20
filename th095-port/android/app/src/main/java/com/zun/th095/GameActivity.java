package com.zun.th095;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;

/**
 * SDL2 game surface with the TH10-style control shell:
 *   - drag anywhere for relative movement (native gesture policy)
 *   - touch fires one photo pulse, two fingers hold aim
 *   - black-bar tap on the dominant-hand side sends Escape
 *   - these two Java buttons send Escape as well
 *   - Back sends Escape
 */
public class GameActivity extends SDLActivity {
    private static native void nativeTapEsc();
    private static native void nativeSetHandedness(int leftHanded);
    private static native void nativeSetCheatMove(int enabled);
    private static native void nativeSetPatchLanguage(String patchLanguage);
    private static native void nativeSetTextEncoding(String encoding);

    private static final String PREFS = "port";
    private static final String KEY_LEFT_HANDED = "th095_left_handed";
    private static final String KEY_CHEAT_MOVE = "th095_cheat_move";
    private static final String KEY_PATCH_LANGUAGE = "th095_patch_language";
    private static final String KEY_TEXT_ENCODING = "th095_text_encoding";

    private LinearLayout overlay;
    private boolean returningToLauncher;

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

    private void tapEsc() {
        try {
            nativeTapEsc();
        } catch (Throwable ignored) {
        }
    }

    private void pushHandedness(boolean leftHanded) {
        try {
            nativeSetHandedness(leftHanded ? 1 : 0);
        } catch (Throwable ignored) {
        }
    }

    private void pushCheatMove(boolean enabled) {
        try {
            nativeSetCheatMove(enabled ? 1 : 0);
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
        SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        return preferences.getBoolean(KEY_LEFT_HANDED, false);
    }

    private boolean isCheatMove() {
        SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        return preferences.getBoolean(KEY_CHEAT_MOVE, false);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        addOverlay();
        pushCheatMove(isCheatMove());
        pushPatchLanguage();
        pushTextEncoding();
        requestDisplayRefreshRate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushHandedness(isLeftHanded());
        pushCheatMove(isCheatMove());
        pushPatchLanguage();
        pushTextEncoding();
        placeOverlay();
        requestDisplayRefreshRate();
    }

    /** Ask the panel for a fixed 60 Hz source; the game logic is 60 Hz. */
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
        final long[] delays = {600, 2000};
        for (final long delay : delays) {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        Surface surface = (mSurface != null) ? mSurface.getHolder().getSurface() : null;
                        if (surface != null && surface.isValid()) {
                            if (Build.VERSION.SDK_INT >= 31) {
                                surface.setFrameRate(60f,
                                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                                        Surface.CHANGE_FRAME_RATE_ALWAYS);
                            } else {
                                surface.setFrameRate(60f,
                                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, delay);
        }
    }

    private void addOverlay() {
        if (mLayout == null) return;
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.HORIZONTAL);

        Button menu = overlayButton("\u2261");
        menu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { tapEsc(); }
        });
        Button esc = roundEscButton();
        esc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View view) { tapEsc(); }
        });
        overlay.addView(menu);
        overlay.addView(esc);
        mLayout.addView(overlay, overlayParams());
        overlay.bringToFront();
        pushHandedness(isLeftHanded());
    }

    private void placeOverlay() {
        if (overlay == null) return;
        overlay.setLayoutParams(overlayParams());
        overlay.bringToFront();
    }

    private RelativeLayout.LayoutParams overlayParams() {
        int margin = dp(6);
        RelativeLayout.LayoutParams params = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT);
        params.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        params.addRule(isLeftHanded()
                ? RelativeLayout.ALIGN_PARENT_LEFT
                : RelativeLayout.ALIGN_PARENT_RIGHT);
        params.setMargins(margin, margin, margin, margin);
        return params;
    }

    private Button overlayButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        button.setTextColor(0xCCFFFFFF);
        button.setBackgroundColor(0x00000000);
        button.setAlpha(0.55f);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(dp(44), dp(40));
        layout.rightMargin = dp(2);
        button.setLayoutParams(layout);
        return button;
    }

    private Button roundEscButton() {
        Button button = new Button(this);
        button.setText("Esc");
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        button.setTextColor(0xE6FFFFFF);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x40000000);
        circle.setStroke(Math.max(1, dp(2)), 0xCCFFFFFF);
        button.setBackground(circle);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setGravity(Gravity.CENTER);
        int size = dp(56);
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(size, size);
        layout.leftMargin = dp(4);
        button.setLayoutParams(layout);
        return button;
    }

    public void showErrorAndFinish(final String message) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                Toast.makeText(GameActivity.this, message, Toast.LENGTH_LONG).show();
                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                    @Override public void run() { finish(); }
                }, 2500);
            }
        });
    }

    @Override
    public void onBackPressed() {
        tapEsc();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_UP) tapEsc();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
