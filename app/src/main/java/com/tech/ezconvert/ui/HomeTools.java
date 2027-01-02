package com.tech.ezconvert.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Toast;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.tech.ezconvert.customcommand.CustomCommandPresetManager;
import com.tech.ezconvert.customcommand.CustomCommandSession;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.Set;
import java.util.Map;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import org.json.JSONObject;
import org.json.JSONArray;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import android.widget.TextView;
import android.widget.AdapterView;
import android.graphics.Typeface;
import java.util.function.Supplier;

/** Main page extras: batch audio fix, favourite presets, space warning and a two-column layout. */
public final class HomeTools {

    public static void install(Activity activity, View anchor, Supplier<List<Uri>> files) {
        if (activity instanceof androidx.activity.ComponentActivity) {
            ((androidx.activity.ComponentActivity) activity).getOnBackPressedDispatcher()
                    .addCallback((androidx.activity.ComponentActivity) activity,
                            new androidx.activity.OnBackPressedCallback(true) {
                                @Override
                                public void handleOnBackPressed() {
                                    new MaterialAlertDialogBuilder(activity)
                                            .setTitle("Exit EzConvert?")
                                            .setPositiveButton("Yes", (d, w) -> activity.finish())
                                            .setNegativeButton("No", null)
                                            .show();
                                }
                            });
        }
        ViewGroup card = (ViewGroup) anchor.getParent();
        int at = card.indexOfChild(anchor) + 1;
        card.addView(button(activity, "Auto-name episodes",
                v -> EpisodeTools.rename(activity, files.get())), at);
        at++;
        card.addView(button(activity, "Join videos", v -> JoinTools.join(activity, files.get())), at);
        card.addView(button(activity, "Add audio / subtitle",
                v -> JoinTools.addExternal(activity, files.get())), at);
        at += 2;
        card.addView(button(activity, "Batch fix + join", v -> batch(activity, files.get())), at);
        card.addView(button(activity, "★ Favourite presets", v -> presets(activity, files.get())), at + 1);
    }

    private static MaterialButton button(Activity activity, String text, View.OnClickListener click) {
        MaterialButton button = new MaterialButton(activity);
        button.setText(text);
        button.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        button.setOnClickListener(click);
        return button;
    }

    /** Puts the buttons of a card side by side, two per row. */
    public static void twoColumns(View anyButton) {
        ViewGroup card = (ViewGroup) anyButton.getParent();
        List<View> buttons = new ArrayList<>();
        for (int i = 0; i < card.getChildCount(); i++) {
            if (card.getChildAt(i) instanceof MaterialButton) buttons.add(card.getChildAt(i));
        }
        if (buttons.size() < 2) return;
        int at = card.indexOfChild(buttons.get(0));
        for (View view : buttons) card.removeView(view);
        LinearLayout row = null;
        for (int i = 0; i < buttons.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(card.getContext());
                card.addView(row, at++, new LinearLayout.LayoutParams(-1, -2));
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
            params.setMargins(6, 6, 6, 6);
            row.addView(buttons.get(i), params);
        }
    }

    /** Opens the command screen, after a warning if storage looks too low. */
    public static void open(Activity activity, List<Uri> uris, String command, String outputName) {
        long needed = 0;
        for (Uri uri : uris) {
            try (ParcelFileDescriptor file = activity.getContentResolver().openFileDescriptor(uri, "r")) {
                if (file != null) needed += Math.max(0, file.getStatSize());
            } catch (Exception ignored) {
                // Size unknown: leave it out of the estimate
            }
        }
        long free = Environment.getExternalStorageDirectory().getUsableSpace();
        Runnable start = () -> {
            Intent intent = new Intent(activity, CustomCommandActivity.class);
            ArrayList<String> list = new ArrayList<>();
            ClipData clip = ClipData.newRawUri("videos", uris.get(0));
            for (Uri uri : uris) {
                if (!list.isEmpty()) clip.addItem(new ClipData.Item(uri));
                list.add(uri.toString());
            }
            intent.setClipData(clip);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.putStringArrayListExtra("track_uris", list);
            intent.putExtra("track_command", command);
            intent.putExtra("track_name", outputName);
            activity.startActivity(intent);
        };
        // Up to twice the input size can be needed: a temporary copy plus the output
        if (free >= needed * 2) {
            start.run();
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Low storage space")
                .setMessage("Free: " + free / 1_000_000 + " MB. This job may need about "
                        + needed * 2 / 1_000_000 + " MB.")
                .setPositiveButton("Continue anyway", (d, w) -> start.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static boolean noFiles(Activity activity, List<Uri> uris) {
        if (!uris.isEmpty()) return false;
        Toast.makeText(activity, "Select your video files first", Toast.LENGTH_SHORT).show();
        return true;
    }

    /** Reads the languages in the selected files first, so only real choices are shown. */
    private static void batch(Activity activity, List<Uri> uris) {
        if (noFiles(activity, uris)) return;
        Toast.makeText(activity, "Reading tracks…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            // Language code -> number of files that have it
            Map<String, Integer> audio = new TreeMap<>();
            Map<String, Integer> subs = new TreeMap<>();
            // Type + language code -> the kinds of track found, such as "EAC3 5.1"
            Map<String, Set<String>> details = new TreeMap<>();
            int unreadable = 0;
            for (Uri uri : uris) {
                try {
                    String path = "content".equals(uri.getScheme())
                            ? FFmpegKitConfig.getSafParameterForRead(activity, uri) : uri.getPath();
                    JSONArray streams = new JSONObject(FFprobeKit.executeWithArguments(new String[]{
                            "-v", "quiet", "-print_format", "json", "-show_streams", path}).getOutput())
                            .getJSONArray("streams");
                    Set<String> seen = new HashSet<>();
                    for (int i = 0; i < streams.length(); i++) {
                        JSONObject stream = streams.getJSONObject(i);
                        String type = stream.optString("codec_type");
                        if (!"audio".equals(type) && !"subtitle".equals(type)) continue;
                        JSONObject tags = stream.optJSONObject("tags");
                        String code = tags == null ? "" : tags.optString("language");
                        if (code.isEmpty()) continue;
                        details.computeIfAbsent(type + code, k -> new LinkedHashSet<>())
                                .add(trackDetail(stream, tags));
                        if (!seen.add(type + code)) continue;
                        ("audio".equals(type) ? audio : subs).merge(code, 1, Integer::sum);
                    }
                } catch (Exception e) {
                    unreadable++;
                }
            }
            int failed = unreadable;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (failed > 0) {
                    Toast.makeText(activity, "Could not read " + failed + " file(s)",
                            Toast.LENGTH_LONG).show();
                }
                batchForm(activity, uris, audio, subs, details);
            });
        }).start();
    }

    private static void batchForm(Activity activity, List<Uri> uris,
                                  Map<String, Integer> audioFound, Map<String, Integer> subsFound,
                                  Map<String, Set<String>> details) {
        String[] formats = {"Keep as it is", "Opus", "AAC", "AC3", "EAC3"};
        String[] encoders = {"copy", "libopus", "aac", "ac3", "eac3"};
        String[] rates = {"96k", "128k", "192k", "256k", "384k", "640k"};
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(48, 16, 48, 0);
        Map<String, CheckBox> audio = keepBoxes(activity, form, "Audio to keep", audioFound,
                details, "audio", uris.size());
        Map<String, CheckBox> subs = keepBoxes(activity, form, "Subtitles to keep", subsFound,
                details, "subtitle", uris.size());
        heading(activity, form, "Convert audio to");
        Spinner format = spinner(activity, formats);
        Spinner rate = spinner(activity, rates);
        rate.setSelection(2);
        rate.setVisibility(View.GONE);
        format.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                rate.setVisibility(position == 0 ? View.GONE : View.VISIBLE);
            }
            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        form.addView(format);
        form.addView(rate);
        heading(activity, form, "Other");
        CheckBox chapters = box(activity, form, "Remove chapters", false);
        CheckBox covers = box(activity, form, "Remove cover image", false);
        CheckBox join = box(activity, form, "Join into one file", false);
        join.setVisibility(uris.size() > 1 ? View.VISIBLE : View.GONE);
        CheckBox mp4 = box(activity, form, "Save as MP4 (default MKV)", false);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Batch fix " + uris.size() + " file(s)")
                .setView(scroll)
                .setPositiveButton("Next", (dialog, which) -> {
                    StringBuilder command = new StringBuilder("-i %INPUT% -map 0:V?");
                    mapKept(command, "a", audio);
                    mapKept(command, "s", subs);
                    // Fonts and other attachments stay; cover art is a video stream flagged attached_pic
                    command.append(" -map 0:t?");
                    if (!covers.isChecked()) command.append(" -map 0:v:disp:attached_pic?");
                    if (chapters.isChecked()) command.append(" -map_chapters -1");
                    command.append(" -c copy");
                    int chosen = format.getSelectedItemPosition();
                    if (chosen > 0) {
                        command.append(" -c:a ").append(encoders[chosen])
                                .append(" -b:a ").append((String) rate.getSelectedItem());
                        if (chosen == 1) {
                            command.append(" -filter:a \"aformat=channel_layouts=7.1|5.1|stereo|mono\"");
                        }
                    }
                    command.append(" %OUTPUT_1%");
                    String built = command.toString();
                    EpisodeTools.dryRun(activity, uris, built, () -> {
                        if (join.isChecked() || mp4.isChecked()) {
                            Pipeline.start(activity, uris, built, join.isChecked(), mp4.isChecked());
                        } else {
                            open(activity, uris, built, "{{name}}_fixed.mkv");
                        }
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void heading(Activity activity, LinearLayout form, String text) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTypeface(null, Typeface.BOLD);
        view.setPadding(0, 32, 0, 8);
        form.addView(view);
    }

    private static CheckBox box(Activity activity, LinearLayout form, String text, boolean checked) {
        CheckBox box = new CheckBox(activity);
        box.setText(text);
        box.setChecked(checked);
        form.addView(box);
        return box;
    }

    /** One ticked box per language found; unticking removes it. Unlabelled tracks always stay. */
    private static Map<String, CheckBox> keepBoxes(Activity activity, LinearLayout form, String title,
                                                   Map<String, Integer> found,
                                                   Map<String, Set<String>> details,
                                                   String type, int files) {
        Map<String, CheckBox> boxes = new LinkedHashMap<>();
        if (found.isEmpty()) return boxes;
        heading(activity, form, title);
        for (Map.Entry<String, Integer> entry : found.entrySet()) {
            String code = entry.getKey();
            String name = languageName(code);
            if (name.equalsIgnoreCase(code)) name = code;
            if (files > 1) name += "  (" + entry.getValue() + " of " + files + " files)";
            name += "\n" + String.join(", ", details.get(type + code));
            boxes.put(code, box(activity, form, name, true));
        }
        return boxes;
    }

    /** Short description of one track: codec, channels, and its title or forced flag. */
    private static String trackDetail(JSONObject stream, JSONObject tags) {
        String codec = stream.optString("codec_name", "unknown");
        if ("subrip".equals(codec)) codec = "srt";
        if ("hdmv_pgs_subtitle".equals(codec)) codec = "pgs";
        String detail = codec.toUpperCase(Locale.ENGLISH);
        int channels = stream.optInt("channels");
        if (channels > 0) {
            detail += " " + (channels == 8 ? "7.1" : channels == 6 ? "5.1"
                    : channels == 2 ? "2.0" : channels == 1 ? "mono" : channels + "ch");
        }
        String title = tags.optString("title");
        if (!title.isEmpty()) detail += " (" + title + ")";
        JSONObject flags = stream.optJSONObject("disposition");
        if (flags != null && flags.optInt("forced") == 1) detail += " forced";
        return detail;
    }

    private static String languageName(String code) {
        switch (code) {
            case "hin": return "Hindi";
            case "eng": return "English";
            case "tam": return "Tamil";
            case "tel": return "Telugu";
            case "kan": return "Kannada";
            case "mal": return "Malayalam";
            case "und": return "Unknown language";
            default: return new Locale(code).getDisplayLanguage(Locale.ENGLISH);
        }
    }

    /** Maps every track of a type, then subtracts the unticked languages. */
    private static void mapKept(StringBuilder command, String type, Map<String, CheckBox> boxes) {
        command.append(" -map 0:").append(type).append('?');
        for (Map.Entry<String, CheckBox> entry : boxes.entrySet()) {
            if (entry.getValue().isChecked()) continue;
            // No trailing ?: FFmpeg would read it as part of the language and remove nothing
            command.append(" -map -0:").append(type).append(":m:language:").append(entry.getKey());
        }
    }

    private static Spinner spinner(Activity activity, String[] items) {
        Spinner spinner = new Spinner(activity);
        spinner.setAdapter(new ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_dropdown_item, items));
        return spinner;
    }

    private static void presets(Activity activity, List<Uri> uris) {
        if (noFiles(activity, uris)) return;
        CustomCommandPresetManager manager = new CustomCommandPresetManager(activity);
        String[] names = manager.getNames().toArray(new String[0]);
        if (names.length == 0) {
            Toast.makeText(activity, "Save a preset on the command screen first", Toast.LENGTH_LONG).show();
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Favourite presets")
                .setItems(names, (dialog, which) -> {
                    CustomCommandSession preset = manager.load(names[which]);
                    if (preset == null) return;
                    open(activity, uris, preset.commandText, preset.outputFileNames.isEmpty()
                            ? "{{name}}_preset.mkv" : preset.outputFileNames.get(0));
                })
                .show();
    }
}
