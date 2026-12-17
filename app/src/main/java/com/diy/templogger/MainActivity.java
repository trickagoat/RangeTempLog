package com.diy.templogger;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity implements BleLink.Listener {

    private static final int REQ_PERMS = 1;
    private static final int REQ_BT_ON = 2;
    private static final int REQ_SAVE = 3;

    private static final long HOUR = 3600000L;
    private static final long[] RANGES = { 6 * HOUR, 24 * HOUR, 7 * 24 * HOUR, 30 * 24 * HOUR, 0 };
    private static final String[] RANGE_LABELS = { "6H", "24H", "7D", "30D", "All" };

    private static final Pattern DATA =
            Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}),(-?\\d+(?:\\.\\d+)?)$");
    private static final Pattern END = Pattern.compile("^--- END ?(\\d*) ?---$");

    private BleLink ble;
    private DataStore store;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TextView statusText, currentText, currentTime, statsText;
    private Button connectBtn, syncBtn;
    private final List<Button> rangeButtons = new ArrayList<>();
    private ChartView chart;
    private int rangeIndex = 1;   // 24H

    // Sync state
    private boolean syncing = false;
    private boolean inBlock = false;
    private int blockLines = 0;
    private int blockAdded = 0;
    private String blockMaxTs = null;
    private long lastRxTime = 0;

    // ---------------- Setup ----------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("templogger", MODE_PRIVATE);
        store = new DataStore(getFilesDir());
        ble = new BleLink(this, this);
        rangeIndex = prefs.getInt("range", 1);
        buildUi();
        refreshChart();
        updateButtons();
    }

    private int px(int dpVal) {
        return Math.round(dpVal * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(12), px(8), px(12), px(8));
        root.setBackgroundColor(Color.WHITE);

        statusText = new TextView(this);
        statusText.setTextColor(Color.GRAY);
        statusText.setText("Not connected");
        root.addView(statusText);

        currentText = new TextView(this);
        currentText.setTextSize(40);
        currentText.setTypeface(Typeface.DEFAULT_BOLD);
        currentText.setTextColor(Color.rgb(33, 33, 33));
        currentText.setGravity(Gravity.CENTER_HORIZONTAL);
        currentText.setText("--.-°");
        root.addView(currentText);

        currentTime = new TextView(this);
        currentTime.setGravity(Gravity.CENTER_HORIZONTAL);
        currentTime.setTextColor(Color.GRAY);
        root.addView(currentTime);

        LinearLayout row1 = row();
        connectBtn = button("Connect", row1);
        syncBtn = button("Sync", row1);
        root.addView(row1);

        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (ble.isBusy()) ble.disconnect();
                else startConnect();
            }
        });
        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startSync(false); }
        });
        syncBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                startSync(true);
                return true;
            }
        });

        LinearLayout row2 = row();
        for (int i = 0; i < RANGES.length; i++) {
            final int idx = i;
            Button b = button(RANGE_LABELS[i], row2);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    rangeIndex = idx;
                    prefs.edit().putInt("range", idx).apply();
                    refreshChart();
                }
            });
            rangeButtons.add(b);
        }
        root.addView(row2);

        statsText = new TextView(this);
        statsText.setTextColor(Color.rgb(66, 66, 66));
        statsText.setPadding(0, px(4), 0, px(4));
        root.addView(statsText);

        chart = new ChartView(this);
        root.addView(chart, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout row3 = row();
        Button saveBtn = button("Save CSV", row3);
        Button clearBtn = button("Clear phone data", row3);
        root.addView(row3);

        saveBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveCsv(); }
        });
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { confirmClear(); }
        });

        setContentView(root);
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private Button button(String label, LinearLayout parent) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        parent.addView(b, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return b;
    }

    private void updateButtons() {
        connectBtn.setText(ble.isBusy() ? "Disconnect" : "Connect");
        syncBtn.setEnabled(ble.isReady() && !syncing);
        for (int i = 0; i < rangeButtons.size(); i++) {
            Button b = rangeButtons.get(i);
            b.setAlpha(i == rangeIndex ? 1f : 0.45f);
            b.setTypeface(i == rangeIndex ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
    }

    // ---------------- Permissions & connecting ----------------

    private String[] neededPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[] { Manifest.permission.BLUETOOTH_SCAN,
                                  Manifest.permission.BLUETOOTH_CONNECT };
        }
        return new String[] { Manifest.permission.ACCESS_FINE_LOCATION };
    }

    private void startConnect() {
        if (!ble.hasBluetooth()) { onStatus("This phone has no Bluetooth"); return; }
        List<String> missing = new ArrayList<>();
        for (String p : neededPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        }
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            return;
        }
        if (!ble.isEnabled()) {
            startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_BT_ON);
            return;
        }
        ble.connect();
        updateButtons();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQ_PERMS) return;
        boolean ok = results.length > 0;
        for (int r : results) ok &= (r == PackageManager.PERMISSION_GRANTED);
        if (ok) startConnect();
        else onStatus(Build.VERSION.SDK_INT >= 31
                ? "Needs the 'Nearby devices' permission to find the logger"
                : "Needs the 'Location' permission to scan for Bluetooth devices");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_BT_ON && resultCode == RESULT_OK) {
            startConnect();
        } else if (requestCode == REQ_SAVE && resultCode == RESULT_OK && data != null) {
            writeCsv(data.getData());
        }
    }

    // ---------------- BleLink.Listener ----------------

    @Override
    public void onStatus(String text) {
        statusText.setText(text);
        updateButtons();
    }

    @Override
    public void onReady() {
        updateButtons();
        ble.send("NOW");
        startSync(false);                    // fetch anything new right away
        handler.removeCallbacks(poller);
        handler.postDelayed(poller, 15000);
    }

    @Override
    public void onDisconnected() {
        handler.removeCallbacks(poller);
        handler.removeCallbacks(watchdog);
        if (syncing) {
            store.flush();
            syncing = false;
            inBlock = false;
            refreshChart();
        }
        updateButtons();
    }

    @Override
    public void onLine(String raw) {
        String line = raw.trim();
        lastRxTime = System.currentTimeMillis();
        if (line.isEmpty()) return;

        if (line.equals("--- BEGIN ---")) {
            inBlock = true;
            blockLines = 0;
            blockAdded = 0;
            blockMaxTs = null;
            return;
        }

        Matcher end = END.matcher(line);
        if (end.matches()) {
            inBlock = false;
            int expected = end.group(1).isEmpty() ? -1 : Integer.parseInt(end.group(1));
            finishSync(expected);
            return;
        }

        Matcher m = DATA.matcher(line);
        if (inBlock) {
            blockLines++;
            if (m.matches()) {
                String ts = m.group(1);
                if (store.add(ts, m.group(2))) blockAdded++;
                if (blockMaxTs == null || ts.compareTo(blockMaxTs) > 0) blockMaxTs = ts;
            }
            if (blockLines % 250 == 0) statusText.setText("Receiving… " + blockLines + " lines");
        } else if (m.matches()) {
            // Reply to NOW: live reading (not stored; the logger saves its own each minute)
            currentText.setText(m.group(2) + "°");
            currentTime.setText("Live · " + m.group(1).substring(11, 16));
        } else if (line.startsWith("SD error") || line.startsWith("No log file")) {
            statusText.setText("Logger: " + line);
            if (syncing) { syncing = false; handler.removeCallbacks(watchdog); updateButtons(); }
        }
    }

    // ---------------- Sync ----------------

    /** full = true re-downloads the whole log (long-press Sync). */
    private void startSync(boolean full) {
        if (!ble.isReady() || syncing) return;
        String mark = full ? null : prefs.getString("syncMark", null);
        syncing = true;
        inBlock = false;
        lastRxTime = System.currentTimeMillis();
        ble.send(mark == null ? "DUMP" : "SINCE " + mark);
        statusText.setText(mark == null ? "Downloading full log…" : "Fetching new readings…");
        handler.removeCallbacks(watchdog);
        handler.postDelayed(watchdog, 5000);
        updateButtons();
    }

    private void finishSync(int expected) {
        if (!syncing) return;
        syncing = false;
        handler.removeCallbacks(watchdog);
        store.flush();

        boolean complete = expected < 0 || expected == blockLines;
        if (complete) {
            if (blockMaxTs != null) {
                String old = prefs.getString("syncMark", null);
                if (old == null || blockMaxTs.compareTo(old) > 0) {
                    prefs.edit().putString("syncMark", blockMaxTs).apply();
                }
            }
            statusText.setText(blockAdded == 0 ? "Up to date"
                    : "Synced " + blockAdded + " new reading" + (blockAdded == 1 ? "" : "s"));
        } else {
            statusText.setText("Transfer incomplete (" + blockLines + " of " + expected
                    + " lines). Tap Sync to retry.");
        }
        refreshChart();
        updateButtons();
    }

    // Gives up if the logger stops sending during a sync
    private final Runnable watchdog = new Runnable() {
        @Override public void run() {
            if (!syncing) return;
            if (System.currentTimeMillis() - lastRxTime > 30000) {
                syncing = false;
                inBlock = false;
                store.flush();
                statusText.setText("Sync timed out. Tap Sync to retry.");
                refreshChart();
                updateButtons();
            } else {
                handler.postDelayed(this, 5000);
            }
        }
    };

    // Asks for a live reading every 15 s while connected
    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (!ble.isReady()) return;
            if (!syncing) ble.send("NOW");
            handler.postDelayed(this, 15000);
        }
    };

    // ---------------- Chart & stats ----------------

    private void refreshChart() {
        updateButtons();
        if (store.isEmpty()) {
            chart.setData(new long[0], new float[0], 0, 1);
            statsText.setText("No readings on this phone yet");
            return;
        }
        long end = store.lastTime();
        long range = RANGES[rangeIndex];
        long start = (range == 0) ? store.firstTime() : end - range;

        SortedMap<Long, Float> sub = store.range(start, end);
        int n = sub.size();
        long[] t = new long[n];
        float[] v = new float[n];
        int i = 0;
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        double sum = 0;
        for (Map.Entry<Long, Float> e : sub.entrySet()) {
            t[i] = e.getKey();
            v[i] = e.getValue();
            min = Math.min(min, v[i]);
            max = Math.max(max, v[i]);
            sum += v[i];
            i++;
        }
        chart.setData(t, v, start, end);

        if (!ble.isReady() || currentText.getText().toString().startsWith("--")) {
            currentText.setText(String.format(Locale.US, "%.1f°", store.lastValue()));
            currentTime.setText("Last logged · " + new SimpleDateFormat("MMM d HH:mm",
                    Locale.getDefault()).format(new Date(end)));
        }

        if (n == 0) {
            statsText.setText("No readings in this range");
        } else {
            statsText.setText(String.format(Locale.US,
                    "Min %.1f°   Max %.1f°   Avg %.1f°   (%,d readings)",
                    min, max, sum / n, n));
        }
    }

    // ---------------- Save / clear ----------------

    private void saveCsv() {
        if (store.isEmpty()) {
            Toast.makeText(this, "Nothing to save yet", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/csv");
        i.putExtra(Intent.EXTRA_TITLE, "templog-"
                + new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()) + ".csv");
        startActivityForResult(i, REQ_SAVE);
    }

    private void writeCsv(Uri uri) {
        if (uri == null) return;
        try (OutputStream os = getContentResolver().openOutputStream(uri)) {
            if (os == null) throw new java.io.IOException("Could not open file");
            store.writeCsv(os);
            Toast.makeText(this, "Saved " + store.size() + " readings", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle("Clear phone data?")
                .setMessage("Deletes the readings stored in this app. The log on the "
                        + "logger's SD card is not touched, and the next Sync will "
                        + "download it all again.")
                .setPositiveButton("Clear", (d, w) -> {
                    store.clear();
                    prefs.edit().remove("syncMark").apply();
                    currentText.setText("--.-°");
                    currentTime.setText("");
                    refreshChart();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        store.flush();
        if (ble.isBusy()) ble.disconnect();
        super.onDestroy();
    }
}
