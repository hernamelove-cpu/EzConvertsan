package com.tech.ezconvert.ui;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipDrawable;
import com.google.android.material.chip.ChipGroup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Reads a file's audio and subtitle tracks and turns the user's choices into FFmpeg arguments. */
public final class TrackPicker {
    public interface Result { void onCommand(String command); }

    private static final String[] AUDIO = {"Keep", "Remove", "Opus", "AAC", "AC3", "EAC3"};
    private static final String[] CODECS = {"copy", "", "libopus", "aac", "ac3", "eac3"};
    private static final String[] SUBS = {"Keep", "Remove"};
    private static final String[] RATES = {"Auto", "96k", "128k", "192k", "256k", "384k", "640k"};
    private static final String[] LAYOUT_NAMES = {"Same", "Mono", "Stereo", "5.1", "7.1"};
    private static final String[] LAYOUTS = {"", "mono", "stereo", "5.1", "7.1"};
    private static final int[] LAYOUT_CHANNELS = {0, 1, 2, 6, 8};

    private static final class Row {
        JSONObject stream;
        ChipGroup action;
        ChipGroup rate;
        ChipGroup layout;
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

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private static TextView text(Context context, String value, int appearance) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextAppearance(appearance);
        view.setPadding(0, dp(context, 6), 0, dp(context, 2));
        return view;
    }

    private static ChipGroup chips(Context context, String[] names) {
        ChipGroup group = new ChipGroup(context);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        for (String name : names) {
            Chip chip = new Chip(context);
            chip.setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0,
                    com.google.android.material.R.style.Widget_Material3_Chip_Filter));
            chip.setId(View.generateViewId());
            chip.setText(name);
            chip.setCheckable(true);
            group.addView(chip);
        }
        group.check(group.getChildAt(0).getId());
        return group;
    }

    private static int selected(ChipGroup group) {
        return group.indexOfChild(group.findViewById(group.getCheckedChipId()));
    }

    private static String describe(JSONObject stream, boolean audio) {
        String info = stream.optString("codec_name").toUpperCase(Locale.ROOT);
        if (!audio) return info;
        int channels = stream.optInt("channels");
        String layout = channels == 1 ? "Mono" : channels == 2 ? "Stereo"
                : channels == 6 ? "5.1" : channels == 8 ? "7.1" : channels + " ch";
        return info + "  •  " + layout;
    }

    private static String name(JSONObject stream) {
        JSONObject tags = stream.optJSONObject("tags");
        String code = tags == null ? "" : tags.optString("language");
        String title = tags == null ? "" : tags.optString("title");
        String language = code.isEmpty() || "und".equals(code)
                ? "Unknown language" : new Locale(code).getDisplayLanguage(Locale.ENGLISH);
        return title.isEmpty() ? language : language + " — " + title;
    }

    private static void choose(Activity activity, JSONArray streams, Result result) {
        if (activity.isFinishing()) return;
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(activity, 16), 0, dp(activity, 16), dp(activity, 8));
        List<Row> rows = new ArrayList<>();
        for (String type : new String[]{"audio", "subtitle"}) {
            boolean audio = "audio".equals(type);
            boolean headed = false;
            for (int i = 0; i < streams.length(); i++) {
                JSONObject stream = streams.optJSONObject(i);
                if (!type.equals(stream.optString("codec_type"))) continue;
                if (!headed) {
                    list.addView(text(activity, audio ? "Audio" : "Subtitles",
                            com.google.android.material.R.style.TextAppearance_Material3_TitleMedium));
                    headed = true;
                }
                rows.add(card(activity, list, stream, audio));
            }
        }
        if (rows.isEmpty()) {
            list.addView(text(activity, "No audio or subtitle tracks found",
                    com.google.android.material.R.style.TextAppearance_Material3_BodyLarge));
        }

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(activity, "Tracks",
                com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall);
        title.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 4));
        root.addView(title);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        // Weight 1 keeps the button pinned to the bottom while the cards scroll
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        MaterialButton make = new MaterialButton(activity);
        make.setText("Make command");
        make.setOnClickListener(v -> {
            sheet.dismiss();
            result.onCommand(build(rows));
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, dp(activity, 56));
        params.setMargins(dp(activity, 16), dp(activity, 8), dp(activity, 16), dp(activity, 16));
        root.addView(make, params);

        sheet.setContentView(root, new ViewGroup.LayoutParams(-1,
                (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.85f)));
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        // Dragging inside the list should scroll it, not close the sheet
        sheet.getBehavior().setDraggable(false);
        sheet.show();
    }

    private static Row card(Activity activity, LinearLayout list, JSONObject stream, boolean audio) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setRadius(dp(activity, 20));
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        card.addView(body);
        TextView heading = text(activity, name(stream),
                com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        body.addView(heading);
        body.addView(text(activity, describe(stream, audio),
                com.google.android.material.R.style.TextAppearance_Material3_BodySmall));

        Row row = new Row();
        row.stream = stream;
        row.action = chips(activity, audio ? AUDIO : SUBS);
        body.addView(row.action);

        LinearLayout options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setVisibility(View.GONE);
        if (audio) {
            int label = com.google.android.material.R.style.TextAppearance_Material3_LabelLarge;
            row.rate = chips(activity, RATES);
            row.layout = chips(activity, LAYOUT_NAMES);
            options.addView(text(activity, "Bitrate", label));
            options.addView(row.rate);
            options.addView(text(activity, "Channels", label));
            options.addView(row.layout);
            body.addView(options);
        }
        row.action.setOnCheckedStateChangeListener((group, ids) -> {
            int choice = selected(group);
            // Bitrate and channels only matter when converting
            options.setVisibility(choice > 1 ? View.VISIBLE : View.GONE);
            body.setAlpha(choice == 1 ? 0.5f : 1f);
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(activity, 5), 0, dp(activity, 5));
        list.addView(card, params);
        return row;
    }

    private static String build(List<Row> rows) {
        StringBuilder maps = new StringBuilder("-i %INPUT% -map 0:v?");
        StringBuilder codecs = new StringBuilder(" -map 0:t? -map_chapters 0 -c copy");
        int audio = 0;
        int subtitle = 0;
        for (Row row : rows) {
            int choice = selected(row.action);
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
            int layout = selected(row.layout);
            if (choice > 1) {
                int channels = layout > 0 ? LAYOUT_CHANNELS[layout] : row.stream.optInt("channels", 2);
                String target = LAYOUTS[layout];
                // AC3 and EAC3 encoders stop at 5.1
                if (choice >= 4 && channels > 6) {
                    channels = 6;
                    target = "5.1";
                }
                String rate = selected(row.rate) > 0
                        ? RATES[selected(row.rate)]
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
