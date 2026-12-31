// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.app.AlertDialog;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * N3 Keypad for Android: a gesture pad or on-screen buttons for DJI Goggles N3 (firmware V01.00.0900 or V01.00.1500)
 * over USB ADB. Gestures: swipe = Up/Down/Left/Right, tap = Select, double tap = Back.
 * The goggles must already expose a root ADB shell. The watch companion sends the same
 * gestures over the Wear OS message API; this activity forwards them to the goggles.
 */
public final class MainActivity extends Activity implements MessageClient.OnMessageReceivedListener {
    static final String ACTION_PATH = "/n3/action", STATUS_PATH = "/n3/status";
    /** Shared with the watch app: {@code mode} = "gestures" or "buttons". */
    static final String SETTINGS_PATH = "/n3/settings";
    private static final String ACTION_PERMISSION = "dev.n3keypad.USB_PERMISSION";
    /** Input device for Up/Down/Left/Right: 2 = ext_key (firmware 0900), 3 = omc_keys (firmware 1500). */
    private static volatile int directionNode = 2;
    static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3, SELECT = 4, BACK = 5;
    private static final String[] NAMES = {"Up", "Down", "Left", "Right", "Select", "Back"};
    // {input node, key code}, same mapping as the Windows app.
    private static final int[][] MAP = {{2, 108}, {2, 103}, {2, 106}, {2, 105}, {0, 28}, {0, 158}};
    private static final String HINT = "Swipe to move\nTap = Select\nDouble tap = Back";
    private static final int GRAY = 0xFF808080, AMBER = 0xFFFFC107, GREEN = 0xFF2ECC71, RED = 0xFFFF5252;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private UsbManager usb;
    private AdbKey key;            // worker thread only
    private volatile AdbUsb adb;   // null when not connected
    private boolean busy, ready;   // UI thread only
    private boolean keepAlive;     // KeypadService running
    private float dp;
    private TextView pad;
    private View led;
    private Button check;
    private View buttons;                             // button mode keypad
    private final List<Button> keys = new ArrayList<>();
    private boolean buttonMode, invert;               // saved settings
    private SharedPreferences prefs;
    private WatchSetup watch;

    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (ACTION_PERMISSION.equals(intent.getAction())) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) connect();
                else report(RED, "USB permission was denied.", false);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                worker.execute(MainActivity.this::disconnect);
                if (!busy) showState(GRAY, "Goggles disconnected", false);
            }
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usb = (UsbManager) getSystemService(USB_SERVICE);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        buttonMode = "buttons".equals(prefs.getString("mode", "gestures"));
        invert = prefs.getBoolean("invert", false);
        setContentView(buildUi());
        applyMode();
        syncModeToWatch();
        watch.start();
        // The background notification needs this on Android 13+; the app works without it.
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
        IntentFilter filter = new IntentFilter(ACTION_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbEvents, filter, RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbEvents, filter);
        Wearable.getMessageClient(getApplicationContext()).addListener(this);
        connect();
    }

    @Override protected void onResume() {
        super.onResume();
        watch.refresh();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(intent.getAction())) connect();
    }

    private volatile boolean exitStarted;

    @Override protected void onDestroy() {
        exitStarted = true;
        ready = false;
        ui.removeCallbacksAndMessages(null);
        // Finish an in-flight key command before releasing USB.
        unregisterReceiver(usbEvents);
        setKeepAlive(false);
        watch.stop();
        Wearable.getMessageClient(getApplicationContext()).removeListener(this);
        worker.execute(this::disconnect);
        worker.shutdown();
        super.onDestroy();
    }

    private View buildUi() {
        dp = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int padding = (int) (16 * dp);
        root.setPadding(padding, padding, padding, padding);

        // The whole pad is one touch surface.
        pad = new TextView(this);
        pad.setText(HINT);
        pad.setTextSize(20);
        pad.setGravity(Gravity.CENTER);
        GradientDrawable frame = new GradientDrawable();
        frame.setCornerRadius(24 * dp);
        frame.setStroke((int) (2 * dp), GRAY);
        pad.setBackground(frame);
        pad.setAlpha(0.4f);
        GestureDetector gestures = new GestureDetector(this, new SwipeGestures((int) (48 * dp)));
        pad.setOnTouchListener((v, e) -> {
            gestures.onTouchEvent(e);
            return true;
        });
        // Gesture pad and button keypad share the same space; Settings picks which one shows.
        FrameLayout control = new FrameLayout(this);
        control.addView(pad, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buttons = buildButtons();
        control.addView(buttons, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(control, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        led = new View(this);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(GRAY);
        led.setBackground(dot);
        LinearLayout.LayoutParams ledSize = new LinearLayout.LayoutParams((int) (16 * dp), (int) (16 * dp));
        ledSize.topMargin = (int) (20 * dp);
        ledSize.bottomMargin = (int) (16 * dp);
        root.addView(led, ledSize);

        // Bottom bar: watch (left), Check USB (center), settings cog (right).
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        TextView watchIcon = new TextView(this);
        watchIcon.setText("Watch");
        Drawable clock = getDrawable(R.drawable.ic_watch).mutate();
        clock.setTint(GRAY); // WatchSetup turns it green when the watch app is connected
        watchIcon.setCompoundDrawablesRelativeWithIntrinsicBounds(clock, null, null, null);
        watchIcon.setCompoundDrawablePadding((int) (6 * dp));
        watchIcon.setPadding(0, (int) (12 * dp), 0, (int) (12 * dp));
        watch = new WatchSetup(this, watchIcon, clock);
        watchIcon.setOnClickListener(v -> watch.onTap());
        bar.addView(watchIcon, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        check = new Button(this);
        check.setText("Check USB");
        check.setOnClickListener(v -> connect());
        bar.addView(check, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Cog sits at the far right; the spacer keeps Check USB centered.
        LinearLayout rightSide = new LinearLayout(this);
        rightSide.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ImageView cog = new ImageView(this);
        Drawable gear = getDrawable(R.drawable.ic_settings).mutate();
        gear.setTint(GRAY);
        cog.setImageDrawable(gear);
        int touch = (int) (12 * dp);
        cog.setPadding(touch, touch, 0, touch);
        cog.setContentDescription("Settings");
        cog.setTooltipText("Settings");
        cog.setOnClickListener(v -> openSettings());
        rightSide.addView(cog);
        bar.addView(rightSide, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return root;
    }

    /**
     * Button mode keypad:      Up
     *                    Left Select Right
     *                          Down
     *                          Back
     */
    private View buildButtons() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.CENTER);
        int[][] rows = {{-1, UP, -1}, {LEFT, SELECT, RIGHT}, {-1, DOWN, -1}, {BACK}};
        for (int[] row : rows) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int action : row) {
                LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, (int) (72 * dp), 1f);
                int m = (int) (4 * dp);
                cell.setMargins(m, m, m, m);
                if (action < 0) {
                    line.addView(new View(this), cell);
                    continue;
                }
                Button key = new Button(this);
                key.setText(NAMES[action]);
                key.setTextSize(18);
                key.setOnClickListener(v -> {
                    if (!ready) return;
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    press(action, null, false);
                });
                keys.add(key);
                line.addView(key, cell);
            }
            LinearLayout.LayoutParams full = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
            if (row.length == 1) full.topMargin = (int) (16 * dp); // Back sits apart from the d-pad
            grid.addView(line, full);
        }
        return grid;
    }

    /** Cog menu: control mode and Up/Down inversion. Changes apply and save immediately. */
    private void openSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (20 * dp);
        box.setPadding(inset, (int) (8 * dp), inset, 0);

        TextView controlLabel = new TextView(this);
        controlLabel.setText("Goggles control");
        controlLabel.setTextSize(14);
        controlLabel.setAlpha(0.7f);
        box.addView(controlLabel);

        RadioGroup mode = new RadioGroup(this);
        RadioButton gesturesOption = new RadioButton(this);
        gesturesOption.setText("Gestures (swipe, tap, double tap)");
        gesturesOption.setId(View.generateViewId());
        RadioButton buttonsOption = new RadioButton(this);
        buttonsOption.setText("Buttons (watch: 4-way pad + center button)");
        buttonsOption.setId(View.generateViewId());
        mode.addView(gesturesOption);
        mode.addView(buttonsOption);
        mode.check(buttonMode ? buttonsOption.getId() : gesturesOption.getId());
        mode.setOnCheckedChangeListener((group, id) -> {
            buttonMode = id == buttonsOption.getId();
            prefs.edit().putString("mode", buttonMode ? "buttons" : "gestures").apply();
            applyMode();
            syncModeToWatch();
        });
        box.addView(mode);

        Switch flip = new Switch(this);
        flip.setText("Invert swipe Up/Down");
        flip.setChecked(invert);
        flip.setPadding(0, (int) (16 * dp), 0, 0);
        flip.setOnCheckedChangeListener((b, on) -> {
            invert = on;
            prefs.edit().putBoolean("invert", on).apply();
        });
        box.addView(flip);

        TextView note = new TextView(this);
        note.setText("The watch follows the control setting. Invert applies to phone and watch swipes; "
            + "Up and Down buttons always send what they say.");
        note.setTextSize(12);
        note.setAlpha(0.7f);
        box.addView(note);

        new AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(box)
            .setPositiveButton("Done", null)
            .show();
    }

    /** Shows the gesture pad or the buttons. The watch gets the same setting via {@link #syncModeToWatch}. */
    private void applyMode() {
        pad.setVisibility(buttonMode ? View.GONE : View.VISIBLE);
        buttons.setVisibility(buttonMode ? View.VISIBLE : View.GONE);
    }

    /**
     * Publishes the control mode as a Wear OS data item. The watch reads it when it opens and
     * gets a change event if it's already open; it works even if the phone app isn't running later.
     */
    private void syncModeToWatch() {
        PutDataMapRequest settings = PutDataMapRequest.create(SETTINGS_PATH);
        settings.getDataMap().putString("mode", buttonMode ? "buttons" : "gestures");
        Wearable.getDataClient(getApplicationContext()).putDataItem(settings.asPutDataRequest().setUrgent());
    }

    /** Maps gestures to actions. A single tap waits briefly to rule out a double tap. */
    private final class SwipeGestures extends GestureDetector.SimpleOnGestureListener {
        private final int minDistance;

        SwipeGestures(int minDistance) { this.minDistance = minDistance; }

        @Override public boolean onDown(MotionEvent e) { return true; }

        @Override public boolean onSingleTapConfirmed(MotionEvent e) { gesture(SELECT); return true; }

        @Override public boolean onDoubleTap(MotionEvent e) { gesture(BACK); return true; }

        @Override public boolean onFling(MotionEvent start, MotionEvent end, float vx, float vy) {
            if (start == null) return false;
            gesture(swipeDirection(end.getX() - start.getX(), end.getY() - start.getY(), minDistance));
            return true;
        }
    }

    /** Dominant axis wins. Returns -1 for movements shorter than minDistance. */
    static int swipeDirection(float dx, float dy, float minDistance) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) < minDistance) return -1;
        return Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? RIGHT : LEFT) : (dy > 0 ? DOWN : UP);
    }

    private void gesture(int action) {
        if (!ready || action < 0) return;
        pad.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        press(action, null, true);
    }

    /**
     * An action from the watch: {@code data[0]} is the action index; optional {@code data[1]} is 1
     * when it came from a watch button (Invert only applies to swipes). Older watch builds send one byte.
     */
    @Override public void onMessageReceived(MessageEvent event) {
        byte[] data = event.getData();
        if (!ACTION_PATH.equals(event.getPath()) || data == null || data.length < 1 || data.length > 2) return;
        int action = data[0];
        boolean swipe = data.length == 1 || data[1] != 1;
        String source = event.getSourceNodeId();
        if (action < 0 || action >= NAMES.length) return;
        runOnUiThread(() -> {
            if (!ready) reply(source, "Phone not ready");
            else if (busy) reply(source, "Busy");
            else press(action, source, swipe);
        });
    }

    /** Sends a short status line back to the watch that made the request. */
    private void reply(String node, String status) {
        if (exitStarted) return;
        if (node != null)
            Wearable.getMessageClient(getApplicationContext())
                .sendMessage(node, STATUS_PATH, status.getBytes(StandardCharsets.UTF_8));
    }

    /** Finds the goggles, gets USB permission, opens ADB, and verifies the target. */
    private void connect() {
        if (exitStarted) return;
        if (busy) return;
        busy = true;
        showState(AMBER, "Checking USB...", false);
        worker.execute(() -> {
            if (exitStarted) return;
            try {
                UsbDevice device = findDevice();
                if (device == null) throw new IOException("No goggles found. Use a USB-C OTG adapter; a direct USB-C to USB-C cable does not work.");
                if (!usb.hasPermission(device)) {
                    ui.post(() -> {
                        busy = false;
                        showState(AMBER, "Waiting for USB permission", false);
                        requestPermission(device);
                    });
                    return;
                }
                disconnect();
                if (key == null) key = AdbKey.loadOrCreate(getFilesDir());
                AdbUsb session = AdbUsb.open(usb, device, key, "n3keypad@" + Build.MODEL);
                try {
                    verify(session);
                } catch (IOException | RuntimeException e) {
                    session.close();
                    throw e;
                }
                adb = session;
                report(GREEN, "Ready", true);
            } catch (Exception e) {
                disconnect();
                report(RED, message(e), false);
            }
        });
    }

    /**
     * Sends one key press. Input made while another press is in flight is ignored.
     * {@code swipe}: phone or watch gesture, so Invert applies; buttons always send their label.
     */
    private void press(int input, String node, boolean swipe) {
        if (exitStarted) return;
        int action = swipe && invert && (input == UP || input == DOWN) ? (input == UP ? DOWN : UP) : input;
        AdbUsb session = adb;
        if (busy || session == null) return;
        busy = true;
        setLed(AMBER, "Sending " + NAMES[action]);
        pad.setText(NAMES[action]);
        int inputNode = MAP[action][0] == 2 ? directionNode : MAP[action][0];
        String dev = "/dev/input/event" + inputNode;
        int code = MAP[action][1];
        String command = "sendevent " + dev + " 1 " + code + " 1 && { sendevent " + dev + " 0 0 0; r=$?; "
            + "sendevent " + dev + " 1 " + code + " 0 && sendevent " + dev + " 0 0 0 && [ $r -eq 0 ]; }; echo __RC=$?";
        worker.execute(() -> {
            if (exitStarted) return;
            try {
                if (!session.shell(command).contains("__RC=0"))
                    throw new IOException(NAMES[action] + " was not accepted by the goggles.");
                report(GREEN, NAMES[action] + " sent", true);
                reply(node, NAMES[action] + " sent");
            } catch (Exception e) {
                disconnect();
                report(RED, message(e), false);
                reply(node, message(e));
            }
        });
    }

    /** Same safety checks as the Windows app: never send input to an unverified target. */
    private static void verify(AdbUsb s) throws IOException {
        if (!"e3t_zv300".equals(s.shell("getprop ro.product.device").trim()))
            throw new IOException("Expected DJI Goggles N3 (e3t_zv300). Nothing was sent.");
        String firmware = s.shell("getprop dji.prop.external_version").trim();
        if (!"01.00.09.00".equals(firmware)
                && !"01.00.15.00".equals(firmware)
                && !"01.00.1500".equals(firmware))
            throw new IOException("Unsupported firmware: " + (firmware.isEmpty() ? "(not reported)" : firmware)
                    + ". Expected V01.00.0900 or V01.00.1500. Nothing was sent.");
        directionNode = "01.00.09.00".equals(firmware) ? 2 : 3;
        if (!s.shell("id").trim().startsWith("uid=0"))
            throw new IOException("A root ADB shell is required. Nothing was sent.");
        String map = s.shell("cat /proc/bus/input/devices").replace("\r", "");
        if (!hasInput(map, "gpio_keys", "event0") || !hasInput(map, "ext_key", "event2"))
            throw new IOException("Input devices do not match the verified mapping. Nothing was sent.");
        if (directionNode == 3 && !hasInput(map, "omc_keys", "event3"))
            throw new IOException("Input devices do not match the verified mapping for firmware 1500 (omc_keys on event3 not found). Nothing was sent.");
    }

    private static boolean hasInput(String map, String name, String node) {
        Pattern n = Pattern.compile("(?m)^N: Name=\"" + name + "\"[ \\t]*$");
        Pattern h = Pattern.compile("(?m)^H: Handlers=.*\\b" + node + "\\b");
        for (String block : map.split("\n\\s*\n"))
            if (n.matcher(block).find() && h.matcher(block).find()) return true;
        return false;
    }

    private UsbDevice findDevice() {
        for (UsbDevice d : usb.getDeviceList().values())
            if (AdbUsb.findInterface(d) != null) return d;
        return null;
    }

    private void requestPermission(UsbDevice device) {
        if (exitStarted) return;
        Intent intent = new Intent(ACTION_PERMISSION).setPackage(getPackageName());
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        usb.requestPermission(device, PendingIntent.getBroadcast(this, 0, intent, flags));
    }

    private void disconnect() { // worker thread
        AdbUsb session = adb;
        adb = null;
        if (session != null) session.close();
    }

    private void report(int color, String status, boolean nowReady) {
        ui.post(() -> {
            busy = false;
            showState(color, status, nowReady);
            if (color == RED) Toast.makeText(this, status, Toast.LENGTH_LONG).show();
        });
    }

    private void showState(int color, String status, boolean nowReady) {
        if (exitStarted) return;
        ready = nowReady;
        setKeepAlive(nowReady);
        setLed(color, status);
        pad.setAlpha(nowReady ? 1f : 0.4f);
        if (!nowReady) pad.setText(HINT);
        ((GradientDrawable) pad.getBackground()).setStroke((int) (2 * dp), nowReady ? GREEN : GRAY);
        check.setEnabled(!busy);
        for (Button key : keys) {
            key.setEnabled(nowReady);
            key.setAlpha(nowReady ? 1f : 0.4f);
        }
    }

    /** Runs KeypadService only while the goggles are ready, so the watch works in the background. */
    private void setKeepAlive(boolean on) {
        if (on && exitStarted) return;
        if (on == keepAlive) return;
        keepAlive = on;
        Intent service = new Intent(this, KeypadService.class);
        if (on) startForegroundService(service);
        else stopService(service);
    }

    private void setLed(int color, String status) {
        ((GradientDrawable) led.getBackground()).setColor(color);
        led.setContentDescription("Status: " + status);
        led.setTooltipText(status);
    }

    private static String message(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
