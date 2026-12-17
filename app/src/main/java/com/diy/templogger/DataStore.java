package com.diy.templogger;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Readings kept on the phone: time (ms) -> temperature.
 * Saved as a CSV file in the app's private storage; duplicates are ignored.
 */
public class DataStore {

    private final TreeMap<Long, Float> data = new TreeMap<>();
    private final File file;
    private final StringBuilder pending = new StringBuilder();
    private final SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);

    public DataStore(File dir) {
        file = new File(dir, "readings.csv");
        fmt.setLenient(false);
        load();
    }

    public long parseTime(String ts) {
        try {
            Date d = fmt.parse(ts);
            return (d == null) ? -1 : d.getTime();
        } catch (ParseException e) {
            return -1;
        }
    }

    public String formatTime(long t) {
        return fmt.format(new Date(t));
    }

    /** Adds a reading. Returns true if it was new. */
    public boolean add(String timestamp, String value) {
        long t = parseTime(timestamp);
        if (t < 0 || data.containsKey(t)) return false;
        float v;
        try {
            v = Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return false;
        }
        data.put(t, v);
        pending.append(timestamp).append(',').append(value).append('\n');
        return true;
    }

    /** Writes newly added readings to the file. */
    public void flush() {
        if (pending.length() == 0) return;
        try (FileWriter w = new FileWriter(file, true)) {
            w.write(pending.toString());
            pending.setLength(0);
        } catch (IOException ignored) { }
    }

    private void load() {
        if (!file.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = r.readLine()) != null) {
                int comma = line.indexOf(',');
                if (comma < 0) continue;
                long t = parseTime(line.substring(0, comma));
                if (t < 0) continue;
                try {
                    data.put(t, Float.parseFloat(line.substring(comma + 1).trim()));
                } catch (NumberFormatException ignored) { }
            }
        } catch (IOException ignored) { }
    }

    public void clear() {
        data.clear();
        pending.setLength(0);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    public int size()       { return data.size(); }
    public boolean isEmpty(){ return data.isEmpty(); }
    public long firstTime() { return data.firstKey(); }
    public long lastTime()  { return data.lastKey(); }
    public float lastValue(){ return data.lastEntry().getValue(); }

    /** Readings with start <= time <= end. */
    public SortedMap<Long, Float> range(long start, long end) {
        return data.subMap(start, true, end, true);
    }

    public void writeCsv(OutputStream os) throws IOException {
        Writer w = new OutputStreamWriter(os, StandardCharsets.UTF_8);
        w.write("time,temp\n");
        for (Map.Entry<Long, Float> e : data.entrySet()) {
            w.write(formatTime(e.getKey()));
            w.write(',');
            w.write(String.format(Locale.US, "%.1f", e.getValue()));
            w.write('\n');
        }
        w.flush();
    }
}
