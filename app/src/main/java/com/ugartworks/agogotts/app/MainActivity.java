package com.ugartworks.agogotts.app;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.SeekBar;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final String CLOUD_API = "https://agogotts-cloud-inference.onrender.com";
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout screenContainer;
    private TextView navStudio, navLibrary, navSettings;
    private File latestAudio;
    private View miniPlayer;
    private TextView miniTitle, miniToggle, miniTime, miniSpeed;
    private SeekBar miniSeek;
    private int miniDurationMs;
    private boolean userSeeking;
    private String playingPath = "";
    private boolean playbackReceiverRegistered;
    private boolean pendingSavePermission;
    private final android.content.BroadcastReceiver playbackReceiver = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, Intent intent) { updatePlaybackUi(intent); }
    };
    private String latestText = "";

    private SharedPreferences prefs() {
        return getSharedPreferences("agogo_settings", MODE_PRIVATE);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        String appearance = getSharedPreferences("agogo_settings", MODE_PRIVATE)
                .getString("appearance_mode", "light");
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                "dark".equals(appearance) ? androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES :
                "system".equals(appearance) ? androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM :
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(getColor(R.color.canvas));
        getWindow().setNavigationBarColor(getColor(R.color.canvas));
        boolean darkUi = (getResources().getConfiguration().uiMode &
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int systemUi = darkUi ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (android.os.Build.VERSION.SDK_INT >= 26 && !darkUi)
            systemUi |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(systemUi);
        setContentView(R.layout.activity_main);
        miniPlayer = findViewById(R.id.mini_player);
        miniTitle = findViewById(R.id.mini_player_title);
        miniToggle = findViewById(R.id.mini_player_toggle);
        miniSpeed = findViewById(R.id.mini_player_speed);
        miniTime = findViewById(R.id.mini_player_time);
        miniSeek = findViewById(R.id.mini_player_seek);
        miniToggle.setOnClickListener(v -> sendPlaybackAction(PlaybackService.ACTION_TOGGLE, null));
        miniSpeed.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(this, miniSpeed);
            float[] speeds = new float[]{0.75f, 1f, 1.25f, 1.5f, 2f};
            String[] labels = new String[]{"0.75×", "1×", "1.25×", "1.5×", "2×"};
            for (int i = 0; i < labels.length; i++) {
                final float selected = speeds[i];
                menu.getMenu().add(labels[i]).setOnMenuItemClickListener(item -> {
                    sendPlaybackSpeed(selected);
                    return true;
                });
            }
            menu.show();
        });
        miniSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {}
            @Override public void onStartTrackingTouch(SeekBar bar) { userSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (miniDurationMs > 0) {
                    int position = (int) (miniDurationMs * (bar.getProgress() / 1000f));
                    sendPlaybackAction(PlaybackService.ACTION_SEEK, position);
                }
                userSeeking = false;
            }
        });
        screenContainer = findViewById(R.id.screen_container);
        navStudio = findViewById(R.id.nav_studio);
        navLibrary = findViewById(R.id.nav_library);
        navSettings = findViewById(R.id.nav_settings);
        navStudio.setOnClickListener(v -> showScreen("studio"));
        navLibrary.setOnClickListener(v -> showScreen("library"));
        navSettings.setOnClickListener(v -> showScreen("settings"));
        findViewById(R.id.header_action).setOnClickListener(this::showOverflowMenu);
        showScreen("studio");
        showSplash();
        network.execute(() -> {
            try {
                OfflineTtsEngine.prepareBundledModels(getApplicationContext(), message -> {});
            } catch (Exception error) {
                runOnUiThread(() -> Toast.makeText(this,
                        "Offline speech assets could not be prepared: " + error.getMessage(),
                        Toast.LENGTH_LONG).show());
            }
        });
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 510);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(PlaybackService.BROADCAST_STATE);
        ContextCompat.registerReceiver(this, playbackReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        playbackReceiverRegistered = true;
        startService(new Intent(this, PlaybackService.class).setAction(PlaybackService.ACTION_QUERY));
    }

    @Override protected void onStop() {
        if (playbackReceiverRegistered) {
            unregisterReceiver(playbackReceiver);
            playbackReceiverRegistered = false;
        }
        super.onStop();
    }

    @Override protected void onResume() {
        super.onResume();
        SeasonalExperience.maybeShowNewYearNotification(this);
    }

    private void sendPlaybackAction(String action, Integer position) {
        Intent intent = new Intent(this, PlaybackService.class).setAction(action);
        if (position != null) intent.putExtra(PlaybackService.EXTRA_POSITION, position);
        if (android.os.Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(this, intent);
        else startService(intent);
    }

    private void sendPlaybackSpeed(float speed) {
        Intent intent = new Intent(this, PlaybackService.class).setAction(PlaybackService.ACTION_SPEED);
        intent.putExtra(PlaybackService.EXTRA_SPEED, speed);
        if (android.os.Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(this, intent);
        else startService(intent);
    }

    private void updatePlaybackUi(Intent intent) {
        boolean active = intent.getBooleanExtra(PlaybackService.EXTRA_ACTIVE, false);
        boolean playing = intent.getBooleanExtra(PlaybackService.EXTRA_PLAYING, false);
        if (miniPlayer != null) miniPlayer.setVisibility(active ? View.VISIBLE : View.GONE);
        if (!active) {
            playingPath = "";
            miniDurationMs = 0;
            GraphiteOrbView stoppedOrb = screenContainer == null ? null :
                    screenContainer.findViewById(R.id.graphite_orb);
            if (stoppedOrb != null) {
                stoppedOrb.setSpeakingAmplitude(0f);
                stoppedOrb.setState(GraphiteOrbView.State.IDLE);
            }
            return;
        }
        playingPath = intent.getStringExtra(PlaybackService.EXTRA_PATH);
        String title = intent.getStringExtra(PlaybackService.EXTRA_TITLE);
        if (miniTitle != null) miniTitle.setText(title == null ? "agogoTTS audio" : title);
        if (miniToggle != null) miniToggle.setText(playing ? "Ⅱ" : "▶");
        if (miniSpeed != null) miniSpeed.setText(String.format(java.util.Locale.ROOT, "%.2f×",
                intent.getFloatExtra(PlaybackService.EXTRA_SPEED, 1f)));
        int position = intent.getIntExtra(PlaybackService.EXTRA_POSITION, 0);
        miniDurationMs = intent.getIntExtra(PlaybackService.EXTRA_DURATION, 0);
        if (miniSeek != null && miniDurationMs > 0 && !userSeeking) {
            miniSeek.setProgress(Math.min(1000, (int) (position * 1000f / miniDurationMs)));
        }
        if (miniTime != null) miniTime.setText(formatTime(position) + " / " + formatTime(miniDurationMs));
        GraphiteOrbView orb = screenContainer == null ? null : screenContainer.findViewById(R.id.graphite_orb);
        if (orb != null) {
            orb.setState(playing ? GraphiteOrbView.State.SPEAKING : GraphiteOrbView.State.IDLE);
            orb.setSpeakingAmplitude(playing ? intent.getFloatExtra(PlaybackService.EXTRA_AMPLITUDE, 0f) : 0f);
        }
    }

    private String formatTime(int millis) {
        int seconds = Math.max(0, millis / 1000);
        return String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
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
        bee.setImageResource(R.drawable.ic_launcher_original);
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
        main.postDelayed(() -> {
            ViewGroup parent = (ViewGroup) overlay.getParent();
            if (parent != null) parent.removeView(overlay);
        }, 1500);
    }

    private TextView brandText(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        t.setTypeface(android.graphics.Typeface.create("sans-serif", bold ?
                android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL));
        return t;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void showScreen(String screen) {
        // Studio is a fresh workspace each time it is opened; recordings remain in Library.
        if (!screen.equals("studio")) {
            latestAudio = null;
            latestText = "";
        }
        screenContainer.removeAllViews();
        int layout = screen.equals("library") ? R.layout.library_screen :
                screen.equals("settings") ? R.layout.settings_screen : R.layout.studio_screen;
        View content = getLayoutInflater().inflate(layout, screenContainer, false);
        screenContainer.addView(content);
        navStudio.setTextColor(getColor(screen.equals("studio") ? R.color.accent : R.color.text_secondary));
        navLibrary.setTextColor(getColor(screen.equals("library") ? R.color.accent : R.color.text_secondary));
        navSettings.setTextColor(getColor(screen.equals("settings") ? R.color.accent : R.color.text_secondary));
        int selectedTint = getColor(R.color.accent);
        int normalTint = getColor(R.color.text_secondary);
        navStudio.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(
                screen.equals("studio") ? selectedTint : normalTint));
        navLibrary.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(
                screen.equals("library") ? selectedTint : normalTint));
        navSettings.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(
                screen.equals("settings") ? selectedTint : normalTint));
        if (screen.equals("studio")) bindStudio(content);
        if (screen.equals("settings")) bindSettings(content);
        if (screen.equals("library")) bindLibrary(content);
    }

    private void showOverflowMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Visit agogoTTS website");
        menu.getMenu().add("Audio and model information");
        menu.getMenu().add("About agogoTTS");
        menu.getMenu().add("Credits");
        menu.setOnMenuItemClickListener(item -> {
            String title = item.getTitle().toString();
            if (title.equals("Visit agogoTTS website")) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://agogotts.ugartworks-comp.workers.dev/")));
                } catch (Exception error) {
                    Toast.makeText(this, "Unable to open the website.", Toast.LENGTH_SHORT).show();
                }
            } else if (title.equals("Audio and model information")) {
                showAudioModelInfo();
            } else if (title.equals("About agogoTTS")) {
                showAboutDialog();
            } else if (title.equals("Credits")) {
                showCreditsDialog();
            }
            return true;
        });
        menu.show();
    }

    private void showAboutDialog() {
        new AlertDialog.Builder(this)
                .setTitle("agogoTTS")
                .setMessage("Mawu a Chichewa\nVersion " + "0.3.0" +
                        "\n\nagogoTTS is a Chichewa text-to-speech app for offline and online use.\n\n" +
                        "Designed & built by James Mlelemba")
                .setPositiveButton("Close", null)
                .show();
    }

    private void showAudioModelInfo() {
        new AlertDialog.Builder(this)
                .setTitle("Audio and model information")
                .setMessage("Offline speech\nVITS INT8 model with the Chichewa G2P model, bundled for on-device generation.\n\n" +
                        "Online speech\nFP32 and INT8 model options. Streaming can be enabled in Settings when Online is selected.\n\n" +
                        "Audio format\nGenerated recordings are saved as WAV.")
                .setPositiveButton("Close", null)
                .show();
    }

    private void showCreditsDialog() {
        new AlertDialog.Builder(this)
                .setTitle("Credits")
                .setMessage("UG ARTWORKS\nDesigned & built by James Mlelemba")
                .setPositiveButton("Close", null)
                .show();
    }

    private void bindSettings(View root) {
        root.findViewById(R.id.settings_about).setOnClickListener(v -> showAboutDialog());
        TextView mode = root.findViewById(R.id.settings_mode);
        TextView offline = root.findViewById(R.id.settings_offline);
        TextView online = root.findViewById(R.id.settings_online);
        TextView fp32 = root.findViewById(R.id.settings_fp32);
        TextView int8 = root.findViewById(R.id.settings_int8);
        View modelGroup = root.findViewById(R.id.settings_model_group);
        View streamingGroup = root.findViewById(R.id.settings_streaming_group);
        Switch streaming = root.findViewById(R.id.streaming_switch);
        streaming.setOnCheckedChangeListener((button, checked) ->
                prefs().edit().putBoolean("streaming_enabled", checked).apply());
        Runnable refreshMode = () -> {
            boolean isOnline = prefs().getBoolean("online_mode", false);
            String modelName = prefs().getString("online_model", "FP32");
            mode.setText(isOnline ? "Online · " + modelName + " model" :
                    "Offline · INT8 model bundled in this app");
            offline.setTextColor(getColor(isOnline ? R.color.text_secondary : R.color.text_primary));
            offline.setBackgroundResource(isOnline ? R.drawable.choice_unselected_bg : R.drawable.choice_selected_bg);
            online.setTextColor(getColor(isOnline ? R.color.text_primary : R.color.text_secondary));
            online.setBackgroundResource(isOnline ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            fp32.setTextColor(getColor(modelName.equals("FP32") ? R.color.text_primary : R.color.text_secondary));
            fp32.setBackgroundResource(modelName.equals("FP32") ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            int8.setTextColor(getColor(modelName.equals("INT8") ? R.color.text_primary : R.color.text_secondary));
            int8.setBackgroundResource(modelName.equals("INT8") ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            // Do not display controls that cannot apply in the current mode.
            modelGroup.setVisibility(isOnline ? View.VISIBLE : View.GONE);
            streamingGroup.setVisibility(isOnline ? View.VISIBLE : View.GONE);
            boolean streamEnabled = isOnline && prefs().getBoolean("streaming_enabled", false);
            if (streaming.isChecked() != streamEnabled) streaming.setChecked(streamEnabled);
        };
        offline.setOnClickListener(v -> { prefs().edit().putBoolean("online_mode", false).putBoolean("streaming_enabled", false).apply(); refreshMode.run(); });
        online.setOnClickListener(v -> { prefs().edit().putBoolean("online_mode", true).apply(); refreshMode.run(); });
        fp32.setOnClickListener(v -> { prefs().edit().putString("online_model", "FP32").apply(); refreshMode.run(); });
        int8.setOnClickListener(v -> { prefs().edit().putString("online_model", "INT8").apply(); refreshMode.run(); });
        refreshMode.run();

        TextView neural = root.findViewById(R.id.tone_neural);
        TextView hardcoded = root.findViewById(R.id.tone_hardcoded);
        Runnable refreshTone = () -> {
            boolean useNeural = prefs().getString("tone_mode", "neural").equals("neural");
            neural.setTextColor(getColor(useNeural ? R.color.text_primary : R.color.text_secondary));
            neural.setBackgroundResource(useNeural ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            hardcoded.setTextColor(getColor(useNeural ? R.color.text_secondary : R.color.text_primary));
            hardcoded.setBackgroundResource(useNeural ? R.drawable.choice_unselected_bg : R.drawable.choice_selected_bg);
        };
        neural.setOnClickListener(v -> { prefs().edit().putString("tone_mode", "neural").apply(); refreshTone.run(); });
        hardcoded.setOnClickListener(v -> { prefs().edit().putString("tone_mode", "hardcoded").apply(); refreshTone.run(); });
        refreshTone.run();

        TextView light = root.findViewById(R.id.appearance_light);
        TextView dark = root.findViewById(R.id.appearance_dark);
        TextView system = root.findViewById(R.id.appearance_system);
        Runnable refreshAppearance = () -> {
            String appearance = prefs().getString("appearance_mode", "light");
            light.setTextColor(getColor(appearance.equals("light") ? R.color.text_primary : R.color.text_secondary));
            light.setBackgroundResource(appearance.equals("light") ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            dark.setTextColor(getColor(appearance.equals("dark") ? R.color.text_primary : R.color.text_secondary));
            dark.setBackgroundResource(appearance.equals("dark") ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
            system.setTextColor(getColor(appearance.equals("system") ? R.color.text_primary : R.color.text_secondary));
            system.setBackgroundResource(appearance.equals("system") ? R.drawable.choice_selected_bg : R.drawable.choice_unselected_bg);
        };
        light.setOnClickListener(v -> setAppearance("light", refreshAppearance));
        dark.setOnClickListener(v -> setAppearance("dark", refreshAppearance));
        system.setOnClickListener(v -> setAppearance("system", refreshAppearance));
        refreshAppearance.run();

        Switch reducedMotion = root.findViewById(R.id.reduced_motion_switch);
        reducedMotion.setChecked(prefs().getBoolean("reduced_motion", false));
        reducedMotion.setOnCheckedChangeListener((button, checked) ->
                prefs().edit().putBoolean("reduced_motion", checked).apply());

        Switch seasonalEffects = root.findViewById(R.id.seasonal_effects_switch);
        Switch holidayGreetings = root.findViewById(R.id.holiday_greetings_switch);
        seasonalEffects.setChecked(prefs().getBoolean("seasonal_effects_enabled", true));
        holidayGreetings.setChecked(prefs().getBoolean("holiday_greetings_enabled", true));
        seasonalEffects.setOnCheckedChangeListener((button, checked) ->
                prefs().edit().putBoolean("seasonal_effects_enabled", checked).apply());
        holidayGreetings.setOnCheckedChangeListener((button, checked) ->
                prefs().edit().putBoolean("holiday_greetings_enabled", checked).apply());

        TextView storageSummary = root.findViewById(R.id.storage_summary);
        TextView clearLibrary = root.findViewById(R.id.clear_library);
        Runnable refreshStorage = () -> {
            File folder = new File(getFilesDir(), "recordings");
            File[] files = folder.listFiles((dir, name) -> name.toLowerCase(java.util.Locale.ROOT).endsWith(".wav") ||
                    name.toLowerCase(java.util.Locale.ROOT).endsWith(".mp3"));
            long bytes = 0;
            int count = files == null ? 0 : files.length;
            if (files != null) for (File file : files) bytes += file.length();
            storageSummary.setText(count + (count == 1 ? " recording" : " recordings") +
                    " · " + formatBytes(bytes));
            clearLibrary.setEnabled(count > 0);
            clearLibrary.setAlpha(count > 0 ? 1f : 0.45f);
        };
        clearLibrary.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("Clear Library?")
                .setMessage("All saved recordings in agogoTTS will be permanently deleted.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (dialog, which) -> {
                    File folder = new File(getFilesDir(), "recordings");
                    File[] files = folder.listFiles();
                    if (playingPath.startsWith(folder.getAbsolutePath() + File.separator))
                        sendPlaybackAction(PlaybackService.ACTION_STOP, null);
                    if (files != null) for (File file : files) file.delete();
                    latestAudio = null;
                    refreshStorage.run();
                }).show());
        refreshStorage.run();
    }

    private void setAppearance(String mode, Runnable refresh) {
        prefs().edit().putString("appearance_mode", mode).apply();
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                "dark".equals(mode) ? androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES :
                "system".equals(mode) ? androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM :
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO);
        refresh.run();
    }

    private void bindStudio(View root) {
        TextView clear = root.findViewById(R.id.clear_text);
        TextView generate = root.findViewById(R.id.generate_button);
        View playback = root.findViewById(R.id.playback_panel);
        TextView play = root.findViewById(R.id.play_button);
        TextView save = root.findViewById(R.id.save_button);
        TextView share = root.findViewById(R.id.share_button);
        EditText input = root.findViewById(R.id.text_input);
        TextView status = root.findViewById(R.id.generation_status);
        TextView active = root.findViewById(R.id.active_engine);
        GraphiteOrbView orb = root.findViewById(R.id.graphite_orb);
        orb.setReducedMotion(prefs().getBoolean("reduced_motion", false));

        View seasonalBanner = root.findViewById(R.id.seasonal_banner);
        TextView seasonalTitle = root.findViewById(R.id.seasonal_title);
        TextView seasonalMessage = root.findViewById(R.id.seasonal_message);
        SeasonalExperience.Season season = SeasonalExperience.currentSeason();
        boolean showSeasonalStyle = season != null &&
                prefs().getBoolean("seasonal_effects_enabled", true);
        boolean showHolidayGreeting = season != null &&
                prefs().getBoolean("holiday_greetings_enabled", true);
        if (showSeasonalStyle || showHolidayGreeting) {
            seasonalTitle.setText(season.title);
            seasonalTitle.setVisibility(showSeasonalStyle ? View.VISIBLE : View.GONE);
            seasonalTitle.setTextColor(getColor(showSeasonalStyle ? R.color.accent : R.color.text_primary));
            seasonalMessage.setText(season.message);
            seasonalMessage.setVisibility(showHolidayGreeting ? View.VISIBLE : View.GONE);
            seasonalBanner.setVisibility(View.VISIBLE);
        } else {
            seasonalBanner.setVisibility(View.GONE);
        }
        boolean onlineMode = prefs().getBoolean("online_mode", false);
        String model = prefs().getString("online_model", "FP32");
        String tone = prefs().getString("tone_mode", "neural");
        active.setText((onlineMode ? "Online · " + model : "Offline · INT8") +
                " · " + ("neural".equals(tone) ? "Neural" : "Hardcoded"));
        TextView sampleHello = root.findViewById(R.id.sample_hello);
        TextView sampleThanks = root.findViewById(R.id.sample_thanks);
        TextView sampleHow = root.findViewById(R.id.sample_how);
        sampleHello.setOnClickListener(v -> input.setText("Moni!"));
        sampleThanks.setOnClickListener(v -> input.setText("Zikomo kwambiri."));
        sampleHow.setOnClickListener(v -> input.setText("Muli bwanji?"));
        TextView stats = root.findViewById(R.id.text_stats);
        Runnable updateStats = () -> {
            String value = input.getText().toString().trim();
            int words = value.isEmpty() ? 0 : value.split("\\s+").length;
            stats.setText(words + (words == 1 ? " word" : " words") +
                    " · " + input.getText().length() + " characters");
        };
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) { updateStats.run(); }
            @Override public void afterTextChanged(android.text.Editable value) {}
        });
        updateStats.run();
        clear.setOnClickListener(v -> input.setText(""));
        generate.setOnClickListener(v -> {
            String text = input.getText().toString().trim();
            if (text.isEmpty()) { input.setError("Enter Chichewa text first"); return; }
            if (!prefs().getBoolean("online_mode", false)) {
                requestOfflineSpeech(text, generate, status, playback, orb);
                return;
            }
            requestSpeech(text, prefs().getString("online_model", "FP32"), generate, status, playback, orb);
        });
        play.setOnClickListener(v -> playLatest(status, orb));
        save.setOnClickListener(v -> saveLatest(status));
        share.setOnClickListener(v -> shareLatest(status));
    }

    private void requestOfflineSpeech(String text, TextView generate,
                                      TextView status, View playback, GraphiteOrbView orb) {
        generate.setEnabled(false);
        orb.setGenerating(true);
        generate.setText("Preparing offline voice…");
        status.setText("Checking local Chichewa models…");
        playback.setVisibility(View.GONE);
        network.execute(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            File dir = new File(getFilesDir(), "recordings");
            if (!dir.exists()) dir.mkdirs();
            File target = new File(dir, safeName(text) + "-" + System.currentTimeMillis() + ".wav");
            try {
                OfflineTtsEngine.generate(getApplicationContext(), text, target,
                        prefs().getString("tone_mode", "neural"),
                        message -> main.post(() -> status.setText(message)));
                if (!target.exists() || target.length() < 44)
                    throw new IllegalStateException("The offline engine did not produce a valid WAV file.");
                latestAudio = target;
                latestText = text;
                main.post(() -> {
                    generate.setEnabled(true);
                    orb.setGenerating(false);
                    generate.setText("Generate speech");
                    status.setText("Offline speech generated · " + formatBytes(target.length()));
                    playback.setVisibility(View.VISIBLE);
                    Toast.makeText(this, "Generated on this device", Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                main.post(() -> {
                    generate.setEnabled(true);
                    orb.setGenerating(false);
                    generate.setText("Generate speech");
                    status.setText("Offline generation failed: " + message);
                });
                if (target.exists()) target.delete();
            }
        });
    }

    private void requestSpeech(String text, String model, TextView generate,
                               TextView status, View playback, GraphiteOrbView orb) {
        boolean streaming = prefs().getBoolean("streaming_enabled", false);
        generate.setEnabled(false);
        orb.setGenerating(true);
        generate.setText(streaming ? "Streaming…" : "Connecting…");
        status.setText(streaming ? "Connecting to the live Chichewa voice…" :
                "Sending text to the agogoTTS cloud voice…");
        playback.setVisibility(View.GONE);
        network.execute(() -> {
            HttpURLConnection connection = null;
            android.media.AudioTrack liveTrack = null;
            File rawPcm = null;
            try {
                URL url = new URL(CLOUD_API + (streaming ? "/v1/tts/stream" : "/v1/tts"));
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(180000);
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                JSONObject body = new JSONObject();
                body.put("text", text);
                body.put("model", model.toLowerCase(java.util.Locale.ROOT));
                body.put("tone_mode", prefs().getString("tone_mode", "neural"));
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(payload.length);
                try (OutputStream out = connection.getOutputStream()) { out.write(payload); }
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) {
                    InputStream err = connection.getErrorStream();
                    String detail = err == null ? "HTTP " + code : readText(err);
                    throw new IllegalStateException(detail);
                }
                File dir = new File(getFilesDir(), "recordings");
                if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Cannot create recordings folder.");
                File target = new File(dir, safeName(text) + "-" + System.currentTimeMillis() + ".wav");
                if (streaming) {
                    int sampleRate = connection.getHeaderFieldInt("X-Sample-Rate", 22050);
                    rawPcm = new File(dir, ".agogo-stream-" + System.currentTimeMillis() + ".pcm.part");
                    if (rawPcm.exists() && !rawPcm.delete())
                        throw new IllegalStateException("Cannot clear the previous temporary audio file.");

                    // Network receiver and AudioTrack writer are independent. The bounded
                    // queue provides a small read-ahead buffer without unbounded RAM growth.
                    final byte[] END_OF_STREAM = new byte[0];
                    final java.util.concurrent.ArrayBlockingQueue<byte[]> audioQueue =
                            new java.util.concurrent.ArrayBlockingQueue<>(8);
                    final java.util.concurrent.atomic.AtomicReference<Throwable> playbackFailure =
                            new java.util.concurrent.atomic.AtomicReference<>();
                    Thread audioConsumer = new Thread(() ->
                            consumePcmQueue(sampleRate, audioQueue, END_OF_STREAM,
                                    playbackFailure, status, orb), "agogo-audio-consumer");
                    audioConsumer.start();

                    long total = 0;
                    int carry = -1;
                    boolean consumerSignalled = false;
                    try {
                        try (InputStream in = connection.getInputStream();
                             FileOutputStream pcmOut = new FileOutputStream(rawPcm)) {
                            byte[] buffer = new byte[8192];
                            int n;
                            while ((n = in.read(buffer)) != -1) {
                                Throwable failed = playbackFailure.get();
                                if (failed != null)
                                    throw new IllegalStateException("Live playback failed: " + failed.getMessage(), failed);
                                if (n == 0) continue;
                                if (carry >= 0) {
                                    byte[] aligned = new byte[n + 1];
                                    aligned[0] = (byte) carry;
                                    System.arraycopy(buffer, 0, aligned, 1, n);
                                    buffer = aligned;
                                    n++;
                                    carry = -1;
                                }
                                if ((n & 1) != 0) { carry = buffer[n - 1] & 0xff; n--; }
                                if (n <= 0) continue;

                                pcmOut.write(buffer, 0, n);
                                total += n;
                                byte[] chunk = java.util.Arrays.copyOf(buffer, n);
                                while (!audioQueue.offer(chunk, 200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                                    Throwable error = playbackFailure.get();
                                    if (error != null)
                                        throw new IllegalStateException("Live playback failed: " + error.getMessage(), error);
                                }
                                float level = pcmAmplitude(chunk, n);
                                main.post(() -> orb.setSpeakingAmplitude(level));
                            }
                            if (carry >= 0)
                                throw new IllegalStateException("The audio stream ended with an incomplete PCM sample.");
                            pcmOut.flush();
                            pcmOut.getFD().sync();
                        }
                        if (total == 0) throw new IllegalStateException("The cloud service returned no streamed audio.");
                        audioQueue.put(END_OF_STREAM);
                        consumerSignalled = true;
                        audioConsumer.join();
                        Throwable playbackError = playbackFailure.get();
                        if (playbackError != null)
                            throw new IllegalStateException("Live playback failed: " + playbackError.getMessage(), playbackError);
                    } finally {
                        if (!consumerSignalled) {
                            audioQueue.offer(END_OF_STREAM);
                            audioConsumer.join(3000);
                            if (audioConsumer.isAlive()) audioConsumer.interrupt();
                        }
                    }
                    if (!rawPcm.isFile() || rawPcm.length() != total)
                        throw new IllegalStateException("The streamed audio file is incomplete; it was not saved.");
                    writeWav(rawPcm, target, sampleRate);
                    if (!rawPcm.delete()) rawPcm.deleteOnExit();
                    rawPcm = null;
                } else {                } else {
                    String type = connection.getContentType();
                    if (type == null || !type.toLowerCase(java.util.Locale.ROOT).contains("audio/wav"))
                        throw new IllegalStateException("The server did not return a WAV audio file.");
                    try (InputStream in = connection.getInputStream();
                         FileOutputStream out = new FileOutputStream(target)) {
                        byte[] buffer = new byte[16384]; int n;
                        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                    }
                }
                if (target.length() < 44) throw new IllegalStateException("The returned WAV file is empty or incomplete.");
                latestAudio = target;
                latestText = text;
                main.post(() -> {
                    generate.setEnabled(true);
                    orb.setGenerating(false);
                    orb.setSpeakingAmplitude(0f);
                    generate.setText("Generate speech");
                    status.setText((streaming ? "Stream complete" : "Speech generated") +
                            " · " + formatBytes(target.length()));
                    playback.setVisibility(View.VISIBLE);
                    Toast.makeText(this, streaming ? "Streaming generation complete" :
                            "Speech generated", Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                String message = e.getMessage() == null ? "Unable to generate speech." : e.getMessage();
                main.post(() -> {
                    generate.setEnabled(true);
                    orb.setGenerating(false);
                    orb.setSpeakingAmplitude(0f);
                    generate.setText("Generate speech");
                    status.setText("Generation failed: " + message);
                });
            } finally {
                if (liveTrack != null) {
                    try { liveTrack.stop(); } catch (Exception ignored) {}
                    liveTrack.release();
                }
                if (rawPcm != null) rawPcm.delete();
                if (connection != null) connection.disconnect();
            }
        });
    }

    private void consumePcmQueue(int sampleRate,
                                java.util.concurrent.ArrayBlockingQueue<byte[]> queue,
                                byte[] endMarker,
                                java.util.concurrent.atomic.AtomicReference<Throwable> failure,
                                TextView status, GraphiteOrbView orb) {
        android.media.AudioTrack track = null;
        long writtenBytes = 0;
        try {
            int min = android.media.AudioTrack.getMinBufferSize(sampleRate,
                    android.media.AudioFormat.CHANNEL_OUT_MONO,
                    android.media.AudioFormat.ENCODING_PCM_16BIT);
            int bufferSize = Math.max(min, sampleRate * 2);
            track = new android.media.AudioTrack.Builder()
                    .setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new android.media.AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(android.media.AudioTrack.MODE_STREAM).build();
            boolean started = false;
            while (true) {
                byte[] chunk = queue.take();
                if (chunk == endMarker) break;
                int offset = 0;
                while (offset < chunk.length) {
                    int count = track.write(chunk, offset, chunk.length - offset,
                            android.media.AudioTrack.WRITE_BLOCKING);
                    if (count < 0)
                        throw new IllegalStateException("AudioTrack write failed (" + count + ").");
                    if (count == 0) continue;
                    offset += count;
                    writtenBytes += count;
                }
                if (!started) {
                    track.play();
                    started = true;
                    main.post(() -> {
                        status.setText("Streaming speech · playing while the next audio arrives…");
                        orb.setState(GraphiteOrbView.State.SPEAKING);
                    });
                }
            }
            if (started) {
                long expectedFrames = writtenBytes / 2L;
                long deadline = android.os.SystemClock.elapsedRealtime() +
                        (expectedFrames * 1000L / sampleRate) + 5000L;
                while ((track.getPlaybackHeadPosition() & 0xffffffffL) < expectedFrames &&
                        android.os.SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(10);
                }
                if ((track.getPlaybackHeadPosition() & 0xffffffffL) < expectedFrames)
                    throw new IllegalStateException("Playback did not finish draining the final audio buffer.");
            }
        } catch (Throwable t) {
            failure.compareAndSet(null, t);
        } finally {
            if (track != null) {
                try { track.stop(); } catch (Exception ignored) {}
                track.release();
            }
        }
    }

    private float pcmAmplitude(byte[] pcm, int length) {
        if (pcm == null || length < 2) return 0f;
        double sum = 0d;
        int count = length / 2;
        for (int i = 0; i + 1 < length; i += 2) {
            short sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            double value = sample / 32768d;
            sum += value * value;
        }
        return count == 0 ? 0f : (float) Math.min(1d, Math.sqrt(sum / count) * 2.6d);
    }

    private void writeWav(File pcm, File wav, int sampleRate) throws Exception {
        long dataSize = pcm.length();
        try (InputStream in = new java.io.FileInputStream(pcm);
             FileOutputStream out = new FileOutputStream(wav)) {
            byte[] header = new byte[44];
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            b.put(new byte[]{'R','I','F','F'}); b.putInt((int) (36 + dataSize));
            b.put(new byte[]{'W','A','V','E'}); b.put(new byte[]{'f','m','t',' '});
            b.putInt(16); b.putShort((short) 1); b.putShort((short) 1);
            b.putInt(sampleRate); b.putInt(sampleRate * 2); b.putShort((short) 2);
            b.putShort((short) 16); b.put(new byte[]{'d','a','t','a'}); b.putInt((int) dataSize);
            out.write(header);
            byte[] buffer = new byte[16384]; int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
    }

    private String readText(InputStream input) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[2048]; int n;
            while ((n = in.read(b)) != -1) out.write(b, 0, n);
            return out.toString("UTF-8");
        }
    }

    private String formatBytes(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    private void playLatest(TextView status, GraphiteOrbView orb) {
        if (latestAudio == null || !latestAudio.exists()) {
            status.setText("Generate speech before playing it.");
            return;
        }
        playFile(latestAudio, status, orb);
    }

    private void playFile(File file, TextView status, GraphiteOrbView orb) {
        if (file == null || !file.isFile()) {
            if (status != null) status.setText("This recording is no longer available.");
            return;
        }
        latestAudio = file;
        latestText = file.getName().replaceFirst("(?i)\\.(wav|mp3)$", "");
        Intent intent = new Intent(this, PlaybackService.class)
                .setAction(PlaybackService.ACTION_PLAY)
                .putExtra(PlaybackService.EXTRA_PATH, file.getAbsolutePath())
                .putExtra(PlaybackService.EXTRA_TITLE, latestText);
        if (android.os.Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(this, intent);
        else startService(intent);
        if (status != null) status.setText("Playing from Library");
        if (orb != null) orb.setState(GraphiteOrbView.State.SPEAKING);
    }

    private void showPlaybackMessage(TextView status, String message) {
        if (status != null) status.setText(message);
        else Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void saveLatest(TextView status) {
        if (latestAudio == null || !latestAudio.exists()) {
            showPlaybackMessage(status, "Select a recording before saving it.");
            return;
        }
        if (android.os.Build.VERSION.SDK_INT < 29 &&
                checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE") !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingSavePermission = true;
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, 511);
            return;
        }
        try {
            String extension = latestAudio.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".mp3") ? ".mp3" : ".wav";
            String mime = extension.equals(".mp3") ? "audio/mpeg" : "audio/wav";
            android.content.ContentValues values = new android.content.ContentValues();
            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, safeName(latestText) + extension);
            values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime);
            if (android.os.Build.VERSION.SDK_INT >= 29)
                values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        android.os.Environment.DIRECTORY_MUSIC + "/agogoTTS");
            Uri uri = getContentResolver().insert(android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new IllegalStateException("Android could not create the audio file.");
            try (InputStream in = new java.io.FileInputStream(latestAudio);
                 OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("Android could not open the destination file.");
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) != -1) out.write(b, 0, n);
            }
            showPlaybackMessage(status, "Saved to Music/agogoTTS");
        } catch (Exception e) {
            showPlaybackMessage(status, "Save failed: " + e.getMessage());
        }
    }

    private String safeName(String text) {
        String value = text == null ? "agogoTTS-audio" :
                text.trim().replaceAll("[^\\p{L}\\p{N} -]", "").replaceAll("\\s+", " ");
        if (value.length() > 48) {
            String[] words = value.split("\\s+");
            StringBuilder firstWords = new StringBuilder();
            for (int i = 0; i < Math.min(4, words.length); i++) {
                if (firstWords.length() > 0) firstWords.append(' ');
                firstWords.append(words[i]);
            }
            value = firstWords.toString();
        }
        return value.isEmpty() ? "agogoTTS-audio" : value;
    }

    private void shareLatest(TextView status) {
        if (latestAudio == null || !latestAudio.exists()) {
            showPlaybackMessage(status, "Select a recording before sharing it.");
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", latestAudio);
            String mime = latestAudio.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".mp3")
                    ? "audio/mpeg" : "audio/wav";
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime);
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "agogoTTS · Mawu a Chichewa");
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share Chichewa speech"));
        } catch (Exception e) {
            showPlaybackMessage(status, "Sharing failed: " + e.getMessage());
        }
    }

    private void bindLibrary(View root) {
        EditText search = root.findViewById(R.id.library_search);
        LinearLayout list = root.findViewById(R.id.library_list);
        TextView empty = root.findViewById(R.id.library_empty);
        Runnable render = () -> {
            list.removeAllViews();
            File folder = new File(getFilesDir(), "recordings");
            File[] files = folder.listFiles((dir, name) -> {
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                return lower.endsWith(".wav") || lower.endsWith(".mp3");
            });
            if (files == null) files = new File[0];
            java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            String query = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            int shown = 0;
            for (File file : files) {
                String name = file.getName().replaceFirst("(?i)\\.(wav|mp3)$", "");
                if (!query.isEmpty() && !name.toLowerCase(java.util.Locale.ROOT).contains(query)) continue;

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(52));
                row.setPadding(dp(4), dp(3), dp(2), dp(3));

                TextView fileIcon = new TextView(this);
                fileIcon.setText(playingPath.equals(file.getAbsolutePath()) ? "▶" : "♫");
                fileIcon.setTextColor(getColor(R.color.text_secondary));
                fileIcon.setTextSize(18);
                fileIcon.setGravity(Gravity.CENTER);
                row.addView(fileIcon, new LinearLayout.LayoutParams(dp(30), dp(42)));

                LinearLayout details = new LinearLayout(this);
                details.setOrientation(LinearLayout.VERTICAL);
                details.setGravity(Gravity.CENTER_VERTICAL);
                details.setPadding(dp(7), 0, dp(4), 0);
                TextView title = new TextView(this);
                title.setText(name);
                title.setTextColor(getColor(R.color.text_primary));
                title.setTextSize(14);
                title.setMaxLines(1);
                title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                TextView meta = new TextView(this);
                meta.setText(android.text.format.DateFormat.format("dd MMM yyyy, HH:mm", file.lastModified()) +
                        "    " + formatBytes(file.length()));
                meta.setTextColor(getColor(R.color.text_secondary));
                meta.setTextSize(10);
                meta.setSingleLine(true);
                details.addView(title);
                details.addView(meta);
                row.addView(details, new LinearLayout.LayoutParams(0, -2, 1));

                TextView more = new TextView(this);
                more.setText("⋮");
                more.setTextSize(20);
                more.setGravity(Gravity.CENTER);
                more.setTextColor(getColor(R.color.text_secondary));
                row.addView(more, new LinearLayout.LayoutParams(dp(34), dp(42)));

                list.addView(row, new LinearLayout.LayoutParams(-1, -2));
                View separator = new View(this);
                separator.setBackgroundColor(getColor(R.color.line));
                list.addView(separator, new LinearLayout.LayoutParams(-1, dp(1)));

                View.OnClickListener start = v -> {
                    latestAudio = file;
                    latestText = name;
                    if (playingPath.equals(file.getAbsolutePath())) sendPlaybackAction(PlaybackService.ACTION_TOGGLE, null);
                    else playFile(file, null, null);
                };
                fileIcon.setOnClickListener(start);
                title.setOnClickListener(start);
                meta.setOnClickListener(start);
                row.setOnClickListener(start);
                more.setOnClickListener(v -> new AlertDialog.Builder(this)
                        .setTitle(name)
                        .setItems(new String[]{"Share audio", "Save to Music", "Delete recording"}, (dialog, which) -> {
                            latestAudio = file;
                            latestText = name;
                            if (which == 0) shareLatest(null);
                            else if (which == 1) saveLatest(null);
                            else new AlertDialog.Builder(this)
                                    .setTitle("Delete recording?")
                                    .setMessage("This will permanently delete " + name + ".")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete", (d, w) -> {
                                        if (file.getAbsolutePath().equals(playingPath))
                                            sendPlaybackAction(PlaybackService.ACTION_STOP, null);
                                        if (file.delete()) {
                                            if (latestAudio != null && latestAudio.equals(file)) latestAudio = null;
                                            list.removeView(row);
                                            list.removeView(separator);
                                            if (list.getChildCount() <= 1) {
                                                empty.setVisibility(View.VISIBLE);
                                                empty.setText("Your generated audio will appear here.");
                                            }
                                        } else Toast.makeText(this, "Could not delete recording", Toast.LENGTH_SHORT).show();
                                    }).show();
                        }).show());
                shown++;
            }
            empty.setVisibility(shown == 0 ? View.VISIBLE : View.GONE);
            if (shown == 0) empty.setText(query.isEmpty() ?
                    "Your generated audio will appear here." : "No recordings match that search.");
        };
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { render.run(); }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        render.run();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 511 && pendingSavePermission) {
            pendingSavePermission = false;
            if (grantResults.length > 0 &&
                    grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                saveLatest(null);
            } else {
                showPlaybackMessage(null, "Storage permission is required to save recordings on this Android version.");
            }
        }
    }

    @Override protected void onDestroy() {
        network.shutdown();
        super.onDestroy();
    }
}