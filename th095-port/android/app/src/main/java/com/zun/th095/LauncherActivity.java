package com.zun.th095;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.system.Os;
import android.text.SpannableString;
import android.text.style.UnderlineSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/**
 * TH10/TH08-style start screen: show data status, let the user import the two
 * original files, choose handedness, and only then start the SDL activity.
 */
public class LauncherActivity extends Activity {
    private static final String TAG = "th095";
    private static final String DATA_DIR = "th095";
    private static final String PREFS = "port";
    private static final String KEY_LEFT_HANDED = "th095_left_handed";
    private static final String KEY_CHEAT_MOVE = "th095_cheat_move";
    private static final String KEY_LANGUAGE = "th095_language";
    private static final String KEY_APPLIED_LANGUAGE = "th095_applied_language";
    private static final String KEY_PATCH_LANGUAGE = "th095_patch_language";
    private static final String KEY_TEXT_ENCODING = "th095_text_encoding";
    private static final String KEY_UI_LANGUAGE = "th095_ui_language";
    private static final String SITE_URL =
        "https://minadukitouka.github.io/touka-touhou-droid/";
    private static final int REQUEST_DATA = 1;
    private static final int REQUEST_BGM = 2;
    private static final int REQUEST_LANGUAGE = 3;

    private static final String[] UI_CODES =
        {"system", "zh", "ja", "en", "ru", "es", "pt"};
    private static final String[] UI_NAMES =
        {"", "中文", "日本語", "English", "Русский", "Español", "Português"};

    private static final String[] LANGUAGE_ARCHIVES =
        {"th095_jp.dat", "th095c.dat", "th095e.dat"};
    private static final String[] PATCH_ZIPS =
        {"", "th095_zh.zip", "th095_en.zip"};
    private static final String[] PATCH_CODES =
        {"", "zh", "en"};

    private TextView status;
    private Button startButton;
    private Button importDataButton;
    private Button importBgmButton;
    private Button handedButton;
    private Button cheatButton;
    private Spinner uiLanguageSpinner;
    private Spinner languageSpinner;
    private File dataDirectory;
    private String pendingLanguageFile;
    private boolean languageInitializing;
    private boolean uiLanguageInitializing;

    @Override
    protected void attachBaseContext(Context base) {
        String code = base.getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_UI_LANGUAGE, "system");
        if (code == null || code.isEmpty() || code.equals("system")) {
            super.attachBaseContext(base);
            return;
        }
        Locale locale = new Locale(code);
        Locale.setDefault(locale);
        Configuration configuration = new Configuration(base.getResources().getConfiguration());
        configuration.setLocale(locale);
        super.attachBaseContext(base.createConfigurationContext(configuration));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        String code = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_UI_LANGUAGE, "system");
        if (code == null || code.equals("system")) recreate();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dataDirectory = dataDirectory();
        setContentView(buildUi());
        uiLanguageInitializing = true;
        uiLanguageSpinner.setSelection(uiLanguageIndex());
        uiLanguageInitializing = false;
        uiLanguageSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view,
                                                 int position, long id) {
                if (uiLanguageInitializing) return;
                String code = UI_CODES[position];
                String current = getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getString(KEY_UI_LANGUAGE, "system");
                if (code.equals(current)) return;
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_UI_LANGUAGE, code).apply();
                recreate();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        handedButton.setText(labelForHandedness());
        handedButton.setOnClickListener(v -> {
            setLeftHanded(!isLeftHanded());
            handedButton.setText(labelForHandedness());
        });
        cheatButton.setText(labelForCheatMove());
        cheatButton.setOnClickListener(v -> {
            setCheatMove(!isCheatMove());
            cheatButton.setText(labelForCheatMove());
        });
        languageInitializing = true;
        languageSpinner.setSelection(languageIndex());
        languageInitializing = false;
        languageSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view,
                                                 int position, long id) {
                if (languageInitializing) return;
                onLanguageSelected(position);
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {
            }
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
        return getString(isLeftHanded()
            ? R.string.handedness_left : R.string.handedness_right);
    }

    private boolean isCheatMove() {
        return getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean(KEY_CHEAT_MOVE, false);
    }

    private void setCheatMove(boolean enabled) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_CHEAT_MOVE, enabled).apply();
    }

    private String labelForCheatMove() {
        return getString(isCheatMove() ? R.string.cheat_on : R.string.cheat_off);
    }

    private File japaneseArchive() {
        File backup = new File(dataDirectory, "th095_jp.dat");
        return backup.isFile() ? backup : new File(dataDirectory, "th095.dat");
    }

    private int uiLanguageIndex() {
        String code = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_UI_LANGUAGE, "system");
        for (int i = 0; i < UI_CODES.length; i++)
            if (UI_CODES[i].equals(code)) return i;
        return 0;
    }

    private String gameLanguageName(int index) {
        if (index == 1) return getString(R.string.game_lang_zh);
        if (index == 2) return getString(R.string.game_lang_en);
        return getString(R.string.game_lang_jp);
    }

    private ArrayAdapter<String> uiLanguageAdapter() {
        String[] labels = new String[UI_CODES.length];
        labels[0] = getString(R.string.ui_system);
        for (int i = 1; i < labels.length; i++) labels[i] = UI_NAMES[i];
        return new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextColor(0xffeeeeee);
                view.setTextSize(14f);
                return view;
            }

            @Override public View getDropDownView(int position, View convertView,
                                                  ViewGroup parent) {
                TextView view = (TextView) super.getDropDownView(position, convertView, parent);
                view.setTextColor(0xffeeeeee);
                view.setTextSize(14f);
                view.setPadding(dp(16), dp(10), dp(16), dp(10));
                return view;
            }
        };
    }

    private ArrayAdapter<String> gameLanguageAdapter() {
        String[] labels = new String[LANGUAGE_ARCHIVES.length];
        for (int i = 0; i < labels.length; i++) labels[i] = gameLanguageName(i);
        return new ArrayAdapter<String>(this,
            android.R.layout.simple_spinner_item, labels) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView view = (TextView) super.getView(position, convertView, parent);
                view.setTextColor(0xffeeeeee);
                view.setTextSize(14f);
                return view;
            }

            @Override public View getDropDownView(int position, View convertView,
                                                  ViewGroup parent) {
                TextView view = (TextView) super.getDropDownView(position, convertView, parent);
                view.setTextColor(0xffeeeeee);
                view.setTextSize(14f);
                view.setPadding(dp(16), dp(10), dp(16), dp(10));
                return view;
            }
        };
    }

    private String migrateLanguageCode(String value) {
        if (value == null) return "th095_jp.dat";
        if (value.equals("th095e.dat")) return "th095e.dat";
        if (value.equals("th095c.dat")) return "th095c.dat";
        if (value.equals("th095.dat")) return "th095_jp.dat";
        return value;
    }

    private int languageIndex() {
        String archive = migrateLanguageCode(getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_LANGUAGE, LANGUAGE_ARCHIVES[0]));
        for (int i = 0; i < LANGUAGE_ARCHIVES.length; i++)
            if (LANGUAGE_ARCHIVES[i].equals(archive)) return i;
        return 0;
    }

    private File languageArchive(int index) {
        if (index == 0) return japaneseArchive();
        return new File(dataDirectory, LANGUAGE_ARCHIVES[index]);
    }

    private String languageLabel(int index) {
        String suffix = languageInstalled(index) ? "" :
            getString(R.string.language_not_installed_suffix);
        return gameLanguageName(index) + suffix;
    }

    private boolean languageInstalled(int index) {
        if (index == 0) return true;
        if (languageArchive(index).isFile()) return true;
        String zip = PATCH_ZIPS[index];
        if (zip.isEmpty()) return false;
        try {
            String[] assets = getAssets().list(DATA_DIR);
            if (assets != null)
                for (String asset : assets) if (asset.equals(zip)) return true;
        } catch (IOException ignored) {
        }
        return new File(dataDirectory, "patches/" + PATCH_CODES[index]).isDirectory();
    }

    private void onLanguageSelected(int position) {
        final String archive = LANGUAGE_ARCHIVES[position];
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_LANGUAGE, archive).apply();
        refreshStatus();
        if (!languageInstalled(position)) {
            new AlertDialog.Builder(this)
                .setTitle(getString(R.string.game_data_not_installed, gameLanguageName(position)))
                .setMessage(getString(R.string.language_missing_message, archive))
                .setPositiveButton(getString(R.string.import_action), (dialog, which) -> {
                    pendingLanguageFile = archive;
                    pickFile(REQUEST_LANGUAGE);
                })
                .setNegativeButton(getString(R.string.cancel), (dialog, which) -> {
                    languageInitializing = true;
                    languageSpinner.setSelection(0);
                    languageInitializing = false;
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_LANGUAGE, LANGUAGE_ARCHIVES[0]).apply();
                    refreshStatus();
                })
                .show();
        }
    }

    private void applySelectedLanguage() throws IOException {
        int index = languageIndex();
        File selected = languageArchive(index);
        File active = new File(dataDirectory, "th095.dat");
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_TEXT_ENCODING,
                index == 1 ? "gbk" : (index == 2 ? "utf-8" : "cp932"))
            .apply();
        if (index != 0 && !selected.isFile()) {
            // No full translated dat: use the Japanese base plus the changed
            // files extracted from th095_zh.zip / th095_en.zip.
            File japanese = japaneseArchive();
            if (!japanese.isFile()) throw new IOException(getString(R.string.data_missing_title));
            if (japanese.getAbsoluteFile().equals(active.getAbsoluteFile())) {
                // active is already the Japanese base
            } else {
                copyStream(new FileInputStream(japanese), active);
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_PATCH_LANGUAGE, PATCH_CODES[index])
                .putString(KEY_APPLIED_LANGUAGE, "th095_jp.dat")
                .apply();
            return;
        }

        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_PATCH_LANGUAGE, "").apply();
        String applied = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_APPLIED_LANGUAGE, "");
        if (selected.getName().equals(applied) && active.isFile()) return;
        if (!selected.isFile()) throw new IOException(
            getString(R.string.language_file_not_found, selected.getName()));
        if (selected.getAbsoluteFile().equals(active.getAbsoluteFile())) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString(KEY_APPLIED_LANGUAGE, selected.getName()).apply();
            return;
        }

        File japaneseBackup = new File(dataDirectory, "th095_jp.dat");
        if (!selected.getName().equals("th095.dat") &&
            !selected.getName().equals("th095_jp.dat") &&
            !japaneseBackup.isFile() && active.isFile()) {
            copyStream(new FileInputStream(active), japaneseBackup);
        }
        copyStream(new FileInputStream(selected), active);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_APPLIED_LANGUAGE, selected.getName()).apply();
    }

    private void extractSelectedPatch() throws IOException {
        int index = languageIndex();
        if (index == 0 || languageArchive(index).isFile()) return;
        String zip = PATCH_ZIPS[index];
        if (zip.isEmpty()) throw new IOException(getString(R.string.language_switch_failed));
        File destination = new File(dataDirectory, "patches/" + PATCH_CODES[index]);
        // Old builds extracted additional (corrupt) entries into this folder.
        // Always start from an empty directory so stale overlay files cannot
        // shadow the current diff pack.
        deleteTree(destination);
        if (!destination.mkdirs() && !destination.isDirectory())
            throw new IOException(getString(R.string.language_switch_failed));
        AssetManager assets = getAssets();
        try (java.util.zip.ZipInputStream input =
                 new java.util.zip.ZipInputStream(assets.open(DATA_DIR + "/" + zip))) {
            java.util.zip.ZipEntry entry;
            byte[] buffer = new byte[1 << 16];
            while ((entry = input.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                File target = new File(destination, entry.getName());
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream output = new FileOutputStream(target)) {
                    int count;
                    while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
                }
            }
        }
    }

    private void deleteTree(File file) throws IOException {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) deleteTree(child);
        }
        if (!file.delete() && file.exists())
            throw new IOException(getString(R.string.language_switch_failed));
    }

    private View buildUiLanguageBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(cardBackground());
        bar.setPadding(dp(12), dp(4), dp(12), dp(0));

        TextView hint = new TextView(this);
        hint.setText(R.string.ui_language_hint);
        hint.setTextColor(0xffeeeeee);
        hint.setTextSize(15f);
        hint.setPadding(0, 0, dp(8), 0);
        bar.addView(hint);

        uiLanguageSpinner = new Spinner(this);
        ArrayAdapter<String> adapter = uiLanguageAdapter();
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        uiLanguageSpinner.setAdapter(adapter);
        uiLanguageSpinner.setPadding(0, 0, 0, 0);
        bar.addView(uiLanguageSpinner, new LinearLayout.LayoutParams(0, dp(48), 1f));
        return bar;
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
        subtitle.setText(getString(R.string.subtitle_format, BuildConfig.VERSION_NAME));
        subtitle.setTextColor(0xff9a9aa8);
        subtitle.setTextSize(13f);
        subtitle.setGravity(Gravity.CENTER);
        subtitle.setPadding(0, dp(4), 0, dp(16));
        root.addView(subtitle);

        LinearLayout.LayoutParams uiLanguageParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uiLanguageParams.topMargin = dp(2);
        uiLanguageParams.bottomMargin = dp(12);
        root.addView(buildUiLanguageBar(), uiLanguageParams);

        status = new TextView(this);
        status.setTextColor(0xffcccccc);
        status.setTextSize(13f);
        status.setGravity(Gravity.START);
        status.setPadding(dp(8), dp(10), dp(8), dp(10));
        status.setTextIsSelectable(true);
        root.addView(status, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        startButton = new Button(this);
        startButton.setText(R.string.start_game);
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
        importDataButton.setText(R.string.import_data);
        importDataButton.setAllCaps(false);
        importDataButton.setOnClickListener(v -> pickFile(REQUEST_DATA));
        importBgmButton = new Button(this);
        importBgmButton.setText(R.string.import_bgm);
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

        cheatButton = new Button(this);
        cheatButton.setAllCaps(false);
        cheatButton.setTextSize(13f);
        cheatButton.setPadding(dp(8), 0, dp(8), 0);
        LinearLayout.LayoutParams cheatParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        cheatParams.topMargin = dp(6);
        root.addView(cheatButton, cheatParams);

        LinearLayout languageCard = new LinearLayout(this);
        languageCard.setOrientation(LinearLayout.VERTICAL);
        languageCard.setBackground(cardBackground());
        languageCard.setPadding(dp(12), dp(6), dp(12), dp(2));

        TextView languageTitle = new TextView(this);
        languageTitle.setText(R.string.game_language);
        languageTitle.setTextColor(0xff9a9aa8);
        languageTitle.setTextSize(12f);
        languageCard.addView(languageTitle);

        languageSpinner = new Spinner(this);
        ArrayAdapter<String> languageAdapter = gameLanguageAdapter();
        languageAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        languageSpinner.setAdapter(languageAdapter);
        languageSpinner.setPadding(0, 0, 0, 0);
        languageCard.addView(languageSpinner, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));

        LinearLayout.LayoutParams languageParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        languageParams.topMargin = dp(6);
        root.addView(languageCard, languageParams);

        TextView help = new TextView(this);
        help.setText(R.string.controls_help);
        help.setTextColor(0xff8f8f9c);
        help.setTextSize(12f);
        help.setPadding(dp(8), dp(10), dp(8), dp(10));
        root.addView(help);

        Button quit = new Button(this);
        quit.setText(R.string.quit);
        quit.setAllCaps(false);
        quit.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams quitParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        quitParams.topMargin = dp(4);
        root.addView(quit, quitParams);

        TextView site = new TextView(this);
        String siteLabel = getString(R.string.official_site);
        String siteText = siteLabel + "\n" + SITE_URL;
        SpannableString siteSpan = new SpannableString(siteText);
        siteSpan.setSpan(new UnderlineSpan(), siteLabel.length() + 1,
            siteText.length(), 0);
        site.setText(siteSpan);
        site.setTextColor(0xff7aa2ff);
        site.setTextSize(12f);
        site.setGravity(Gravity.CENTER);
        site.setPadding(dp(8), dp(12), dp(8), dp(20));
        site.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SITE_URL)));
            } catch (Exception ignored) {
            }
        });
        root.addView(site, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private GradientDrawable cardBackground() {
        GradientDrawable card = new GradientDrawable();
        card.setColor(0xff2a2a34);
        card.setCornerRadius(dp(8));
        card.setStroke(1, 0xff444450);
        return card;
    }

    private void refreshStatus() {
        File data = new File(dataDirectory, "th095.dat");
        File bgm = new File(dataDirectory, "thbgm.dat");
        boolean dataOk = data.isFile() && data.length() > 0;
        boolean bgmOk = bgm.isFile() && bgm.length() > 0;
        StringBuilder text = new StringBuilder();
        text.append(getString(R.string.data_directory)).append('\n')
            .append(dataDirectory.getAbsolutePath()).append("\n\n");
        text.append("th095.dat: ").append(dataOk ? formatSize(data.length()) :
            getString(R.string.missing)).append('\n');
        text.append("thbgm.dat: ").append(bgmOk ? formatSize(bgm.length()) :
            getString(R.string.missing_silent));
        text.append('\n').append(getString(R.string.status_language))
            .append(languageLabel(languageIndex()));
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
                .setTitle(R.string.data_missing_title)
                .setMessage(R.string.data_missing_message)
                .setPositiveButton(R.string.ok, null)
                .show();
            return;
        }
        try {
            extractSelectedPatch();
            applySelectedLanguage();
        } catch (IOException error) {
            new AlertDialog.Builder(this)
                .setTitle(R.string.language_switch_failed)
                .setMessage(String.valueOf(error.getMessage()))
                .setPositiveButton(R.string.ok, null)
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
        if (requestCode != REQUEST_DATA && requestCode != REQUEST_BGM &&
            requestCode != REQUEST_LANGUAGE) return;
        Uri uri = data.getData();
        String name;
        if (requestCode == REQUEST_LANGUAGE) {
            if (pendingLanguageFile == null) return;
            name = pendingLanguageFile;
        } else {
            name = requestCode == REQUEST_DATA ? "th095.dat" : "thbgm.dat";
        }
        try {
            dataDirectory.mkdirs();
            copyStream(getContentResolver().openInputStream(uri),
                new File(dataDirectory, name));
            if (requestCode == REQUEST_LANGUAGE) {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_LANGUAGE, name)
                    .apply();
                int index = 0;
                for (int i = 0; i < LANGUAGE_ARCHIVES.length; i++)
                    if (LANGUAGE_ARCHIVES[i].equals(name)) index = i;
                languageInitializing = true;
                languageSpinner.setSelection(index);
                languageInitializing = false;
                pendingLanguageFile = null;
            }
            refreshStatus();
        } catch (Exception error) {
            Log.e(TAG, "import failed", error);
            new AlertDialog.Builder(this)
                .setTitle(R.string.import_failed)
                .setMessage(String.valueOf(error.getMessage()))
                .setPositiveButton(R.string.ok, null)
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
                    String assetPath = DATA_DIR + "/" + name;
                    File destination = new File(dataDirectory, name);
                    final long expected = assetLength(assets, assetPath);
                    if (destination.isFile() && expected >= 0 &&
                        destination.length() == expected) continue;
                    if (destination.isFile() && expected < 0 &&
                        destination.length() > 0) continue;
                    copyAsset(assets, assetPath, destination, expected);
                    copied = true;
                }
            } catch (IOException error) {
                Log.e(TAG, "asset copy failed", error);
            }
            if (copied) runOnUiThread(this::refreshStatus);
        }, "th095-assets").start();
    }

    private long assetLength(AssetManager assets, String path) {
        try (AssetFileDescriptor descriptor = assets.openFd(path)) {
            return descriptor.getLength();
        } catch (IOException error) {
            return -1L;
        }
    }

    private void copyAsset(AssetManager assets, String path, File destination,
                           long expected) throws IOException {
        File parent = destination.getParentFile();
        if (parent != null) parent.mkdirs();
        File temporary = new File(parent, destination.getName() + ".part");
        try (InputStream input = assets.open(path);
             OutputStream output = new FileOutputStream(temporary)) {
            copyLoop(input, output);
        }
        if (expected >= 0 && temporary.length() != expected) {
            temporary.delete();
            throw new IOException("资源大小不匹配: " + path);
        }
        moveReplace(temporary, destination);
    }

    private void copyStream(InputStream input, File destination) throws IOException {
        if (input == null) throw new IOException("无法读取文件");
        File parent = destination.getParentFile();
        if (parent != null) parent.mkdirs();
        File temporary = new File(parent, destination.getName() + ".part");
        try {
            try (OutputStream output = new FileOutputStream(temporary)) {
                copyLoop(input, output);
            }
            moveReplace(temporary, destination);
        } finally {
            try { input.close(); } catch (IOException ignored) { }
        }
    }

    private void copyLoop(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[1 << 16];
        int count;
        while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
    }

    private void moveReplace(File source, File destination) throws IOException {
        try {
            // android.system.Os.rename is available since API 21 and maps to
            // rename(2), which atomically replaces an existing destination.
            Os.rename(source.getAbsolutePath(), destination.getAbsolutePath());
        } catch (Exception atomicFailure) {
            if (destination.exists() && !destination.delete())
                throw new IOException("无法替换 " + destination);
            if (!source.renameTo(destination))
                throw new IOException("无法重命名 " + source);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
