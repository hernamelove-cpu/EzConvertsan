package com.tech.ezconvert.ui;

import android.app.Activity;
import android.net.Uri;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.ReturnCode;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.tech.ezconvert.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Lossless joining (with reorder and compatibility check) and adding external tracks. */
final class JoinTools {

    static void addExternal(Activity activity, List<Uri> files) {
        if (files.size() != 1) {
            toast(activity, "Select just one video first");
            return;
        }
        ((ComponentActivity) activity).getActivityResultRegistry().register("add_external",
                new ActivityResultContracts.OpenDocument(), extra -> {
                    if (extra == null) return;
                    EditText delay = new EditText(activity);
                    delay.setHint("Delay in seconds, e.g. 0.5 or -0.5 (blank = none)");
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle("Sync delay")
                            .setView(delay)
                            .setPositiveButton("Next", (d, w) -> {
                                String offset = delay.getText().toString().trim();
                                if (!offset.matches("-?\\d+(\\.\\d+)?")) offset = "0";
                                HomeTools.open(activity, Arrays.asList(files.get(0), extra),
                                        "-i %INPUT_1% -itsoffset " + offset + " -i %INPUT_2% "
                                                + "-map 0 -map 1:a? -map 1:s? -c copy %OUTPUT_1%",
                                        "{{name}}_added.mkv");
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                }).launch(new String[]{"*/*"});
    }

    static void join(Activity activity, List<Uri> files) {
        if (files.size() < 2) {
            toast(activity, "Select 2 or more videos first");
            return;
        }
        order(activity, files, "Check files", ordered -> check(activity, ordered));
    }

    /** Shows the reorder list, then hands over the chosen order. */
    static void order(Activity activity, List<Uri> files, String next,
                      java.util.function.Consumer<List<Uri>> done) {
        List<Uri> ordered = new ArrayList<>(files);
        // Natural order, so Part 2 comes before Part 10
        Collections.sort(ordered, (a, b) -> key(activity, a).compareTo(key(activity, b)));
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(48, 16, 48, 0);
        draw(activity, list, ordered);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Join order")
                .setView(scroll)
                .setPositiveButton(next, (d, w) -> done.accept(ordered))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String key(Activity activity, Uri uri) {
        String name = String.valueOf(FileUtils.getDisplayName(activity, uri)).toLowerCase();
        // Pads every number with zeros so that text order matches number order
        return name.replaceAll("(\\d+)", "0000000000$1").replaceAll("0*(\\d{10})", "$1");
    }

    private static void draw(Activity activity, LinearLayout list, List<Uri> files) {
        list.removeAllViews();
        for (int i = 0; i < files.size(); i++) {
            int index = i;
            TextView name = new TextView(activity);
            name.setText((i + 1) + ". " + FileUtils.getDisplayName(activity, files.get(i)));
            list.addView(name);
            LinearLayout buttons = new LinearLayout(activity);
            for (int step : new int[]{-1, 1}) {
                MaterialButton move = new MaterialButton(activity);
                move.setText(step < 0 ? "▲ Up" : "▼ Down");
                move.setEnabled(index + step >= 0 && index + step < files.size());
                move.setOnClickListener(v -> {
                    Collections.swap(files, index, index + step);
                    draw(activity, list, files);
                });
                buttons.addView(move);
            }
            list.addView(buttons);
        }
    }

    private static String input(Activity activity, Uri uri) {
        return "content".equals(uri.getScheme())
                ? FFmpegKitConfig.getSafParameterForRead(activity, uri) : uri.getPath();
    }

    private static void check(Activity activity, List<Uri> files) {
        toast(activity, "Checking files…");
        new Thread(() -> {
            StringBuilder problems = new StringBuilder();
            StringBuilder chapters = new StringBuilder(";FFMETADATA1\n");
            String first = null;
            long start = 0;
            for (int i = 0; i < files.size(); i++) {
                String name = FileUtils.getDisplayName(activity, files.get(i));
                try {
                    JSONObject info = new JSONObject(FFprobeKit.executeWithArguments(new String[]{
                            "-v", "quiet", "-print_format", "json", "-show_streams", "-show_format",
                            input(activity, files.get(i))}).getOutput());
                    JSONArray streams = info.getJSONArray("streams");
                    StringBuilder layout = new StringBuilder();
                    for (int s = 0; s < streams.length(); s++) {
                        JSONObject x = streams.getJSONObject(s);
                        layout.append(x.optString("codec_type")).append(' ')
                                .append(x.optString("codec_name")).append(' ')
                                .append(x.optString("width")).append('x').append(x.optString("height"))
                                .append(' ').append(x.optString("r_frame_rate")).append(' ')
                                .append(x.optString("channels")).append(' ')
                                .append(x.optString("sample_rate")).append('\n');
                    }
                    if (first == null) first = layout.toString();
                    else if (!first.equals(layout.toString())) {
                        problems.append("• ").append(name).append(" differs from the first file\n");
                    }
                    long length = Math.round(info.getJSONObject("format").getDouble("duration") * 1000);
                    chapters.append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=").append(start)
                            .append("\nEND=").append(start + length)
                            .append("\ntitle=Part ").append(i + 1).append('\n');
                    start += length;
                } catch (Exception e) {
                    problems.append("• Could not read ").append(name).append('\n');
                }
            }
            activity.runOnUiThread(() -> new MaterialAlertDialogBuilder(activity)
                    .setTitle(problems.length() == 0 ? "All files match" : "Files do not match")
                    .setMessage(problems.length() == 0
                            ? "They can be joined without quality loss."
                            : problems + "\nJoining may fail or play wrongly.")
                    .setPositiveButton(problems.length() == 0 ? "Join" : "Join anyway",
                            (d, w) -> save(activity, files, chapters.toString()))
                    .setNegativeButton("Cancel", null)
                    .show());
        }).start();
    }

    private static void save(Activity activity, List<Uri> files, String chapters) {
        ((ComponentActivity) activity).getActivityResultRegistry().register("join_output",
                new ActivityResultContracts.CreateDocument("video/x-matroska"), output -> {
                    if (output != null) run(activity, files, chapters, output);
                }).launch("joined.mkv");
    }

    private static void run(Activity activity, List<Uri> files, String chapters, Uri output) {
        try {
            File list = new File(activity.getCacheDir(), "join.txt");
            try (FileWriter writer = new FileWriter(list)) {
                for (Uri uri : files) {
                    writer.write("file '" + input(activity, uri).replace("'", "'\\''") + "'\n");
                }
            }
            File marks = new File(activity.getCacheDir(), "chapters.txt");
            try (FileWriter writer = new FileWriter(marks)) {
                writer.write(chapters);
            }
            String[] command = {"-y", "-f", "concat", "-safe", "0",
                    "-protocol_whitelist", "file,saf,crypto,data", "-i", list.getPath(),
                    "-i", marks.getPath(), "-map", "0", "-map_chapters", "1", "-c", "copy",
                    FFmpegKitConfig.getSafParameterForWrite(activity, output)};
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            AlertDialog busy = new MaterialAlertDialogBuilder(activity)
                    .setTitle("Joining…")
                    .setMessage("Keep the app open until this finishes.")
                    .setCancelable(false)
                    .setNegativeButton("Cancel", (d, w) -> FFmpegKit.cancel())
                    .show();
            FFmpegKit.executeWithArgumentsAsync(command, (FFmpegSession session) ->
                    activity.runOnUiThread(() -> {
                        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        busy.dismiss();
                        boolean ok = ReturnCode.isSuccess(session.getReturnCode());
                        String log = String.valueOf(session.getAllLogsAsString());
                        new MaterialAlertDialogBuilder(activity)
                                .setTitle(ok ? "Joined" : "Join did not finish")
                                .setMessage(ok ? "Saved to the place you chose."
                                        : log.substring(Math.max(0, log.length() - 1200)))
                                .setPositiveButton("OK", null)
                                .show();
                    }));
        } catch (Exception e) {
            toast(activity, "Could not start: " + e.getMessage());
        }
    }

    private static void toast(Activity activity, String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
