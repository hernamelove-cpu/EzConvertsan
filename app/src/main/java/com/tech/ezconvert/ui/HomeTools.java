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
import java.util.function.Supplier;

/** Main page extras: batch audio fix, favourite presets, space warning and a two-column layout. */
public final class HomeTools {

    public static void install(Activity activity, View anchor, Supplier<List<Uri>> files) {
        ViewGroup card = (ViewGroup) anchor.getParent();
        int at = card.indexOfChild(anchor) + 1;
        card.addView(button(activity, "Batch audio fix", v -> batch(activity, files.get())), at);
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

    private static void batch(Activity activity, List<Uri> uris) {
        if (noFiles(activity, uris)) return;
        String[] languages = {"French", "Hindi", "Tamil", "Telugu", "Spanish", "German", "Japanese"};
        String[][] codes = {{"fre", "fra"}, {"hin"}, {"tam"}, {"tel"}, {"spa"}, {"ger", "deu"}, {"jpn"}};
        String[] formats = {"Keep audio as it is", "Opus", "AAC", "AC3", "EAC3"};
        String[] encoders = {"copy", "libopus", "aac", "ac3", "eac3"};
        String[] rates = {"96k", "128k", "192k", "256k", "384k", "640k"};
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(48, 16, 48, 0);
        CheckBox[] boxes = new CheckBox[languages.length];
        for (int i = 0; i < languages.length; i++) {
            boxes[i] = new CheckBox(activity);
            boxes[i].setText("Remove " + languages[i] + " audio");
            form.addView(boxes[i]);
        }
        Spinner format = spinner(activity, formats);
        Spinner rate = spinner(activity, rates);
        rate.setSelection(2);
        form.addView(format);
        form.addView(rate);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);
        new MaterialAlertDialogBuilder(activity)
                .setTitle("Batch fix " + uris.size() + " file(s)")
                .setView(scroll)
                .setPositiveButton("Next", (dialog, which) -> {
                    StringBuilder command = new StringBuilder("-i %INPUT% -map 0");
                    for (int i = 0; i < boxes.length; i++) {
                        if (!boxes[i].isChecked()) continue;
                        // The ? lets files without that language pass
                        for (String code : codes[i]) {
                            command.append(" -map -0:a:m:language:").append(code).append('?');
                        }
                    }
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
                    open(activity, uris, command.toString(), "{{name}}_fixed.mkv");
                })
                .setNegativeButton("Cancel", null)
                .show();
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
