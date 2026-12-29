// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad.wear;

import android.app.Activity;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.android.gms.wearable.DataClient;
import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.PutDataMapRequest;
import com.google.android.gms.wearable.Wearable;
import java.nio.charset.StandardCharsets;

/**
 * N3 Keypad watch companion. Follows the phone's control setting:
 * Gestures: swipe = Up/Down/Left/Right, tap = Select, double tap = Back.
 * Buttons: four wedges around a center button (tap = Select, double tap = Back).
 * Every action goes to the phone app, which forwards it to the goggles.
 */
public final class WatchActivity extends Activity
        implements MessageClient.OnMessageReceivedListener, DataClient.OnDataChangedListener {
    private static final String ACTION_PATH = "/n3/action", STATUS_PATH = "/n3/status";
    /** Written by the phone: {@code mode} = "gestures" or "buttons". */
    static final String SETTINGS_PATH = "/n3/settings";
    /** Written by this app: {@code version} = installed versionCode, so the phone can spot old copies. */
    static final String WATCH_INFO_PATH = "/n3/watch";
    static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3, SELECT = 4, BACK = 5;
    /** Second message byte: tells the phone the action came from a button, so Invert doesn't apply. */
    static final byte FROM_GESTURE = 0, FROM_BUTTON = 1;
    private static final String[] NAMES = {"Up", "Down", "Left", "Right", "Select", "Back"};
    private static final String HINT = "Swipe to move\nTap = Select\n2x tap = Back";

    private TextView face;
    private DPadView dpad;
    private SharedPreferences prefs;
    private boolean buttonMode;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Stay awake while the app is open, and show over the watch's lock screen.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        float dp = getResources().getDisplayMetrics().density;

        face = new TextView(this);
        face.setText(HINT);
        face.setTextSize(16);
        face.setGravity(Gravity.CENTER);
        int inset = (int) (24 * dp); // keep text inside the round screen
        face.setPadding(inset, inset, inset, inset);
        GestureDetector gestures = new GestureDetector(this, new Gestures((int) (32 * dp)));
        face.setOnTouchListener((v, e) -> {
            gestures.onTouchEvent(e);
            return true;
        });

        dpad = new DPadView(this);
        dpad.setListener(action -> send(action, FROM_BUTTON));

        FrameLayout root = new FrameLayout(this);
        root.addView(face, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(dpad, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        // Last known setting first, so the right layout shows instantly; the phone's copy follows.
        applyMode("buttons".equals(prefs.getString("mode", "gestures")));
        publishVersion();
    }

    @Override protected void onResume() {
        super.onResume();
        Wearable.getMessageClient(this).addListener(this);
        Wearable.getDataClient(this).addListener(this);
        Wearable.getDataClient(this).getDataItems(Uri.parse("wear://*" + SETTINGS_PATH))
            .addOnSuccessListener(items -> {
                for (DataItem item : items) readSettings(item);
                items.release();
            });
    }

    @Override protected void onPause() {
        Wearable.getMessageClient(this).removeListener(this);
        Wearable.getDataClient(this).removeListener(this);
        super.onPause();
    }

    /** The phone changed Gestures/Buttons while this app is open. */
    @Override public void onDataChanged(DataEventBuffer events) {
        for (DataEvent event : events)
            if (event.getType() == DataEvent.TYPE_CHANGED) readSettings(event.getDataItem());
    }

    private void readSettings(DataItem item) {
        if (!SETTINGS_PATH.equals(item.getUri().getPath())) return;
        String mode = DataMapItem.fromDataItem(item).getDataMap().getString("mode", "gestures");
        boolean buttons = "buttons".equals(mode);
        prefs.edit().putString("mode", mode).apply();
        runOnUiThread(() -> applyMode(buttons));
    }

    private void applyMode(boolean buttons) {
        buttonMode = buttons;
        face.setVisibility(buttons ? View.GONE : View.VISIBLE);
        dpad.setVisibility(buttons ? View.VISIBLE : View.GONE);
        if (!buttons) face.setText(HINT);
        else dpad.setStatus("");
    }

    /** Lets the phone app compare this copy's version with the one it carries. */
    private void publishVersion() {
        try {
            long version = getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
            PutDataMapRequest info = PutDataMapRequest.create(WATCH_INFO_PATH);
            info.getDataMap().putLong("version", version);
            Wearable.getDataClient(this).putDataItem(info.asPutDataRequest().setUrgent());
        } catch (Exception ignored) {
            // Not critical: the phone then treats this copy as out of date and offers an update.
        }
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        private final int minDistance;

        Gestures(int minDistance) { this.minDistance = minDistance; }

        @Override public boolean onDown(MotionEvent e) { return true; }

        @Override public boolean onSingleTapConfirmed(MotionEvent e) { send(SELECT, FROM_GESTURE); return true; }

        @Override public boolean onDoubleTap(MotionEvent e) { send(BACK, FROM_GESTURE); return true; }

        @Override public boolean onFling(MotionEvent start, MotionEvent end, float vx, float vy) {
            if (start == null) return false;
            send(swipeDirection(end.getX() - start.getX(), end.getY() - start.getY(), minDistance), FROM_GESTURE);
            return true;
        }
    }

    /** Same rule as the phone pad: dominant axis wins; -1 if the swipe is too short. */
    static int swipeDirection(float dx, float dy, float minDistance) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) < minDistance) return -1;
        return Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? RIGHT : LEFT) : (dy > 0 ? DOWN : UP);
    }

    /** Sends {action, source} to every connected phone running the app. */
    private void send(int action, byte source) {
        if (action < 0) return;
        if (source == FROM_GESTURE) face.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        showStatus(NAMES[action] + "...");
        Wearable.getNodeClient(this).getConnectedNodes()
            .addOnSuccessListener(nodes -> {
                if (nodes.isEmpty()) { showStatus("Phone not connected"); return; }
                for (Node node : nodes)
                    Wearable.getMessageClient(this)
                        .sendMessage(node.getId(), ACTION_PATH, new byte[] {(byte) action, source})
                        .addOnFailureListener(e -> showStatus("Send failed"));
            })
            .addOnFailureListener(e -> showStatus("Phone not connected"));
    }

    private void showStatus(String text) {
        if (buttonMode) dpad.setStatus(text);
        else face.setText(text);
    }

    /** Status line from the phone, e.g. "Select sent" or an error. */
    @Override public void onMessageReceived(MessageEvent event) {
        if (!STATUS_PATH.equals(event.getPath())) return;
        String status = new String(event.getData(), StandardCharsets.UTF_8);
        runOnUiThread(() -> showStatus(status));
    }
}
