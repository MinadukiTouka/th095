package com.zun.th095;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.AssetManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies the optional bundled game data out of the APK, then hands control to
 * SDLActivity. Data is deliberately not required at build time: a public APK
 * carries no original files, and a local build can bundle them with
 * -Pth095.bundleGameData=true.
 */
public class LauncherActivity extends Activity {
    private static final String TAG = "th095";
    private static final String DATA_DIR = "th095";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView label = new TextView(this);
        label.setText("東方文花帖\n准备数据…");
        label.setGravity(Gravity.CENTER);
        label.setTextColor(0xffffffff);
        label.setBackgroundColor(0xff000000);
        setContentView(label);

        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ready = prepareData();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!ready) {
                            showMissingDataDialog();
                            return;
                        }
                        startActivity(new Intent(LauncherActivity.this, GameActivity.class));
                        finish();
                    }
                });
            }
        }, "th095-assets").start();
    }

    private void showMissingDataDialog() {
        final File directory = dataDirectory();
        new AlertDialog.Builder(this)
            .setTitle("缺少游戏数据")
            .setMessage("没有找到 th095.dat。\n\n请把原版 1.02a 的 th095.dat 与 thbgm.dat 放到：\n"
                + directory.getAbsolutePath())
            .setPositiveButton("退出", new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface dialog, int which) {
                    finish();
                }
            })
            .setCancelable(false)
            .show();
    }

    private File dataDirectory() {
        File external = getExternalFilesDir(null);
        File root = external != null ? external : getFilesDir();
        return new File(root, DATA_DIR);
    }

    private boolean prepareData() {
        File directory = dataDirectory();
        if (!directory.isDirectory() && !directory.mkdirs()) {
            Log.e(TAG, "cannot create " + directory);
            return false;
        }
        AssetManager assets = getAssets();
        try {
            String[] names = assets.list(DATA_DIR);
            if (names == null) return false;
            for (String name : names) {
                File destination = new File(directory, name);
                if (destination.isFile() && destination.length() > 0) continue;
                copyAsset(assets, DATA_DIR + "/" + name, destination);
            }
        } catch (IOException error) {
            Log.e(TAG, "asset copy failed", error);
        }
        File data = new File(directory, "th095.dat");
        if (!data.isFile()) {
            Log.e(TAG, "th095.dat missing; put the original 1.02a data in " + directory);
            return false;
        }
        return true;
    }

    private void copyAsset(AssetManager assets, String name, File destination) throws IOException {
        InputStream input = null;
        OutputStream output = null;
        try {
            input = assets.open(name);
            output = new FileOutputStream(destination);
            byte[] buffer = new byte[1 << 16];
            int count;
            while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
            if (output != null) try { output.close(); } catch (IOException ignored) { }
        }
    }
}
