// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad.wear;

import android.app.Activity;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.TextView;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import java.nio.charset.StandardCharsets;

/**
 * N3 Keypad watch companion: the same gestures as the phone pad, sent to the phone app,
 * which forwards them to the goggles. Swipe = Up/Down/Left/Right, tap = Select, double tap = Back.
 */
public final class WatchActivity extends Activity implements MessageClient.OnMessageReceivedListener {
    private static final String ACTION_PATH = "/n3/action", STATUS_PATH = "/n3/status";
    static final int UP = 0, DOWN = 1, LEFT = 2, RIGHT = 3, SELECT = 4, BACK = 5;
    private static final String[] NAMES = {"Up", "Down", "Left", "Right", "Select", "Back"};
    private static final String HINT = "Swipe to move\nTap = Select\n2x tap = Back";

    private TextView face;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // Stay awake while the app is open, and show over the watch's lock screen.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setShowWhenLocked(true);
        setTurnScreenOn(true);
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
        setContentView(face);
    }

    @Override protected void onResume() {
        super.onResume();
        Wearable.getMessageClient(this).addListener(this);
    }

    @Override protected void onPause() {
        Wearable.getMessageClient(this).removeListener(this);
        super.onPause();
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        private final int minDistance;

        Gestures(int minDistance) { this.minDistance = minDistance; }

        @Override public boolean onDown(MotionEvent e) { return true; }

        @Override public boolean onSingleTapConfirmed(MotionEvent e) { send(SELECT); return true; }

        @Override public boolean onDoubleTap(MotionEvent e) { send(BACK); return true; }

        @Override public boolean onFling(MotionEvent start, MotionEvent end, float vx, float vy) {
            if (start == null) return false;
            send(swipeDirection(end.getX() - start.getX(), end.getY() - start.getY(), minDistance));
            return true;
        }
    }

    /** Same rule as the phone pad: dominant axis wins; -1 if the swipe is too short. */
    static int swipeDirection(float dx, float dy, float minDistance) {
        if (Math.max(Math.abs(dx), Math.abs(dy)) < minDistance) return -1;
        return Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? RIGHT : LEFT) : (dy > 0 ? DOWN : UP);
    }

    /** Sends the action index to every connected phone running the app. */
    private void send(int action) {
        if (action < 0) return;
        face.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        face.setText(NAMES[action] + "...");
        Wearable.getNodeClient(this).getConnectedNodes()
            .addOnSuccessListener(nodes -> {
                if (nodes.isEmpty()) { face.setText("Phone not connected"); return; }
                for (Node node : nodes)
                    Wearable.getMessageClient(this)
                        .sendMessage(node.getId(), ACTION_PATH, new byte[] {(byte) action})
                        .addOnFailureListener(e -> face.setText("Send failed"));
            })
            .addOnFailureListener(e -> face.setText("Phone not connected"));
    }

    /** Status line from the phone, e.g. "Select sent" or an error. */
    @Override public void onMessageReceived(MessageEvent event) {
        if (!STATUS_PATH.equals(event.getPath())) return;
        String status = new String(event.getData(), StandardCharsets.UTF_8);
        runOnUiThread(() -> face.setText(status));
    }
}
