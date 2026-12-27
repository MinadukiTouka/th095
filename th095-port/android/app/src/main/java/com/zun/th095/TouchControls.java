package com.zun.th095;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * TH08-style on-screen touch controls and layout editor.
 *
 * Runtime buttons only inject game actions; they never synthesize SDL touch
 * events. The layout editor lives over the paused game frame and is opened
 * from PortMenu's touch settings panel.
 */
public final class TouchControls {
    public interface Listener {
        void setTouchAction(int action, boolean down);
        void clearTouchActions();
        void tapEsc();
        void openPortMenu();
        void finishTouchEditor();
    }

    public static final int CTL_MOVE = 0;
    public static final int CTL_SHOT = 1;
    public static final int CTL_BOMB = 2;
    public static final int CTL_FOCUS = 3;
    public static final int CTL_PAUSE = 4;
    public static final int CTL_SKIP = 5;
    public static final int CTL_MENU = 6;
    private static final int CTL_COUNT = 7;

    // Matches the action indices in android_compat.cpp / PortMenu.
    private static final int ACTION_SHOT = 4;   // Z
    private static final int ACTION_BOMB = 5;   // X
    private static final int ACTION_FOCUS = 6;  // Shift
    private static final int ACTION_SKIP = 8;   // Ctrl

    private static final String PREFS = "port";
    private static final String KEY_ENABLED = "th095_touch_enabled";
    private static final String KEY_LAYOUT = "th095_touch_layout";
    private static final long PAUSE_LONG_MS = 600;

    private static final String[] NAMES = {
        "move", "shot", "bomb", "focus", "pause", "skip", "menu"
    };
    private static final int[] LABELS = {
        R.string.touch_label_move,
        R.string.touch_label_shot,
        R.string.touch_label_bomb,
        R.string.touch_label_focus,
        R.string.touch_label_pause,
        R.string.touch_label_skip,
        R.string.touch_label_menu,
    };

    private static final class Control {
        int kind;
        float x, y, w, h, opacity;
        boolean visible;

        Control copy() {
            Control out = new Control();
            out.kind = kind;
            out.x = x; out.y = y; out.w = w; out.h = h;
            out.opacity = opacity; out.visible = visible;
            return out;
        }
    }

    private final Activity activity;
    private final ViewGroup parent;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final FrameLayout runtimeLayer;
    private final TextView[] runtimeViews = new TextView[CTL_COUNT];

    private Control[] landscape;
    private Control[] portrait;
    private Control[] editLandscape;
    private Control[] editPortrait;
    private FrameLayout editorRoot;
    private LinearLayout editorPanel;
    private final TextView[] editorViews = new TextView[CTL_COUNT];
    private ScaleGestureDetector scaleDetector;

    private boolean enabled;
    private boolean editing;
    private boolean portMenuOpen;
    private int selected = -1;
    private boolean focusLatched;
    private boolean dragging;
    private float dragStartX, dragStartY, dragControlX, dragControlY;
    private boolean scaling;
    private final boolean[] held = new boolean[CTL_COUNT];
    private boolean pauseMenuTriggered;
    private final Runnable pauseLongPress = new Runnable() {
        @Override public void run() {
            pauseMenuTriggered = true;
            listener.openPortMenu();
        }
    };

    public TouchControls(Activity activity, ViewGroup parent, Listener listener) {
        this.activity = activity;
        this.parent = parent;
        this.listener = listener;
        this.prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.enabled = prefs.getBoolean(KEY_ENABLED, false);
        boolean left = prefs.getBoolean("th095_left_handed", false);
        landscape = defaultLayout(true, left);
        portrait = defaultLayout(false, left);
        loadLayout();

        runtimeLayer = new FrameLayout(activity);
        runtimeLayer.setClickable(false);
        runtimeLayer.setFocusable(false);
        runtimeLayer.setVisibility(View.GONE);
        parent.addView(runtimeLayer, new RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT,
            RelativeLayout.LayoutParams.MATCH_PARENT));
        runtimeLayer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                positionRuntimeViews();
                if (editing) positionEditorViews();
            }
        });

        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            final int k = kind;
            TextView view = makeView(kind);
            runtimeViews[kind] = view;
            runtimeLayer.addView(view, new FrameLayout.LayoutParams(1, 1));
            view.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent e) {
                    return runtimeTouch(k, e);
                }
            });
        }
        updateRuntimeVisibility();
    }

    public void refreshVisibility() {
        enabled = prefs.getBoolean(KEY_ENABLED, false);
        if (!enabled) clearHeldState();
        updateRuntimeVisibility();
    }

    public boolean isEditing() {
        return editing;
    }

    public void setPortMenuOpen(boolean open) {
        if (portMenuOpen == open) return;
        portMenuOpen = open;
        if (open) clearHeldState();
        updateRuntimeVisibility();
    }

    public void clearHeldState() {
        boolean changed = false;
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            if (held[kind]) {
                held[kind] = false;
                changed = true;
            }
        }
        focusLatched = false;
        listener.clearTouchActions();
        if (changed || runtimeViews[CTL_FOCUS] != null) updateRuntimeVisuals();
    }

    private void updateRuntimeVisibility() {
        if (runtimeLayer == null) return;
        boolean show = enabled && !editing && !portMenuOpen;
        runtimeLayer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) positionRuntimeViews();
    }

    private void updateRuntimeVisuals() {
        if (runtimeViews[CTL_FOCUS] == null) return;
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            Control c = layoutFor(kind, false);
            if (c == null) continue;
            TextView view = runtimeViews[kind];
            view.setBackground(makeBackground(kind, kind == CTL_FOCUS && focusLatched));
            view.setAlpha(c.opacity);
        }
    }

    private void positionRuntimeViews() {
        if (runtimeLayer == null || landscape == null) return;
        int width = runtimeLayer.getWidth();
        int height = runtimeLayer.getHeight();
        if (width <= 0 || height <= 0) return;
        Control[] controls = controlsFor(width >= height, false);
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            Control c = controls[kind];
            TextView view = runtimeViews[kind];
            positionView(view, c, width, height, false);
            view.setVisibility(c.visible ? View.VISIBLE : View.GONE);
        }
    }

    private void positionView(TextView view, Control c, int width, int height, boolean editor) {
        float pxPerMm = pxPerMm();
        int wPx, hPx;
        float centerX, centerY;
        if (c.kind == CTL_MOVE) {
            wPx = Math.max(1, Math.round(c.w * width));
            hPx = Math.max(1, Math.round(c.h * height));
            centerX = c.x * width;
            centerY = c.y * height;
            float halfW = wPx / 2.0f, halfH = hPx / 2.0f;
            centerX = Math.max(halfW, Math.min(width - halfW, centerX));
            centerY = Math.max(halfH, Math.min(height - halfH, centerY));
        } else {
            wPx = hPx = Math.max(1, Math.round(c.w * pxPerMm));
            float r = wPx / 2.0f;
            centerX = Math.max(r, Math.min(width - r, c.x * width));
            centerY = Math.max(r, Math.min(height - r, c.y * height));
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(wPx, hPx);
        view.setLayoutParams(lp);
        view.setX(centerX - wPx / 2.0f);
        view.setY(centerY - hPx / 2.0f);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP,
            c.kind == CTL_MOVE ? 12f : (c.kind == CTL_SKIP || c.kind == CTL_MENU ? 11f : 15f));
        view.setAlpha(editor ? (c.visible ? Math.max(0.35f, c.opacity) : 0.25f) : c.opacity);
    }

    private boolean runtimeTouch(int kind, MotionEvent e) {
        if (!enabled || editing || portMenuOpen) return false;
        Control c = layoutFor(kind, false);
        if (c == null || !c.visible) return false;
        int action = e.getActionMasked();
        if (kind == CTL_MOVE) return false;
        if (kind == CTL_PAUSE) {
            if (action == MotionEvent.ACTION_DOWN) {
                pauseMenuTriggered = false;
                handler.removeCallbacks(pauseLongPress);
                handler.postDelayed(pauseLongPress, PAUSE_LONG_MS);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(pauseLongPress);
                if (!pauseMenuTriggered && action == MotionEvent.ACTION_UP)
                    listener.tapEsc();
                pauseMenuTriggered = false;
                return true;
            }
            return true;
        }
        if (kind == CTL_MENU) {
            if (action == MotionEvent.ACTION_UP) listener.openPortMenu();
            return true;
        }
        if (kind == CTL_FOCUS) {
            if (action == MotionEvent.ACTION_UP) {
                focusLatched = !focusLatched;
                listener.setTouchAction(ACTION_FOCUS, focusLatched);
                updateRuntimeVisuals();
            }
            return true;
        }
        int nativeAction;
        switch (kind) {
        case CTL_SHOT: nativeAction = ACTION_SHOT; break;
        case CTL_BOMB: nativeAction = ACTION_BOMB; break;
        case CTL_SKIP: nativeAction = ACTION_SKIP; break;
        default: return false;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (!held[kind]) {
                held[kind] = true;
                listener.setTouchAction(nativeAction, true);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (held[kind]) {
                held[kind] = false;
                listener.setTouchAction(nativeAction, false);
            }
            return true;
        }
        return true;
    }

    public void beginEdit() {
        if (editing) return;
        editing = true;
        selected = -1;
        editLandscape = copyLayout(landscape);
        editPortrait = copyLayout(portrait);
        ensureEditorRoot();
        editorRoot.setVisibility(View.VISIBLE);
        editorRoot.bringToFront();
        updateRuntimeVisibility();
        updateEditorViews();
        updateEditorPanel();
    }

    public void endEdit(boolean save) {
        if (!editing) return;
        editing = false;
        handler.removeCallbacks(pauseLongPress);
        if (save) {
            landscape = editLandscape;
            portrait = editPortrait;
            prefs.edit().putString(KEY_LAYOUT, serialize(landscape, portrait)).apply();
        }
        if (editorRoot != null) editorRoot.setVisibility(View.GONE);
        selected = -1;
        updateRuntimeVisibility();
        listener.finishTouchEditor();
    }

    public boolean handleKeyEvent(KeyEvent event) {
        if (!editing) return false;
        if (event.getAction() == KeyEvent.ACTION_UP &&
            (event.getKeyCode() == KeyEvent.KEYCODE_BACK ||
             event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE)) {
            endEdit(false);
        }
        return true;
    }

    private void ensureEditorRoot() {
        if (editorRoot != null) return;
        editorRoot = new FrameLayout(activity);
        parent.addView(editorRoot, new RelativeLayout.LayoutParams(
            RelativeLayout.LayoutParams.MATCH_PARENT, RelativeLayout.LayoutParams.MATCH_PARENT));
        View dim = new View(activity);
        dim.setBackgroundColor(0x90000000);
        dim.setClickable(true);
        dim.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        editorRoot.addView(dim, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        scaleDetector = new ScaleGestureDetector(activity,
            new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector detector) {
                    if (selected >= 0) {
                        scaling = true;
                        editScale(selected, detector.getScaleFactor());
                    }
                    return true;
                }
            });
        editorRoot.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                                 int ol, int ot, int or, int ob) {
                if (editing) positionEditorViews();
            }
        });
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            final int k = kind;
            TextView view = makeView(kind);
            editorViews[kind] = view;
            editorRoot.addView(view, new FrameLayout.LayoutParams(1, 1));
            view.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent e) {
                    return editorTouch(k, e);
                }
            });
        }
        editorPanel = new LinearLayout(activity);
        editorPanel.setOrientation(LinearLayout.VERTICAL);
        editorPanel.setBackground(card());
        editorPanel.setPadding(dp(10), dp(8), dp(10), dp(8));
        FrameLayout.LayoutParams panelParams = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        panelParams.topMargin = dp(8);
        editorRoot.addView(editorPanel, panelParams);
        editorRoot.setVisibility(View.GONE);
    }

    private boolean editorTouch(int kind, MotionEvent e) {
        if (!editing) return false;
        scaleDetector.onTouchEvent(e);
        if (scaling && e.getPointerCount() > 1) return true;
        switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
            selected = kind;
            dragging = true;
            scaling = false;
            dragStartX = e.getRawX();
            dragStartY = e.getRawY();
            Control down = editControl(kind);
            dragControlX = down == null ? 0 : down.x;
            dragControlY = down == null ? 0 : down.y;
            updateEditorPanel();
            updateEditorViews();
            return true;
        case MotionEvent.ACTION_MOVE:
            if (dragging && selected == kind) {
                Control move = editControl(kind);
                if (move != null) {
                    int width = Math.max(1, editorRoot.getWidth());
                    int height = Math.max(1, editorRoot.getHeight());
                    move.x = dragControlX + (e.getRawX() - dragStartX) / width;
                    move.y = dragControlY + (e.getRawY() - dragStartY) / height;
                    fit(move, width, height);
                    positionEditorViews();
                }
            }
            return true;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL:
            dragging = false;
            scaling = false;
            return true;
        default:
            return true;
        }
    }

    private void editScale(int kind, float factor) {
        Control c = editControl(kind);
        if (c == null) return;
        if (c.kind == CTL_MOVE) {
            c.w = Math.max(0.1f, Math.min(1.0f, c.w * factor));
            c.h = Math.max(0.1f, Math.min(1.0f, c.h * factor));
        } else {
            c.w = Math.max(6.0f, Math.min(30.0f, c.w * factor));
            c.h = c.w;
        }
        fit(c, Math.max(1, editorRoot.getWidth()), Math.max(1, editorRoot.getHeight()));
        positionEditorViews();
        updateEditorPanel();
    }

    private void adjustSelectedSize(float delta) {
        if (selected < 0) return;
        Control c = editControl(selected);
        if (c == null) return;
        if (c.kind == CTL_MOVE) {
            c.w = Math.max(0.1f, Math.min(1.0f, c.w + delta));
            c.h = Math.max(0.1f, Math.min(1.0f, c.h + delta));
        } else {
            c.w = Math.max(6.0f, Math.min(30.0f, c.w + delta));
            c.h = c.w;
        }
        fit(c, Math.max(1, editorRoot.getWidth()), Math.max(1, editorRoot.getHeight()));
        positionEditorViews();
        updateEditorPanel();
    }

    private void adjustSelectedOpacity(float delta) {
        if (selected < 0) return;
        Control c = editControl(selected);
        if (c == null) return;
        c.opacity = Math.max(0.1f, Math.min(1.0f, c.opacity + delta));
        positionEditorViews();
        updateEditorPanel();
    }

    private void toggleSelectedVisible() {
        if (selected < 0) return;
        Control c = editControl(selected);
        if (c == null) return;
        c.visible = !c.visible;
        positionEditorViews();
        updateEditorPanel();
    }

    private void updateEditorViews() {
        if (editorRoot == null) return;
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            TextView view = editorViews[kind];
            Control c = editControl(kind);
            view.setBackground(makeBackground(kind, false));
            view.setText(label(kind));
            if (c != null) {
                view.setVisibility(View.VISIBLE);
                view.setText(c.visible ? label(kind) : label(kind) + "  x");
            }
        }
        positionEditorViews();
    }

    private void positionEditorViews() {
        if (editorRoot == null) return;
        int width = editorRoot.getWidth();
        int height = editorRoot.getHeight();
        if (width <= 0 || height <= 0) return;
        for (int kind = 0; kind < CTL_COUNT; ++kind) {
            Control c = editControl(kind);
            if (c != null) positionView(editorViews[kind], c, width, height, true);
        }
    }

    private void updateEditorPanel() {
        if (editorPanel == null) return;
        editorPanel.removeAllViews();
        TextView title = new TextView(activity);
        title.setText(R.string.touch_edit_title);
        title.setTextColor(0xffeeeeee);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setGravity(Gravity.CENTER);
        editorPanel.addView(title);
        TextView help = new TextView(activity);
        help.setTextColor(0xff9a9aa8);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        help.setGravity(Gravity.CENTER);
        if (selected < 0) {
            help.setText(R.string.touch_edit_hint);
        } else {
            Control c = editControl(selected);
            help.setText(activity.getString(R.string.touch_edit_selected,
                label(selected) + (c != null && c.visible ? "" : " (off)")));
        }
        editorPanel.addView(help);

        if (selected >= 0) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            addSmallButton(row, R.string.touch_edit_size_minus, new View.OnClickListener() {
                @Override public void onClick(View v) { adjustSelectedSize(-1.0f); }
            });
            addSmallButton(row, R.string.touch_edit_size_plus, new View.OnClickListener() {
                @Override public void onClick(View v) { adjustSelectedSize(1.0f); }
            });
            addSmallButton(row, R.string.touch_edit_opacity_minus, new View.OnClickListener() {
                @Override public void onClick(View v) { adjustSelectedOpacity(-0.05f); }
            });
            addSmallButton(row, R.string.touch_edit_opacity_plus, new View.OnClickListener() {
                @Override public void onClick(View v) { adjustSelectedOpacity(0.05f); }
            });
            editorPanel.addView(row);
            CheckBox shown = new CheckBox(activity);
            shown.setText(R.string.touch_edit_shown);
            shown.setTextColor(0xffeeeeee);
            Control c = editControl(selected);
            shown.setChecked(c != null && c.visible);
            shown.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { toggleSelectedVisible(); }
            });
            editorPanel.addView(shown);
        }

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        addSmallButton(buttons, R.string.touch_edit_reset, new View.OnClickListener() {
            @Override public void onClick(View v) {
                Control[] fresh = defaultLayout(editorLandscape(), isLeftHanded());
                Control[] target = editorLandscape() ? editLandscape : editPortrait;
                for (int i = 0; i < CTL_COUNT; ++i) target[i] = fresh[i];
                selected = -1;
                updateEditorViews();
                updateEditorPanel();
            }
        });
        addSmallButton(buttons, R.string.touch_edit_cancel, new View.OnClickListener() {
            @Override public void onClick(View v) { endEdit(false); }
        });
        addSmallButton(buttons, R.string.touch_edit_save, new View.OnClickListener() {
            @Override public void onClick(View v) { endEdit(true); }
        });
        editorPanel.addView(buttons);
    }

    private void addSmallButton(LinearLayout row, int label, View.OnClickListener listener) {
        Button button = new Button(activity);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        button.setTextColor(0xffeeeeee);
        button.setBackground(smallButtonBackground());
        button.setPadding(dp(4), 0, dp(4), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            0, dp(34), 1f);
        params.leftMargin = dp(2);
        params.rightMargin = dp(2);
        row.addView(button, params);
    }

    private boolean editorLandscape() {
        return editorRoot == null || editorRoot.getWidth() >= editorRoot.getHeight();
    }

    private boolean isLeftHanded() {
        return prefs.getBoolean("th095_left_handed", false);
    }

    private Control editControl(int kind) {
        Control[] controls = editorLandscape() ? editLandscape : editPortrait;
        return controls == null ? null : controls[kind];
    }

    private Control layoutFor(int kind, boolean edit) {
        // Runtime placement uses the current orientation of the runtime layer.
        boolean land = runtimeLayer != null && runtimeLayer.getWidth() >= runtimeLayer.getHeight();
        Control[] controls = controlsFor(land, edit);
        return controls == null ? null : controls[kind];
    }

    private Control[] controlsFor(boolean land, boolean edit) {
        if (edit) return land ? editLandscape : editPortrait;
        return land ? landscape : portrait;
    }

    private Control[] defaultLayout(boolean land, boolean left) {
        Control[] out = new Control[CTL_COUNT];
        for (int i = 0; i < CTL_COUNT; ++i) {
            Control c = new Control();
            c.kind = i;
            c.x = 0.5f; c.y = 0.5f; c.opacity = 0.65f; c.visible = true;
            out[i] = c;
        }
        Control move = out[CTL_MOVE];
        move.x = land ? 0.30f : 0.40f;
        move.y = land ? 0.62f : 0.55f;
        move.w = land ? 0.28f : 0.40f;
        move.h = land ? 0.42f : 0.28f;
        move.opacity = 0.25f;
        move.visible = false;

        out[CTL_SHOT].x = land ? 0.90f : 0.84f;
        out[CTL_SHOT].y = land ? 0.78f : 0.85f;
        out[CTL_SHOT].w = out[CTL_SHOT].h = 15.0f;

        out[CTL_BOMB].x = land ? 0.82f : 0.84f;
        out[CTL_BOMB].y = land ? 0.61f : 0.70f;
        out[CTL_BOMB].w = out[CTL_BOMB].h = 12.0f;

        out[CTL_FOCUS].x = land ? 0.76f : 0.62f;
        out[CTL_FOCUS].y = land ? 0.89f : 0.93f;
        out[CTL_FOCUS].w = out[CTL_FOCUS].h = 13.0f;

        out[CTL_SKIP].x = land ? 0.81f : 0.72f;
        out[CTL_SKIP].y = land ? 0.45f : 0.10f;
        out[CTL_SKIP].w = out[CTL_SKIP].h = 8.0f;

        out[CTL_PAUSE].x = land ? 0.94f : 0.12f;
        out[CTL_PAUSE].y = land ? 0.12f : 0.09f;
        out[CTL_PAUSE].w = out[CTL_PAUSE].h = 9.0f;

        out[CTL_MENU].x = land ? 0.94f : 0.30f;
        out[CTL_MENU].y = land ? 0.28f : 0.07f;
        out[CTL_MENU].w = out[CTL_MENU].h = 8.0f;

        if (left) {
            for (Control c : out) c.x = 1.0f - c.x;
        }
        return out;
    }

    private Control[] copyLayout(Control[] source) {
        Control[] out = new Control[CTL_COUNT];
        for (int i = 0; i < CTL_COUNT; ++i) out[i] = source[i].copy();
        return out;
    }

    private void fit(Control c, int width, int height) {
        if (c.kind == CTL_MOVE) {
            c.w = Math.max(0.1f, Math.min(1.0f, c.w));
            c.h = Math.max(0.1f, Math.min(1.0f, c.h));
            c.x = Math.max(c.w / 2.0f, Math.min(1.0f - c.w / 2.0f, c.x));
            c.y = Math.max(c.h / 2.0f, Math.min(1.0f - c.h / 2.0f, c.y));
        } else {
            c.w = Math.max(6.0f, Math.min(30.0f, c.w));
            c.h = c.w;
            float r = c.w * pxPerMm() / 2.0f;
            c.x = Math.max(r / Math.max(1, width), Math.min(1.0f - r / Math.max(1, width), c.x));
            c.y = Math.max(r / Math.max(1, height), Math.min(1.0f - r / Math.max(1, height), c.y));
        }
    }

    private void loadLayout() {
        if (!prefs.contains(KEY_LAYOUT)) return;
        String value = prefs.getString(KEY_LAYOUT, "");
        if (value == null || value.trim().isEmpty()) return;
        try {
            String[] parts = value.split("\\|");
            for (String part : parts) {
                int colon = part.indexOf(':');
                if (colon <= 0) continue;
                String side = part.substring(0, colon).trim();
                Control[] target;
                Control[] defaults;
                if ("L".equals(side)) { target = new Control[CTL_COUNT]; defaults = defaultLayout(true, isLeftHanded()); }
                else if ("P".equals(side)) { target = new Control[CTL_COUNT]; defaults = defaultLayout(false, isLeftHanded()); }
                else continue;
                for (String item : part.substring(colon + 1).split(";")) {
                    if (item.trim().isEmpty()) continue;
                    String[] fields = item.split(",", -1);
                    if (fields.length < 7) continue;
                    int kind = -1;
                    for (int i = 0; i < CTL_COUNT; ++i)
                        if (NAMES[i].equals(fields[0].trim())) kind = i;
                    if (kind < 0) continue;
                    try {
                        Control c = new Control();
                        c.kind = kind;
                        c.x = Float.parseFloat(fields[1]);
                        c.y = Float.parseFloat(fields[2]);
                        c.w = Float.parseFloat(fields[3]);
                        c.h = Float.parseFloat(fields[4]);
                        c.opacity = Float.parseFloat(fields[5]);
                        c.visible = Integer.parseInt(fields[6].trim()) != 0;
                        c.opacity = Math.max(0.1f, Math.min(1.0f, c.opacity));
                        target[kind] = c;
                    } catch (NumberFormatException ignored) {
                    }
                }
                for (int i = 0; i < CTL_COUNT; ++i) if (target[i] == null) target[i] = defaults[i];
                if ("L".equals(side)) landscape = target; else portrait = target;
            }
        } catch (RuntimeException ignored) {
        }
    }

    private String serialize(Control[] l, Control[] p) {
        StringBuilder out = new StringBuilder("L:");
        appendSide(out, l);
        out.append("|P:");
        appendSide(out, p);
        return out.toString();
    }

    private void appendSide(StringBuilder out, Control[] controls) {
        boolean first = true;
        for (Control c : controls) {
            if (!first) out.append(';');
            first = false;
            out.append(String.format(Locale.US, "%s,%.4f,%.4f,%.2f,%.2f,%.3f,%d",
                NAMES[c.kind], c.x, c.y, c.w, c.h, c.opacity, c.visible ? 1 : 0));
        }
    }

    private TextView makeView(int kind) {
        TextView view = new TextView(activity);
        view.setGravity(Gravity.CENTER);
        view.setIncludeFontPadding(false);
        view.setTextColor(0xffeeeeee);
        view.setText(label(kind));
        view.setBackground(makeBackground(kind, false));
        if (kind == CTL_MOVE) {
            view.setClickable(false);
            view.setFocusable(false);
        } else {
            view.setClickable(true);
            view.setFocusable(false);
        }
        return view;
    }

    private String label(int kind) {
        return activity.getString(LABELS[kind]);
    }

    private GradientDrawable makeBackground(int kind, boolean active) {
        GradientDrawable drawable = new GradientDrawable();
        if (kind == CTL_MOVE) {
            drawable.setColor(0x33202028);
            drawable.setCornerRadius(dp(8));
            drawable.setStroke(Math.max(1, dp(1)), 0x88ffffff);
        } else {
            drawable.setShape(GradientDrawable.OVAL);
            drawable.setColor(active ? 0xbbd08a32 : 0xbb202028);
            drawable.setStroke(Math.max(1, dp(1)), 0xccffffff);
        }
        return drawable;
    }

    private GradientDrawable card() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xff20202a);
        drawable.setCornerRadius(dp(8));
        drawable.setStroke(Math.max(1, dp(1)), 0xff444450);
        return drawable;
    }

    private GradientDrawable smallButtonBackground() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(0xff343442);
        drawable.setCornerRadius(dp(5));
        drawable.setStroke(Math.max(1, dp(1)), 0xff50505e);
        return drawable;
    }

    private float pxPerMm() {
        return activity.getResources().getDisplayMetrics().density * 160.0f / 25.4f;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
