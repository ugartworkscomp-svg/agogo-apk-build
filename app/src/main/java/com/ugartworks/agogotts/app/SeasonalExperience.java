package com.ugartworks.agogotts.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

public final class SeasonalExperience {
    private static final String CHANNEL_ID = "agogo_seasonal_greetings";
    private SeasonalExperience() {}

    public static final class Season {
        public final String key, title, message, accent;
        public Season(String key, String title, String message, String accent) {
            this.key = key; this.title = title; this.message = message; this.accent = accent;
        }
    }

    public static Season currentSeason() {
        Calendar date = Calendar.getInstance(TimeZone.getTimeZone("Africa/Blantyre"), Locale.ROOT);
        int month = date.get(Calendar.MONTH) + 1;
        int day = date.get(Calendar.DAY_OF_MONTH);

        if (month == 12 && day <= 25)
            return new Season("christmas", day == 25 ? "Merry Christmas" : "Christmas season",
                    day == 25 ? "Khrisimasi yabwino! From agogoTTS." : "A little Christmas warmth, with Chichewa at the heart of it.",
                    "christmas");
        if (month == 1 && day == 15)
            return new Season("chilembwe", "John Chilembwe Day",
                    "Remembering John Chilembwe and his contribution to Malawi's history.", "commemorative");
        if (month == 3 && day <= 3)
            return new Season("martyrs", "Martyrs' Day",
                    "Remembering those who gave their lives in the struggle for Malawi.", "commemorative");
        if (month == 7 && day <= 6)
            return new Season("independence", day == 6 ? "Happy Independence Day" : "Independence season",
                    day == 6 ? "Tsiku labwino la ufulu! Celebrating Malawi." : "Celebrating Malawi's journey and identity.", "national");
        if (month == 10 && day >= 10 && day <= 15)
            return new Season("mothers", day == 15 ? "Happy Mother's Day" : "Mother's Day",
                    day == 15 ? "To mothers and mother figures: thank you." : "A moment to appreciate mothers and mother figures.", "floral");
        return null;
    }

    public static void maybeShowNewYearNotification(Context context) {
        Calendar date = Calendar.getInstance(TimeZone.getTimeZone("Africa/Blantyre"), Locale.ROOT);
        if (date.get(Calendar.MONTH) != Calendar.JANUARY || date.get(Calendar.DAY_OF_MONTH) != 1) return;
        if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;

        int year = date.get(Calendar.YEAR);
        String prefs = "agogo_settings";
        if (!context.getSharedPreferences(prefs, Context.MODE_PRIVATE)
                .getBoolean("holiday_greetings_enabled", true)) return;
        if (context.getSharedPreferences(prefs, Context.MODE_PRIVATE).getInt("new_year_notification_year", 0) == year) return;

        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "Seasonal greetings",
                    NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Occasional greetings from agogoTTS");
            manager.createNotificationChannel(channel);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL_ID) : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_launcher_bee)
                .setContentTitle("Happy New Year!")
                .setContentText("Wishing you a wonderful year ahead from agogoTTS.")
                .setAutoCancel(true);
        try {
            manager.notify(6201, builder.build());
            context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit()
                    .putInt("new_year_notification_year", year).apply();
        } catch (SecurityException ignored) {
            // Permission can be granted later; the next foreground visit retries.
        }
    }
}
