package relay.flashpro;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int BACK = Color.rgb(10, 11, 13), TILE = Color.rgb(35, 38, 44), RED = Color.rgb(200, 16, 46);
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private TextView text;
    private Button start;
    private WebView gauges;
    private String loaded;
    private boolean failed;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getPreferences(MODE_PRIVATE);
        if (prefs.getBoolean("headUnit", builtWide())) showGauges(); else showMenu();
    }

    /** Head units are built landscape and phones portrait, whichever way they are being held. */
    @SuppressWarnings("deprecation")
    private boolean builtWide() {
        Display d = getWindowManager().getDefaultDisplay();
        Point size = new Point();
        d.getRealSize(size);
        boolean turned = d.getRotation() == Surface.ROTATION_90 || d.getRotation() == Surface.ROTATION_270;
        return turned ? size.y > size.x : size.x > size.y;
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (gauges != null) findPhone(); else updateMenu();
            ui.removeCallbacks(this);
            ui.postDelayed(this, gauges != null ? 3000 : 500);
        }
    };

    // ---- phone ----

    private void showMenu() {
        gauges = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(0);
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setGravity(Gravity.CENTER);
        v.setBackgroundColor(BACK);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        v.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("Gauge Relay");
        title.setTextColor(Color.WHITE);
        title.setTextSize(32);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setGravity(Gravity.CENTER);
        v.addView(title);
        text = new TextView(this);
        text.setTextColor(Color.rgb(190, 194, 200));
        text.setTextSize(18);
        text.setGravity(Gravity.CENTER);
        text.setPadding(0, pad / 3, 0, pad);
        v.addView(text);
        start = button(v, "", x -> toggle());
        button(v, "Pick a different Bluetooth device", x -> { if (allowed()) pick(); });
        button(v, "Show the gauges on this screen", x -> {
            prefs.edit().putBoolean("headUnit", true).apply();
            showGauges();
        });
        TextView note = new TextView(this);
        note.setText("For the Hondata FlashPro. Not made by or affiliated with Hondata.\nUse at your own risk. Don't use the screen while driving.");
        note.setTextColor(Color.rgb(140, 144, 150));
        note.setTextSize(13);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, pad, 0, 0);
        v.addView(note);
        setContentView(v);
        updateMenu();
    }

    private Button button(LinearLayout v, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setOnClickListener(l);
        b.setTextColor(Color.WHITE);
        b.setStateListAnimator(null);
        paint(b, TILE);
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams((int) Math.min(520 * dp, getResources().getDisplayMetrics().widthPixels - 48 * dp), (int) (60 * dp));
        p.bottomMargin = (int) (12 * dp);
        v.addView(b, p);
        return b;
    }

    private void paint(Button b, int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(16 * getResources().getDisplayMetrics().density);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), shape, null));
    }

    private void updateMenu() {
        String s = RelayService.status;
        String label = s == null ? "Start sending" : "Stop sending";
        if (!label.contentEquals(start.getText())) {
            start.setText(label);
            paint(start, s == null ? RED : TILE);
        }
        text.setText(s == null ? "Turn on this phone's hotspot and close Hondata Mobile first." : s);
    }

    private void toggle() {
        if (RelayService.status != null) {
            stopService(new Intent(this, RelayService.class));
            return;
        }
        if (!allowed()) return;
        prefs.edit().putBoolean("headUnit", false).apply(); // only a phone sends, so this settles a wrong guess
        String saved = prefs.getString("address", null);
        if (saved == null) pick(); else send(saved);
    }

    private boolean allowed() {
        List<String> ask = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            ask.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (ask.isEmpty()) return true;
        if (Build.VERSION.SDK_INT >= 33) ask.add(Manifest.permission.POST_NOTIFICATIONS);
        requestPermissions(ask.toArray(new String[0]), 1);
        return false;
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) toggle();
        else say("Allow Nearby devices for this app in the phone's settings, then try again.");
    }

    private void pick() {
        BluetoothAdapter bt = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        if (bt == null || !bt.isEnabled()) { say("Turn on Bluetooth first."); return; }
        List<BluetoothDevice> paired = new ArrayList<>(bt.getBondedDevices());
        if (paired.isEmpty()) { say("Pair the FlashPro in the phone's Bluetooth settings first."); return; }
        String[] names = new String[paired.size()];
        for (int i = 0; i < names.length; i++) names[i] = paired.get(i).getName() + "\n" + paired.get(i).getAddress();
        new AlertDialog.Builder(this).setTitle("Which one is the FlashPro?").setItems(names, (d, i) -> {
            String address = paired.get(i).getAddress();
            prefs.edit().putString("address", address).apply();
            stopService(new Intent(this, RelayService.class));
            ui.postDelayed(() -> send(address), 500);
        }).show();
    }

    private void send(String address) {
        Intent i = new Intent(this, RelayService.class).putExtra("address", address);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }

    private void say(String s) { new AlertDialog.Builder(this).setMessage(s).setPositiveButton("OK", null).show(); }

    // ---- head unit ----

    private void showGauges() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        loaded = null;
        gauges = new WebView(this);
        gauges.setBackgroundColor(BACK);
        gauges.getSettings().setJavaScriptEnabled(true);
        gauges.setWebViewClient(new WebViewClient() {
            @Override public void onReceivedError(WebView w, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                failed = true;
                message("Joined the phone's hotspot. Waiting for the phone: open this app there and tap start sending.");
            }
            @SuppressWarnings("deprecation")
            @Override public void onReceivedError(WebView w, int code, String d, String url) {
                if (Build.VERSION.SDK_INT >= 23) return;
                failed = true;
                message("Joined the phone's hotspot. Waiting for the phone: open this app there and tap start sending.");
            }
        });
        setContentView(gauges);
        gauges.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);
        ui.post(tick);
    }

    /** The hotspot hands out a different address over time, so always use whatever the Wi-Fi gateway is now. */
    @SuppressWarnings("deprecation")
    private void findPhone() {
        int g = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE)).getDhcpInfo().gateway;
        if (g == 0) {
            if (!"none".equals(loaded)) message("Connect this head unit's Wi-Fi to the phone's hotspot.");
            loaded = "none";
            return;
        }
        String url = "http://" + (g & 255) + "." + (g >> 8 & 255) + "." + (g >> 16 & 255) + "." + (g >> 24 & 255) + ":" + Web.PORT + "/";
        if (url.equals(loaded) && !failed) return;
        loaded = url;
        failed = false;
        gauges.loadUrl(url);
    }

    private void message(String s) {
        gauges.loadDataWithBaseURL(null, "<body style='background:#0a0b0d;color:#fff;font:26px sans-serif;display:flex;"
                + "align-items:center;justify-content:center;height:90vh;text-align:center;padding:0 10vw'>" + s, "text/html", "utf-8", null);
    }

    @Override public void onBackPressed() {
        if (gauges == null) { super.onBackPressed(); return; }
        prefs.edit().remove("headUnit").apply();
        showMenu();
    }
}
