package com.tech.ezconvert.ui;

import android.app.Activity;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.widget.EditText;
import android.widget.Toast;

import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.tech.ezconvert.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dry run report for batch jobs, and tidy episode file names. */
final class EpisodeTools {

    /** Finds S01E04, s1.e4 or 1x04; group 1 is the show name before it. */
    private static final Pattern EPISODE = Pattern.compile(
            "(?i)^(.*?)[ ._\\-\\[(]*(?:s(\\d{1,2})[ ._-]?e(\\d{1,3})|\\b(\\d{1,2})x(\\d{2,3})\\b)");

    static void dryRun(Activity activity, List<Uri> files, String command, Runnable proceed) {
        Toast.makeText(activity, "Preparing report…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            StringBuilder report = new StringBuilder();
            int warnings = 0;
            String[] tokens = FFmpegKitConfig.parseArguments(command);
            for (Uri uri : files) {
                report.append(FileUtils.getDisplayName(activity, uri)).append('\n');
                try {
                    String path = "content".equals(uri.getScheme())
                            ? FFmpegKitConfig.getSafParameterForRead(activity, uri) : uri.getPath();
                    JSONArray streams = new JSONObject(FFprobeKit.executeWithArguments(new String[]{
                            "-v", "quiet", "-print_format", "json", "-show_streams", path}).getOutput())
                            .getJSONArray("streams");
                    List<String> keep = new ArrayList<>();
                    List<String> remove = new ArrayList<>();
                    boolean hadAudio = false;
                    boolean keptAudio = false;
                    for (int i = 0; i < streams.length(); i++) {
                        JSONObject stream = streams.getJSONObject(i);
                        String type = stream.optString("codec_type");
                        if (!"audio".equals(type) && !"subtitle".equals(type)) continue;
                        JSONObject tags = stream.optJSONObject("tags");
                        String language = tags == null ? "" : tags.optString("language");
                        boolean kept = kept(tokens, type.substring(0, 1), language);
                        String label = type + " " + (language.isEmpty() ? "unlabelled" : language)
                                + " (" + stream.optString("codec_name") + ")";
                        (kept ? keep : remove).add(label);
                        if ("audio".equals(type)) {
                            hadAudio = true;
                            keptAudio |= kept;
                        }
                    }
                    report.append("  Keep: ").append(keep.isEmpty() ? "-" : String.join(", ", keep))
                            .append("\n  Remove: ")
                            .append(remove.isEmpty() ? "-" : String.join(", ", remove)).append('\n');
                    if (hadAudio && !keptAudio) {
                        report.append("  ⚠ NO AUDIO would be left\n");
                        warnings++;
                    }
                } catch (Exception e) {
                    report.append("  ⚠ Could not read this file\n");
                    warnings++;
                }
                report.append('\n');
            }
            StringBuilder summary = new StringBuilder("Video is copied unchanged.\n");
            boolean converting = false;
            for (int i = 0; i + 1 < tokens.length; i++) {
                if ("-c:a".equals(tokens[i])) {
                    summary.append("Kept audio becomes ").append(tokens[i + 1].replace("lib", ""));
                    converting = true;
                }
                if ("-b:a".equals(tokens[i])) summary.append(" at ").append(tokens[i + 1]);
                if ("-map_chapters".equals(tokens[i])) summary.append("\nChapters are removed");
            }
            if (!converting) summary.append("Audio is not converted");
            String text = summary + "\n\n" + report;
            String title = warnings == 0 ? "Dry run: looks fine" : "Dry run: " + warnings + " warning(s)";
            activity.runOnUiThread(() -> new MaterialAlertDialogBuilder(activity)
                    .setTitle(title)
                    .setMessage(text)
                    .setPositiveButton("Continue", (d, w) -> proceed.run())
                    .setNegativeButton("Cancel", null)
                    .show());
        }).start();
    }

    /** Applies the command's -map options, in order, to one audio or subtitle track. */
    private static boolean kept(String[] tokens, String type, String language) {
        boolean kept = false;
        for (int i = 0; i + 1 < tokens.length; i++) {
            if (!"-map".equals(tokens[i])) continue;
            String map = tokens[i + 1].replace("?", "");
            boolean negative = map.startsWith("-");
            if (negative) map = map.substring(1);
            String[] parts = map.split(":");
            boolean matches = parts.length == 1
                    || (parts[1].equals(type) && (parts.length == 2
                    || (parts.length == 4 && parts[3].equals(language))));
            if (matches) kept = !negative;
        }
        return kept;
    }

    static void rename(Activity activity, List<Uri> files) {
        if (files.isEmpty()) {
            Toast.makeText(activity, "Select your video files first", Toast.LENGTH_SHORT).show();
            return;
        }
        String guess = "";
        for (Uri uri : files) {
            Matcher m = EPISODE.matcher(String.valueOf(FileUtils.getDisplayName(activity, uri)));
            if (m.find()) {
                guess = m.group(1).replaceAll("[._]+", " ").trim();
                break;
            }
        }
        EditText show = new EditText(activity);
        show.setText(guess);
        show.setHint("Show name");
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Show name")
                .setView(show)
                .setPositiveButton("Preview", (d, w) -> preview(activity, files,
                        show.getText().toString().replaceAll("[\\\\/:*?\"<>|]", "").trim()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void preview(Activity activity, List<Uri> files, String show) {
        Map<Uri, String> names = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder();
        for (Uri uri : files) {
            String old = String.valueOf(FileUtils.getDisplayName(activity, uri));
            Matcher m = EPISODE.matcher(old);
            String name = null;
            if (m.find()) {
                int season = Integer.parseInt(m.group(2) != null ? m.group(2) : m.group(4));
                int episode = Integer.parseInt(m.group(3) != null ? m.group(3) : m.group(5));
                int dot = old.lastIndexOf('.');
                name = (show + String.format(Locale.ROOT, " S%02dE%02d", season, episode)).trim()
                        + (dot > 0 ? old.substring(dot) : "");
            }
            // Two files must never get the same name
            if (name == null || name.equals(old) || names.containsValue(name)) {
                text.append("Skipped: ").append(old).append("\n\n");
            } else {
                names.put(uri, name);
                text.append(old).append("\n→ ").append(name).append("\n\n");
            }
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Rename " + names.size() + " file(s)?")
                .setMessage(text)
                .setPositiveButton("Rename", (d, w) -> apply(activity, names))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void apply(Activity activity, Map<Uri, String> names) {
        int done = 0;
        for (Map.Entry<Uri, String> entry : names.entrySet()) {
            Uri uri = entry.getKey();
            try {
                if ("content".equals(uri.getScheme())) {
                    if (DocumentsContract.renameDocument(activity.getContentResolver(),
                            uri, entry.getValue()) != null) done++;
                } else {
                    File from = new File(uri.getPath());
                    File to = new File(from.getParentFile(), entry.getValue());
                    if (!to.exists() && from.renameTo(to)) done++;
                }
            } catch (Exception ignored) {
                // Counted as not renamed; some sources do not allow renaming
            }
        }
        new MaterialAlertDialogBuilder(activity)
                .setMessage("Renamed " + done + " of " + names.size()
                        + ". Select the files again before converting them.")
                .setPositiveButton("OK", null)
                .show();
    }
}
