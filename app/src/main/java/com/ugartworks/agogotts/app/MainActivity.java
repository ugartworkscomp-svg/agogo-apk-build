package com.ugartworks.agogotts.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private FrameLayout screenContainer;
    private TextView navStudio, navLibrary, navSettings;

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
        final boolean[] onlineMode = {false};
        final String[] model = {"FP32"};
        Runnable refresh = () -> {
            modelRow.setVisibility(onlineMode[0] ? View.VISIBLE : View.GONE);
            offline.setTextColor(getColor(onlineMode[0] ? R.color.text_secondary : R.color.text_primary));
            online.setTextColor(getColor(onlineMode[0] ? R.color.text_primary : R.color.text_secondary));
            fp32.setTextColor(getColor(model[0].equals("FP32") ? R.color.text_primary : R.color.text_secondary));
            int8.setTextColor(getColor(model[0].equals("INT8") ? R.color.text_primary : R.color.text_secondary));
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
