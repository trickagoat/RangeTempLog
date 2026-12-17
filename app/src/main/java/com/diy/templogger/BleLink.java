package com.diy.templogger;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

/**
 * Bluetooth LE link to the ESP32 "TempLogger" (Nordic UART Service).
 * All Listener callbacks arrive on the main thread.
 * Permissions are checked by MainActivity before connect() is called.
 */
@SuppressLint("MissingPermission")
public class BleLink {

    public interface Listener {
        void onStatus(String text);
        void onReady();
        void onDisconnected();
        void onLine(String line);
    }

    public static final String DEVICE_NAME = "TempLogger";
    private static final UUID SVC  = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E");
    private static final UUID RX   = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E"); // phone -> ESP32
    private static final UUID TX   = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E"); // ESP32 -> phone
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;

    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rxChar;
    private boolean scanning = false;
    private boolean ready = false;
    private boolean writing = false;
    private final ArrayDeque<String> writeQueue = new ArrayDeque<>();
    private final StringBuilder rxBuffer = new StringBuilder();

    public BleLink(Context context, Listener listener) {
        this.ctx = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = (bm == null) ? null : bm.getAdapter();
    }

    public boolean hasBluetooth() { return adapter != null; }
    public boolean isEnabled()    { return adapter != null && adapter.isEnabled(); }
    public boolean isBusy()       { return scanning || gatt != null; }
    public boolean isReady()      { return ready; }

    // ---------------- Connect / disconnect ----------------

    public void connect() {
        if (isBusy()) return;
        if (adapter == null) { listener.onStatus("This phone has no Bluetooth"); return; }
        scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) { listener.onStatus("Bluetooth is off"); return; }

        listener.onStatus("Searching for " + DEVICE_NAME + "…");
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build();
        scanning = true;
        scanner.startScan(null, settings, scanCallback);
        main.postDelayed(scanTimeout, 12000);
    }

    public void disconnect() {
        if (scanning) stopScan();
        if (gatt != null) {
            if (ready) {
                gatt.disconnect();          // close() happens in the callback
            } else {
                gatt.close();
                gatt = null;
            }
        }
        resetState();
        listener.onStatus("Disconnected");
        listener.onDisconnected();
    }

    private void resetState() {
        ready = false;
        writing = false;
        rxChar = null;
        writeQueue.clear();
        rxBuffer.setLength(0);
    }

    private void stopScan() {
        scanning = false;
        main.removeCallbacks(scanTimeout);
        try {
            if (scanner != null) scanner.stopScan(scanCallback);
        } catch (Exception ignored) { }
    }

    private final Runnable scanTimeout = new Runnable() {
        @Override public void run() {
            if (!scanning) return;
            stopScan();
            listener.onStatus(DEVICE_NAME + " not found. Is it powered on and nearby?");
            listener.onDisconnected();
        }
    };

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override public void onScanResult(int callbackType, ScanResult result) {
            if (!scanning) return;
            ScanRecord rec = result.getScanRecord();
            String name = (rec != null) ? rec.getDeviceName() : null;
            if (name == null) name = result.getDevice().getName();
            boolean match = DEVICE_NAME.equals(name);
            if (!match && rec != null) {
                List<ParcelUuid> uuids = rec.getServiceUuids();
                match = uuids != null && uuids.contains(new ParcelUuid(SVC));
            }
            if (!match) return;

            stopScan();
            listener.onStatus("Connecting…");
            gatt = result.getDevice().connectGatt(ctx, false, gattCallback,
                    BluetoothDevice.TRANSPORT_LE);
        }

        @Override public void onScanFailed(int errorCode) {
            scanning = false;
            main.removeCallbacks(scanTimeout);
            listener.onStatus("Bluetooth scan failed (code " + errorCode + "). Try again.");
            listener.onDisconnected();
        }
    };

    // ---------------- GATT ----------------

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {

        @Override
        public void onConnectionStateChange(final BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                post("Connected, setting up…");
                g.requestMtu(247);                      // bigger packets = faster sync
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                g.close();
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gatt != g) return;          // already handled by disconnect()
                        gatt = null;
                        resetState();
                        listener.onStatus("Disconnected");
                        listener.onDisconnected();
                    }
                });
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            g.discoverServices();
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            BluetoothGattService svc = g.getService(SVC);
            BluetoothGattCharacteristic tx = (svc == null) ? null : svc.getCharacteristic(TX);
            final BluetoothGattCharacteristic rx = (svc == null) ? null : svc.getCharacteristic(RX);
            if (tx == null || rx == null) {
                post("That device isn't a TempLogger");
                g.disconnect();
                return;
            }
            main.post(new Runnable() {
                @Override public void run() { rxChar = rx; }
            });
            g.setCharacteristicNotification(tx, true);
            BluetoothGattDescriptor d = tx.getDescriptor(CCCD);
            if (d == null) {
                post("Device setup error (no notify descriptor)");
                g.disconnect();
                return;
            }
            d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            g.writeDescriptor(d);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            main.post(new Runnable() {
                @Override public void run() {
                    ready = true;
                    listener.onStatus("Connected");
                    listener.onReady();
                }
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            main.post(new Runnable() {
                @Override public void run() {
                    writing = false;
                    pump();
                }
            });
        }

        // Android 13+
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            receive(value);
        }

        // Android 12 and older
        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            receive(c.getValue());
        }
    };

    private void post(final String status) {
        main.post(new Runnable() {
            @Override public void run() { listener.onStatus(status); }
        });
    }

    // ---------------- Receive: split incoming text into lines ----------------

    private void receive(byte[] value) {
        if (value == null || value.length == 0) return;
        final String text = new String(value, StandardCharsets.UTF_8);
        main.post(new Runnable() {
            @Override public void run() {
                rxBuffer.append(text);
                int nl;
                while ((nl = rxBuffer.indexOf("\n")) >= 0) {
                    String line = rxBuffer.substring(0, nl).replace("\r", "");
                    rxBuffer.delete(0, nl + 1);
                    listener.onLine(line);
                }
            }
        });
    }

    // ---------------- Send commands (one write at a time) ----------------

    public void send(String command) {
        if (!ready) return;
        writeQueue.add(command + "\n");
        pump();
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (writing || writeQueue.isEmpty() || gatt == null || rxChar == null) return;
        String s = writeQueue.poll();
        rxChar.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        rxChar.setValue(s.getBytes(StandardCharsets.UTF_8));
        writing = gatt.writeCharacteristic(rxChar);
        if (!writing) pump();   // write refused; skip it and try the next one
    }
}
