// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.CapabilityInfo;
import com.google.android.gms.wearable.Wearable;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Watch status icon and setup flow:
 * watch connected? -> watch app installed? -> watch Wireless debugging found? -> pair and install.
 */
final class WatchSetup implements CapabilityClient.OnCapabilityChangedListener {
    /** Advertised by the watch app (wear/src/main/res/values/wear.xml). */
    static final String CAPABILITY = "n3_keypad_watch";
    private static final String CONNECT_SERVICE = "_adb-tls-connect._tcp", PAIRING_SERVICE = "_adb-tls-pairing._tcp";
    private static final int GRAY = 0xFF808080, GREEN = 0xFF2ECC71;

    private final Activity activity;
    private final TextView icon;
    private final GradientDrawable dot;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy; // UI thread only

    WatchSetup(Activity activity, TextView icon, GradientDrawable dot) {
        this.activity = activity;
        this.icon = icon;
        this.dot = dot;
    }

    void start() {
        Wearable.getCapabilityClient(activity).addListener(this, CAPABILITY);
        refresh();
    }

    void stop() {
        Wearable.getCapabilityClient(activity).removeListener(this, CAPABILITY);
        network.shutdownNow();
    }

    /** Updates the icon: green when a reachable watch has the app. */
    void refresh() {
        Wearable.getCapabilityClient(activity).getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener(info -> setConnected(!info.getNodes().isEmpty()))
            .addOnFailureListener(e -> setConnected(false));
    }

    @Override public void onCapabilityChanged(CapabilityInfo info) {
        setConnected(!info.getNodes().isEmpty());
    }

    private void setConnected(boolean connected) {
        dot.setColor(connected ? GREEN : GRAY);
        icon.setContentDescription(connected ? "Watch app connected" : "Watch app not connected");
    }

    /** Tap on the icon: run the checks in order and offer the next step. */
    void onTap() {
        if (busy) return;
        busy = true;
        toast("Checking watch...");
        Wearable.getNodeClient(activity).getConnectedNodes()
            .addOnSuccessListener(nodes -> {
                if (nodes.isEmpty()) {
                    finish("No watch connected",
                        "Connect your watch in the Galaxy Wearable app, then tap the watch icon again.");
                    return;
                }
                String watch = nodes.get(0).getDisplayName();
                Wearable.getCapabilityClient(activity).getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                    .addOnSuccessListener(info -> {
                        if (!info.getNodes().isEmpty()) {
                            setConnected(true);
                            busy = false;
                            toast(watch + ": watch app connected");
                        } else {
                            setConnected(false);
                            findWirelessDebugging(watch);
                        }
                    })
                    .addOnFailureListener(e -> finish("Watch check failed", message(e)));
            })
            .addOnFailureListener(e -> finish("Watch check failed", message(e)));
    }

    private void findWirelessDebugging(String watch) {
        toast("Watch app not found. Looking for the watch's Wireless debugging...");
        discover(CONNECT_SERVICE, 6000, address -> {
            busy = false;
            if (address == null) showSetupHelp(watch);
            else offerInstall(watch, address);
        });
    }

    private void showSetupHelp(String watch) {
        new AlertDialog.Builder(activity)
            .setTitle("Set up the watch")
            .setMessage("The watch app isn't installed on " + watch + ", and this phone couldn't find the "
                + "watch's Wireless debugging.\n\nOn the watch:\n"
                + "1. Settings > About watch > Software information: tap Software version 5 times.\n"
                + "2. Settings > Developer options: turn on ADB debugging and Wireless debugging.\n"
                + "3. Connect the watch to the same Wi-Fi network as this phone.\n\n"
                + "Then tap Check again.")
            .setPositiveButton("Check again", (d, w) -> onTap())
            .setNegativeButton("Close", null)
            .show();
    }

    private void offerInstall(String watch, InetSocketAddress connect) {
        new AlertDialog.Builder(activity)
            .setTitle("Install watch app")
            .setMessage("Wireless debugging found at " + connect.getHostString() + ".\n\n"
                + "Install the N3 Keypad watch app on " + watch + "?")
            .setPositiveButton("Install", (d, w) -> install(connect, null, null))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private void askPairingCode(InetSocketAddress connect) {
        EditText code = new EditText(activity);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        code.setHint("6-digit code");
        new AlertDialog.Builder(activity)
            .setTitle("Pair with the watch")
            .setMessage("This phone needs permission to install on the watch.\n\nOn the watch: Developer options > "
                + "Wireless debugging > Pair new device. Keep that screen open and enter the code shown.")
            .setView(code)
            .setPositiveButton("Pair", (d, w) -> {
                String pin = code.getText().toString().trim();
                toast("Looking for the pairing screen...");
                discover(PAIRING_SERVICE, 10000, pairing -> {
                    if (pairing == null)
                        show("Pairing screen not found",
                            "Keep Pair new device open on the watch, then tap Install again.");
                    else install(connect, pairing, pin);
                });
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    /** Connects (pairing first if a code is given), streams the bundled APK, and reports the result. */
    private void install(InetSocketAddress connect, InetSocketAddress pairing, String pin) {
        toast(pairing == null ? "Connecting to the watch..." : "Pairing with the watch...");
        network.execute(() -> {
            WatchAdb adb = null;
            try {
                adb = new WatchAdb(activity.getFilesDir(), AdbKey.loadOrCreate(activity.getFilesDir()));
                if (pairing != null && !adb.pair(pairing.getHostString(), pairing.getPort(), pin))
                    throw new Exception("Pairing failed. Check the code and try again.");
                boolean connected;
                try {
                    connected = adb.connect(connect.getHostString(), connect.getPort());
                } catch (Exception e) {
                    connected = false;
                }
                if (!connected) {
                    if (pairing == null) { ui.post(() -> askPairingCode(connect)); return; }
                    throw new Exception("Paired, but could not connect. Check that Wireless debugging is still on.");
                }
                ui.post(() -> toast("Installing watch app..."));
                String result = adb.install(readBundledApk());
                if (result.contains("Success")) {
                    ui.post(() -> {
                        refresh();
                        show("Watch app installed",
                            "Open N3 Keypad on the watch. You can turn off Wireless debugging on the watch now.");
                    });
                } else {
                    String hint = result.contains("UPDATE_INCOMPATIBLE")
                        ? "\n\nUninstall the old N3 Keypad from the watch, then try again." : "";
                    ui.post(() -> show("Install failed", result + hint));
                }
            } catch (Exception e) {
                ui.post(() -> show("Install failed", message(e)));
            } finally {
                if (adb != null) {
                    try { adb.disconnect(); } catch (Exception ignored) { }
                }
            }
        });
    }

    /** The watch APK built alongside this app (copied into assets by app/build.gradle.kts). */
    private byte[] readBundledApk() throws Exception {
        try (InputStream in = activity.getAssets().open("wear.apk")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    /** Finds the first ADB service of {@code type} on the local network that isn't this phone. */
    private void discover(String type, long timeoutMs, Consumer<InetSocketAddress> result) {
        NsdManager nsd = (NsdManager) activity.getSystemService(Context.NSD_SERVICE);
        Set<InetAddress> self = localAddresses();
        AtomicBoolean done = new AtomicBoolean();
        NsdManager.DiscoveryListener[] listener = new NsdManager.DiscoveryListener[1];
        Consumer<InetSocketAddress> finish = address -> {
            if (!done.compareAndSet(false, true)) return;
            try { nsd.stopServiceDiscovery(listener[0]); } catch (IllegalArgumentException ignored) { }
            ui.post(() -> result.accept(address));
        };
        listener[0] = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int code) { finish.accept(null); }
            @Override public void onStopDiscoveryFailed(String t, int code) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onServiceFound(NsdServiceInfo found) {
                nsd.resolveService(found, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo s, int code) { }
                    @Override public void onServiceResolved(NsdServiceInfo s) {
                        InetAddress host = s.getHost();
                        if (host != null && !self.contains(host)) finish.accept(new InetSocketAddress(host, s.getPort()));
                    }
                });
            }
        };
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener[0]);
        ui.postDelayed(() -> finish.accept(null), timeoutMs);
    }

    private static Set<InetAddress> localAddresses() {
        Set<InetAddress> addresses = new HashSet<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                addresses.addAll(Collections.list(n.getInetAddresses()));
        } catch (SocketException | NullPointerException ignored) {
            // Best effort: an unfiltered list only risks offering this phone's own service.
        }
        return addresses;
    }

    private void finish(String title, String text) {
        busy = false;
        show(title, text);
    }

    private void show(String title, String text) {
        new AlertDialog.Builder(activity).setTitle(title).setMessage(text).setPositiveButton("OK", null).show();
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }

    private static String message(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
