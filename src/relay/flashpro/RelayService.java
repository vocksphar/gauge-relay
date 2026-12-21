package relay.flashpro;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/** Keeps the FlashPro connection and the gauge server running while the phone screen is off. */
public class RelayService extends Service implements Web.Host {
    private static final UUID SERIAL = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    static volatile String status;

    private volatile boolean running;
    private volatile BluetoothSocket socket;
    private volatile long connectedAt;
    private Web web;
    private PowerManager.WakeLock wake;
    private boolean quitting;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && "stop".equals(intent.getAction())) {
            // Stop button on the notification: shut everything down and close the app.
            quitting = true;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        goForeground();
        if (running) return START_REDELIVER_INTENT;
        try {
            web = new Web(asset("index.html"), asset("channels.txt"), this);
        } catch (IOException e) {
            status = "Could not start: " + e.getMessage();
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "relay:live");
        wake.acquire();
        String address = intent.getStringExtra("address");
        new Thread(() -> connectLoop(address), "flashpro").start();
        new Thread(this::watchdog, "watchdog").start();
        return START_REDELIVER_INTENT;
    }

    private void connectLoop(String address) {
        BluetoothAdapter bt = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        while (running) {
            try {
                if (bt == null || !bt.isEnabled()) throw new IOException("Bluetooth is off");
                web.status("Connecting to the FlashPro");
                BluetoothSocket s = bt.getRemoteDevice(address).createRfcommSocketToServiceRecord(SERIAL);
                socket = s;
                s.connect();
                connectedAt = System.nanoTime();
                Hd.run(s.getInputStream(), s.getOutputStream(), web);
            } catch (IOException | SecurityException e) {
                web.status(bt == null || !bt.isEnabled() ? "Phone Bluetooth is off" : "FlashPro not connected, retrying");
            } catch (InterruptedException e) {
                return;
            } finally {
                connectedAt = 0;
                drop();
            }
            pause(2000);
        }
    }

    /** Bluetooth reads have no timeout, so a silent FlashPro has to be disconnected from outside. */
    private void watchdog() {
        while (running) {
            pause(1000);
            status = web.status;
            long now = System.nanoTime(), since = connectedAt;
            if (since != 0 && now - Math.max(since, web.lastHeard) > 5_000_000_000L) drop();
        }
    }

    private void drop() {
        BluetoothSocket s = socket;
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    private void goForeground() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("live", "Sending gauges", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "live");
        } else {
            b = new Notification.Builder(this);
        }
        Notification n = b.setSmallIcon(R.drawable.icon).setContentTitle("Sending FlashPro data to the head unit")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .addAction(R.drawable.icon, "Stop", PendingIntent.getService(this, 1,
                        new Intent(this, RelayService.class).setAction("stop"), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(1, n);
    }

    @Override public String layout() { return getSharedPreferences("gauges", MODE_PRIVATE).getString("layout", ""); }

    @Override public void saveLayout(String s) { getSharedPreferences("gauges", MODE_PRIVATE).edit().putString("layout", s).apply(); }

    @Override public OutputStream newLog(String name) throws IOException {
        if (Build.VERSION.SDK_INT < 29) return new FileOutputStream(new File(getExternalFilesDir(null), name));
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, "text/csv");
        v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/FlashPro");
        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        OutputStream o = u == null ? null : getContentResolver().openOutputStream(u);
        if (o == null) throw new IOException("no storage");
        return o;
    }

    private String asset(String name) throws IOException {
        try (InputStream i = getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = i.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toString("UTF-8");
        }
    }

    @Override public void onDestroy() {
        running = false;
        status = null;
        drop();
        if (web != null) web.close();
        if (wake != null && wake.isHeld()) wake.release();
        // Also closes the menu screen if it is open, so nothing of the app is left running.
        if (quitting) android.os.Process.killProcess(android.os.Process.myPid());
    }
}
