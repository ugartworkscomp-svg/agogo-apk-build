package com.ugartworks.agogotts.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.MediaMetadata;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.RandomAccessFile;

public final class PlaybackService extends Service {
    public static final String ACTION_PLAY = "com.ugartworks.agogotts.PLAY";
    public static final String ACTION_TOGGLE = "com.ugartworks.agogotts.TOGGLE";
    public static final String ACTION_STOP = "com.ugartworks.agogotts.STOP";
    public static final String ACTION_SEEK = "com.ugartworks.agogotts.SEEK";
    public static final String ACTION_SPEED = "com.ugartworks.agogotts.SPEED";
    public static final String ACTION_QUERY = "com.ugartworks.agogotts.QUERY";
    public static final String BROADCAST_STATE = "com.ugartworks.agogotts.PLAYBACK_STATE";
    public static final String EXTRA_PATH = "path";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_POSITION = "position";
    public static final String EXTRA_DURATION = "duration";
    public static final String EXTRA_PLAYING = "playing";
    public static final String EXTRA_ACTIVE = "active";
    public static final String EXTRA_AMPLITUDE = "amplitude";
    public static final String EXTRA_SPEED = "speed";

    private static final String CHANNEL_ID = "agogo_audio_playback";
    private static final int NOTIFICATION_ID = 4107;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private MediaSession mediaSession;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private String currentPath = "";
    private String currentTitle = "agogoTTS audio";
    private boolean prepared;
    private boolean pausedByFocus;
    private float currentSpeed = 1f;
    private RandomAccessFile amplitudeFile;
    private long pcmDataOffset;
    private long pcmDataSize;
    private int pcmSampleRate;
    private int pcmChannels;
    private int pcmBits;
    private int pcmBlockAlign;
    private int pcmFormat;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            publishState();
            if (player != null) handler.postDelayed(this, 650);
        }
    };

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            pausedByFocus = false;
            if (player != null && player.isPlaying()) pausePlayback();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (player != null && player.isPlaying()) {
                pausedByFocus = true;
                pausePlayback();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN && pausedByFocus) {
            pausedByFocus = false;
            resumePlayback();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        createNotificationChannel();
        mediaSession = new MediaSession(this, "agogoTTSPlayback");
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resumePlayback(); }
            @Override public void onPause() { pausePlayback(); }
            @Override public void onStop() { stopPlayback(true); }
            @Override public void onSeekTo(long position) {
                if (player != null && prepared) {
                    player.seekTo((int) Math.max(0, Math.min(position, player.getDuration())));
                    publishState();
                }
            }
        });
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS |
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setActive(true);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_PLAY.equals(action)) {
            String path = intent.getStringExtra(EXTRA_PATH);
            String title = intent.getStringExtra(EXTRA_TITLE);
            if (path != null) startPlayback(path, title);
        } else if (ACTION_TOGGLE.equals(action)) {
            if (player != null && prepared && player.isPlaying()) pausePlayback();
            else resumePlayback();
        } else if (ACTION_SEEK.equals(action)) {
            if (player != null && prepared) {
                player.seekTo(Math.max(0, Math.min(intent.getIntExtra(EXTRA_POSITION, 0), player.getDuration())));
                publishState();
            }
        } else if (ACTION_QUERY.equals(action)) {
            publishState();
            if (player == null) stopSelf();
        } else if (ACTION_SPEED.equals(action)) {
            setPlaybackSpeed(intent.getFloatExtra(EXTRA_SPEED, 1f));
        } else if (ACTION_STOP.equals(action)) {
            stopPlayback(true);
        }
        return START_NOT_STICKY;
    }

    private void startPlayback(String path, String title) {
        File file = new File(path);
        if (!file.isFile()) {
            stopPlayback(true);
            return;
        }
        currentPath = file.getAbsolutePath();
        prepareAmplitudeReader(file);
        currentTitle = title == null || title.trim().isEmpty() ? file.getName() : title;
        prepared = false;
        closeAmplitudeReader();
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
        startForeground(NOTIFICATION_ID, buildNotification(false));
        MediaPlayer next = new MediaPlayer();
        player = next;
        try {
            next.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            next.setWakeMode(this, android.os.PowerManager.PARTIAL_WAKE_LOCK);
            next.setDataSource(this, Uri.fromFile(file));
            next.setOnPreparedListener(mp -> {
                if (player != mp) return;
                prepared = true;
                requestAudioFocus();
                try { mp.setPlaybackParams(new android.media.PlaybackParams().setSpeed(currentSpeed)); }
                catch (Exception ignored) {}
                mp.start();
                updateSessionState();
                updateNotification();
                handler.removeCallbacks(ticker);
                handler.post(ticker);
                publishState();
            });
            next.setOnCompletionListener(mp -> stopPlayback(true));
            next.setOnErrorListener((mp, what, extra) -> {
                stopPlayback(true);
                return true;
            });
            next.prepareAsync();
            updateSessionState();
            publishState();
        } catch (Exception e) {
            stopPlayback(true);
        }
    }

    private void requestAudioFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener(focusListener, handler)
                    .setWillPauseWhenDucked(true).build();
            audioManager.requestAudioFocus(focusRequest);
        } else {
            //noinspection deprecation
            audioManager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
        }
    }

    private void abandonAudioFocus() {
        if (audioManager == null) return;
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null)
            audioManager.abandonAudioFocusRequest(focusRequest);
        else {
            //noinspection deprecation
            audioManager.abandonAudioFocus(focusListener);
        }
    }

    private void setPlaybackSpeed(float speed) {
        currentSpeed = Math.max(0.5f, Math.min(2f, speed));
        if (player != null && prepared) {
            try { player.setPlaybackParams(new android.media.PlaybackParams().setSpeed(currentSpeed)); }
            catch (Exception ignored) {}
        }
        publishState();
    }

    private void pausePlayback() {
        if (player != null && prepared && player.isPlaying()) {
            player.pause();
            updateSessionState();
            updateNotification();
            publishState();
        }
    }

    private void resumePlayback() {
        if (player != null && prepared && !player.isPlaying()) {
            requestAudioFocus();
            player.start();
            updateSessionState();
            updateNotification();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
            publishState();
        }
    }

    private void stopPlayback(boolean stopService) {
        handler.removeCallbacks(ticker);
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) {}
            player.release();
            player = null;
        }
        prepared = false;
        closeAmplitudeReader();
        abandonAudioFocus();
        if (mediaSession != null) {
            mediaSession.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_STOPPED, 0, 0f).build());
        }
        stopForeground(true);
        publishState();
        if (stopService) stopSelf();
    }

    private void updateSessionState() {
        if (mediaSession == null) return;
        int state = player == null || !prepared ? PlaybackState.STATE_BUFFERING :
                player.isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long position = player == null || !prepared ? 0 : player.getCurrentPosition();
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE |
                        PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP |
                        PlaybackState.ACTION_SEEK_TO)
                .setState(state, position, currentSpeed)
                .build());
        mediaSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "agogoTTS · Mawu a Chichewa")
                .putLong(MediaMetadata.METADATA_KEY_DURATION,
                        player != null && prepared ? player.getDuration() : 0).build());
    }

    private Notification buildNotification(boolean playing) {
        Intent toggle = new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE);
        Intent stop = new Intent(this, PlaybackService.class).setAction(ACTION_STOP);
        PendingIntent togglePending = PendingIntent.getService(this, 1, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stopPending = PendingIntent.getService(this, 2, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent openApp = new Intent(this, MainActivity.class);
        PendingIntent contentPending = PendingIntent.getActivity(this, 3, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID) : new Notification.Builder(this);
        builder.setSmallIcon(R.drawable.ic_launcher_bee)
                .setContentTitle(currentTitle)
                .setContentText("agogoTTS · Mawu a Chichewa")
                .setContentIntent(contentPending)
                .setOnlyAlertOnce(true)
                .setOngoing(player != null)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,
                                playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play),
                        playing ? "Pause" : "Play", togglePending).build())
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,
                                android.R.drawable.ic_menu_close_clear_cancel),
                        "Stop", stopPending).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1));
        return builder.build();
    }

    private void updateNotification() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (manager != null) manager.notify(NOTIFICATION_ID,
                buildNotification(player != null && prepared && player.isPlaying()));
    }

    private void publishState() {
        Intent state = new Intent(BROADCAST_STATE);
        state.setPackage(getPackageName());
        boolean active = player != null;
        int position = active && prepared ? player.getCurrentPosition() : 0;
        int duration = active && prepared ? player.getDuration() : 0;
        boolean playing = active && prepared && player.isPlaying();
        state.putExtra(EXTRA_PATH, currentPath);
        state.putExtra(EXTRA_TITLE, currentTitle);
        state.putExtra(EXTRA_POSITION, position);
        state.putExtra(EXTRA_DURATION, duration);
        state.putExtra(EXTRA_PLAYING, playing);
        state.putExtra(EXTRA_ACTIVE, active);
        state.putExtra(EXTRA_AMPLITUDE, playing ? computeAmplitude(position) : 0f);
        state.putExtra(EXTRA_SPEED, currentSpeed);
        sendBroadcast(state);
        updateSessionState();
    }

    private void prepareAmplitudeReader(File file) {
        closeAmplitudeReader();
        try {
            RandomAccessFile input = new RandomAccessFile(file, "r");
            if (input.length() < 44) { input.close(); return; }
            byte[] header = new byte[12];
            input.readFully(header);
            if (!ascii(header, 0, "RIFF") || !ascii(header, 8, "WAVE")) {
                input.close();
                return;
            }
            pcmFormat = 0;
            pcmChannels = 0;
            pcmSampleRate = 0;
            pcmBits = 0;
            pcmBlockAlign = 0;
            pcmDataOffset = -1;
            pcmDataSize = 0;
            while (input.getFilePointer() + 8 <= input.length()) {
                byte[] chunk = new byte[4];
                input.readFully(chunk);
                long size = readUInt32LE(input);
                long start = input.getFilePointer();
                if (ascii(chunk, 0, "fmt ") && size >= 16) {
                    pcmFormat = readUInt16LE(input);
                    pcmChannels = readUInt16LE(input);
                    pcmSampleRate = (int) readUInt32LE(input);
                    readUInt32LE(input); // byte rate
                    pcmBlockAlign = readUInt16LE(input);
                    pcmBits = readUInt16LE(input);
                } else if (ascii(chunk, 0, "data")) {
                    pcmDataOffset = start;
                    pcmDataSize = size;
                    break;
                }
                input.seek(Math.min(input.length(), start + size + (size & 1)));
            }
            if (pcmFormat == 1 && pcmChannels > 0 && pcmSampleRate > 0 &&
                    pcmBits == 16 && pcmBlockAlign >= pcmChannels * 2 && pcmDataOffset >= 0) {
                amplitudeFile = input;
            } else {
                input.close();
            }
        } catch (Exception ignored) {
            closeAmplitudeReader();
        }
    }

    private float computeAmplitude(int positionMs) {
        if (amplitudeFile == null || pcmSampleRate <= 0 || pcmBlockAlign <= 0) return 0f;
        try {
            long frame = (long) positionMs * pcmSampleRate / 1000L;
            long offset = pcmDataOffset + frame * pcmBlockAlign;
            if (offset < pcmDataOffset || offset >= pcmDataOffset + pcmDataSize) return 0f;
            int frames = Math.max(1, pcmSampleRate / 25);
            int bytesToRead = (int) Math.min((long) frames * pcmBlockAlign,
                    pcmDataOffset + pcmDataSize - offset);
            bytesToRead -= bytesToRead % 2;
            if (bytesToRead <= 0) return 0f;
            byte[] samples = new byte[bytesToRead];
            amplitudeFile.seek(offset);
            amplitudeFile.readFully(samples);
            double sum = 0d;
            int count = 0;
            for (int i = 0; i + 1 < samples.length; i += 2) {
                short sample = (short) ((samples[i] & 0xff) | (samples[i + 1] << 8));
                double normalized = sample / 32768d;
                sum += normalized * normalized;
                count++;
            }
            if (count == 0) return 0f;
            return (float) Math.min(1d, Math.sqrt(sum / count) * 2.6d);
        } catch (Exception ignored) {
            return 0f;
        }
    }

    private void closeAmplitudeReader() {
        if (amplitudeFile != null) {
            try { amplitudeFile.close(); } catch (Exception ignored) {}
            amplitudeFile = null;
        }
    }

    private static boolean ascii(byte[] value, int offset, String expected) {
        if (value.length < offset + expected.length()) return false;
        for (int i = 0; i < expected.length(); i++)
            if (value[offset + i] != (byte) expected.charAt(i)) return false;
        return true;
    }

    private static int readUInt16LE(RandomAccessFile input) throws Exception {
        int a = input.read();
        int b = input.read();
        if (a < 0 || b < 0) throw new java.io.EOFException();
        return a | (b << 8);
    }

    private static long readUInt32LE(RandomAccessFile input) throws Exception {
        long a = readUInt16LE(input);
        long b = readUInt16LE(input);
        return a | (b << 16);
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                    "agogoTTS audio playback", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Playback controls for saved Chichewa speech");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Playback intentionally continues when the app is swiped away.
        super.onTaskRemoved(rootIntent);
    }

    @Nullable @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        stopPlayback(false);
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        super.onDestroy();
    }
}
