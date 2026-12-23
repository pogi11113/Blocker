package com.blocker;

import android.app.Activity;
import android.content.*;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.*;

public class MainActivity extends Activity {
    static final String[] MODES = {"Relaxed", "Normal", "Strict"};
    private SharedPreferences prefs;
    private TextView status;
    private Button mode;
    private LinearLayout page;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("safe", MODE_PRIVATE);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(60, 120, 60, 60);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(17, 22, 51));
        scroll.addView(page);
        setContentView(scroll);

        text("🛡️ Safe Browse", 28);
        status = text("", 17);
        button("1. Turn on the blocker", Color.rgb(62, 224, 143),
                () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button("2. Set up adult-site DNS filter", Color.rgb(255, 181, 46), () -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(
                    ClipData.newPlainText("DNS", "family.cloudflare-dns.com"));
            Toast.makeText(this, "Copied. Find Private DNS and paste it.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_WIRELESS_SETTINGS));
        });
        button("3. Keep running in background", Color.rgb(180, 140, 255), () -> {
            if (getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) {
                Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show();
                return;
            }
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    android.net.Uri.parse("package:" + getPackageName())));
        });
        mode = button("", Color.rgb(79, 168, 255), () -> {
            prefs.edit().putInt("mode", (prefs.getInt("mode", 1) + 1) % 3).apply();
            refresh();
        });
        text("Block more sites (one word or address per line)", 15);
        EditText sites = new EditText(this);
        sites.setText(prefs.getString("sites", ""));
        sites.setHint("example-site.com");
        sites.setHintTextColor(Color.GRAY);
        sites.setTextColor(Color.WHITE);
        sites.setMinLines(3);
        page.addView(sites);
        button("Save blocked sites", Color.rgb(255, 107, 138), () -> {
            prefs.edit().putString("sites", sites.getText().toString().trim()).apply();
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        });
        text("Images are checked on this phone. Nothing is saved or uploaded.", 14);
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        String on = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        boolean active = on != null && on.contains(getPackageName() + "/");
        status.setText((active ? "✅ Protection is ON" : "❌ Protection is OFF")
                + "\nPages blocked: " + prefs.getInt("blocked", 0));
        mode.setText("Strictness: " + MODES[prefs.getInt("mode", 1)]);
    }

    private TextView text(String value, int size) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, 24, 0, 24);
        page.addView(view);
        return view;
    }

    private Button button(String label, int color, Runnable action) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextSize(17);
        view.setTextColor(Color.rgb(17, 22, 51));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(40);
        view.setBackground(shape);
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, 160);
        p.topMargin = 36;
        page.addView(view, p);
        return view;
    }
}
