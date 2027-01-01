package com.tech.ezconvert.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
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
import com.google.android.material.color.MaterialColors;
import androidx.core.graphics.ColorUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Reads a file's audio and subtitle tracks and turns the user's choices into FFmpeg arguments. */
public final class TrackPicker {
    /** Suggested output name for the last command, such as {{name}}_eng-hin_Opus.mkv */
    static String outputName = "{{name}}_tracks.mkv";

    public interface Result { void onCommand(String command); }

    private static final String[] AUDIO = {"Keep", "Remove", "Opus", "AAC", "AC3", "EAC3"};
    private static final String[] CODECS = {"copy", "", "libopus", "aac", "ac3", "eac3"};
    private static final String[] SUBS = {"Keep", "Remove"};
    private static final String[] RATES = {"Auto", "96k", "128k", "192k", "256k", "384k", "640k"};
    private static final String[] LAYOUT_NAMES = {"Same", "Mono", "Stereo", "5.1", "7.1"};
    private static final String[] LAYOUTS = {"", "mono", "stereo", "5.1", "7.1"};
    private static final int[] LAYOUT_CHANNELS = {0, 1, 2, 6, 8};

    private static final class Row {
        String type;
        JSONObject stream;
        ChipGroup action;
        ChipGroup rate;
        ChipGroup layout;
        CheckBox isDefault;
        CheckBox isForced;
        EditText title;
        EditText language;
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
                        "-v", "quiet", "-print_format", "json", "-show_streams", "-show_chapters", "-show_format", path}).getOutput();
                JSONObject info = new JSONObject(json);
                activity.runOnUiThread(() -> choose(activity, info, result));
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

    /** One line like: AUDIO · eac3 (5.1(side) 48000Hz 192kbps) */
    private static String describe(JSONObject stream, String type, double duration) {
        List<String> details = new ArrayList<>();
        if ("video".equals(type) || "cover".equals(type)) {
            details.add(stream.optInt("width") + "x" + stream.optInt("height"));
            String[] rate = stream.optString("avg_frame_rate").split("/");
            if ("video".equals(type) && rate.length == 2 && !"0".equals(rate[1])) {
                details.add(String.format(Locale.ROOT, "%.2ffps",
                        Double.parseDouble(rate[0]) / Double.parseDouble(rate[1])));
            }
            details.add(stream.optString("pix_fmt"));
        } else if ("audio".equals(type)) {
            details.add(stream.optString("channel_layout", stream.optInt("channels") + " ch"));
            details.add(stream.optString("sample_rate") + "Hz");
        }
        JSONObject tags = stream.optJSONObject("tags");
        long bits = stream.optLong("bit_rate", tags == null ? 0 : tags.optLong("BPS"));
        if (bits > 0) details.add((bits / 1000) + "kbps");
        // MKV files often store exact track sizes; otherwise estimate from bitrate and length
        long bytes = tags == null ? 0 : tags.optLong("NUMBER_OF_BYTES", tags.optLong("NUMBER_OF_BYTES-eng"));
        if (bytes > 0) details.add(size(bytes));
        else if (bits > 0 && duration > 0 && !"cover".equals(type)) {
            details.add("≈" + size((long) (bits / 8.0 * duration)));
        }
        if (tags != null && !tags.optString("filename").isEmpty()) details.add(tags.optString("filename"));
        String info = type.toUpperCase(Locale.ROOT) + " · " + stream.optString("codec_name", "file");
        if (!details.isEmpty()) info += " (" + String.join(" ", details).trim() + ")";
        JSONObject disposition = stream.optJSONObject("disposition");
        if (disposition != null && disposition.optInt("default") == 1) info += "\nDefault";
        return info;
    }

    private static String size(long bytes) {
        if (bytes >= 1L << 30) return String.format(Locale.ROOT, "%.2f GB", bytes / (double) (1L << 30));
        if (bytes >= 1L << 20) return String.format(Locale.ROOT, "%.1f MB", bytes / (double) (1L << 20));
        return Math.max(1, bytes / 1024) + " KB";
    }

    private static String tag(JSONObject stream, String key) {
        JSONObject tags = stream.optJSONObject("tags");
        return tags == null ? "" : tags.optString(key);
    }

    private static boolean flag(JSONObject stream, String key) {
        JSONObject disposition = stream.optJSONObject("disposition");
        return disposition != null && disposition.optInt(key) == 1;
    }

    private static EditText field(Context context, String hint, String value) {
        EditText field = new EditText(context);
        field.setHint(hint);
        field.setText(value);
        field.setSingleLine(true);
        return field;
    }

    private static CheckBox check(Context context, String label, boolean checked) {
        CheckBox box = new CheckBox(context);
        box.setText(label);
        box.setChecked(checked);
        return box;
    }

    private static String time(double seconds) {
        int total = (int) seconds;
        return String.format(Locale.ROOT, "%d:%02d:%02d", total / 3600, total / 60 % 60, total % 60);
    }

    private static String name(JSONObject stream) {
        JSONObject tags = stream.optJSONObject("tags");
        String code = tags == null ? "" : tags.optString("language");
        String title = tags == null ? "" : tags.optString("title");
        String language = code.isEmpty() || "und".equals(code)
                ? "Unknown language" : new Locale(code).getDisplayLanguage(Locale.ENGLISH);
        return title.isEmpty() ? language : language + " — " + title;
    }

    private static void choose(Activity activity, JSONObject info, Result result) {
        if (activity.isFinishing()) return;
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(activity, 16), 0, dp(activity, 16), dp(activity, 8));
        List<Row> rows = new ArrayList<>();
        JSONObject format = info.optJSONObject("format");
        double duration = format == null ? 0 : format.optDouble("duration", 0);
        String total = format == null || format.optLong("size") <= 0 ? "" : " · " + size(format.optLong("size"));
        JSONArray streams = info.optJSONArray("streams");
        if (streams == null) streams = new JSONArray();
        for (String type : new String[]{"video", "audio", "subtitle", "cover", "attachment"}) {
            boolean found = false;
            for (int i = 0; i < streams.length(); i++) {
                JSONObject stream = streams.optJSONObject(i);
                String kind = stream.optString("codec_type");
                JSONObject disposition = stream.optJSONObject("disposition");
                // Embedded cover art appears as a video stream flagged "attached_pic"
                if ("video".equals(kind) && disposition != null
                        && disposition.optInt("attached_pic") == 1) kind = "cover";
                if (!type.equals(kind)) continue;
                rows.add(card(activity, list, stream, type, duration));
                found = true;
            }
            if (!found && "cover".equals(type)) note(activity, list, "cover", "No cover image");
        }
        JSONArray chapters = info.optJSONArray("chapters");
        if (chapters == null || chapters.length() == 0) {
            note(activity, list, "chapter", "No chapters");
        } else {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < chapters.length(); i++) {
                JSONObject chapter = chapters.optJSONObject(i);
                JSONObject tags = chapter.optJSONObject("tags");
                names.append(time(chapter.optDouble("start_time"))).append("  ")
                        .append(tags == null ? "Chapter " + (i + 1) : tags.optString("title"))
                        .append('\n');
            }
            Row row = new Row();
            row.type = "chapter";
            LinearLayout body = box(activity, list, "chapter");
            body.addView(text(activity, "CHAPTERS · " + chapters.length(),
                    com.google.android.material.R.style.TextAppearance_Material3_TitleSmall));
            body.addView(text(activity, names.toString().trim(),
                    com.google.android.material.R.style.TextAppearance_Material3_BodySmall));
            row.action = chips(activity, SUBS);
            tint(row.action, colorFor("chapter"));
            body.addView(row.action);
            rows.add(row);
        }

        ChipGroup filter = chips(activity,
                new String[]{"All", "Video", "Audio", "Subtitles", "Chapters", "Cover"});
        String[] kinds = {"", "video", "audio", "subtitle", "chapter", "cover"};
        filter.setOnCheckedStateChangeListener((group, ids) -> {
            String wanted = kinds[selected(group)];
            for (int i = 0; i < list.getChildCount(); i++) {
                View child = list.getChildAt(i);
                // Attachments (fonts and similar) are listed with the cover
                boolean show = wanted.isEmpty() || wanted.equals(child.getTag())
                        || ("cover".equals(wanted) && "attachment".equals(child.getTag()));
                child.setVisibility(show ? View.VISIBLE : View.GONE);
            }
        });
        HorizontalScrollView tabs = new HorizontalScrollView(activity);
        tabs.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        tabs.addView(filter);
        filter.setSingleLine(true);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(activity, "Tracks" + total,
                com.google.android.material.R.style.TextAppearance_Material3_HeadlineSmall);
        title.setPadding(dp(activity, 20), dp(activity, 20), dp(activity, 20), dp(activity, 4));
        root.addView(title);
        ChipGroup container = chips(activity, new String[]{"Save as MKV", "Save as MP4"});
        container.setPadding(dp(activity, 16), 0, dp(activity, 16), 0);
        root.addView(container);
        root.addView(tabs);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(list);
        // Weight 1 keeps the button pinned to the bottom while the cards scroll
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        MaterialButton make = new MaterialButton(activity);
        make.setText("Make command");
        make.setOnClickListener(v -> {
            sheet.dismiss();
            boolean mp4 = selected(container) == 1;
            String command = build(rows, mp4);
            if (mp4) outputName = outputName.replace(".mkv", ".mp4");
            result.onCommand(command);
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

    private static int colorFor(String kind) {
        switch (kind) {
            case "video": return 0xFF2979FF;
            case "audio": return 0xFF00A86B;
            case "subtitle": return 0xFFFF8F00;
            case "chapter": return 0xFF8E44EC;
            case "cover": return 0xFFE91E63;
            default: return 0xFF00ACC1;
        }
    }

    private static void tint(ChipGroup group, int color) {
        ColorStateList background = new ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{ColorUtils.setAlphaComponent(color, 110), Color.TRANSPARENT});
        for (int i = 0; i < group.getChildCount(); i++) {
            Chip chip = (Chip) group.getChildAt(i);
            chip.setChipBackgroundColor(background);
            chip.setChipStrokeColor(ColorStateList.valueOf(color));
        }
    }

    private static LinearLayout box(Activity activity, LinearLayout list, String tag) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setRadius(dp(activity, 20));
        card.setTag(tag);
        // Each kind of track gets its own colour, tinted so it also works in dark mode
        int color = colorFor(tag);
        card.setCardBackgroundColor(MaterialColors.layer(MaterialColors.getColor(activity,
                com.google.android.material.R.attr.colorSurface, Color.WHITE), color, 0.16f));
        card.setStrokeColor(color);
        card.setStrokeWidth(dp(activity, 2));
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 10));
        card.addView(body);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(activity, 5), 0, dp(activity, 5));
        list.addView(card, params);
        return body;
    }

    private static void note(Activity activity, LinearLayout list, String tag, String message) {
        box(activity, list, tag).addView(text(activity, message,
                com.google.android.material.R.style.TextAppearance_Material3_BodyMedium));
    }

    private static Row card(Activity activity, LinearLayout list, JSONObject stream, String type, double duration) {
        boolean audio = "audio".equals(type);
        LinearLayout body = box(activity, list, type);
        TextView heading = text(activity, describe(stream, type, duration),
                com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
        heading.setTextColor(colorFor(type));
        body.addView(heading);
        if (audio || "subtitle".equals(type)) {
            body.addView(text(activity, name(stream),
                    com.google.android.material.R.style.TextAppearance_Material3_BodySmall));
        }

        Row row = new Row();
        row.type = type;
        row.stream = stream;
        row.action = chips(activity, audio ? AUDIO : SUBS);
        tint(row.action, colorFor(type));
        // The main video is always copied, so it has nothing to choose
        if (!"video".equals(type)) body.addView(row.action);

        LinearLayout options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setVisibility(View.GONE);
        if (audio) {
            int label = com.google.android.material.R.style.TextAppearance_Material3_LabelLarge;
            row.rate = chips(activity, RATES);
            row.layout = chips(activity, LAYOUT_NAMES);
            tint(row.rate, colorFor(type));
            tint(row.layout, colorFor(type));
            options.addView(text(activity, "Bitrate", label));
            options.addView(row.rate);
            options.addView(text(activity, "Channels", label));
            options.addView(row.layout);
            body.addView(options);
        }
        LinearLayout edit = new LinearLayout(activity);
        edit.setOrientation(LinearLayout.VERTICAL);
        if (audio || "subtitle".equals(type)) {
            row.isDefault = check(activity, "Default", flag(stream, "default"));
            row.isForced = check(activity, "Forced", flag(stream, "forced"));
            row.title = field(activity, "Track name", tag(stream, "title"));
            row.language = field(activity, "Language code (eng, hin, tam…)", tag(stream, "language"));
            LinearLayout flags = new LinearLayout(activity);
            flags.addView(row.isDefault);
            flags.addView(row.isForced);
            edit.addView(flags);
            edit.addView(row.title);
            edit.addView(row.language);
            body.addView(edit);
        }
        row.action.setOnCheckedStateChangeListener((group, ids) -> {
            int choice = selected(group);
            // Bitrate and channels only matter when converting
            options.setVisibility(choice > 1 ? View.VISIBLE : View.GONE);
            body.setAlpha(choice == 1 ? 0.5f : 1f);
            edit.setVisibility(choice == 1 ? View.GONE : View.VISIBLE);
        });

        return row;
    }

    private static void metadata(StringBuilder command, String target, String key,
                                 EditText field, String original) {
        // % is reserved for the app's %INPUT% and %OUTPUT% placeholders
        String value = field.getText().toString().trim().replace("%", "");
        if (value.equals(original)) return;
        String escaped = value.replace("\\", "\\\\").replace("\"", "\\\"");
        command.append(" -metadata:s").append(target).append(" \"")
                .append(key).append('=').append(escaped).append('"');
    }

    private static String smartName(List<Row> rows) {
        List<String> languages = new ArrayList<>();
        List<String> formats = new ArrayList<>();
        for (Row row : rows) {
            if (!"audio".equals(row.type)) continue;
            int choice = selected(row.action);
            if (choice == 1) continue;
            String language = row.language.getText().toString().replaceAll("[^A-Za-z]", "");
            if (!language.isEmpty() && !"und".equals(language) && !languages.contains(language)) {
                languages.add(language);
            }
            if (choice > 1 && !formats.contains(AUDIO[choice])) formats.add(AUDIO[choice]);
        }
        StringBuilder name = new StringBuilder("{{name}}");
        if (!languages.isEmpty()) name.append('_').append(String.join("-", languages));
        if (!formats.isEmpty()) name.append('_').append(String.join("-", formats));
        if (languages.isEmpty() && formats.isEmpty()) name.append("_tracks");
        return name.append(".mkv").toString();
    }

    private static String build(List<Row> rows, boolean mp4) {
        outputName = smartName(rows);
        StringBuilder maps = new StringBuilder("-i %INPUT%");
        StringBuilder codecs = new StringBuilder(" -c copy");
        int audio = 0;
        int subtitle = 0;
        String chapterSource = "0";
        for (Row row : rows) {
            int choice = selected(row.action);
            if ("chapter".equals(row.type)) {
                if (choice == 1) chapterSource = "-1";
                continue;
            }
            if (choice == 1) continue;
            if (mp4) {
                // MP4 has no attachments and only takes text subtitles
                if ("attachment".equals(row.type)) continue;
                if ("subtitle".equals(row.type) && !Arrays.asList("subrip", "ass", "ssa",
                        "webvtt", "mov_text").contains(row.stream.optString("codec_name"))) continue;
            }
            maps.append(" -map 0:").append(row.stream.optInt("index"));
            if (!"audio".equals(row.type) && !"subtitle".equals(row.type)) continue;
            if (row.isDefault != null) {
                boolean isAudio = "audio".equals(row.type);
                String target = (isAudio ? ":a:" : ":s:") + (isAudio ? audio : subtitle);
                // + and - change only these two flags and keep the others
                codecs.append(" -disposition").append(target).append(' ')
                        .append(row.isDefault.isChecked() ? "+default" : "-default")
                        .append(row.isForced.isChecked() ? "+forced" : "-forced");
                metadata(codecs, target, "title", row.title, tag(row.stream, "title"));
                metadata(codecs, target, "language", row.language, tag(row.stream, "language"));
            }
            if (row.rate == null) {
                // MP4 text subtitles cannot be copied into MKV, so they become SRT
                if (mp4) {
                    codecs.append(" -c:s:").append(subtitle).append(" mov_text");
                } else if ("mov_text".equals(row.stream.optString("codec_name"))) {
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
        return maps.toString() + " -map_chapters " + chapterSource + codecs + " %OUTPUT_1%";
    }
}
