package com.allen.vybe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Intent;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.FrameMetrics;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import org.vosk.Model;
import org.vosk.Recognizer;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Framework-only probe: no app internals or AndroidX/Kotlin test runtime are required. */
public final class PlatformPerformanceProbe extends Instrumentation {
    private Bundle arguments;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        this.arguments = arguments == null ? new Bundle() : arguments;
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            String report;
            if ("smoke".equals(arguments.getString("mode"))) {
                browserSmoke();
                voiceSmoke();
                report = "PASS: filtered browser playback, system play/seek/pause, offline voice JNI";
            } else {
                report = measureFrames();
            }
            result.putString("stream", "\n" + report + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            result.putString("stream", "\nFAIL: " + android.util.Log.getStackTraceString(failure));
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private Activity launch(String className, Intent intent) throws Exception {
        // Bring the task to the foreground on devices that restrict background launches.
        try (ParcelFileDescriptor descriptor = getUiAutomation().executeShellCommand(
                "am start -W -f 0x10008000 -n com.allen.vybe/.MainActivity");
             FileInputStream input = new FileInputStream(descriptor.getFileDescriptor())) {
            byte[] buffer = new byte[1024];
            while (input.read(buffer) != -1) { /* drain the shell result */ }
        }
        intent.setClassName(getTargetContext(), className);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Activity activity = startActivitySync(intent);
        runOnMainSync(() -> activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        return activity;
    }

    private String measureFrames() throws Exception {
        Activity activity = launch("com.allen.vybe.MainActivity", new Intent());
        List<Long> samples = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger droppedReports = new AtomicInteger();
        HandlerThread collector = new HandlerThread("frame-measurements");
        collector.start();
        android.view.Window.OnFrameMetricsAvailableListener listener = (window, metrics, dropped) -> {
            samples.add(metrics.getMetric(FrameMetrics.TOTAL_DURATION));
            droppedReports.addAndGet(dropped);
        };
        try {
            SystemClock.sleep(2000);
            runOnMainSync(() -> activity.getWindow().addOnFrameMetricsAvailableListener(listener, new Handler(collector.getLooper())));
            for (int repeat = 0; repeat < 6; repeat++) {
                for (int tab : new int[]{1, 2, 0}) {
                    runOnMainSync(() -> {
                        android.view.View root = activity.getWindow().getDecorView();
                        float density = root.getResources().getDisplayMetrics().density;
                        int bottom = root.getRootWindowInsets().getInsets(WindowInsets.Type.navigationBars()).bottom;
                        float x = root.getWidth() * (tab * 2 + 1) / 6f;
                        float y = root.getHeight() - bottom - 40 * density;
                        long time = SystemClock.uptimeMillis();
                        dispatch(activity, time, time, MotionEvent.ACTION_DOWN, x, y);
                        dispatch(activity, time, time + 30, MotionEvent.ACTION_UP, x, y);
                    });
                    SystemClock.sleep(350);
                }
                swipe(activity, true);
                swipe(activity, false);
            }
            SystemClock.sleep(500);
        } finally {
            runOnMainSync(() -> activity.getWindow().removeOnFrameMetricsAvailableListener(listener));
            collector.quitSafely();
            collector.join(3000);
            runOnMainSync(activity::finish);
        }
        List<Long> times;
        synchronized (samples) { times = new ArrayList<>(samples); }
        Collections.sort(times);
        check(times.size() >= 30, "Frame measurement requires a visible activity");
        int over16 = 0, over32 = 0;
        StringBuilder raw = new StringBuilder();
        for (long time : times) {
            if (time > 16_670_000) over16++;
            if (time > 32_000_000) over32++;
            if (raw.length() > 0) raw.append(',');
            raw.append(time / 1_000_000.0);
        }
        String report = "frames=" + times.size() + ", medianMs=" + percentile(times, .5)
                + ", p90Ms=" + percentile(times, .9) + ", p95Ms=" + percentile(times, .95)
                + ", maxMs=" + times.get(times.size() - 1) / 1_000_000.0
                + ", over16ms=" + over16 + ", over32ms=" + over32 + ", droppedReports=" + droppedReports.get();
        try (FileOutputStream output = new FileOutputStream(new File(getTargetContext().getExternalFilesDir(null), "ui-frame-times.txt"))) {
            output.write((report + "\n" + raw).getBytes(StandardCharsets.UTF_8));
        }
        return report;
    }

    private static double percentile(List<Long> times, double percentile) {
        return times.get((int) ((times.size() - 1) * percentile)) / 1_000_000.0;
    }

    private void swipe(Activity activity, boolean upward) {
        long start = SystemClock.uptimeMillis();
        for (int step = 0; step <= 18; step++) {
            final int index = step;
            runOnMainSync(() -> {
                android.view.View root = activity.getWindow().getDecorView();
                float fraction = index / 18f;
                float y = root.getHeight() * (upward ? .68f - .35f * fraction : .33f + .35f * fraction);
                int action = index == 0 ? MotionEvent.ACTION_DOWN : index == 18 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
                dispatch(activity, start, SystemClock.uptimeMillis(), action, root.getWidth() / 2f, y);
            });
            SystemClock.sleep(16);
        }
        SystemClock.sleep(250);
    }

    private static void dispatch(Activity activity, long down, long time, int action, float x, float y) {
        MotionEvent event = MotionEvent.obtain(down, time, action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try { activity.dispatchTouchEvent(event); } finally { event.recycle(); }
    }

    private void browserSmoke() throws Exception {
        Intent intent = new Intent();
        intent.putStringArrayListExtra("queue", new ArrayList<>(Collections.singletonList("fixture")));
        intent.putStringArrayListExtra("titles", new ArrayList<>(Collections.singletonList("Optimized playback check")));
        Activity activity = launch("com.allen.vybe.BrowserMusicActivity", intent);
        CountDownLatch connected = new CountDownLatch(1);
        MediaController[] controller = new MediaController[1];
        MediaBrowser[] browser = new MediaBrowser[1];
        try {
            runOnMainSync(() -> {
                browser[0] = new MediaBrowser(getTargetContext(), new ComponentName(getTargetContext(),
                        "com.allen.vybe.browser.BrowserPlaybackService"), new MediaBrowser.ConnectionCallback() {
                    @Override public void onConnected() {
                        controller[0] = new MediaController(getTargetContext(), browser[0].getSessionToken());
                        connected.countDown();
                    }
                }, null);
                browser[0].connect();
            });
            check(connected.await(15, TimeUnit.SECONDS), "Media session did not connect");
            // The service withholds navigation until native Rust filtering is ready.
            await("Filtered local audio did not load", () -> controller[0].getMetadata() != null
                    && controller[0].getMetadata().getLong("android.media.metadata.DURATION") == 32000);
            runOnMainSync(() -> controller[0].getTransportControls().play());
            await("System Play failed", () -> controller[0].getPlaybackState().getState() == PlaybackState.STATE_PLAYING);
            runOnMainSync(() -> controller[0].getTransportControls().seekTo(8000));
            await("System Seek failed", () -> controller[0].getPlaybackState().getPosition() >= 7500
                    && controller[0].getPlaybackState().getPosition() <= 12000);
            runOnMainSync(() -> controller[0].getTransportControls().pause());
            await("System Pause failed", () -> controller[0].getPlaybackState().getState() == PlaybackState.STATE_PAUSED);
            check("Optimized playback check".equals(controller[0].getMetadata().getString("android.media.metadata.TITLE")), "Incorrect media title");
        } finally {
            runOnMainSync(() -> {
                if (controller[0] != null) controller[0].getTransportControls().stop();
                if (browser[0] != null) browser[0].disconnect();
                activity.finish();
            });
        }
    }

    private void voiceSmoke() throws Exception {
        File root = new File(getTargetContext().getCacheDir(), "wake-test-model");
        File directory = new File(root, "vosk-model-small-en-us-0.15");
        if (!new File(directory, "am/final.mdl").exists()) {
            try (ZipInputStream zip = new ZipInputStream(getTargetContext().getAssets().open("voice/vosk-model-small-en-us-0.15.zip"))) {
                ZipEntry entry;
                byte[] buffer = new byte[16384];
                while ((entry = zip.getNextEntry()) != null) {
                    File file = new File(root, entry.getName());
                    check(file.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator), "Invalid model path");
                    if (entry.isDirectory()) { file.mkdirs(); continue; }
                    file.getParentFile().mkdirs();
                    try (FileOutputStream output = new FileOutputStream(file)) {
                        int count;
                        while ((count = zip.read(buffer)) != -1) output.write(buffer, 0, count);
                    }
                }
            }
        }
        try (Model model = new Model(directory.getAbsolutePath()); Recognizer recognizer = new Recognizer(model, 16000f)) {
            recognizer.acceptWaveForm(new byte[3200], 3200);
            check(new org.json.JSONObject(recognizer.getFinalResult()).has("text"), "Voice recognizer returned no result");
        }
    }

    private static void await(String message, BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while (!condition.getAsBoolean() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100);
        check(condition.getAsBoolean(), message);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
