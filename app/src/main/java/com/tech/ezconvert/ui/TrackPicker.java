package com.tech.ezconvert.ui;

import android.app.Activity;
import android.net.Uri;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Reads a file's audio and subtitle tracks and turns the user's choices into FFmpeg arguments. */
public final class TrackPicker {
    public interface Result { void onCommand(String command); }

    private static final String[] AUDIO = {"Keep", "Remove", "Opus", "AAC", "AC3", "EAC3"};
    private static final String[] CODECS = {"copy", "", "libopus", "aac", "ac3", "eac3"};
    private static final String[] SUBS = {"Keep", "Remove"};
    private static final String[] RATES = {"Auto", "96k", "128k", "192k", "256k", "384k", "640k"};

    private static final String[] LAYOUT_NAMES = {"Same channels", "Mono", "Stereo", "5.1", "7.1"};
    private static final String[] LAYOUTS = {"", "mono", "stereo", "5.1", "7.1"};
    private static final int[] LAYOUT_CHANNELS = {0, 1, 2, 6, 8};

    private static final class Row {
        Spinner layout;
        JSONObject stream;
        Spinner action;
        Spinner rate;
    }

    public static void show(Activity activity, String uri, Result result) {
        Toast.makeText(activity, "Reading tracks…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Uri parsed = Uri.parse(uri);
                String path = "content".equals(parsed.getScheme())
                        ? FFmpegKitConfig.getSafParameterForRead(activity, parsed)
                        : parsed.getPath();
                String json = FFprobeKit.executeWithArguments(new String[]{
                        "-v", "quiet", "-print_format", "json", "-show_streams", path}).getOutput();
                JSONArray streams = new JSONObject(json).getJSONArray("streams");
                activity.runOnUiThread(() -> choose(activity, streams, result));
            } catch (Exception e) {
                activity.runOnUiThread(() -> Toast.makeText(activity,
                        "Could not read tracks: " + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private static Spinner spinner(Activity activity, String[] items) {
        Spinner spinner = new Spinner(activity);
        spinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, items));
        return spinner;
    }

    private static void choose(Activity activity, JSONArray streams, Result result) {
        if (activity.isFinishing()) return;
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        list.setPadding(pad, pad / 2, pad, 0);
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < streams.length(); i++) {
            JSONObject s = streams.optJSONObject(i);
            String type = s.optString("codec_type");
            boolean audio = "audio".equals(type);
            if (!audio && !"subtitle".equals(type)) continue;
            JSONObject tags = s.optJSONObject("tags");
            String label = (audio ? "Audio" : "Subtitle") + " #" + s.optInt("index")
                    + "  " + (tags == null ? "" : tags.optString("language") + " " + tags.optString("title"))
                    + "\n" + s.optString("codec_name")
                    + (audio ? ", " + s.optInt("channels") + " channels" : "");
            TextView text = new TextView(activity);
            text.setText(label);
            list.addView(text);
            Row row = new Row();
            row.stream = s;
            row.action = spinner(activity, audio ? AUDIO : SUBS);
            list.addView(row.action);
            if (audio) {
                row.rate = spinner(activity, RATES);
                row.layout = spinner(activity, LAYOUT_NAMES);
                list.addView(row.rate);
                list.addView(row.layout);
            }
            rows.add(row);
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Pick tracks")
                .setView(scroll)
                .setPositiveButton("Make command", (d, w) -> result.onCommand(build(rows)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String build(List<Row> rows) {
        StringBuilder maps = new StringBuilder("-i %INPUT% -map 0:v?");
        StringBuilder codecs = new StringBuilder(" -map 0:t? -map_chapters 0 -c copy");
        int audio = 0;
        int subtitle = 0;
        for (Row row : rows) {
            int choice = row.action.getSelectedItemPosition();
            if (choice == 1) continue;
            maps.append(" -map 0:").append(row.stream.optInt("index"));
            if (row.rate == null) {
                // MP4 text subtitles cannot be copied into MKV, so they become SRT
                if ("mov_text".equals(row.stream.optString("codec_name"))) {
                    codecs.append(" -c:s:").append(subtitle).append(" srt");
                }
                subtitle++;
                continue;
            }
            int layout = row.layout.getSelectedItemPosition();
            // Changing channels needs re-encoding, so "Keep" converts with the same codec family
            if (choice == 0 && layout > 0) {
                String codec = row.stream.optString("codec_name");
                choice = "eac3".equals(codec) ? 5 : "ac3".equals(codec) ? 4 : "opus".equals(codec) ? 2 : 3;
            }
            if (choice > 1) {
                int channels = layout > 0 ? LAYOUT_CHANNELS[layout] : row.stream.optInt("channels", 2);
                String target = LAYOUTS[layout];
                // AC3 and EAC3 encoders stop at 5.1
                if (choice >= 4 && channels > 6) {
                    channels = 6;
                    target = "5.1";
                }
                String rate = row.rate.getSelectedItemPosition() > 0
                        ? (String) row.rate.getSelectedItem()
                        : channels > 2 ? (choice <= 3 ? "256k" : "448k") : (choice <= 3 ? "128k" : "192k");
                codecs.append(" -c:a:").append(audio).append(' ').append(CODECS[choice])
                        .append(" -b:a:").append(audio).append(' ').append(rate);
                // Opus rejects some surround layouts such as 5.1(side)
                if (target.isEmpty() && choice == 2) target = "7.1|5.1|stereo|mono";
                if (!target.isEmpty()) {
                    codecs.append(" -filter:a:").append(audio)
                            .append(" \"aformat=channel_layouts=").append(target).append('"');
                }
            }
            audio++;
        }
        return maps.toString() + codecs + " %OUTPUT_1%";
    }
}
