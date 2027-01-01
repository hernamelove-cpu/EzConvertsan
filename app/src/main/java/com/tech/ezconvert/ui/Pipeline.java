package com.tech.ezconvert.ui;

import android.app.Activity;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.view.WindowManager;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegKitConfig;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.FFprobeKit;
import com.arthenica.ffmpegkit.ReturnCode;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.tech.ezconvert.utils.FileUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs the chosen steps one after another: fix every file, then join and/or change to MP4. */
final class Pipeline {

    static void start(Activity activity, List<Uri> files, String fix, boolean join, boolean mp4) {
        java.util.function.Consumer<List<Uri>> pick = ordered ->
                ((ComponentActivity) activity).getActivityResultRegistry().register("pipeline_folder",
                        new ActivityResultContracts.OpenDocumentTree(), folder -> {
                            if (folder != null) run(activity, ordered, fix, join, mp4, folder);
                        }).launch(null);
        if (join && files.size() > 1) {
            JoinTools.order(activity, files, "Choose save folder", pick);
        } else {
            pick.accept(files);
        }
    }

    private static void run(Activity activity, List<Uri> files, String fix,
                            boolean join, boolean mp4, Uri folder) {
        AtomicBoolean cancelled = new AtomicBoolean();
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        AlertDialog busy = new MaterialAlertDialogBuilder(activity)
                .setTitle("Working…")
                .setMessage("Starting")
                .setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> {
                    cancelled.set(true);
                    FFmpegKit.cancel();
                })
                .show();
        new Thread(() -> {
            File work = new File(activity.getExternalCacheDir(), "pipeline");
            work.mkdirs();
            String result = "All steps finished.";
            try {
                List<File> fixed = new ArrayList<>();
                for (int i = 0; i < files.size(); i++) {
                    say(activity, busy, "Step 1: fixing file " + (i + 1) + " of " + files.size());
                    File temp = new File(work, i + ".mkv");
                    List<String> args = new ArrayList<>();
                    args.add("-y");
                    for (String part : FFmpegKitConfig.parseArguments(fix)) {
                        if (part.equals("%INPUT%")) args.add(input(activity, files.get(i)));
                        else if (part.equals("%OUTPUT_1%")) args.add(temp.getPath());
                        else args.add(part);
                    }
                    ffmpeg(args, cancelled);
                    fixed.add(temp);
                }
                String extension = mp4 ? ".mp4" : ".mkv";
                if (join) {
                    say(activity, busy, "Step 2: checking and joining");
                    File list = new File(work, "join.txt");
                    File marks = new File(work, "chapters.txt");
                    try (FileWriter names = new FileWriter(list);
                         FileWriter chapters = new FileWriter(marks)) {
                        chapters.write(";FFMETADATA1\n");
                        String first = null;
                        long start = 0;
                        for (int i = 0; i < fixed.size(); i++) {
                            JSONObject info = probe(fixed.get(i));
                            String layout = layout(info);
                            if (first == null) first = layout;
                            else if (!first.equals(layout)) {
                                throw new Exception(FileUtils.getDisplayName(activity, files.get(i))
                                        + " does not match the first file, so they were not joined.");
                            }
                            long length = Math.round(
                                    info.getJSONObject("format").getDouble("duration") * 1000);
                            chapters.write("[CHAPTER]\nTIMEBASE=1/1000\nSTART=" + start
                                    + "\nEND=" + (start + length) + "\ntitle=Part " + (i + 1) + "\n");
                            start += length;
                            names.write("file '" + fixed.get(i).getPath() + "'\n");
                        }
                    }
                    List<String> args = new ArrayList<>(Arrays.asList("-y", "-f", "concat", "-safe", "0",
                            "-i", list.getPath(), "-i", marks.getPath()));
                    finish(activity, args, mp4, "1", folder, "joined" + extension, cancelled);
                } else {
                    for (int i = 0; i < fixed.size(); i++) {
                        say(activity, busy, "Step 2: saving file " + (i + 1) + " of " + fixed.size());
                        String name = FileUtils.getDisplayName(activity, files.get(i))
                                .replaceFirst("\\.[^.]+$", "") + "_fixed" + extension;
                        List<String> args = new ArrayList<>(
                                Arrays.asList("-y", "-i", fixed.get(i).getPath()));
                        finish(activity, args, mp4, "0", folder, name, cancelled);
                    }
                }
            } catch (Exception e) {
                result = cancelled.get() ? "Cancelled." : e.getMessage();
            } finally {
                File[] temps = work.listFiles();
                if (temps != null) for (File temp : temps) temp.delete();
            }
            String message = result;
            activity.runOnUiThread(() -> {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                busy.dismiss();
                new MaterialAlertDialogBuilder(activity)
                        .setTitle("Job ended")
                        .setMessage(message)
                        .setPositiveButton("OK", null)
                        .show();
            });
        }).start();
    }

    private static void finish(Activity activity, List<String> args, boolean mp4, String chapterInput,
                               Uri folder, String name, AtomicBoolean cancelled) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                folder, DocumentsContract.getTreeDocumentId(folder));
        Uri output = DocumentsContract.createDocument(activity.getContentResolver(), parent,
                mp4 ? "video/mp4" : "video/x-matroska", name);
        args.addAll(Arrays.asList("-map_chapters", chapterInput));
        if (mp4) {
            args.addAll(Arrays.asList("-map", "0:V", "-map", "0:a?", "-map", "0:s?",
                    "-c", "copy", "-c:s", "mov_text"));
        } else {
            args.addAll(Arrays.asList("-map", "0", "-c", "copy"));
        }
        args.add(FFmpegKitConfig.getSafParameterForWrite(activity, output));
        ffmpeg(args, cancelled);
    }

    private static void ffmpeg(List<String> args, AtomicBoolean cancelled) throws Exception {
        if (cancelled.get()) throw new Exception("Cancelled.");
        FFmpegSession session = FFmpegKit.executeWithArguments(args.toArray(new String[0]));
        if (!ReturnCode.isSuccess(session.getReturnCode())) {
            String log = String.valueOf(session.getAllLogsAsString());
            throw new Exception(log.substring(Math.max(0, log.length() - 1200)));
        }
    }

    private static String input(Activity activity, Uri uri) {
        return "content".equals(uri.getScheme())
                ? FFmpegKitConfig.getSafParameterForRead(activity, uri) : uri.getPath();
    }

    private static JSONObject probe(File file) throws Exception {
        return new JSONObject(FFprobeKit.executeWithArguments(new String[]{"-v", "quiet",
                "-print_format", "json", "-show_streams", "-show_format", file.getPath()}).getOutput());
    }

    private static String layout(JSONObject info) throws Exception {
        JSONArray streams = info.getJSONArray("streams");
        StringBuilder layout = new StringBuilder();
        for (int i = 0; i < streams.length(); i++) {
            JSONObject s = streams.getJSONObject(i);
            for (String key : new String[]{"codec_type", "codec_name", "width", "height",
                    "channels", "sample_rate"}) {
                layout.append(s.optString(key)).append(' ');
            }
        }
        return layout.toString();
    }

    private static void say(Activity activity, AlertDialog dialog, String text) {
        activity.runOnUiThread(() -> dialog.setMessage(text + "\nKeep the app open."));
    }
}
