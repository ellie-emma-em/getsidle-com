package com.sidle.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothStatusCodes;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.ConnectPolicy;
import com.sidle.protocol.extension.Radio;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import com.sidle.protocol.core.Envelope;

/**
 * Android BLE transport. The GATT connection is deliberately short-lived: scan, connect,
 * exchange newline-delimited profile/relay/envelope frames, disconnect. Advertising continues
 * at low power so other phones can find this one.
 *
 * Core objects never touch Android classes. This class is the concrete Radio adapter.
 *
 * Permissions: {@link #start(byte[])} verifies {@link #hasPermissions(Context)} before touching
 * the radio, and every path that can still run after a grant is revoked converts the resulting
 * {@link SecurityException} into a stop or a status message. Because the grant is checked once at
 * this seam, lint's per-call MissingPermission check is suppressed for the class.
 */
@SuppressLint("MissingPermission")
public final class BleMesh implements MeshRadio {
    public interface Callback {
        /** Own profile, queued relay Cells, and encrypted envelopes, one per line. */
        List<String> localFrames();

        /**
         * True when this node is holding frames a peer still has to receive, which shortens the
         * wait before dialling it again.
         */
        boolean hasPendingData();

        /** Called for each complete remote frame (P, R, E, B, or A). */
        void onRemoteFrame(String frame, int rssi);

        void onStatus(String message);

        /** Something the owner must show as a problem, kept visible until it is cleared. */
        void onFailure(String message);

        /** Lifecycle breadcrumb for the on-device log: scan, connect, GATT, advertise. */
        void onTrace(String line);

        void onAdvertisement(String shortToken, int rssi);
    }

    private static final UUID SERVICE_UUID =
            UUID.fromString("8f7a4f2c-1f7e-4b47-9b7c-9a7f9a2f6d10");
    private static final UUID CONTROL_UUID =
            UUID.fromString("8f7a4f2c-1f7e-4b47-9b7c-9a7f9a2f6d11");
    private static final UUID DATA_UUID =
            UUID.fromString("8f7a4f2c-1f7e-4b47-9b7c-9a7f9a2f6d12");
    private static final UUID CCCD =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");
    private static final ParcelUuid SERVICE_DATA =
            ParcelUuid.fromString("0000fac0-0000-1000-8000-00805f9b34fb");

    private static final int SCAN_WINDOW_MS = 9000;
    private static final int SCAN_PERIOD_MS = 30000;
    private static final int CONNECT_TIMEOUT_MS = 25000;
    private static final int SYNC_TIMEOUT_MS = 15000;
    private static final int MAX_NOTIFY_ATTEMPTS = 3;
    private static final long NOTIFY_RETRY_MS = 350L;
    private static final long DEFER_DIAL_MS = 10000L;
    private static final long RETRY_AFTER_MS = 60000L;
    /** Wait before redialling a peer this node still owes frames to. */
    private static final long URGENT_RETRY_AFTER_MS = 5000L;
    /**
     * Cap on urgent dials for one peer inside a scan cycle. A peer that stays out of range must not
     * turn a queued message into a five-second scan loop for seven days.
     */
    private static final int MAX_URGENT_ATTEMPTS = 4;
    private static final int MAX_SESSION_BYTES = 96 * 1024;
    private static final int MAX_ADVERTISE_ATTEMPTS = 3;
    private static final String TAG = "Sidle";
    /** What Android reports when the local adapter address is not readable. */
    private static final String UNKNOWN_ADDRESS = "02:00:00:00:00:00";

    private final Context context;
    private final Callback callback;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Queue<BluetoothDevice> connectQueue = new LinkedList<BluetoothDevice>();
    private final Map<String, Integer> advertisedRssi = new HashMap<String, Integer>();
    private final Set<String> deferredPeers = new HashSet<String>();
    private final Map<String, Integer> urgentAttempts = new HashMap<String, Integer>();
    private final ConnectPolicy connectPolicy =
            new ConnectPolicy(RETRY_AFTER_MS, URGENT_RETRY_AFTER_MS);
    private final ConcurrentLinkedQueue<Cell> relays = new ConcurrentLinkedQueue<Cell>();

    private BluetoothAdapter adapter;
    private BluetoothLeAdvertiser advertiser;
    private BluetoothLeScanner scanner;
    private BluetoothGattServer gattServer;
    private BluetoothGatt client;
    private BluetoothDevice clientDevice;
    private ClientSession clientSession;
    private boolean running;
    private boolean scanning;
    private boolean connecting;
    private boolean resyncRequested;
    private int activeConnections;
    private int clientRssi = -75;
    private int advertiseAttempts;
    private int scanFailures;
    private byte[] advertiseToken = new byte[0];

    public BleMesh(Context context, Callback callback) {
        this.context = context.getApplicationContext();
        this.callback = callback;
    }

    public static boolean hasPermissions(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                    == PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                    == PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public synchronized boolean start(byte[] identityHash) {
        if (running) {
            return true;
        }
        if (!hasPermissions(context)) {
            reportFailure("start", "Bluetooth permissions are not granted");
            return false;
        }
        BluetoothManager manager = (BluetoothManager) context.getSystemService(
                Context.BLUETOOTH_SERVICE);
        adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            reportFailure("start", "Bluetooth is off");
            return false;
        }
        // isMultipleAdvertisementSupported() is advisory only: phones report false and then
        // advertise fine, and the value flaps while Wi-Fi reassociates. Never refuse to start on
        // it; the AdvertiseCallback reports what the stack actually did.
        if (!adapter.isMultipleAdvertisementSupported()) {
            Log.i(TAG, "adapter reports no multi-advertisement support; trying anyway");
        }
        try {
            createGattServer();
            running = true;
            advertiseToken = identityHash;
            advertiseAttempts = 0;
            scanFailures = 0;
            attemptAdvertising();
            scheduleScanCycle();
            callback.onStatus("Nearby mode is on");
            callback.onTrace("started: GATT service up, advertising, scanning");
            return true;
        } catch (SecurityException denied) {
            reportFailure("start", "Bluetooth permission was revoked");
            stop();
            return false;
        } catch (RuntimeException failure) {
            // A stack that refuses the GATT service, advertising, or the scanner must fail into a
            // visible status instead of crashing the foreground service.
            reportFailure("start", "Nearby mode could not start: " + describe(failure));
            stop();
            return false;
        }
    }

    private void reportFailure(String stage, String message) {
        Log.w(TAG, stage + ": " + message);
        callback.onFailure(message);
    }

    private void reportFailure(String stage, RuntimeException failure) {
        Log.w(TAG, stage + " failed", failure);
        callback.onFailure("Bluetooth " + stage + " failed: " + describe(failure));
    }

    private void trace(String line) {
        Log.i(TAG, line);
        callback.onTrace(line);
    }

    private static String describe(RuntimeException failure) {
        String message = failure.getMessage();
        return message == null || message.isEmpty()
                ? failure.getClass().getSimpleName() : message;
    }

    public synchronized void stop() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        stopScan();
        stopAdvertising();
        closeClient();
        if (gattServer != null) {
            try {
                gattServer.clearServices();
            } catch (SecurityException ignored) {
            }
            try {
                gattServer.close();
            } catch (SecurityException ignored) {
            }
            gattServer = null;
        }
        connectQueue.clear();
        serverSessions.clear();
        advertisedRssi.clear();
        connecting = false;
        activeConnections = 0;
        advertiseAttempts = 0;
        scanFailures = 0;
        connectPolicy.clear();
        // Deliberately silent about status: the owner sets it, so a start failure it just
        // reported is not overwritten by "Nearby mode is off" on the way down.
        Log.i(TAG, "stopped");
    }

    public boolean isRunning() {
        return running;
    }

    public int relayQueueSize() {
        return relays.size();
    }

    /** Asks the transport to look for a nearby peer promptly after a local send. */
    public synchronized void requestSync() {
        if (!running) {
            return;
        }
        if (connecting || client != null) {
            // A transfer is already in flight: ask again once it finishes instead of dropping the
            // request, so a message typed mid-exchange still leaves promptly.
            resyncRequested = true;
            return;
        }
        if (pushPendingToServer()) {
            return;
        }
        startScan();
        handler.removeCallbacks(stopScanRunnable);
        handler.postDelayed(stopScanRunnable, SCAN_WINDOW_MS);
    }

    public List<Cell> takeRelays(int maximum) {
        ArrayList<Cell> result = new ArrayList<Cell>();
        Cell cell;
        while (result.size() < maximum && (cell = relays.poll()) != null) {
            result.add(cell);
        }
        return result;
    }

    public void requeueRelays(List<Cell> cells) {
        relays.addAll(cells);
    }

    @Override
    public void onReceive(Object frame) {
        // Inbound frames are handed to MeshController directly; this seam is intentionally
        // unused in the concrete adapter.
    }

    @Override
    public void onSend(Object frame) {
        if (frame instanceof Cell) {
            relays.add((Cell) frame);
        }
    }

    @Override
    public Object onTransmit(Object frame) {
        return Integer.valueOf(1);
    }

    @Override
    public Object onReceiveDelayMs(Object frame) {
        return null;
    }

    @Override
    public boolean isAvailable() {
        return running && adapter != null && adapter.isEnabled();
    }

    private void createGattServer() {
        BluetoothManager manager = (BluetoothManager) context.getSystemService(
                Context.BLUETOOTH_SERVICE);
        gattServer = manager == null ? null : manager.openGattServer(context, serverCallback);
        if (gattServer == null) {
            throw new IllegalStateException("Android refused to open a GATT server");
        }
        BluetoothGattService service = new BluetoothGattService(
                SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY);
        BluetoothGattCharacteristic control = new BluetoothGattCharacteristic(
                CONTROL_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE
                        | BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                BluetoothGattCharacteristic.PERMISSION_WRITE);
        BluetoothGattCharacteristic data = new BluetoothGattCharacteristic(
                DATA_UUID,
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ);
        data.addDescriptor(new BluetoothGattDescriptor(
                CCCD, BluetoothGattDescriptor.PERMISSION_READ
                | BluetoothGattDescriptor.PERMISSION_WRITE));
        service.addCharacteristic(control);
        service.addCharacteristic(data);
        if (!gattServer.addService(service)) {
            throw new IllegalStateException("Android refused the Sidle GATT service");
        }
    }

    private void attemptAdvertising() {
        if (!running) {
            return;
        }
        try {
            advertiser = adapter.getBluetoothLeAdvertiser();
            if (advertiser == null) {
                reportFailure("advertise", "Bluetooth LE advertising is unavailable; "
                        + "this phone can still scan and connect");
                return;
            }
            AdvertiseSettings settings = new AdvertiseSettings.Builder()
                    .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
                    .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                    .setConnectable(true)
                    .setTimeout(0)
                    .build();
            byte[] token = new byte[8];
            System.arraycopy(advertiseToken, 0, token, 0,
                    Math.min(8, advertiseToken.length));
            AdvertiseData data = new AdvertiseData.Builder()
                    .setIncludeDeviceName(false)
                    .addServiceData(SERVICE_DATA, token)
                    .build();
            // Returns void: the real answer arrives in advertiseCallback.onStartFailure.
            advertiser.startAdvertising(settings, data, advertiseCallback);
            trace("advertising requested");
        } catch (SecurityException denied) {
            reportFailure("advertise", "Bluetooth advertise permission was revoked");
        } catch (RuntimeException failure) {
            reportFailure("advertise", failure);
        }
    }

    private void stopAdvertising() {
        if (advertiser != null) {
            try {
                advertiser.stopAdvertising(advertiseCallback);
            } catch (SecurityException ignored) {
            }
            advertiser = null;
        }
    }

    private int urgentAttemptsFor(String address) {
        Integer used = urgentAttempts.get(address);
        return used == null ? 0 : used.intValue();
    }

    private void scheduleScanCycle() {
        if (!running) {
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (!running) {
                        return;
                    }
                    if (!connecting && client == null) {
                        urgentAttempts.clear();
                        startScan();
                        handler.postDelayed(stopScanRunnable, SCAN_WINDOW_MS);
                    }
                    handler.postDelayed(this, SCAN_PERIOD_MS);
                }
            }
        }, 1500L);
    }

    private final Runnable stopScanRunnable = new Runnable() {
        @Override
        public void run() {
            stopScan();
        }
    };

    private void startScan() {
        if (scanning || adapter == null || !running) {
            return;
        }
        try {
            scanner = adapter.getBluetoothLeScanner();
        } catch (RuntimeException failure) {
            scanner = null;
        }
        if (scanner == null) {
            reportFailure("scan", "Bluetooth scanner is unavailable");
            scheduleScanRetry();
            return;
        }
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build();
        // Match on the service-data UUID alone: Android reads a null data/mask pair as "any
        // payload for this UUID", while zero-length arrays are compared literally by some stacks.
        ScanFilter filter = new ScanFilter.Builder()
                .setServiceData(SERVICE_DATA, null, null)
                .build();
        try {
            scanner.startScan(Collections.singletonList(filter), settings, scanCallback);
            scanning = true;
            scanFailures = 0;
            trace("scan started");
        } catch (SecurityException denied) {
            reportFailure("scan", "Bluetooth scan permission was revoked");
        } catch (RuntimeException failure) {
            reportFailure("scan", failure);
            scanner = null;
            scheduleScanRetry();
        }
    }

    /**
     * Android can leave a scanner unusable for the rest of the process after
     * SCAN_FAILED_APPLICATION_REGISTRATION_FAILED (2) or SCAN_FAILED_INTERNAL_ERROR (3): every
     * later startScan fails without a callback. Drop the reference and back off so a fresh
     * registration is tried instead of a dead one.
     */
    private void scheduleScanRetry() {
        if (!running) {
            return;
        }
        final long delay = Math.min(60_000L, 2_000L << Math.min(5, scanFailures));
        scanFailures++;
        trace("scan retry in " + (delay / 1000L) + "s");
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (running && !connecting && client == null) {
                        startScan();
                        handler.removeCallbacks(stopScanRunnable);
                        handler.postDelayed(stopScanRunnable, SCAN_WINDOW_MS);
                    }
                }
            }
        }, delay);
    }

    private void stopScan() {
        if (!scanning || scanner == null) {
            scanning = false;
            return;
        }
        try {
            scanner.stopScan(scanCallback);
        } catch (SecurityException ignored) {
        }
        scanning = false;
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            if (result == null || result.getScanRecord() == null) {
                return;
            }
            byte[] data = result.getScanRecord().getServiceData(SERVICE_DATA);
            if (data == null || data.length < 8) {
                return;
            }
            String token = Envelope.hex(data).substring(0, 16);
            int rssi = result.getRssi();
            synchronized (BleMesh.this) {
                try {
                    String address = result.getDevice().getAddress();
                    advertisedRssi.put(address, Integer.valueOf(rssi));
                    callback.onAdvertisement(token, rssi);
                    if (!running || connecting || client != null) {
                        return;
                    }
                    if (!connectPolicy.mayAttempt(address, System.currentTimeMillis(),
                            callback.hasPendingData())) {
                        return;
                    }
                    connectQueue.add(result.getDevice());
                    connectNext();
                } catch (RuntimeException failure) {
                    reportFailure("scan result", failure);
                }
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            synchronized (BleMesh.this) {
                if (errorCode == ScanCallback.SCAN_FAILED_ALREADY_STARTED) {
                    // Our own registration is still live, so keep collecting results.
                    scanning = true;
                    return;
                }
                scanning = false;
                scanner = null;
                reportFailure("scan", describeScanFailure(errorCode) + "; retrying");
                scheduleScanRetry();
            }
        }
    };

    private final AdvertiseCallback advertiseCallback = new AdvertiseCallback() {
        @Override
        public void onStartSuccess(AdvertiseSettings settingsInEffect) {
            synchronized (BleMesh.this) {
                advertiseAttempts = 0;
                trace("advertising");
            }
            // Other phones can now find this one.
            callback.onStatus("Advertising nearby");
        }

        @Override
        public void onStartFailure(final int errorCode) {
            synchronized (BleMesh.this) {
                if (!running) {
                    return;
                }
                String reason = describeAdvertiseFailure(errorCode);
                Log.w(TAG, "advertise failed: " + reason);
                // A radio that genuinely cannot advertise, or a data error, will not fix itself.
                // Everything else (too many advertisers, already advertising, internal error) is
                // a transient bus state that clears within seconds.
                boolean permanent = errorCode == AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED
                        || errorCode == AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE;
                if (permanent || advertiseAttempts >= MAX_ADVERTISE_ATTEMPTS) {
                    // Keep running: a phone that cannot advertise can still scan, connect and
                    // pull data, so the mesh is degraded rather than off.
                    reportFailure("advertise", reason + "; this phone can still scan and connect");
                    return;
                }
                advertiseAttempts++;
                final long delay = 2_000L * advertiseAttempts;
                trace("advertise retry " + advertiseAttempts + " in " + (delay / 1000L) + "s");
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        synchronized (BleMesh.this) {
                            stopAdvertising();
                            attemptAdvertising();
                        }
                    }
                }, delay);
            }
        }
    };

    private static String describeAdvertiseFailure(int errorCode) {
        switch (errorCode) {
            case AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE:
                return "advertisement data too large";
            case AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS:
                return "too many advertisers";
            case AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED:
                return "already advertising";
            case AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED:
                return "advertising is not supported by this radio";
            case AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR:
                return "internal Bluetooth error while advertising";
            default:
                return "advertising failed (" + errorCode + ")";
        }
    }

    private static String describeScanFailure(int errorCode) {
        switch (errorCode) {
            case ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED:
                return "Bluetooth scan registration failed";
            case ScanCallback.SCAN_FAILED_INTERNAL_ERROR:
                return "internal Bluetooth error while scanning";
            case ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED:
                return "scanning is not supported by this radio";
            case ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES:
                return "out of Bluetooth hardware resources";
            case ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY:
                return "scanning too frequently";
            default:
                return "Bluetooth scan failed (" + errorCode + ")";
        }
    }

    /**
     * Two phones that see each other at the same moment both dial, which leaves a pair with two
     * GATT links and two half-used sessions. The device with the lower address dials; the other
     * waits one deferral window, then dials anyway if the peer never did, so a one-sided failure
     * still connects.
     */
    private boolean deferToPeerDial(BluetoothDevice device, String address) {
        String local = localAddress();
        if (local == null || UNKNOWN_ADDRESS.equals(local) || deferredPeers.contains(address)) {
            return false;
        }
        if (address.compareToIgnoreCase(local) < 0) {
            return false;
        }
        deferredPeers.add(address);
        trace("waiting for peer " + address + " to dial us first");
        final BluetoothDevice target = device;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (!running || connecting || client != null || activeConnections > 0) {
                        return;
                    }
                    connectQueue.add(target);
                    connectNext();
                }
            }
        }, DEFER_DIAL_MS);
        return true;
    }

    @SuppressLint("HardwareIds")
    private String localAddress() {
        try {
            BluetoothAdapter current = adapter;
            if (current == null) {
                current = defaultAdapter();
            }
            return current == null ? null : current.getAddress();
        } catch (SecurityException denied) {
            return null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * The system adapter, asked for the way a current app has to ask. The static getter still works but
     * is deprecated, and the manager route is the one that keeps working when the phone is running more
     * than one profile.
     */
    private BluetoothAdapter defaultAdapter() {
        BluetoothManager manager = (BluetoothManager)
                context.getSystemService(Context.BLUETOOTH_SERVICE);
        return manager == null ? null : manager.getAdapter();
    }

    private void connectNext() {
        if (connecting || client != null || !running) {
            return;
        }
        BluetoothDevice device = connectQueue.poll();
        if (device == null) {
            return;
        }
        long now = System.currentTimeMillis();
        String address = device.getAddress();
        // The retry window is checked at the moment of the attempt and recorded only once the
        // attempt is real. Checking it against a timestamp taken at discovery time threw away
        // every peer that had just been queued, so no connection was ever attempted.
        boolean urgent = callback.hasPendingData() && urgentAttemptsFor(address) < MAX_URGENT_ATTEMPTS;
        if (!connectPolicy.mayAttempt(address, now, urgent)) {
            return;
        }
        if (serverSessions.containsKey(address)) {
            // The peer is already connected to us in the other direction; a second link per pair
            // only splits the data channel.
            return;
        }
        if (!urgent && deferToPeerDial(device, address)) {
            return;
        }
        stopScan();
        connecting = true;
        clientDevice = device;
        Integer rssi = advertisedRssi.get(address);
        clientRssi = rssi == null ? -75 : rssi.intValue();
        try {
            BluetoothGatt gatt = device.connectGatt(context, false, clientCallback,
                    BluetoothDevice.TRANSPORT_LE);
            if (gatt == null) {
                // Returned when the stack is out of GATT clients or the adapter is resetting.
                connecting = false;
                clientDevice = null;
                reportFailure("connect", "Bluetooth refused the connection to " + address);
                scheduleRetrySoon();
                return;
            }
            client = gatt;
            clientSession = new ClientSession(device);
            connectPolicy.recordAttempt(address, now);
            if (urgent) {
                urgentAttempts.put(address, Integer.valueOf(urgentAttemptsFor(address) + 1));
            }
            trace("connecting to peer " + address + (urgent ? " (queued data waiting)" : ""));
            handler.postDelayed(clientTimeout, CONNECT_TIMEOUT_MS);
        } catch (SecurityException denied) {
            connecting = false;
            reportFailure("connect", "Bluetooth connect permission was revoked");
            closeClient();
        } catch (RuntimeException failure) {
            connecting = false;
            reportFailure("connect", failure);
            closeClient();
        }
    }

    private final Runnable clientTimeout = new Runnable() {
        @Override
        public void run() {
            synchronized (BleMesh.this) {
                if (connecting) {
                    trace("sync timed out");
                    callback.onStatus("A nearby sync timed out");
                    closeClient();
                }
            }
        }
    };

    private synchronized void closeClient() {
        handler.removeCallbacks(clientTimeout);
        if (client != null) {
            try {
                client.disconnect();
                client.close();
            } catch (SecurityException ignored) {
            }
        }
        client = null;
        clientDevice = null;
        clientSession = null;
        connecting = false;
    }

    private final BluetoothGattCallback clientCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            synchronized (BleMesh.this) {
                try {
                    if (gatt != client) {
                        return;
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS
                            || newState != BluetoothProfile.STATE_CONNECTED) {
                        trace("link ended (status " + status + ", state " + newState + ")");
                        closeClient();
                        scheduleRetrySoon();
                        return;
                    }
                    trace("link up, discovering services");
                    if (!gatt.discoverServices()) {
                        trace("service discovery refused");
                        closeClient();
                        scheduleRetrySoon();
                    }
                } catch (RuntimeException failure) {
                    // Permission revoked mid-session, adapter reset, stack exception: none of
                    // these may escape a BLE callback, because that kills the app process.
                    reportFailure("connection", failure);
                    closeClient();
                    scheduleRetrySoon();
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            synchronized (BleMesh.this) {
                if (gatt != client || status != BluetoothGatt.GATT_SUCCESS) {
                    closeClient();
                    scheduleRetrySoon();
                    return;
                }
                clientSession.ready = true;
                trace("services discovered");
                if (!gatt.requestMtu(517)) {
                    enableNotifications(gatt);
                } else {
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (clientSession != null && !clientSession.notificationsEnabled) {
                                enableNotifications(gatt);
                            }
                        }
                    }, 1500L);
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt gatt, int mtu, int status) {
            synchronized (BleMesh.this) {
                if (gatt == client && clientSession != null) {
                    clientSession.mtu = Math.max(23, mtu);
                }
                if (gatt == client) {
                    enableNotifications(gatt);
                }
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt gatt, BluetoothGattDescriptor descriptor,
                                      int status) {
            synchronized (BleMesh.this) {
                if (gatt != client || clientSession == null
                        || !descriptor.getUuid().equals(CCCD)) {
                    return;
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    // Trusting the status blindly is what left the old code waiting 45 s for
                    // notifications that were never subscribed.
                    trace("peer subscription failed (status " + status + ")");
                    retryNotifications(gatt);
                    return;
                }
                clientSession.notificationsEnabled = true;
                trace("peer notifications enabled");
                writeSync(gatt);
            }
        }

        /**
         * Below Android 13 this is the only callback there is, and the platform still deprecates it, so
         * the warning is expected rather than outstanding: dropping the override would break every
         * phone older than 13, which is the entire point of keeping it.
         */
        @SuppressWarnings("deprecation")
        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt,
                                            BluetoothGattCharacteristic characteristic) {
            handleData(gatt, characteristic, cachedValue(characteristic));
        }

        /**
         * Android 13 and later hand the bytes over with the callback, and deprecate reading them back
         * off the characteristic. Both callbacks arrive here; which one the platform picks is not this
         * code's business, and a phone that fires both simply assembles the same line twice into an
         * idempotent frame.
         */
        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt,
                                            BluetoothGattCharacteristic characteristic,
                                            byte[] value) {
            handleData(gatt, characteristic, value);
        }

        private void handleData(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
                                byte[] value) {
            synchronized (BleMesh.this) {
                try {
                    if (gatt != client || clientSession == null
                            || !characteristic.getUuid().equals(DATA_UUID)) {
                        return;
                    }
                    clientSession.assembler.feed(value, line -> {
                        if ("END".equals(line)) {
                            finishClientReceive(gatt);
                        } else {
                            callback.onRemoteFrame(line, clientRssi);
                        }
                    });
                } catch (RuntimeException failure) {
                    reportFailure("receive", failure);
                    closeClient();
                    scheduleRetrySoon();
                }
            }
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt gatt,
                                          BluetoothGattCharacteristic characteristic,
                                          int status) {
            synchronized (BleMesh.this) {
                try {
                    if (gatt != client || clientSession == null
                            || clientSession.phase != ClientSession.PHASE_SENDING) {
                        return;
                    }
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        trace("chunk write failed (status " + status + ")");
                        closeClient();
                        scheduleRetrySoon();
                        return;
                    }
                    writeNextChunk(gatt);
                } catch (RuntimeException failure) {
                    reportFailure("send", failure);
                    closeClient();
                    scheduleRetrySoon();
                }
            }
        }
    };

    private void enableNotifications(BluetoothGatt gatt) {
        if (clientSession == null || clientSession.notificationsEnabled) {
            return;
        }
        BluetoothGattService service = gatt.getService(SERVICE_UUID);
        if (service == null) {
            trace("peer has no Sidle service, dropping link");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        BluetoothGattCharacteristic data = service.getCharacteristic(DATA_UUID);
        if (data == null) {
            trace("peer has no data characteristic, dropping link");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        // Counted before the attempt so a registration that keeps failing cannot loop forever.
        clientSession.notificationAttempts++;
        if (!gatt.setCharacteristicNotification(data, true)) {
            trace("peer refused notification registration");
            retryNotifications(gatt);
            return;
        }
        BluetoothGattDescriptor descriptor = data.getDescriptor(CCCD);
        if (descriptor == null) {
            // A sync sent now would wait for frames the peer has no way to push. This is a
            // mismatch worth saying out loud instead of burning a full timeout in silence.
            trace("peer data characteristic has no CCCD, cannot subscribe");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        if (!writeDescriptorValue(gatt, descriptor,
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
            // The stack is still busy with the previous operation (usually the MTU exchange).
            trace("peer subscription not sent yet, retrying");
            retryNotifications(gatt);
            return;
        }
        trace("subscribing to peer notifications (attempt "
                + clientSession.notificationAttempts + ")");
    }

    private void retryNotifications(BluetoothGatt gatt) {
        if (clientSession == null) {
            return;
        }
        if (clientSession.notificationAttempts >= MAX_NOTIFY_ATTEMPTS) {
            trace("peer notifications unavailable after " + clientSession.notificationAttempts
                    + " attempts, dropping link");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        final BluetoothGatt target = gatt;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (gatt == target && clientSession != null
                            && !clientSession.notificationsEnabled) {
                        enableNotifications(target);
                    }
                }
            }
        }, NOTIFY_RETRY_MS);
    }

    private void writeSync(BluetoothGatt gatt) {
        if (clientSession == null) {
            return;
        }
        if (!clientSession.notificationsEnabled) {
            trace("sync skipped: peer notifications are not enabled");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        BluetoothGattService service = gatt.getService(SERVICE_UUID);
        BluetoothGattCharacteristic control = service == null ? null
                : service.getCharacteristic(CONTROL_UUID);
        if (control == null) {
            closeClient();
            scheduleRetrySoon();
            return;
        }
        handler.removeCallbacks(clientTimeout);
        handler.postDelayed(clientTimeout, SYNC_TIMEOUT_MS);
        clientSession.phase = ClientSession.PHASE_RECEIVING;
        if (!writeValue(gatt, control, "SYNC\n".getBytes(StandardCharsets.US_ASCII),
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)) {
            trace("sync request refused by the stack");
            closeClient();
            scheduleRetrySoon();
            return;
        }
        trace("sync requested, waiting for peer frames");
    }

    private void finishClientReceive(BluetoothGatt gatt) {
        if (clientSession == null || clientSession.phase != ClientSession.PHASE_RECEIVING) {
            return;
        }
        List<String> frames = callback.localFrames();
        StringBuilder builder = new StringBuilder();
        for (String frame : frames) {
            if (frame == null || frame.indexOf('\n') >= 0 || frame.length() > 48000) {
                continue;
            }
            builder.append(frame).append('\n');
        }
        builder.append("END\n");
        byte[] payload = builder.toString().getBytes(StandardCharsets.US_ASCII);
        int chunkSize = Math.max(20, clientSession.mtu - 3);
        for (int offset = 0; offset < payload.length; offset += chunkSize) {
            int length = Math.min(chunkSize, payload.length - offset);
            byte[] chunk = new byte[length];
            System.arraycopy(payload, offset, chunk, 0, length);
            clientSession.outbound.add(chunk);
        }
        clientSession.phase = ClientSession.PHASE_SENDING;
        writeNextChunk(gatt);
    }

    private void writeNextChunk(BluetoothGatt gatt) {
        if (clientSession == null) {
            return;
        }
        byte[] chunk = clientSession.outbound.poll();
        if (chunk == null) {
            handler.removeCallbacks(clientTimeout);
            clientSession.phase = ClientSession.PHASE_DONE;
            try {
                gatt.disconnect();
            } catch (SecurityException ignored) {
            }
            final boolean resync = resyncRequested;
            resyncRequested = false;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    closeClient();
                    if (resync) {
                        requestSync();
                    } else {
                        scheduleRetrySoon();
                    }
                }
            }, 400L);
            return;
        }
        BluetoothGattService service = gatt.getService(SERVICE_UUID);
        BluetoothGattCharacteristic control = service == null ? null
                : service.getCharacteristic(CONTROL_UUID);
        if (control == null) {
            closeClient();
            scheduleRetrySoon();
            return;
        }
        if (!writeValue(gatt, control, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)) {
            closeClient();
            scheduleRetrySoon();
        }
    }

    /**
     * The peer dialled us and subscribed, so the link is already open in the direction our frames
     * travel. Sending now avoids waiting for the peer to ask for its next sync.
     *
     * @return true when something was pushed and no scan is needed
     */
    private boolean pushPendingToServer() {
        if (!callback.hasPendingData()) {
            return false;
        }
        for (ServerSession session : serverSessions.values()) {
            if (!session.notificationsEnabled || session.sendingStarted && !session.complete) {
                continue;
            }
            session.complete = false;
            session.sendingStarted = false;
            session.waitingLogged = false;
            session.outbound.clear();
            trace("pushing our queued frames to " + session.device.getAddress());
            beginServerSend(session);
            return true;
        }
        return false;
    }

    private void scheduleRetrySoon() {
        if (!running) {
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (running && !connecting && client == null) {
                        startScan();
                        handler.postDelayed(stopScanRunnable, SCAN_WINDOW_MS);
                    }
                }
            }
        }, 2500L);
    }

    private final BluetoothGattServerCallback serverCallback =
            new BluetoothGattServerCallback() {
        @Override
        public void onConnectionStateChange(BluetoothDevice device, int status, int newState) {
            synchronized (BleMesh.this) {
                try {
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        activeConnections++;
                        if (clientDevice != null
                                && device.getAddress().equals(clientDevice.getAddress())
                                && gattServer != null) {
                            // Both phones dialled at once. Keep the link we opened (the tie-break
                            // makes that the lower address) and drop the duplicate, so only one
                            // GATT connection per pair carries notifications.
                            trace("duplicate link from " + device.getAddress() + ", dropped");
                            gattServer.cancelConnection(device);
                            return;
                        }
                        // The session must exist before the peer's CCCD write arrives: that write
                        // is the subscription, and it comes before any control write.
                        if (!serverSessions.containsKey(device.getAddress())) {
                            serverSessions.put(device.getAddress(), new ServerSession(device));
                        }
                        trace("peer connected to us");
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        activeConnections = Math.max(0, activeConnections - 1);
                        serverSessions.remove(device.getAddress());
                        trace("peer disconnected");
                    }
                } catch (RuntimeException failure) {
                    reportFailure("peer connection", failure);
                }
            }
        }

        @Override
        public void onMtuChanged(BluetoothDevice device, int mtu) {
            synchronized (BleMesh.this) {
                try {
                    ServerSession session = serverSessions.get(device.getAddress());
                    if (session != null) {
                        session.mtu = Math.max(23, mtu);
                    }
                } catch (RuntimeException failure) {
                    reportFailure("peer MTU", failure);
                }
            }
        }

        @Override
        public void onDescriptorWriteRequest(BluetoothDevice device, int requestId,
                                             BluetoothGattDescriptor descriptor,
                                             boolean preparedWrite, boolean responseNeeded,
                                             int offset, byte[] value) {
            if (responseNeeded && gattServer != null) {
                gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS,
                        offset, null);
            }
            synchronized (BleMesh.this) {
                ServerSession session = serverSessions.get(device.getAddress());
                if (session == null) {
                    // A subscription that arrives before any control write still counts.
                    session = new ServerSession(device);
                    serverSessions.put(device.getAddress(), session);
                }
                if (descriptor.getUuid().equals(CCCD)
                        && value != null && value.length > 0 && value[0] != 0) {
                    session.notificationsEnabled = true;
                    trace("peer subscribed to our notifications");
                    if (session.sendingStarted) {
                        // The peer asked for a sync before subscribing: flush what was queued.
                        sendNextServerChunk(session);
                    }
                }
            }
        }

        @Override
        public void onCharacteristicWriteRequest(BluetoothDevice device, int requestId,
                                                 BluetoothGattCharacteristic characteristic,
                                                 boolean preparedWrite, boolean responseNeeded,
                                                 int offset, byte[] value) {
            if (gattServer == null) {
                return;
            }
            if (responseNeeded) {
                gattServer.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null);
            }
            if (preparedWrite || value == null || offset != 0
                    || !characteristic.getUuid().equals(CONTROL_UUID)) {
                return;
            }
            synchronized (BleMesh.this) {
                ServerSession session = serverSessions.get(device.getAddress());
                if (session == null) {
                    session = new ServerSession(device);
                    serverSessions.put(device.getAddress(), session);
                }
                final ServerSession target = session;
                final String address = device.getAddress();
                target.assembler.feed(value, line -> {
                    if ("SYNC".equals(line)) {
                        trace("peer asked for a sync");
                        beginServerSend(target);
                    } else if ("END".equals(line)) {
                        target.complete = true;
                    } else {
                        callback.onRemoteFrame(line, advertisedRssi.containsKey(address)
                                ? advertisedRssi.get(address) : -75);
                    }
                });
            }
        }

        @Override
        public void onNotificationSent(BluetoothDevice device, int status) {
            synchronized (BleMesh.this) {
                ServerSession session = serverSessions.get(device.getAddress());
                if (session == null) {
                    return;
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    // The stack refused one notification: stop pushing until the next CCCD write
                    // instead of forgetting that this peer ever subscribed.
                    session.notificationsEnabled = false;
                    session.waitingLogged = false;
                    trace("notification refused (status " + status + "), waiting for a resubscribe");
                    return;
                }
                sendNextServerChunk(session);
            }
        }
    };

    private final Map<String, ServerSession> serverSessions = new HashMap<String, ServerSession>();

    private void beginServerSend(ServerSession session) {
        if (session.sendingStarted) {
            return;
        }
        session.sendingStarted = true;
        // A peer that writes SYNC but then stalls must not pin a session forever: GATT sessions
        // are short-lived, so anything unfinished after SYNC_TIMEOUT_MS is dropped and retried
        // on the next sync cycle.
        final ServerSession guarded = session;
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (BleMesh.this) {
                    if (!guarded.complete) {
                        serverSessions.remove(guarded.device.getAddress());
                    }
                }
            }
        }, SYNC_TIMEOUT_MS);
        List<String> frames = callback.localFrames();
        StringBuilder builder = new StringBuilder();
        for (String frame : frames) {
            if (frame == null || frame.indexOf('\n') >= 0 || frame.length() > 48000) {
                continue;
            }
            builder.append(frame).append('\n');
        }
        builder.append("END\n");
        byte[] payload = builder.toString().getBytes(StandardCharsets.US_ASCII);
        int chunkSize = Math.max(20, session.mtu - 3);
        for (int offset = 0; offset < payload.length; offset += chunkSize) {
            int length = Math.min(chunkSize, payload.length - offset);
            byte[] chunk = new byte[length];
            System.arraycopy(payload, offset, chunk, 0, length);
            session.outbound.add(chunk);
        }
        sendNextServerChunk(session);
    }

    private void sendNextServerChunk(ServerSession session) {
        if (gattServer == null) {
            return;
        }
        byte[] chunk = session.outbound.pollFirst();
        if (chunk == null) {
            // Everything we held has been notified. Marking the exchange finished keeps the idle
            // guard from discarding a session whose subscription is still perfectly usable.
            session.complete = true;
            session.sendingStarted = false;
            return;
        }
        if (!session.notificationsEnabled) {
            // Nothing may be pushed until the peer subscribed to the data characteristic; keep
            // the chunk queued so the first notification after CCCD write still delivers it.
            session.outbound.addFirst(chunk);
            if (!session.waitingLogged) {
                session.waitingLogged = true;
                trace("peer has not subscribed yet, holding " + session.outbound.size()
                        + " chunk(s) for it");
            }
            return;
        }
        BluetoothGattService service = gattServer.getService(SERVICE_UUID);
        BluetoothGattCharacteristic data = service == null ? null
                : service.getCharacteristic(DATA_UUID);
        if (data == null) {
            return;
        }
        try {
            if (!notifyValue(gattServer, session.device, data, chunk)) {
                // Not subscribed yet, or the stack queue is full: keep the chunk for the next
                // attempt instead of silently dropping the tail of the sync.
                session.outbound.addFirst(chunk);
                trace("notify refused, chunk kept for the retry");
            }
        } catch (SecurityException denied) {
            serverSessions.remove(session.device.getAddress());
        }
    }

    /**
     * Writes bytes to a characteristic.
     *
     * <p>Android 13 moved the value into the write call and deprecated setting it on the characteristic
     * first. The old form is still the only one a phone on Android 12 understands, so it is kept behind a
     * version check rather than dropped — and kept in one place, so the rest of the code never has to
     * know which one it is talking to.
     */
    private static boolean writeValue(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
            byte[] value, int writeType) {
        if (Build.VERSION.SDK_INT >= 33) {
            return gatt.writeCharacteristic(characteristic, value, writeType)
                    == BluetoothStatusCodes.SUCCESS;
        }
        return writeValueLegacy(gatt, characteristic, value, writeType);
    }

    @SuppressWarnings("deprecation")
    private static boolean writeValueLegacy(BluetoothGatt gatt,
            BluetoothGattCharacteristic characteristic, byte[] value, int writeType) {
        characteristic.setWriteType(writeType);
        characteristic.setValue(value);
        return gatt.writeCharacteristic(characteristic);
    }

    /** Subscribing to a peer's notifications, the same split as {@link #writeValue}. */
    private static boolean writeDescriptorValue(BluetoothGatt gatt, BluetoothGattDescriptor descriptor,
            byte[] value) {
        if (Build.VERSION.SDK_INT >= 33) {
            return gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS;
        }
        return writeDescriptorValueLegacy(gatt, descriptor, value);
    }

    @SuppressWarnings("deprecation")
    private static boolean writeDescriptorValueLegacy(BluetoothGatt gatt,
            BluetoothGattDescriptor descriptor, byte[] value) {
        descriptor.setValue(value);
        return gatt.writeDescriptor(descriptor);
    }

    /** Pushing one chunk to a subscribed peer from the server side, the same split again. */
    private static boolean notifyValue(BluetoothGattServer server, BluetoothDevice device,
            BluetoothGattCharacteristic characteristic, byte[] value) {
        if (Build.VERSION.SDK_INT >= 33) {
            return server.notifyCharacteristicChanged(device, characteristic, false, value)
                    == BluetoothStatusCodes.SUCCESS;
        }
        return notifyValueLegacy(server, device, characteristic, value);
    }

    @SuppressWarnings("deprecation")
    private static boolean notifyValueLegacy(BluetoothGattServer server, BluetoothDevice device,
            BluetoothGattCharacteristic characteristic, byte[] value) {
        characteristic.setValue(value);
        return server.notifyCharacteristicChanged(device, characteristic, false);
    }

    /** Reading the bytes back off a characteristic, which only the pre-33 callback has to do. */
    @SuppressWarnings("deprecation")
    private static byte[] cachedValue(BluetoothGattCharacteristic characteristic) {
        return characteristic.getValue();
    }

    private static final class LineAssembler {
        interface LineHandler {
            void onLine(String line);
        }

        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        synchronized void feed(byte[] bytes, LineHandler handler) {
            if (bytes == null) {
                return;
            }
            for (byte value : bytes) {
                if (value == '\n') {
                    String line = new String(buffer.toByteArray(), StandardCharsets.US_ASCII);
                    buffer.reset();
                    if (!line.isEmpty()) {
                        handler.onLine(line);
                    }
                } else {
                    if (buffer.size() >= MAX_SESSION_BYTES) {
                        buffer.reset();
                    }
                    buffer.write(value);
                }
            }
        }
    }

    private final class ServerSession {
        final BluetoothDevice device;
        final LineAssembler assembler = new LineAssembler();
        final ArrayDeque<byte[]> outbound = new ArrayDeque<byte[]>();
        int mtu = 23;
        boolean notificationsEnabled;
        boolean waitingLogged;
        boolean sendingStarted;
        boolean complete;

        ServerSession(BluetoothDevice device) {
            this.device = device;
        }
    }

    private final class ClientSession {
        static final int PHASE_RECEIVING = 1;
        static final int PHASE_SENDING = 2;
        static final int PHASE_DONE = 3;

        final BluetoothDevice device;
        final LineAssembler assembler = new LineAssembler();
        final ArrayDeque<byte[]> outbound = new ArrayDeque<byte[]>();
        int mtu = 23;
        int phase = 0;
        boolean ready;
        int notificationAttempts;
        boolean notificationsEnabled;

        ClientSession(BluetoothDevice device) {
            this.device = device;
        }
    }
}
