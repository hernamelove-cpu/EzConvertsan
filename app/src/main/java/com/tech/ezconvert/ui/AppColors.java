package com.tech.ezconvert.ui;

import android.app.Activity;
import android.content.Context;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.DynamicColorsOptions;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** The user's chosen accent colour, turned into a full Material 3 palette (Android 12 and newer). */
public final class AppColors {
    private static final String[] NAMES =
            {"Default", "Red", "Pink", "Purple", "Blue", "Teal", "Green", "Orange"};
    private static final int[] COLORS = {0, 0xFFD32F2F, 0xFFE91E63, 0xFF7B1FA2,
            0xFF1976D2, 0xFF00897B, 0xFF388E3C, 0xFFF57C00};

    private static int saved(Context context) {
        return context.getSharedPreferences("app_colors", Context.MODE_PRIVATE).getInt("color", 0);
    }

    static void apply(Activity activity) {
        int color = saved(activity);
        if (color == 0) return;
        DynamicColors.applyToActivityIfAvailable(activity,
                new DynamicColorsOptions.Builder().setContentBasedSource(color).build());
    }

    public static void choose(Activity activity) {
        if (!DynamicColors.isDynamicColorAvailable()) {
            android.widget.Toast.makeText(activity, "Colours need Android 12 or newer",
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        int checked = 0;
        for (int i = 0; i < COLORS.length; i++) {
            if (COLORS[i] == saved(activity)) checked = i;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle("App colour")
                .setSingleChoiceItems(NAMES, checked, (dialog, which) -> {
                    activity.getSharedPreferences("app_colors", Context.MODE_PRIVATE)
                            .edit().putInt("color", COLORS[which]).apply();
                    dialog.dismiss();
                    activity.recreate();
                })
                .show();
    }
}
