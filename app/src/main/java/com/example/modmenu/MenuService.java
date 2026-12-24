package com.example.modmenu;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.TypedValue;
import android.view.inputmethod.EditorInfo;
import android.widget.ScrollView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.widget.SeekBar;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.Random;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Menu melayang + penjalan gesture. */
public class MenuService extends AccessibilityService {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private Context ui;
    private SharedPreferences prefs;

    private static final int GOLD = 0xFFD4AF37;
    private static final int BLACK = 0xF50B0B0B;
    private static final int DARK = 0xFF191919;
    private static final int CREAM = 0xFFF5E6B3;

    /** Batas tombol pada gambar toolbar (pecahan dari tinggi). */
    private static final float[] ZONES = {0.193f, 0.345f, 0.498f, 0.650f, 0.803f, 1f};

    /** Satu langkah auto clicker: klik (to == null) atau geser. */
    private static final class Step {
        final View from, to;
        int value = 500, unit = 0; // jeda setelah titik ini

        Step(View from, View to) {
            this.from = from;
            this.to = to;
        }
    }

    private final List<Step> steps = new ArrayList<>();
    private ImageView icon, toolbar, clickerToggle, scriptToggle;
    private LinearLayout menu, settingsPopup, delayPopup;
    private TextView delayTitle;
    private EditText delayValue;
    private Button delayUnit;
    private Step editing;
    private int chosenUnit;
    private static final String[] UNITS =
            {"Millisecond(s)", "Second(s)", "Minute(s)"};
    private static final int[] FACTORS = {1, 1000, 60000};
    private FrameLayout scriptPopup;
    private EditText editor;
    private boolean menuOpen, clickerOn, scriptOn, running, scriptControl;
    private ImageView playButton;

    static MenuService instance;

    private JsRunner js;
    private boolean toolbarHidden, clickerRunning;
    private LinearLayout toolbarBox;
    private TextView coords;
    private View lastMarker;
    private Button menuHide, toolbarHide;

    /** Ukuran yang bisa diubah, dalam persen. */
    private static final String[] SIZE_NAMES = {"Ikon", "Menu", "Toolbar", "Penanda", "Popup"};

    private volatile int run = 0; // berubah tiap start/stop supaya callback lama diabaikan

    @Override
    protected void onServiceConnected() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ui = new ContextThemeWrapper(this, android.R.style.Theme_Material);
        prefs = getSharedPreferences("menu", MODE_PRIVATE);
        prefs.edit().putInt("clk_cycles", 0).apply(); // belum ada target saat mulai
        instance = this;
        buildSettingsPopup();
        buildDelayPopup();
        buildScriptPopup();
        buildRunPopup();
        buildMenu();
        buildToolbar();
        buildPlayButton();
        buildIcon(); // terakhir, supaya selalu di atas
        applySizes();
        refresh();
    }

    private WindowManager.LayoutParams params(int w, int h, int x, int y) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.x = x;
        lp.y = y;
        return lp;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable box(int fill, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        d.setStroke(dp(1), GOLD);
        return d;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(ui);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(box(BLACK, 14));
        card.setPadding(dp(10), dp(8), dp(10), dp(10));
        return card;
    }

    private TextView heading(String text) {
        TextView t = new TextView(ui);
        t.setText(text);
        t.setTextColor(GOLD);
        t.setTextSize(16);
        t.setTypeface(Typeface.SERIF, Typeface.BOLD);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(4), dp(8), dp(4), dp(8));
        return t;
    }

    private ImageView image(int res) {
        ImageView v = new ImageView(ui);
        v.setImageResource(res);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        return v;
    }

    private void buildIcon() {
        icon = image(R.drawable.float_icon);
        WindowManager.LayoutParams lp = params(dp(56), dp(65), dp(4), dp(40));
        icon.setTag(lp);
        draggable(icon, icon, lp);
        icon.setOnClickListener(v -> {
            if (running) {
                stop();
                return;
            }
            if (scriptControl) { // kembali ke menu script
                scriptControl = false;
                refresh();
                return;
            }
            if (clickerOn && toolbarHidden) toolbarHidden = false;
            else menuOpen = !menuOpen;
            refresh();
        });
        wm.addView(icon, lp);
    }

    /** Tombol bulat play/stop; bisa digeser. */
    private void buildPlayButton() {
        playButton = image(R.drawable.float_play);
        WindowManager.LayoutParams lp = params(dp(56), dp(56), dp(8), dp(160));
        playButton.setTag(lp);
        View.OnTouchListener drag = draggable(playButton, playButton, lp);
        playButton.setOnTouchListener(drag);
        playButton.setOnClickListener(v -> {
            if (running) stop();
            else runEditor();
        });
        playButton.setVisibility(View.GONE);
        wm.addView(playButton, lp);
    }

    private void buildMenu() {
        menu = new LinearLayout(ui);
        menu.setOrientation(LinearLayout.VERTICAL);
        WindowManager.LayoutParams lp = params(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, dp(80), dp(40));
        clickerToggle = addCard(R.drawable.card_clicker, lp, () -> {
            clickerOn = !clickerOn;
            toolbarHidden = false;
        });
        scriptToggle = addCard(R.drawable.card_script, lp, () -> scriptOn = !scriptOn);
        menuHide = hideButton(() -> menuOpen = false);
        menu.addView(menuHide);
        wm.addView(menu, lp);
    }

    /** Kartu menu. Gambar toggle ON ditumpuk di atas toggle OFF milik kartu. */
    private ImageView addCard(int res, WindowManager.LayoutParams lp, Runnable action) {
        float k = dp(220) / 768f; // ukuran asli kartu 768 x 332
        FrameLayout card = new FrameLayout(ui);
        card.addView(image(res), new FrameLayout.LayoutParams(dp(220), Math.round(332 * k)));
        ImageView on = image(R.drawable.toggle_on);
        FrameLayout.LayoutParams at =
                new FrameLayout.LayoutParams(Math.round(169 * k), Math.round(82 * k));
        at.leftMargin = Math.round(310 * k);
        at.topMargin = Math.round(173 * k);
        card.addView(on, at);
        draggable(card, menu, lp);
        card.setOnClickListener(v -> {
            action.run();
            refresh();
        });
        menu.addView(card);
        return on;
    }

    private void buildToolbar() {
        toolbar = image(R.drawable.toolbar);
        int width = dp(64);
        WindowManager.LayoutParams lp = params(WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT, dp(8), dp(90));
        float[] down = new float[4];
        boolean[] moved = new boolean[1];
        int[] zone = new int[1];
        toolbar.setOnTouchListener((v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = e.getRawX();
                    down[1] = e.getRawY();
                    down[2] = lp.x;
                    down[3] = lp.y;
                    moved[0] = false;
                    zone[0] = 0;
                    while (zone[0] < 5 && e.getY() > ZONES[zone[0]] * v.getHeight()) zone[0]++;
                    if (clickerRunning && zone[0] != 5) {
                        // berhenti saat disentuh; -1 = angkat jari tidak menekan apa pun
                        if (zone[0] == 0) stop();
                        zone[0] = -1;
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - down[0];
                    float dy = e.getRawY() - down[1];
                    if (Math.abs(dx) + Math.abs(dy) > dp(8)) moved[0] = true;
                    if (moved[0] && zone[0] == 5) { // tombol geser
                        lp.x = (int) (down[2] + dx);
                        lp.y = (int) (down[3] + dy);
                        wm.updateViewLayout(toolbarBox, lp);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0] && zone[0] >= 0) press(zone[0]);
                    return true;
                default:
                    return false;
            }
        });
        toolbarBox = new LinearLayout(ui);
        toolbarBox.setOrientation(LinearLayout.VERTICAL);

        coords = heading("X: -\nY: -");
        coords.setTextSize(12);
        coords.setBackground(box(BLACK, 8));
        toolbarBox.addView(coords, new LinearLayout.LayoutParams(dp(76),
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams image =
                new LinearLayout.LayoutParams(width, Math.round(width * 1523f / 360f));
        image.setMargins(dp(6), 0, dp(6), 0);
        toolbarBox.addView(toolbar, image);
        toolbarHide = hideButton(() -> toolbarHidden = true);
        toolbarBox.addView(toolbarHide);
        wm.addView(toolbarBox, lp);
    }

    private Button hideButton(Runnable action) {
        return button("Hide", v -> {
            action.run();
            refresh();
        });
    }

    private void press(int zone) {
        switch (zone) {
            case 0: startClicker(); break;
            case 1: changeSteps(() -> addStep(false)); break;
            case 2: changeSteps(() -> addStep(true)); break;
            case 3: changeSteps(this::removeStep); break;
            case 4:
                if (clickerRunning) return;
                clickerStop.load();
                visible(settingsPopup, settingsPopup.getVisibility() != View.VISIBLE);
                setTyping(false);
                break;
            default: // tombol geser: ketukan diabaikan
                break;
        }
    }

    /** Number of cycles ikut naik/turun saat target ditambah/dihapus. */
    private void changeSteps(Runnable action) {
        if (clickerRunning) return;
        int before = steps.size();
        action.run();
        int diff = steps.size() - before;
        if (diff == 0) return;
        int count = Math.max(clickerStop.count() + diff, 0);
        clickerStop.cycles.setText(String.valueOf(count));
        prefs.edit().putInt("clk_cycles", count).apply();
    }

    private LinearLayout runPopup, configList;
    private EditText configName, scriptConfigName;
    private LinearLayout scriptConfigList;
    private StopPanel clickerStop, scriptStop;
    private boolean antiDetect;
    private final Random random = new Random();

    /** Bagian "Stop after" + Anti-detection; dipakai auto clicker dan script. */
    private final class StopPanel {
        final String key;
        final ImageView[] radios = new ImageView[3];
        ImageView check;
        EditText time, cycles;
        int mode;
        boolean anti;

        StopPanel(LinearLayout parent, String key, boolean withCycles) {
            this.key = key;
            parent.addView(label("Stop after", 18));
            parent.addView(label("Choose a condition to stop", 13));
            option(parent, 0, "Run indefinitely", null);
            time = input("00:05:00");
            time.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
            option(parent, 1, "Amount of time:", time);
            if (withCycles) {
                cycles = input("0");
                cycles.setInputType(InputType.TYPE_CLASS_NUMBER);
                option(parent, 2, "Number of cycles:", cycles);
            }
            LinearLayout row = new LinearLayout(ui);
            row.setGravity(Gravity.CENTER_VERTICAL);
            check = image(R.drawable.check_off);
            row.addView(check, new LinearLayout.LayoutParams(dp(26), dp(26)));
            row.addView(label("Anti-detection", 14));
            row.setOnClickListener(v -> {
                anti = !anti;
                show();
            });
            add(parent, row);
            load();
        }

        private EditText input(String text) {
            EditText e = field(text, text);
            e.setBackgroundResource(R.drawable.num_box);
            e.setGravity(Gravity.CENTER);
            e.setPadding(dp(8), dp(4), dp(8), dp(4));
            return e;
        }

        private void option(LinearLayout parent, int index, String text, EditText input) {
            LinearLayout row = new LinearLayout(ui);
            row.setGravity(Gravity.CENTER_VERTICAL);
            radios[index] = image(R.drawable.radio_off);
            row.addView(radios[index], new LinearLayout.LayoutParams(dp(28), dp(28)));
            row.addView(label(text, 14));
            if (input != null) row.addView(input, new LinearLayout.LayoutParams(dp(96), dp(38)));
            row.setOnClickListener(v -> {
                mode = index;
                show();
            });
            add(parent, row);
        }

        void show() {
            for (int i = 0; i < 3; i++) {
                if (radios[i] == null) continue;
                radios[i].setImageResource(i == mode ? R.drawable.radio_on : R.drawable.radio_off);
            }
            check.setImageResource(anti ? R.drawable.check_on : R.drawable.check_off);
        }

        void load() {
            mode = prefs.getInt(key + "mode", 0);
            anti = prefs.getBoolean(key + "anti", false);
            time.setText(prefs.getString(key + "time", "00:05:00"));
            if (cycles != null) cycles.setText(String.valueOf(prefs.getInt(key + "cycles", 0)));
            else if (mode == 2) mode = 0; // pengaturan lama
            show();
        }

        long millis() {
            String[] part = time.getText().toString().trim().split(":");
            if (part.length > 3) return 0;
            long total = 0;
            for (String x : part) {
                if (!x.matches("\\d{1,4}")) return 0;
                total = total * 60 + Integer.parseInt(x);
            }
            return total * 1000;
        }

        int count() {
            if (cycles == null) return 0;
            String text = cycles.getText().toString();
            return text.matches("\\d{1,6}") ? Integer.parseInt(text) : 0;
        }

        /** false (dan tidak disimpan) kalau isian yang dipilih tidak valid. */
        boolean save() {
            if (mode == 1 && millis() == 0) {
                toast("Isi waktu dengan format jam:menit:detik");
                return false;
            }
            if (mode == 2 && count() == 0) {
                toast("Jumlah cycle minimal 1");
                return false;
            }
            prefs.edit().putInt(key + "mode", mode).putBoolean(key + "anti", anti)
                    .putString(key + "time", time.getText().toString())
                    .putInt(key + "cycles", count()).apply();
            return true;
        }
    }

    private TextView label(String text, int size) {
        TextView t = new TextView(ui);
        t.setText(text);
        t.setTextColor(CREAM);
        t.setTextSize(size);
        t.setPadding(dp(8), dp(3), dp(8), dp(3));
        return t;
    }

    private Button art(String text, int res, View.OnClickListener action) {
        Button b = button(text, action);
        b.setBackgroundResource(res);
        return b;
    }

    private void row(LinearLayout parent, View... views) {
        LinearLayout row = new LinearLayout(ui);
        for (View v : views) row.addView(v, new LinearLayout.LayoutParams(0, dp(46), 1));
        add(parent, row);
    }

    /** Window popup bergaya gelap yang isinya bisa di-scroll; header dipakai untuk menggeser. */
    private LinearLayout panel(View header, int headerHeight) {
        LinearLayout panel = card();
        panel.setPadding(dp(3), dp(3), dp(3), dp(8));
        WindowManager.LayoutParams lp = params(dp(300), dp(300), dp(70), dp(16));
        panel.setTag(lp);
        draggable(header, panel, lp);
        panel.addView(header, new LinearLayout.LayoutParams(-1, dp(headerHeight)));
        LinearLayout body = new LinearLayout(ui);
        body.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(ui);
        scroll.addView(body);
        panel.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        panel.setVisibility(View.GONE);
        wm.addView(panel, lp);
        return body;
    }

    private void sizePanel(View window) {
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) window.getTag();
        int screen = getResources().getDisplayMetrics().heightPixels;
        setWindowSize(window, lp, sized(300, "Popup"), Math.min(sized(560, "Popup"), screen - dp(48)));
    }

    private void buildSettingsPopup() {
        FrameLayout header = new FrameLayout(ui);
        header.addView(image(R.drawable.cfg_header), new FrameLayout.LayoutParams(-1, -1));
        configName = field(prefs.getString("config", "Config 0"), "Nama config");
        configName.setSingleLine(true);
        configName.setBackground(null);
        configName.setGravity(Gravity.CENTER);
        header.addView(configName, new FrameLayout.LayoutParams(dp(130), -2, Gravity.CENTER));
        View pencil = new View(ui);
        pencil.setOnClickListener(v -> {
            setTyping(true);
            configName.requestFocus();
            configName.selectAll();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(configName, 0);
        });
        header.addView(pencil, new FrameLayout.LayoutParams(dp(48), -1, Gravity.RIGHT));
        LinearLayout body = panel(header, 49);
        settingsPopup = (LinearLayout) body.getParent().getParent();

        row(body, art("", R.drawable.btn_load, v -> showConfigs()), new View(ui));
        configList = new LinearLayout(ui);
        configList.setOrientation(LinearLayout.VERTICAL);
        body.addView(configList);
        clickerStop = new StopPanel(body, "clk_", true);
        slider(body, "Target size", R.drawable.reticle, 56, 56, "Penanda");
        slider(body, "Control bar size", R.drawable.bar_preview, 200, 40, "Toolbar");
        body.addView(label("Small                      Medium                      Large", 11));
        row(body, new View(ui), art("", R.drawable.btn_cancel, v -> {
            configName.setText(prefs.getString("config", "Config 0"));
            clickerStop.load();
            closeSettings();
        }), art("", R.drawable.btn_save, v -> saveConfig()));
    }

    private void slider(LinearLayout body, String title, int res, int w, int h, String name) {
        body.addView(label(title, 14));
        LinearLayout.LayoutParams picture = new LinearLayout.LayoutParams(dp(w), dp(h));
        picture.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(image(res), picture);
        SeekBar bar = new SeekBar(ui);
        bar.setMax(100); // 50% sampai 150%
        bar.setProgress(percent(name) - 50);
        bar.setThumb(new BitmapDrawable(getResources(), Bitmap.createScaledBitmap(
                BitmapFactory.decodeResource(getResources(), R.drawable.knob),
                dp(26), dp(26), true)));
        bar.setProgressTintList(ColorStateList.valueOf(GOLD));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (!user) return;
                prefs.edit().putInt("size_" + name, value + 50).apply();
                applySizes();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        add(body, bar);
    }

    private void closeSettings() {
        setTyping(false);
        configList.removeAllViews();
        visible(settingsPopup, false);
    }

    private void saveConfig() {
        String name = configName.getText().toString().trim();
        if (name.isEmpty()) {
            toast("Isi nama config dulu");
            return;
        }
        if (!clickerStop.save()) return;
        try {
            JSONArray points = new JSONArray();
            for (Step s : steps) {
                JSONObject o = new JSONObject().put("value", s.value).put("unit", s.unit);
                put(o, "x", "y", s.from);
                if (s.to != null) put(o, "x2", "y2", s.to);
                points.put(o);
            }
            JSONObject config = new JSONObject().put("mode", clickerStop.mode)
                    .put("anti", clickerStop.anti).put("time", clickerStop.time.getText().toString())
                    .put("cycles", clickerStop.count()).put("steps", points);
            prefs.edit().putString("config", name).putString("cfg:" + name, config.toString()).apply();
            toast(name + " disimpan");
            closeSettings();
        } catch (JSONException e) {
            toast("Gagal menyimpan: " + e.getMessage());
        }
    }

    private void put(JSONObject o, String x, String y, View marker) throws JSONException {
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) marker.getTag();
        o.put(x, lp.x + lp.width / 2).put(y, lp.y + lp.height / 2);
    }

    private void showConfigs() {
        if (configList.getChildCount() > 0) {
            configList.removeAllViews();
            return;
        }
        for (String key : new TreeMap<String, Object>(prefs.getAll()).keySet()) {
            if (key.startsWith("cfg:")) {
                add(configList, button(key.substring(4), v -> loadConfig(key.substring(4))));
            }
        }
        if (configList.getChildCount() == 0) toast("Belum ada config yang disimpan");
    }

    private void loadConfig(String name) {
        try {
            JSONObject config = new JSONObject(prefs.getString("cfg:" + name, "{}"));
            JSONArray points = config.getJSONArray("steps");
            prefs.edit().putString("config", name).putInt("clk_mode", config.getInt("mode"))
                    .putBoolean("clk_anti", config.getBoolean("anti"))
                    .putString("clk_time", config.getString("time"))
                    .putInt("clk_cycles", config.getInt("cycles")).apply();
            configName.setText(name);
            clickerStop.load();
            while (!steps.isEmpty()) removeStep();
            int half = sized(44, "Penanda") / 2;
            for (int i = 0; i < points.length(); i++) {
                JSONObject o = points.getJSONObject(i);
                addStep(o.has("x2"));
                Step s = steps.get(i);
                s.value = o.getInt("value");
                s.unit = o.getInt("unit");
                move(s.from, o.getInt("x") - half, o.getInt("y") - half);
                if (s.to != null) move(s.to, o.getInt("x2") - half, o.getInt("y2") - half);
            }
            configList.removeAllViews();
        } catch (JSONException e) {
            toast("Config rusak: " + e.getMessage());
        }
    }

    private void move(View marker, int x, int y) {
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) marker.getTag();
        lp.x = x;
        lp.y = y;
        wm.updateViewLayout(marker, lp);
    }

    /** Popup yang muncul saat Play di Script ditekan. */
    private void buildRunPopup() {
        FrameLayout header = new FrameLayout(ui);
        header.addView(image(R.drawable.cfg_header), new FrameLayout.LayoutParams(-1, -1));
        scriptConfigName = field(prefs.getString("js_config", "Config 0"), "Nama config");
        scriptConfigName.setSingleLine(true);
        scriptConfigName.setBackground(null);
        scriptConfigName.setGravity(Gravity.CENTER);
        header.addView(scriptConfigName,
                new FrameLayout.LayoutParams(dp(130), -2, Gravity.CENTER));
        View pencil = new View(ui);
        pencil.setOnClickListener(v -> {
            setTyping(true);
            scriptConfigName.requestFocus();
            scriptConfigName.selectAll();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(scriptConfigName, 0);
        });
        header.addView(pencil, new FrameLayout.LayoutParams(dp(48), -1, Gravity.RIGHT));
        LinearLayout body = panel(header, 49);
        runPopup = (LinearLayout) body.getParent().getParent();

        row(body, art("", R.drawable.btn_reset, v -> resetScriptStop()),
                art("", R.drawable.btn_load, v -> showScriptConfigs()));
        scriptConfigList = new LinearLayout(ui);
        scriptConfigList.setOrientation(LinearLayout.VERTICAL);
        body.addView(scriptConfigList);
        scriptStop = new StopPanel(body, "js_run_", false);
        row(body, new View(ui), art("", R.drawable.btn_cancel, v -> {
            scriptConfigName.setText(prefs.getString("js_config", "Config 0"));
            scriptStop.load();
            closeRunPopup();
        }), art("", R.drawable.btn_save, v -> saveScriptConfig()));
        row(body, art("PLAY", R.drawable.btn_gold, v -> {
            if (!scriptStop.save()) return;
            closeRunPopup();
            if (editor.getText().toString().trim().isEmpty()) {
                toast("Script masih kosong");
                return;
            }
            saveEditor();
            scriptControl = true;
            menuOpen = false;
            refresh();
        }));
    }

    private void closeRunPopup() {
        setTyping(false);
        scriptConfigList.removeAllViews();
        visible(runPopup, false);
    }

    private void resetScriptStop() {
        setTyping(false);
        scriptStop.mode = 0;
        scriptStop.anti = false;
        scriptStop.time.setText("00:05:00");
        scriptStop.show();
    }

    private void saveScriptConfig() {
        String name = scriptConfigName.getText().toString().trim();
        if (name.isEmpty()) {
            toast("Isi nama config dulu");
            return;
        }
        if (!scriptStop.save()) return;
        try {
            JSONObject config = new JSONObject().put("mode", scriptStop.mode)
                    .put("anti", scriptStop.anti).put("time", scriptStop.time.getText().toString());
            prefs.edit().putString("js_config", name)
                    .putString("jscfg:" + name, config.toString()).apply();
            toast(name + " disimpan");
            closeRunPopup();
        } catch (JSONException e) {
            toast("Gagal menyimpan: " + e.getMessage());
        }
    }

    private void showScriptConfigs() {
        if (scriptConfigList.getChildCount() > 0) {
            scriptConfigList.removeAllViews();
            return;
        }
        for (String key : new TreeMap<String, Object>(prefs.getAll()).keySet()) {
            if (!key.startsWith("jscfg:")) continue;
            String name = key.substring(6);
            add(scriptConfigList, button(name, v -> loadScriptConfig(name)));
        }
        if (scriptConfigList.getChildCount() == 0) toast("Belum ada config yang disimpan");
    }

    private void loadScriptConfig(String name) {
        try {
            JSONObject config = new JSONObject(prefs.getString("jscfg:" + name, "{}"));
            prefs.edit().putString("js_config", name)
                    .putInt("js_run_mode", config.getInt("mode"))
                    .putBoolean("js_run_anti", config.getBoolean("anti"))
                    .putString("js_run_time", config.getString("time")).apply();
            scriptConfigName.setText(name);
            scriptStop.load();
            scriptConfigList.removeAllViews();
        } catch (JSONException e) {
            toast("Config rusak: " + e.getMessage());
        }
    }

    /** Layar penuh tembus pandang: titik yang diketuk ditulis ke script sebagai tap(x, y). */
    private void chooseCoordinate() {
        setTyping(false);
        visible(runPopup, false);
        visible(scriptPopup, false);
        TextView picker = heading("Ketuk titik yang diinginkan");
        picker.setBackgroundColor(0x44000000);
        picker.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                String line = "tap (" + (int) e.getRawX() + ", " + (int) e.getRawY()
                        + ");\nsleep (500);\n";
                int at = Math.max(editor.getSelectionStart(), 0);
                at = editor.getText().toString().lastIndexOf('\n', at - 1) + 1;
                editor.getText().insert(at, line);
                saveEditor();
                wm.removeView(v);
                visible(scriptPopup, true);
                toast("Ditambahkan: " + line.trim());
            }
            return true;
        });
        wm.addView(picker, params(-1, -1, 0, 0));
    }

    private int jitter(int v) {
        return antiDetect ? Math.max(v + random.nextInt(2 * dp(4) + 1) - dp(4), 0) : v;
    }

    private int vary(int ms) {
        return antiDetect ? ms + random.nextInt(ms / 7 + 1) : ms;
    }

    private int percent(String name) {
        return prefs.getInt("size_" + name, 100);
    }

    /** Ukuran dasar (dp) dikali persentase pilihan pengguna. */
    private int sized(int base, String name) {
        return dp(base) * percent(name) / 100;
    }

    private void setSize(View v, int width, int height) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        lp.width = width;
        lp.height = height;
        v.setLayoutParams(lp);
    }

    private void setWindowSize(View window, WindowManager.LayoutParams lp, int w, int h) {
        lp.width = w;
        lp.height = h;
        wm.updateViewLayout(window, lp);
    }

    private void applySizes() {
        setWindowSize(icon, (WindowManager.LayoutParams) icon.getTag(),
                sized(56, "Ikon"), sized(65, "Ikon"));

        int card = sized(170, "Menu");
        float k = card / 768f; // ukuran asli kartu 768 x 332
        for (int i = 0; i < menu.getChildCount(); i++) {
            View child = menu.getChildAt(i);
            if (child == menuHide) continue;
            FrameLayout frame = (FrameLayout) child;
            setSize(frame.getChildAt(0), card, Math.round(332 * k));
            FrameLayout.LayoutParams at =
                    (FrameLayout.LayoutParams) frame.getChildAt(1).getLayoutParams();
            at.leftMargin = Math.round(310 * k);
            at.topMargin = Math.round(173 * k);
            setSize(frame.getChildAt(1), Math.round(169 * k), Math.round(82 * k));
        }
        setSize(menuHide, card, Math.max(sized(36, "Menu"), dp(30)));

        int width = sized(48, "Toolbar");
        int side = Math.max(width + dp(12), dp(64));
        setSize(toolbar, width, Math.round(width * 1523f / 360f));
        setSize(coords, side, ViewGroup.LayoutParams.WRAP_CONTENT);
        setSize(toolbarHide, side, Math.max(sized(36, "Toolbar"), dp(30)));

        int marker = sized(44, "Penanda");
        for (Step step : steps) {
            for (View v : new View[]{step.from, step.to}) {
                if (v == null) continue;
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) v.getTag();
                // titik tengah dipertahankan supaya posisi klik tidak berubah
                lp.x += (lp.width - marker) / 2;
                lp.y += (lp.height - marker) / 2;
                setWindowSize(v, lp, marker, marker);
                sizeLabel((FrameLayout) v);
            }
        }

        sizePanel(settingsPopup);
        sizePanel(runPopup);
        WindowManager.LayoutParams delay = (WindowManager.LayoutParams) delayPopup.getTag();
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        setWindowSize(delayPopup, delay, Math.min(sized(320, "Popup"), screenWidth - dp(24)),
                sized(220, "Popup"));
        sizeScriptPopup();
    }

    private void sizeLabel(FrameLayout marker) {
        if (marker.getChildCount() < 2) return;
        TextView label = (TextView) marker.getChildAt(1);
        label.setPadding(0, 0, 0, 0);
        label.setTextSize(15 * percent("Penanda") / 100f);
    }

    // Koordinat mengikuti gambar desain (1897 x 1960)
    private static final String[] SLOTS =
            {"fishing", "crafting", "mining", "fletching", "woodcutting", "alchemy"};
    private final View[] slotButtons = new View[SLOTS.length];
    private String lastSlotTap;
    private long lastSlotTapTime;
    private LinearLayout fileList;
    private ScrollView fileScroll;
    private String slot = "script_js";

    private void buildScriptPopup() {
        scriptPopup = new FrameLayout(ui);
        scriptPopup.addView(image(R.drawable.script_menu),
                new FrameLayout.LayoutParams(-1, -1));
        WindowManager.LayoutParams lp = params(dp(340), dp(351), dp(60), dp(8));
        scriptPopup.setTag(lp);
        draggable(scriptPopup, scriptPopup, lp);

        View header = new View(ui);
        draggable(header, scriptPopup, lp);
        place(header, 165, 460, 1570, 140);

        editor = field(prefs.getString("script_js", ""), "Pilih skill di bawah atau Add Folder");
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setTypeface(Typeface.MONOSPACE);
        editor.setGravity(Gravity.TOP);
        editor.setBackground(null);
        editor.setPadding(0, 0, 0, 0);
        place(editor, 240, 620, 1120, 310);

        fileList = new LinearLayout(ui);
        fileList.setOrientation(LinearLayout.VERTICAL);
        fileScroll = new ScrollView(ui);
        fileScroll.setBackgroundColor(0xFF15191C);
        fileScroll.addView(fileList);
        fileScroll.setVisibility(View.GONE);
        place(fileScroll, 240, 620, 1120, 310);

        hotspot(172, 196, 320, 124, v -> resetScript());
        hotspot(545, 145, 808, 225, v -> pickFolder());
        hotspot(1430, 625, 170, 160, v -> chooseCoordinate());
        hotspot(1377, 804, 274, 112, v -> startScriptFromHotkey());
        for (int i = 0; i < SLOTS.length; i++) {
            String name = SLOTS[i];
            slotButtons[i] = hotspot(i % 2 == 0 ? 170 : 978, 1046 + (i / 2) * 266, 750, 225,
                    v -> selectSlot(name));
        }

        View close = hotspot(1668, 105, 127, 125, null);
        close.setOnClickListener(v -> {
            saveEditor();
            scriptOn = false;
            refresh();
        });

        slot = prefs.getString("js_slot", "script_js");
        for (int i = 0; i < SLOTS.length; i++) slotButtons[i].setSelected(SLOTS[i].equals(slot));

        scriptPopup.setVisibility(View.GONE);
        wm.addView(scriptPopup, lp);
    }

    private void place(View v, int x, int y, int w, int h) {
        v.setTag(new int[]{x, y, w, h});
        scriptPopup.addView(v, new FrameLayout.LayoutParams(0, 0));
    }

    private View hotspot(int x, int y, int w, int h, View.OnClickListener action) {
        View v = new View(ui);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(0x55FFD66B));
        states.addState(new int[]{android.R.attr.state_selected}, new ColorDrawable(0x33FFD66B));
        v.setBackground(states);
        v.setOnClickListener(action);
        place(v, x, y, w, h);
        return v;
    }

    private void sizeScriptPopup() {
        int screen = Math.min(getResources().getDisplayMetrics().widthPixels,
                getResources().getDisplayMetrics().heightPixels);
        int width = Math.min(sized(340, "Popup"), screen - dp(24));
        float k = width / 1897f;
        for (int i = 0; i < scriptPopup.getChildCount(); i++) {
            View child = scriptPopup.getChildAt(i);
            int[] r = (int[]) child.getTag();
            if (r == null) continue;
            FrameLayout.LayoutParams at = new FrameLayout.LayoutParams(
                    Math.round(r[2] * k), Math.round(r[3] * k));
            at.leftMargin = Math.round(r[0] * k);
            at.topMargin = Math.round(r[1] * k);
            child.setLayoutParams(at);
        }
        editor.setTextSize(TypedValue.COMPLEX_UNIT_PX, 34 * k);
        setWindowSize(scriptPopup, (WindowManager.LayoutParams) scriptPopup.getTag(),
                width, Math.round(1960 * k));
    }

    private void saveEditor() {
        String text = editor.getText().toString();
        prefs.edit().putString("script_js", text).putString("js_" + slot, text)
                .putString("js_slot", slot).apply();
    }

    private void showScript(String name, String text) {
        slot = name;
        editor.setText(text);
        fileScroll.setVisibility(View.GONE);
        for (int i = 0; i < SLOTS.length; i++) slotButtons[i].setSelected(SLOTS[i].equals(name));
        saveEditor();
    }

    /** Mengosongkan script yang sedang dibuka tanpa mengubah script skill lainnya. */
    private void resetScript() {
        setTyping(false);
        lastSlotTap = null;
        lastSlotTapTime = 0;
        editor.setText("");
        fileScroll.setVisibility(View.GONE);
        saveEditor();
        toast("Script yang sedang dibuka dikosongkan");
    }

    /** Urutan: script yang sengaja dikosongkan, file di folder, suntingan, lalu contoh bawaan. */
    private void openSlot(String name) {
        saveEditor();
        setTyping(false);
        try {
            String saved = prefs.getString("js_" + name, null);
            if (saved != null && saved.isEmpty()) {
                showScript(name, "");
                return;
            }
            for (Map.Entry<String, Uri> file : folderFiles().entrySet()) {
                if (file.getKey().toLowerCase(Locale.ROOT).startsWith(name)) {
                    showScript(name, read(file.getValue()));
                    return;
                }
            }
            if (saved != null) {
                showScript(name, saved);
                return;
            }
            try (InputStream in = getAssets().open(name + ".js")) {
                showScript(name, text(in));
            }
        } catch (IOException | RuntimeException e) {
            toast("Gagal membuka script: " + e.getMessage());
        }
    }

    private void selectSlot(String name) {
        long now = android.os.SystemClock.uptimeMillis();
        if (name.equals(lastSlotTap)
                && now - lastSlotTapTime <= ViewConfiguration.getDoubleTapTimeout()) {
            lastSlotTap = null;
            lastSlotTapTime = 0;
            showScript(name, "");
            toast(name + " dikosongkan");
            return;
        }
        lastSlotTap = name;
        lastSlotTapTime = now;
        openSlot(name);
    }

    private Map<String, Uri> folderFiles() {
        Map<String, Uri> files = new TreeMap<>();
        String saved = prefs.getString("folder", null);
        if (saved == null) return files;
        Uri tree = Uri.parse(saved);
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(
                tree, DocumentsContract.getTreeDocumentId(tree));
        try (Cursor c = getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            while (c != null && c.moveToNext()) {
                String name = c.getString(1);
                if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".js")) {
                    files.put(name, DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)));
                }
            }
        }
        return files;
    }

    private String read(Uri uri) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("file kosong");
            return text(in);
        }
    }

    private static String text(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            if (out.size() > 100_000) throw new IOException("file lebih dari 100 KB");
        }
        return out.toString("UTF-8").replace("\uFEFF", "");
    }

    private void pickFolder() {
        saveEditor();
        setTyping(false);
        menuOpen = false;
        scriptOn = false;
        refresh(); // supaya popup tidak menutupi pemilih folder
        startActivity(new Intent(this, PickActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Dipanggil PickActivity. folder == null berarti batal. */
    void picked(Uri folder) {
        menuOpen = false;
        scriptOn = true;
        refresh();
        if (folder == null) return;
        SharedPreferences.Editor edit = prefs.edit().putString("folder", folder.toString());
        for (String name : SLOTS) edit.remove("js_" + name);
        edit.remove("js_slot");
        edit.apply();
        for (View v : slotButtons) v.setSelected(false);
        slot = "script_js";
        showFiles();
    }

    private void showFiles() {
        try {
            Map<String, Uri> files = folderFiles();
            if (files.isEmpty()) {
                toast("Tidak ada file .js di folder itu");
                return;
            }
            fileList.removeAllViews();
            for (Map.Entry<String, Uri> file : files.entrySet()) {
                add(fileList, button(file.getKey(), v -> {
                    try {
                        showScript("script_js", read(file.getValue()));
                    } catch (IOException | RuntimeException e) {
                        toast("Gagal membaca: " + e.getMessage());
                    }
                }));
            }
            fileScroll.setVisibility(View.VISIBLE);
        } catch (RuntimeException e) {
            toast("Folder tidak bisa dibuka: " + e.getMessage());
        }
    }

    private void runEditor() {
        String source = editor.getText().toString();
        if (source.trim().isEmpty()) {
            toast("Script masih kosong");
            return;
        }
        saveEditor();
        antiDetect = scriptStop.anti;
        int id = begin();
        stopLater(scriptStop, id);
        launch(source, id, 500);
    }

    private void startScriptFromHotkey() {
        setTyping(false);
        if (editor.getText().toString().trim().isEmpty()) {
            toast("Script masih kosong");
            return;
        }
        scriptStop.load();
        scriptControl = true;
        menuOpen = false;
        refresh();
        runEditor();
    }

    private void stopLater(StopPanel panel, int id) {
        if (panel.mode != 1) return;
        handler.postDelayed(() -> {
            if (id != run) return;
            stop();
            toast("Waktu habis");
        }, panel.millis());
    }

    private void launch(String source, int id, int delay) {
        handler.postDelayed(() -> {
            if (id != run) return;
            try {
                if (js != null) js.destroy();
                js = new JsRunner(this, source, host(id, source));
            } catch (RuntimeException e) {
                stop();
                toast("WebView tidak tersedia: " + e.getMessage());
            }
        }, delay);
    }

    /** Fungsi host dipanggil dari thread milik WebView, bukan thread utama. */
    private JsRunner.Host host(int id, String source) {
        return new JsRunner.Host() {
            @Override
            public boolean gesture(int x1, int y1, int x2, int y2, int ms) {
                if (id != run) return false;
                CountDownLatch done = new CountDownLatch(1);
                boolean[] ok = new boolean[1];
                int duration = Math.min(Math.max(ms, 1), 60000);
                handler.post(() -> {
                    if (id != run) {
                        done.countDown();
                        return;
                    }
                    Path path = new Path();
                    path.moveTo(jitter(Math.max(x1, 0)), jitter(Math.max(y1, 0)));
                    if (x1 != x2 || y1 != y2) path.lineTo(jitter(Math.max(x2, 0)), jitter(Math.max(y2, 0)));
                    GestureDescription g = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                            .build();
                    boolean sent = dispatchGesture(g, new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription d) {
                            ok[0] = true;
                            done.countDown();
                        }

                        @Override
                        public void onCancelled(GestureDescription d) {
                            done.countDown();
                        }
                    }, null);
                    if (!sent) done.countDown();
                });
                try {
                    if (!done.await(duration + 2000L, TimeUnit.MILLISECONDS)) return false;
                } catch (InterruptedException e) {
                    return false;
                }
                return ok[0] && pause(20);
            }

            @Override
            public boolean pause(int ms) {
                long left = vary(Math.max(ms, 0));
                try {
                    while (left > 0 && id == run) {
                        long slice = Math.min(left, 50);
                        Thread.sleep(slice);
                        left -= slice;
                    }
                } catch (InterruptedException e) {
                    return false;
                }
                return id == run;
            }

            @Override
            public void log(String message) {
                handler.post(() -> {
                    if (id == run) toast(message);
                });
            }

            @Override
            public void finished(String error) {
                handler.post(() -> {
                    if (id != run) return;
                    if (error.isEmpty()) { // ulangi sampai Stop atau waktu habis
                        launch(source, id, 200);
                        return;
                    }
                    stop();
                    if (error.contains("STOP")) toast("Dihentikan: gesture gagal");
                    else toast(error);
                });
            }
        };
    }

    /** Masuk ke keadaan berjalan dan mengembalikan nomor run yang baru. */
    private int begin() {
        running = true;
        refresh();
        setMarkersTouchable(false);
        toast("Tekan Stop untuk berhenti");
        return ++run;
    }

    private EditText field(String text, String hint) {
        EditText field = new EditText(ui);
        field.setText(text);
        field.setHint(hint);
        field.setTextSize(14);
        field.setTextColor(CREAM);
        field.setHintTextColor(0x88D4AF37);
        field.setBackground(box(DARK, 8));
        field.setPadding(dp(10), dp(8), dp(10), dp(8));
        typable(field);
        return field;
    }

    private void add(LinearLayout parent, View child) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), dp(3), dp(3), dp(3));
        parent.addView(child, lp);
    }

    private static void visible(View v, boolean show) {
        v.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** Menyamakan semua window dengan keadaan menu. */
    private void refresh() {
        visible(menu, menuOpen && !running);
        visible(clickerToggle, clickerOn);
        visible(scriptToggle, scriptOn);
        visible(toolbarBox, clickerOn && (!running || clickerRunning) && !toolbarHidden);
        toolbar.setImageResource(clickerRunning ? R.drawable.toolbar_stop : R.drawable.toolbar);
        if (running) visible(delayPopup, false);
        if (!scriptOn || running) visible(runPopup, false);
        if (!scriptOn) scriptControl = false;
        visible(scriptPopup, scriptOn && !running && !scriptControl);
        visible(playButton, scriptControl && !clickerRunning);
        playButton.setImageResource(running ? R.drawable.float_stop : R.drawable.float_play);
        if (!clickerOn || running || toolbarHidden) visible(settingsPopup, false);
        if (!clickerOn) visible(delayPopup, false);
        for (Step s : steps) {
            visible(s.from, clickerOn);
            if (s.to != null) visible(s.to, clickerOn);
        }
        setTyping(false);
    }

    private boolean isMarker(View v) {
        for (Step s : steps) {
            if (s.from == v || s.to == v) return true;
        }
        return false;
    }

    private void addStep(boolean swipe) {
        int n = steps.size() + 1;
        int x = dp(90 + ((n - 1) % 4) * 60);
        int y = dp(200 + ((n - 1) / 4 % 5) * 70); // ulang dari atas agar tetap di layar
        if (swipe) {
            steps.add(new Step(marker(n + "", false, x, y),
                    marker(n + "\u203A", false, x, y + dp(110))));
        } else {
            steps.add(new Step(marker(n + "", true, x, y), null));
        }
    }

    private View marker(String label, boolean click, int x, int y) {
        int[] numbered = {R.drawable.marker_1, R.drawable.marker_2, R.drawable.marker_3};
        int n = steps.size();
        boolean hasImage = click && n < numbered.length;
        FrameLayout marker = new FrameLayout(ui);
        marker.addView(image(hasImage ? numbered[n] : R.drawable.marker_ring));
        if (!hasImage) marker.addView(heading(label), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        WindowManager.LayoutParams lp = params(sized(44, "Penanda"), sized(44, "Penanda"), x, y);
        marker.setTag(lp);
        sizeLabel(marker);
        draggable(marker, marker, lp);
        marker.setOnClickListener(v -> openDelay(v));
        wm.addView(marker, lp);
        return marker;
    }

    private void removeStep() {
        if (steps.isEmpty()) return;
        Step s = steps.remove(steps.size() - 1);
        if (lastMarker != null && (lastMarker == s.from || lastMarker == s.to)) {
            lastMarker = null;
            coords.setText("X: -\nY: -");
        }
        if (s == editing) visible(delayPopup, false);
        wm.removeView(s.from);
        if (s.to != null) wm.removeView(s.to);
    }

    private void setMarkersTouchable(boolean touchable) {
        for (Step s : steps) {
            for (View v : new View[]{s.from, s.to}) {
                if (v == null) continue;
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) v.getTag();
                if (touchable) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                wm.updateViewLayout(v, lp);
            }
        }
    }

    private Button button(String text, View.OnClickListener action) {
        Button b = new Button(ui);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(GOLD);
        b.setTypeface(Typeface.SERIF, Typeface.BOLD);
        b.setBackground(box(DARK, 10));
        b.setOnClickListener(action);
        return b;
    }

    /** Window hanya menerima fokus saat mengetik, supaya aplikasi di belakang tetap normal. */
    private void typable(EditText field) {
        field.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) setTyping(true);
            return false;
        });
    }

    private void setTyping(boolean typing) {
        for (View popup : new View[]{settingsPopup, delayPopup, runPopup, scriptPopup}) {
            WindowManager.LayoutParams lp = (WindowManager.LayoutParams) popup.getTag();
            if (typing && popup.getVisibility() == View.VISIBLE) {
                lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            } else {
                InputMethodManager imm =
                        (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                imm.hideSoftInputFromWindow(popup.getWindowToken(), 0);
                lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            }
            wm.updateViewLayout(popup, lp);
        }
    }

    private View.OnTouchListener draggable(View handle, View window, WindowManager.LayoutParams lp) {
        float[] down = new float[4];
        boolean[] moved = new boolean[1];
        View.OnTouchListener listener = (v, e) -> {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = e.getRawX();
                    down[1] = e.getRawY();
                    down[2] = lp.x;
                    down[3] = lp.y;
                    moved[0] = false;
                    if (isMarker(window)) showPosition(window);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - down[0];
                    float dy = e.getRawY() - down[1];
                    if (Math.abs(dx) + Math.abs(dy) > dp(8)) moved[0] = true;
                    if (moved[0]) {
                        lp.x = (int) (down[2] + dx);
                        lp.y = (int) (down[3] + dy);
                        wm.updateViewLayout(window, lp);
                        if (isMarker(window)) window.post(() -> showPosition(window));
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moved[0]) v.performClick();
                    return true;
                default:
                    return false;
            }
        };
        handle.setOnTouchListener(listener);
        return listener;
    }

    private String center(View v) {
        int[] xy = new int[2];
        v.getLocationOnScreen(xy);
        return Math.max(xy[0] + v.getWidth() / 2, 0) + ", "
                + Math.max(xy[1] + v.getHeight() / 2, 0);
    }

    /** Menampilkan posisi penanda yang terakhir disentuh di atas toolbar. */
    private void showPosition(View marker) {
        lastMarker = marker;
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (step.from != marker && step.to != marker) continue;
            String name = "Titik " + (i + 1);
            if (step.to != null) name += step.from == marker ? " awal" : " akhir";
            int[] xy = new int[2];
            marker.getLocationOnScreen(xy);
            coords.setText(name + "\nX: " + (xy[0] + marker.getWidth() / 2)
                    + "\nY: " + (xy[1] + marker.getHeight() / 2));
        }
    }

    private void buildDelayPopup() {
        delayPopup = new LinearLayout(ui);
        delayPopup.setOrientation(LinearLayout.VERTICAL);
        delayPopup.setGravity(Gravity.CENTER);
        delayPopup.setPadding(dp(14), dp(10), dp(14), dp(12));
        delayPopup.setBackground(box(0xFF171819, 14));
        delayPopup.setVisibility(View.GONE);

        delayTitle = new TextView(ui);
        delayTitle.setText("The delay time before performing the next action");
        delayTitle.setTextColor(GOLD);
        delayTitle.setTextSize(17);
        delayTitle.setTypeface(Typeface.SERIF, Typeface.BOLD);
        delayTitle.setGravity(Gravity.CENTER);
        delayTitle.setPadding(dp(8), dp(4), dp(8), dp(8));
        delayPopup.addView(delayTitle, new LinearLayout.LayoutParams(-1, 0, 1));

        delayValue = field("500", "Angka");
        delayValue.setInputType(InputType.TYPE_CLASS_NUMBER);
        delayValue.setTextSize(24);
        delayValue.setGravity(Gravity.CENTER);
        delayValue.setBackground(box(0xFF111213, 8));

        LinearLayout fields = new LinearLayout(ui);
        fields.setGravity(Gravity.CENTER);
        fields.addView(delayValue, new LinearLayout.LayoutParams(0, dp(54), 1));
        delayUnit = button("", v -> showDelayUnits());
        fields.addView(delayUnit, new LinearLayout.LayoutParams(0, dp(54), 1));
        LinearLayout.LayoutParams fieldsLp = new LinearLayout.LayoutParams(-1, dp(58));
        fieldsLp.setMargins(0, dp(6), 0, dp(10));
        delayPopup.addView(fields, fieldsLp);

        LinearLayout actions = new LinearLayout(ui);
        actions.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        Button cancel = button("CANCEL", v -> {
            setTyping(false);
            visible(delayPopup, false);
        });
        Button ok = button("OK", v -> saveDelay());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, dp(44), 1);
        cancelLp.setMargins(dp(6), 0, dp(6), 0);
        actions.addView(cancel, cancelLp);
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(44), 1);
        okLp.setMargins(dp(6), 0, dp(6), 0);
        actions.addView(ok, okLp);
        delayPopup.addView(actions);

        WindowManager.LayoutParams lp =
                params(dp(320), dp(220), dp(20), dp(140));
        delayPopup.setTag(lp);
        draggable(delayTitle, delayPopup, lp);
        wm.addView(delayPopup, lp);
        chooseUnit(0);
    }

    private void openDelay(View marker) {
        if (running) return;
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (step.from != marker && step.to != marker) continue;
            editing = step;
            delayTitle.setContentDescription("Jeda titik " + (i + 1));
            delayValue.setText(String.valueOf(step.value));
            chooseUnit(step.unit);
            visible(delayPopup, true);
        }
    }

    private void chooseUnit(int unit) {
        chosenUnit = unit;
        if (delayUnit != null) {
            delayUnit.setText(UNITS[unit] + "  \u25BE");
        }
    }

    private void showDelayUnits() {
        PopupMenu menu = new PopupMenu(ui, delayUnit);
        for (int i = 0; i < UNITS.length; i++) menu.getMenu().add(0, i, i, UNITS[i]);
        menu.setOnMenuItemClickListener(item -> {
            chooseUnit(item.getItemId());
            return true;
        });
        menu.show();
    }

    private void saveDelay() {
        long value;
        try {
            value = Long.parseLong(delayValue.getText().toString());
        } catch (NumberFormatException e) {
            toast("Isi angkanya dulu");
            return;
        }
        long ms = value * FACTORS[chosenUnit];
        if (value < 1 || ms < 20 || ms > 86_400_000L) {
            toast("Jeda harus antara 20 ms dan 24 jam");
            return;
        }
        editing.value = (int) value;
        editing.unit = chosenUnit;
        setTyping(false);
        visible(delayPopup, false);
    }

    private void startClicker() {
        if (!clickerStop.save()) return;
        if (steps.isEmpty()) {
            toast("Tambah penanda dulu dengan tombol + atau geser");
            return;
        }
        StringBuilder source = new StringBuilder(clickerStop.mode == 2
                ? "Loop " + clickerStop.count() + " {\n" : "Loop {\n");
        for (Step s : steps) {
            if (s.to == null) source.append("Click ").append(center(s.from));
            else source.append("MouseClickDrag, left, ").append(center(s.from))
                    .append(", ").append(center(s.to));
            source.append("\nSleep ").append(s.value * FACTORS[s.unit]).append('\n');
        }
        start(source.append('}').toString());
    }

    private void start(String source) {
        Script script;
        try {
            script = Script.parse(source);
        } catch (IllegalArgumentException e) {
            toast(e.getMessage());
            return;
        }
        antiDetect = clickerStop.anti;
        clickerRunning = true;
        int id = begin();
        stopLater(clickerStop, id);
        handler.postDelayed(() -> step(script, id), 500);
    }

    private void stop() {
        if (!running) return;
        running = false;
        clickerRunning = false;
        run++;
        handler.removeCallbacksAndMessages(null);
        if (js != null) {
            js.destroy();
            js = null;
        }
        setMarkersTouchable(true);
        refresh();
    }

    private void step(Script script, int id) {
        if (id != run) return;
        Script.Cmd c = script.next();
        if (c == null) {
            stop();
            toast("Script selesai");
            return;
        }
        if (c.op.equals("wait")) {
            handler.postDelayed(() -> step(script, id), vary(Math.max(c.a[0], 1)));
            return;
        }

        Path path = new Path();
        path.moveTo(jitter(c.a[0]), jitter(c.a[1]));
        int duration = 30;
        if (c.op.equals("hold")) {
            duration = c.a[2];
        } else if (c.op.equals("swipe")) {
            path.lineTo(jitter(c.a[2]), jitter(c.a[3]));
            duration = c.a[4];
        }

        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, duration))
                .build();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription g) {
                handler.postDelayed(() -> step(script, id), 20);
            }

            @Override
            public void onCancelled(GestureDescription g) {
                if (id != run) return;
                stop();
                toast("Dihentikan: gesture dibatalkan");
            }
        }, null);
        if (!sent) {
            stop();
            toast("Gesture gagal dikirim");
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // tidak membaca isi layar
    }

    @Override
    public void onInterrupt() {
        if (icon != null) stop();
    }

    @Override
    public void onDestroy() {
        instance = null;
        if (js != null) js.destroy();
        js = null;
        run++;
        handler.removeCallbacksAndMessages(null);
        for (View v : new View[]{icon, playButton, menu, toolbarBox, settingsPopup, delayPopup, runPopup, scriptPopup}) {
            if (v != null) wm.removeView(v);
        }
        while (!steps.isEmpty()) removeStep();
        super.onDestroy();
    }
}
