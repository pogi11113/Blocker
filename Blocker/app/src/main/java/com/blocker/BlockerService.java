package com.blocker;

import android.accessibilityservice.AccessibilityService;
import android.content.res.AssetFileDescriptor;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.util.*;
import java.util.concurrent.*;
import org.tensorflow.lite.Interpreter;

public class BlockerService extends AccessibilityService {
    // Relaxed, Normal, Strict. Lower = stricter (more false alarms).
    static final float[] EXPLICIT = {0.85f, 0.70f, 0.50f}, SEXY = {0.97f, 0.90f, 0.75f};
    static final Set<String> BROWSERS = new HashSet<>(Arrays.asList(
            "com.android.chrome", "org.mozilla.firefox", "com.brave.browser", "com.microsoft.emmx",
            "com.opera.browser", "com.opera.mini.native", "com.sec.android.app.sbrowser",
            "com.mi.globalbrowser", "com.UCMobile.intl", "com.duckduckgo.mobile.android",
            "com.kiwibrowser.browser", "com.heytap.browser", "com.vivo.browser",
            "com.google.android.googlequicksearchbox"));

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Interpreter model;
    private TextView cover;
    private boolean busy;
    static final long TIMEOUT = 5 * 60 * 1000L;
    // Words that block a site as soon as they appear in the address bar.
    static final String DEFAULT_SITES = "porn\nxvideos\nxnxx\nxhamster\nredtube\nyouporn\nhentai\nxxx";

    private final Runnable check = this::check;

    @Override public void onServiceConnected() {
        try (AssetFileDescriptor f = getAssets().openFd("nsfw.tflite");
             FileInputStream in = new FileInputStream(f.getFileDescriptor())) {
            model = new Interpreter(in.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    f.getStartOffset(), f.getDeclaredLength()));
        } catch (IOException e) {
            // Keep site blocking working even if the image model is not in the APK.
            android.util.Log.e("SafeBrowse", "Model missing, image check is off", e);
        }
        main.post(check);
    }

    private void later(long ms) {
        main.removeCallbacks(check);
        main.postDelayed(check, ms);
    }

    private long remaining() {
        return getSharedPreferences("safe", MODE_PRIVATE).getLong("until", 0) - System.currentTimeMillis();
    }

    private void check() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        String app = root == null ? "" : String.valueOf(root.getPackageName());
        boolean browser = BROWSERS.contains(app);
        // A touch on the black screen can make our own window the active one.
        if (cover != null && app.equals(getPackageName())) browser = true;
        long left = remaining();
        if (left > 0) {
            if (browser) showCover(left);
            else hideCover();
            later(500);
            return;
        }
        hideCover();
        if (!browser) {
            later(1000);
            return;
        }
        if (blockedAddress(root, 0)) {
            block();
            return;
        }
        if (model == null) {
            later(1000);
            return;
        }
        if (busy) return;
        busy = true;
        takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
            @Override public void onSuccess(ScreenshotResult r) {
                Bitmap hw = Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace());
                Bitmap shot = hw.copy(Bitmap.Config.ARGB_8888, false);
                r.getHardwareBuffer().close();
                worker.execute(() -> {
                    boolean found = false;
                    try {
                        found = isExplicit(shot);
                    } catch (RuntimeException | OutOfMemoryError e) {
                        android.util.Log.e("SafeBrowse", "Check failed", e);
                    }
                    shot.recycle();
                    boolean bad = found;
                    main.post(() -> {
                        busy = false;
                        if (bad && remaining() <= 0) block();
                        else later(1000);
                    });
                });
            }
            @Override public void onFailure(int code) { busy = false; later(1000); }
        });
    }

    // Check the whole screen plus three squares, so smaller pictures are seen too.
    private boolean isExplicit(Bitmap shot) {
        int w = shot.getWidth(), h = shot.getHeight();
        if (score(shot)) return true;
        for (int i = 0; i < 3; i++) {
            int top = Math.max(0, (h - w) * i / 2);
            if (score(Bitmap.createBitmap(shot, 0, top, w, Math.min(w, h)))) return true;
        }
        return false;
    }

    private boolean score(Bitmap picture) {
        Bitmap small = Bitmap.createScaledBitmap(picture, 224, 224, true);
        int[] pixels = new int[224 * 224];
        small.getPixels(pixels, 0, 224, 0, 0, 224, 224);
        ByteBuffer input = ByteBuffer.allocateDirect(224 * 224 * 3 * 4).order(ByteOrder.nativeOrder());
        for (int p : pixels) {
            input.putFloat(Color.red(p) / 255f);
            input.putFloat(Color.green(p) / 255f);
            input.putFloat(Color.blue(p) / 255f);
        }
        input.rewind();
        float[][] out = new float[1][5]; // drawings, hentai, neutral, porn, sexy
        model.run(input, out);
        int mode = getSharedPreferences("safe", MODE_PRIVATE).getInt("mode", 1);
        return out[0][1] + out[0][3] > EXPLICIT[mode] || out[0][4] > SEXY[mode];
    }

    // Looks only at the browser's address bar, never at the words on a page.
    private boolean blockedAddress(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 25) return false;
        String id = String.valueOf(node.getViewIdResourceName());
        if ((id.contains("url_bar") || id.contains("url_view") || id.contains("url_field")
                || id.contains("omnibarTextInput") || id.contains("location_bar_edit"))
                && node.getText() != null && !node.isFocused()) {
            String address = node.getText().toString().toLowerCase(Locale.ROOT);
            if (address.contains(" ")) return false;
            String list = DEFAULT_SITES + "\n"
                    + getSharedPreferences("safe", MODE_PRIVATE).getString("sites", "");
            for (String word : list.toLowerCase(Locale.ROOT).split("\\s+")) {
                // The address bar hides "https://" and "www.", so drop them from the list too.
                word = word.replaceFirst("^[a-z]+://", "").replaceFirst("^www\\.", "")
                        .replaceFirst("/+$", "");
                if (!word.isEmpty() && address.contains(word)) return true;
            }
            return false;
        }
        for (int i = 0; i < node.getChildCount(); i++)
            if (blockedAddress(node.getChild(i), depth + 1)) return true;
        return false;
    }

    private void block() {
        android.content.SharedPreferences prefs = getSharedPreferences("safe", MODE_PRIVATE);
        prefs.edit().putInt("blocked", prefs.getInt("blocked", 0) + 1)
                .putLong("until", System.currentTimeMillis() + TIMEOUT).apply();
        performGlobalAction(GLOBAL_ACTION_BACK);
        showCover(TIMEOUT);
        later(500);
    }

    private void showCover(long left) {
        if (cover == null) {
            cover = new TextView(this);
            cover.setTextColor(Color.WHITE);
            cover.setTextSize(20);
            cover.setGravity(Gravity.CENTER);
            cover.setPadding(60, 60, 60, 60);
            cover.setBackgroundColor(Color.BLACK);
            // Tapping goes to the home screen. The timeout keeps running.
            cover.setOnClickListener(v -> performGlobalAction(GLOBAL_ACTION_HOME));
            getSystemService(WindowManager.class).addView(cover, new WindowManager.LayoutParams(-1, -1,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE));
        }
        long seconds = (left + 999) / 1000;
        cover.setText(String.format(Locale.US,
                "Loading, please wait…\n\nDon't open that again to avoid this timeout.\n\n%d:%02d\n\nTap to go home",
                seconds / 60, seconds % 60));
    }

    private void hideCover() {
        if (cover == null) return;
        getSystemService(WindowManager.class).removeView(cover);
        cover = null;
    }

    // React at once when a browser page changes.
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {
        if (remaining() > 0 || !BROWSERS.contains(String.valueOf(e.getPackageName()))) return;
        if (blockedAddress(getRootInActiveWindow(), 0)) block();
    }
    @Override public void onInterrupt() {}
    @Override public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        hideCover();
        worker.shutdown();
        super.onDestroy();
    }
}
