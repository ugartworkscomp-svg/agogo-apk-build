package com.ugartworks.agogotts.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {
    private FrameLayout screenContainer;
    private TextView navStudio, navLibrary, navSettings;
    private final SharedPreferences prefs() {
        return getSharedPreferences("agogo_settings", MODE_PRIVATE);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(getColor(R.color.canvas));
        getWindow().setNavigationBarColor(getColor(R.color.canvas));
        setContentView(R.layout.activity_main);
        screenContainer = findViewById(R.id.screen_container);
        navStudio = findViewById(R.id.nav_studio);
        navLibrary = findViewById(R.id.nav_library);
        navSettings = findViewById(R.id.nav_settings);
        navStudio.setOnClickListener(v -> showScreen("studio"));
        navLibrary.setOnClickListener(v -> showScreen("library"));
        navSettings.setOnClickListener(v -> showScreen("settings"));
        findViewById(R.id.header_action).setOnClickListener(v -> showScreen("settings"));
        showScreen("studio");
        showSplash();
    }

    private void showSplash() {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(getColor(R.color.canvas));
        LinearLayout top = new LinearLayout(this);
        top.setPadding(dp(24), dp(38), dp(24), 0);
        TextView studio = brandText("UG ARTWORKS", 10, R.color.text_secondary, true);
        studio.setLetterSpacing(0.16f);
        top.addView(studio);
        overlay.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        ImageView bee = new ImageView(this);
        bee.setImageResource(R.drawable.ic_launcher_bee);
        bee.setScaleType(ImageView.ScaleType.FIT_CENTER);
        center.addView(bee, new LinearLayout.LayoutParams(dp(104), dp(104)));
        TextView name = brandText("agogoTTS", 32, R.color.text_primary, true);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(-2, -2);
        nameParams.topMargin = dp(14);
        center.addView(name, nameParams);
        TextView subtitle = brandText("Mawu a Chichewa", 14, R.color.text_secondary, false);
        subtitle.setGravity(Gravity.CENTER);
        center.addView(subtitle);
        overlay.addView(center, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));

        TextView credit = brandText("Designed & built by James Mlelemba", 11, R.color.text_secondary, false);
        credit.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams creditParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        creditParams.setMargins(dp(20), 0, dp(20), dp(38));
        overlay.addView(credit, creditParams);

        addContentView(overlay, new ViewGroup.LayoutParams(-1, -1));
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            ViewGroup parent = (ViewGroup) overlay.getParent();
            if (parent != null) parent.removeView(overlay);
        }, 1800);
    }

    private TextView brandText(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        t.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        return t;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showScreen(String screen) {
        screenContainer.removeAllViews();
        int layout = screen.equals("library") ? R.layout.library_screen :
                screen.equals("settings") ? R.layout.settings_screen : R.layout.studio_screen;
        View content = getLayoutInflater().inflate(layout, screenContainer, false);
        screenContainer.addView(content);
        navStudio.setTextColor(getColor(screen.equals("studio") ? R.color.accent : R.color.text_secondary));
        navLibrary.setTextColor(getColor(screen.equals("library") ? R.color.accent : R.color.text_secondary));
        navSettings.setTextColor(getColor(screen.equals("settings") ? R.color.accent : R.color.text_secondary));
        if (screen.equals("studio")) bindStudio(content);
        if (screen.equals("settings")) bindSettings(content);
    }

    private void bindSettings(View root) {
        TextView mode = root.findViewById(R.id.settings_mode);
        boolean online = prefs().getBoolean("online_mode", false);
        String model = prefs().getString("online_model", "FP32");
        mode.setText(online ? "Online · Render server · " + model : "Offline · INT8 model on this device");
        Switch streaming = root.findViewById(R.id.streaming_switch);
        streaming.setChecked(prefs().getBoolean("streaming_enabled", false));
        streaming.setOnCheckedChangeListener((button, checked) ->
                prefs().edit().putBoolean("streaming_enabled", checked).apply());
    }

    private void bindStudio(View root) {
        LinearLayout modelRow = root.findViewById(R.id.online_model_row);
        TextView offline = root.findViewById(R.id.mode_offline);
        TextView online = root.findViewById(R.id.mode_online);
        TextView fp32 = root.findViewById(R.id.model_fp32);
        TextView int8 = root.findViewById(R.id.model_int8);
        TextView clear = root.findViewById(R.id.clear_text);
        TextView generate = root.findViewById(R.id.generate_button);
        View playback = root.findViewById(R.id.playback_panel);
        final boolean[] onlineMode = {prefs().getBoolean("online_mode", false)};
        final String[] model = {prefs().getString("online_model", "FP32")};
        Runnable refresh = () -> {
            modelRow.setVisibility(onlineMode[0] ? View.VISIBLE : View.GONE);
            offline.setTextColor(getColor(onlineMode[0] ? R.color.text_secondary : R.color.text_primary));
            online.setTextColor(getColor(onlineMode[0] ? R.color.text_primary : R.color.text_secondary));
            fp32.setTextColor(getColor(model[0].equals("FP32") ? R.color.text_primary : R.color.text_secondary));
            int8.setTextColor(getColor(model[0].equals("INT8") ? R.color.text_primary : R.color.text_secondary));
            prefs().edit().putBoolean("online_mode", onlineMode[0]).putString("online_model", model[0]).apply();
        };
        offline.setOnClickListener(v -> { onlineMode[0] = false; refresh.run(); });
        online.setOnClickListener(v -> { onlineMode[0] = true; refresh.run(); });
        fp32.setOnClickListener(v -> { model[0] = "FP32"; refresh.run(); });
        int8.setOnClickListener(v -> { model[0] = "INT8"; refresh.run(); });
        clear.setOnClickListener(v -> ((android.widget.EditText) root.findViewById(R.id.text_input)).setText(""));
        generate.setOnClickListener(v -> playback.setVisibility(View.GONE));
        refresh.run();
    }
}