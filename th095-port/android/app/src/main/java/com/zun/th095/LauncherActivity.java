package com.zun.th095;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * TH10/TH08-style start screen: show data status, let the user import the two
 * original files, choose handedness, and only then start the SDL activity.
 */
public class LauncherActivity extends Activity {
    private static final String TAG = "th095";
    private static final String DATA_DIR = "th095";
    private static final String PREFS = "port";
    private static final String KEY_LEFT_HANDED = "th095_left_handed";
    private static final int REQUEST_DATA = 1;
    private static final int REQUEST_BGM = 2;

    private TextView status;
    private Button startButton;
    private Button importDataButton;
    private Button importBgmButton;
    private Button handedButton;
    private File dataDirectory;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dataDirectory = dataDirectory();
        setContentView(buildUi());
        handedButton.setText(labelForHandedness());
        handedButton.setOnClickListener(v -> {
            setLeftHanded(!isLeftHanded());
            handedButton.setText(labelForHandedness());
        });
        refreshStatus();
        copyBundledAssets();
    }

    private File dataDirectory() {
        File external = getExternalFilesDir(null);
        File root = external != null ? external : getFilesDir();
        return new File(root, DATA_DIR);
    }

    private boolean isLeftHanded() {
        return getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean(KEY_LEFT_HANDED, false);
    }

    private void setLeftHanded(boolean left) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_LEFT_HANDED, left).apply();
    }

    private String labelForHandedness() {
        return "触屏惯用手：" + (isLeftHanded()
            ? "左手（Esc 左上 / Z 右侧黑边）"
            : "右手（Esc 右上 / Z 左侧黑边）");
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xff0d0d12);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(20);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
            ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        LinearLayout.LayoutParams iconParams =
            new LinearLayout.LayoutParams(dp(96), dp(96));
        iconParams.topMargin = dp(12);
        root.addView(icon, iconParams);

        TextView title = new TextView(this);
        title.setText("東方文花帖\n～ Shoot the Bullet");
        title.setTextColor(0xffeeeeee);
        title.setTextSize(22f);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(12), 0, 0);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("TH095 1.02a Android 移植 v1.0.0");
        subtitle.setTextColor(0xff9a9aa8);
        subtitle.setTextSize(13f);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        status = new TextView(this);
        status.setTextColor(0xffcccccc);
        status.setTextSize(13f);
        status.setGravity(Gravity.START);
        status.setPadding(dp(8), dp(10), dp(8), dp(10));
        status.setTextIsSelectable(true);
        root.addView(status, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        startButton = new Button(this);
        startButton.setText("开始游戏");
        startButton.setAllCaps(false);
        startButton.setTextSize(18f);
        startButton.setOnClickListener(v -> startGame());
        LinearLayout.LayoutParams startParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(56));
        startParams.topMargin = dp(8);
        root.addView(startButton, startParams);

        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        importDataButton = new Button(this);
        importDataButton.setText("导入 th095.dat");
        importDataButton.setAllCaps(false);
        importDataButton.setOnClickListener(v -> pickFile(REQUEST_DATA));
        importBgmButton = new Button(this);
        importBgmButton.setText("导入 thbgm.dat");
        importBgmButton.setAllCaps(false);
        importBgmButton.setOnClickListener(v -> pickFile(REQUEST_BGM));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(48), 1f);
        importRow.addView(importDataButton, half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(48), 1f);
        half2.leftMargin = dp(8);
        importRow.addView(importBgmButton, half2);
        LinearLayout.LayoutParams importParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        importParams.topMargin = dp(8);
        root.addView(importRow, importParams);

        handedButton = new Button(this);
        handedButton.setAllCaps(false);
        handedButton.setTextSize(13f);
        handedButton.setPadding(dp(8), 0, dp(8), 0);
        LinearLayout.LayoutParams handedParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        handedParams.topMargin = dp(8);
        root.addView(handedButton, handedParams);

        TextView help = new TextView(this);
        help.setText("操纵方法：\n"
            + "单指拖动移动，双指切换低速，三指超低速蓄力（移动只跟随第一根手指）\n"
            + "非战斗场景下，全屏幕任意地方都是Z\n"
            + "战斗场景下，ESC对面的黑色区域是Z（拍照）");
        help.setTextColor(0xff8f8f9c);
        help.setTextSize(12f);
        help.setPadding(dp(8), dp(10), dp(8), dp(10));
        root.addView(help);

        Button quit = new Button(this);
        quit.setText("退出");
        quit.setAllCaps(false);
        quit.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams quitParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        quitParams.topMargin = dp(4);
        root.addView(quit, quitParams);
        return scroll;
    }

    private void refreshStatus() {
        File data = new File(dataDirectory, "th095.dat");
        File bgm = new File(dataDirectory, "thbgm.dat");
        boolean dataOk = data.isFile() && data.length() > 0;
        boolean bgmOk = bgm.isFile() && bgm.length() > 0;
        StringBuilder text = new StringBuilder();
        text.append("数据目录：\n").append(dataDirectory.getAbsolutePath()).append("\n\n");
        text.append("th095.dat：").append(dataOk ? formatSize(data.length()) : "缺失").append('\n');
        text.append("thbgm.dat：").append(bgmOk ? formatSize(bgm.length()) : "缺失（可静音运行）");
        status.setText(text.toString());
        startButton.setEnabled(dataOk);
        startButton.setAlpha(dataOk ? 1.0f : 0.45f);
    }

    private String formatSize(long bytes) {
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private void startGame() {
        File data = new File(dataDirectory, "th095.dat");
        if (!data.isFile()) {
            new AlertDialog.Builder(this)
                .setTitle("缺少 th095.dat")
                .setMessage("请先导入原版 1.02a 的 th095.dat，或安装内置数据的 full 包。")
                .setPositiveButton("知道了", null)
                .show();
            return;
        }
        startActivity(new Intent(this, GameActivity.class));
        finish();
    }

    private void pickFile(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode != REQUEST_DATA && requestCode != REQUEST_BGM) return;
        Uri uri = data.getData();
        String name = requestCode == REQUEST_DATA ? "th095.dat" : "thbgm.dat";
        try {
            dataDirectory.mkdirs();
            copyStream(getContentResolver().openInputStream(uri),
                new File(dataDirectory, name));
            refreshStatus();
        } catch (Exception error) {
            Log.e(TAG, "import failed", error);
            new AlertDialog.Builder(this)
                .setTitle("导入失败")
                .setMessage(String.valueOf(error.getMessage()))
                .setPositiveButton("知道了", null)
                .show();
        }
    }

    private void copyBundledAssets() {
        final AssetManager assets = getAssets();
        final String[] names;
        try {
            names = assets.list(DATA_DIR);
        } catch (IOException error) {
            return;
        }
        if (names == null || names.length == 0) return;
        new Thread(() -> {
            boolean copied = false;
            try {
                dataDirectory.mkdirs();
                for (String name : names) {
                    File destination = new File(dataDirectory, name);
                    if (destination.isFile() && destination.length() > 0) continue;
                    copyStream(assets.open(DATA_DIR + "/" + name), destination);
                    copied = true;
                }
            } catch (IOException error) {
                Log.e(TAG, "asset copy failed", error);
            }
            if (copied) runOnUiThread(this::refreshStatus);
        }, "th095-assets").start();
    }

    private void copyStream(InputStream input, File destination) throws IOException {
        if (input == null) throw new IOException("无法读取文件");
        OutputStream output = new FileOutputStream(destination);
        try {
            byte[] buffer = new byte[1 << 16];
            int count;
            while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
        } finally {
            try { input.close(); } catch (IOException ignored) { }
            try { output.close(); } catch (IOException ignored) { }
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
