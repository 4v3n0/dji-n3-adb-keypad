// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.CapabilityInfo;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Watch status icon (clock, green when connected) plus the setup checklist. Tapping it opens one screen that runs the
 * {@link PairingFlow} steps in order, shows a mark next to each, and only asks for input
 * (pairing code or address) when a step actually needs it.
 */
final class WatchSetup implements CapabilityClient.OnCapabilityChangedListener {
    /** Advertised by the watch app (wear/src/main/res/values/wear.xml). */
    static final String CAPABILITY = "n3_keypad_watch";
    /** Watch app: same application ID as the phone app; activity lives in the wear package. */
    private static final String WATCH_ACTIVITY = "dev.n3keypad/dev.n3keypad.wear.WatchActivity";
    private static final String WATCH_PACKAGE = "dev.n3keypad";
    private static final String CONNECT_SERVICE = "_adb-tls-connect._tcp", PAIRING_SERVICE = "_adb-tls-pairing._tcp";
    private static final int GRAY = 0xFF808080, GREEN = 0xFF2ECC71, RED = 0xFFE74C3C, AMBER = 0xFFF39C12;

    private final Activity activity;
    private final TextView icon;
    private final Drawable clock; // watch icon, tinted by connection state
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** Written by the watch app: {@code version} = its installed versionCode. */
    private static final String WATCH_INFO_PATH = "/n3/watch";
    private WatchAdb adb; // network thread only
    private long bundled = -2; // version of wear.apk in assets; -2 = not read yet (network thread)
    private AlertDialog dialog;

    WatchSetup(Activity activity, TextView icon, Drawable clock) {
        this.activity = activity;
        this.icon = icon;
        this.clock = clock;
    }

    void start() {
        Wearable.getCapabilityClient(activity).addListener(this, CAPABILITY);
        refresh();
    }

    void stop() {
        Wearable.getCapabilityClient(activity).removeListener(this, CAPABILITY);
        if (dialog != null) dialog.dismiss();
        network.execute(this::closeAdb);
        network.shutdown();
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
        clock.setTint(connected ? GREEN : GRAY);
        icon.invalidate();
        icon.setContentDescription(connected ? "Watch app connected" : "Watch app not connected");
    }

    // --- Setup screen -------------------------------------------------------------------

    /** Tap on the watch label: open the checklist and start checking. */
    void onTap() {
        if (dialog != null && dialog.isShowing()) return;
        new Checklist().open();
    }

    private final class Checklist implements PairingFlow.Screen {
        private final float dp = activity.getResources().getDisplayMetrics().density;
        private final Map<PairingFlow.Step, TextView> marks = new EnumMap<>(PairingFlow.Step.class);
        private final Map<PairingFlow.Step, TextView> details = new EnumMap<>(PairingFlow.Step.class);
        private final TextView help = new TextView(activity);
        private final EditText code = new EditText(activity);
        private final EditText address = new EditText(activity);
        private final PairingFlow flow = new PairingFlow(new DeviceEnv(), this);
        private PairingFlow.Need need = PairingFlow.Need.NONE;
        private Button action, extra;

        void open() {
            LinearLayout list = new LinearLayout(activity);
            list.setOrientation(LinearLayout.VERTICAL);
            int pad = (int) (20 * dp);
            list.setPadding(pad, (int) (8 * dp), pad, 0);
            int number = 1;
            for (PairingFlow.Step step : PairingFlow.Step.values()) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
                TextView mark = new TextView(activity);
                mark.setTextSize(18);
                mark.setMinWidth((int) (28 * dp));
                LinearLayout text = new LinearLayout(activity);
                text.setOrientation(LinearLayout.VERTICAL);
                TextView label = new TextView(activity);
                label.setText(number++ + ". " + step.label);
                label.setTextSize(16);
                TextView detail = new TextView(activity);
                detail.setTextSize(13);
                detail.setAlpha(0.7f);
                text.addView(label);
                text.addView(detail);
                row.addView(mark);
                row.addView(text);
                list.addView(row);
                marks.put(step, mark);
                details.put(step, detail);
            }
            help.setTextSize(14);
            help.setPadding(0, (int) (12 * dp), 0, 0);
            list.addView(help);

            code.setInputType(InputType.TYPE_CLASS_NUMBER);
            code.setHint("6-digit code");
            code.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
                @Override public void afterTextChanged(Editable s) {
                    // Six digits is all we need; pair right away unless an address is also required.
                    if (need == PairingFlow.Need.CODE && s.toString().trim().length() == 6) submit();
                }
            });
            address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
            address.setHint("IP:port, e.g. 192.168.1.50:37123");
            list.addView(code);
            list.addView(address);

            ScrollView scroll = new ScrollView(activity);
            scroll.addView(list);
            dialog = new AlertDialog.Builder(activity)
                .setTitle("Watch setup")
                .setView(scroll)
                .setPositiveButton("Retry", null)   // click handlers set below so the dialog stays open
                .setNeutralButton("Change address", null)
                .setNegativeButton("Close", null)
                .create();
            dialog.setOnShowListener(d -> {
                action = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                extra = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                action.setOnClickListener(v -> submit());
                // Neutral button: "Change address" during setup, "Reinstall" once everything is green.
                extra.setOnClickListener(v -> {
                    if (need == PairingFlow.Need.DONE) flow.start(true);
                    else flow.changeAddress();
                });
                ask(PairingFlow.Need.NONE, "", "", false);
                flow.start(false);
            });
            dialog.setOnDismissListener(d -> {
                flow.cancel();
                refresh();
            });
            dialog.show();
        }

        private void submit() {
            switch (need) {
                case CODE: flow.pairWith(text(code), null); break;
                case PAIR_ADDRESS: flow.pairWith(text(code), text(address)); break;
                case ADDRESS: flow.useAddress(text(address)); break;
                case CONFIRM: flow.installAnyway(); break;
                case DONE: dialog.dismiss(); break;
                default: flow.retry(); break;
            }
        }

        @Override public void show(PairingFlow.Step step, PairingFlow.State state, String detail) {
            TextView mark = marks.get(step);
            switch (state) {
                case DONE: mark.setText("\u2713"); mark.setTextColor(GREEN); break;
                case FAILED: mark.setText("\u2717"); mark.setTextColor(RED); break;
                case RUNNING: mark.setText("\u2026"); mark.setTextColor(AMBER); break;
                case SKIPPED: mark.setText("\u2013"); mark.setTextColor(GRAY); break;
                default: mark.setText("\u25CB"); mark.setTextColor(GRAY); break;
            }
            details.get(step).setText(detail);
            if (step == PairingFlow.Step.CONNECTED && state == PairingFlow.State.DONE) setConnected(true);
        }

        @Override public void ask(PairingFlow.Need next, String text, String prefill, boolean change) {
            need = next;
            help.setText(text);
            help.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
            boolean wantsCode = next == PairingFlow.Need.CODE || next == PairingFlow.Need.PAIR_ADDRESS;
            boolean wantsAddress = next == PairingFlow.Need.ADDRESS || next == PairingFlow.Need.PAIR_ADDRESS;
            code.setVisibility(wantsCode ? View.VISIBLE : View.GONE);
            address.setVisibility(wantsAddress ? View.VISIBLE : View.GONE);
            address.setHint(next == PairingFlow.Need.PAIR_ADDRESS
                ? "Pairing IP:port (under the code)" : "Watch IP:port, e.g. 192.168.1.50:37123");
            if (wantsAddress) {
                address.setText(prefill == null ? "" : prefill);
                address.setSelection(address.getText() == null ? 0 : address.getText().length());
            }
            if (wantsCode) { code.setText(""); code.requestFocus(); }
            else if (wantsAddress) address.requestFocus();
            else {
                // Nothing to type: put the keyboard away so the checklist stays visible.
                InputMethodManager keyboard = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (keyboard != null) keyboard.hideSoftInputFromWindow(code.getWindowToken(), 0);
            }
            if (action == null) return;
            switch (next) {
                case CODE: case PAIR_ADDRESS: action.setText("Pair"); break;
                case ADDRESS: action.setText("Check address"); break;
                case CONFIRM: action.setText("Install anyway"); break;
                case DONE: action.setText("Done"); break;
                default: action.setText("Retry"); break;
            }
            action.setVisibility(next == PairingFlow.Need.NONE ? View.GONE : View.VISIBLE);
            extra.setText(next == PairingFlow.Need.DONE ? "Reinstall" : "Change address");
            extra.setVisibility(next == PairingFlow.Need.DONE || change ? View.VISIBLE : View.GONE);
        }

        private String text(EditText field) {
            return field.getText() == null ? "" : field.getText().toString().trim();
        }
    }

    // --- Device actions (results are posted back to the UI thread) ----------------------

    private final class DeviceEnv implements PairingFlow.Env {
        @Override public void watchName(PairingFlow.Callback<String> cb) {
            Wearable.getNodeClient(activity).getConnectedNodes()
                .addOnSuccessListener(nodes -> cb.ok(pickWatch(nodes)))
                .addOnFailureListener(e -> cb.fail("Couldn't reach Wear OS: " + message(e)));
        }

        @Override public void appConnected(PairingFlow.Callback<Boolean> cb) {
            Wearable.getCapabilityClient(activity).getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE)
                .addOnSuccessListener(info -> cb.ok(!info.getNodes().isEmpty()))
                .addOnFailureListener(e -> cb.ok(false));
        }

        @Override public void findDebugging(PairingFlow.Callback<List<InetSocketAddress>> cb) {
            discover(CONNECT_SERVICE, 8000, cb::ok);
        }

        @Override public void findPairing(PairingFlow.Callback<InetSocketAddress> cb) {
            discover(PAIRING_SERVICE, 10000, found -> cb.ok(found.isEmpty() ? null : found.get(0)));
        }

        @Override public void reachable(InetSocketAddress address, PairingFlow.Callback<Boolean> cb) {
            background(cb, () -> {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(address.getHostString(), address.getPort()), 3000);
                    return true;
                } catch (Exception noAnswer) {
                    return false;
                }
            });
        }

        @Override public void identify(PairingFlow.Callback<String> cb) {
            background(cb, () -> requireAdb().shell("getprop ro.product.model; getprop ro.build.characteristics; "
                + "pm has-feature android.hardware.type.watch"));
        }

        @Override public String lastAddress() {
            return activity.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("watch_address", "");
        }

        @Override public void remember(String address) {
            activity.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
                .putString("watch_address", address).apply();
        }

        @Override public void connect(InetSocketAddress address, PairingFlow.Callback<Boolean> cb) {
            background(cb, () -> {
                closeAdb(); // fresh connection each time; ports change when debugging is toggled
                adb = new WatchAdb(activity.getFilesDir(), AdbKey.loadOrCreate(activity.getFilesDir()));
                try {
                    return adb.connect(address.getHostString(), address.getPort());
                } catch (Exception notPaired) {
                    return false;
                }
            });
        }

        @Override public void pair(InetSocketAddress address, String code, PairingFlow.Callback<Boolean> cb) {
            background(cb, () -> {
                WatchAdb pairer = new WatchAdb(activity.getFilesDir(), AdbKey.loadOrCreate(activity.getFilesDir()));
                try {
                    return pairer.pair(address.getHostString(), address.getPort(), code);
                } catch (Exception wrongCode) {
                    return false;
                }
            });
        }

        @Override public void watchAppVersion(PairingFlow.Callback<Long> cb) {
            Wearable.getDataClient(activity).getDataItems(Uri.parse("wear://*" + WATCH_INFO_PATH))
                .addOnSuccessListener(items -> {
                    long newest = -1;
                    for (DataItem item : items)
                        newest = Math.max(newest, DataMapItem.fromDataItem(item).getDataMap().getLong("version", -1));
                    items.release();
                    cb.ok(newest);
                })
                .addOnFailureListener(e -> cb.ok(-1L));
        }

        @Override public void installedVersion(PairingFlow.Callback<Long> cb) {
            background(cb, () -> parseVersionCode(
                requireAdb().shell("dumpsys package " + WATCH_PACKAGE + " | grep -m1 versionCode")));
        }

        @Override public void bundledVersion(PairingFlow.Callback<Long> cb) {
            background(cb, WatchSetup.this::readBundledVersion);
        }

        @Override public void install(PairingFlow.Callback<String> cb) {
            background(cb, () -> requireAdb().install(readBundledApk()));
        }

        @Override public void uninstall(PairingFlow.Callback<String> cb) {
            background(cb, () -> requireAdb().shell("pm uninstall " + WATCH_PACKAGE));
        }

        @Override public void openAndWait(PairingFlow.Callback<Boolean> cb) {
            background(new PairingFlow.Callback<String>() {
                @Override public void ok(String ignored) { waitForApp(cb, System.currentTimeMillis() + 20000); }
                @Override public void fail(String message) { waitForApp(cb, System.currentTimeMillis() + 20000); }
            }, () -> {
                if (adb != null) return adb.shell("am start -n " + WATCH_ACTIVITY);
                return "";
            });
        }

        @Override public void close() {
            if (!network.isShutdown()) network.execute(WatchSetup.this::closeAdb);
        }

        /** Polls until the watch app advertises itself to the phone, or the deadline passes. */
        private void waitForApp(PairingFlow.Callback<Boolean> cb, long deadline) {
            appConnected(new PairingFlow.Callback<Boolean>() {
                @Override public void ok(Boolean connected) {
                    if (Boolean.TRUE.equals(connected)) cb.ok(true);
                    else if (System.currentTimeMillis() > deadline) cb.ok(false);
                    else ui.postDelayed(() -> waitForApp(cb, deadline), 1500);
                }
                @Override public void fail(String message) { cb.ok(false); }
            });
        }
    }

    private interface Work<T> { T run() throws Exception; }

    private <T> void background(PairingFlow.Callback<T> cb, Work<T> work) {
        if (network.isShutdown()) return;
        network.execute(() -> {
            try {
                T result = work.run();
                ui.post(() -> cb.ok(result));
            } catch (Exception e) {
                String text = message(e);
                ui.post(() -> cb.fail(text));
            }
        });
    }

    private WatchAdb requireAdb() throws Exception {
        if (adb == null) throw new Exception("Lost the connection to the watch. Tap Retry.");
        return adb;
    }

    private void closeAdb() {
        if (adb == null) return;
        try { adb.disconnect(); } catch (Exception ignored) { }
        adb = null;
    }

    /** Prefers a watch that is directly connected (nearby) over one reached through the cloud. */
    private static String pickWatch(List<Node> nodes) {
        if (nodes == null || nodes.isEmpty()) return null;
        for (Node n : nodes) if (n.isNearby()) return n.getDisplayName();
        return nodes.get(0).getDisplayName();
    }

    /** "versionCode=8 minSdk=30 ..." from dumpsys; -1 if the package isn't installed. */
    static long parseVersionCode(String dumpsys) {
        Matcher m = Pattern.compile("versionCode=(\\d+)").matcher(dumpsys == null ? "" : dumpsys);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    /** Reads the versionCode of the bundled wear.apk (network thread; cached). */
    private long readBundledVersion() throws Exception {
        if (bundled != -2) return bundled;
        File apk = new File(activity.getCacheDir(), "wear-check.apk");
        try (FileOutputStream out = new FileOutputStream(apk)) {
            out.write(readBundledApk());
        }
        PackageInfo info = activity.getPackageManager().getPackageArchiveInfo(apk.getPath(), 0);
        apk.delete();
        bundled = info != null ? info.getLongVersionCode() : -1;
        return bundled;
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

    /**
     * Collects every IPv4 ADB service of {@code type} on the local network that isn't this phone.
     * Returns 2.5 s after the first one is found (to catch others), or at {@code timeoutMs}.
     */
    private void discover(String type, long timeoutMs, Consumer<List<InetSocketAddress>> result) {
        NsdManager nsd = (NsdManager) activity.getSystemService(Context.NSD_SERVICE);
        Set<InetAddress> self = localAddresses();
        Map<String, InetSocketAddress> found = new LinkedHashMap<>(); // UI thread only
        AtomicBoolean done = new AtomicBoolean();
        NsdManager.DiscoveryListener[] listener = new NsdManager.DiscoveryListener[1];
        Runnable finish = () -> {
            if (!done.compareAndSet(false, true)) return;
            try { nsd.stopServiceDiscovery(listener[0]); } catch (IllegalArgumentException ignored) { }
            ui.post(() -> result.accept(new ArrayList<>(found.values())));
        };
        listener[0] = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int code) { finish.run(); }
            @Override public void onStopDiscoveryFailed(String t, int code) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onServiceFound(NsdServiceInfo service) {
                resolve(nsd, service, 3, s -> {
                    InetAddress host = s.getHost();
                    if (!(host instanceof Inet4Address) || self.contains(host)) return;
                    String ip = host.getHostAddress();
                    InetSocketAddress address = InetSocketAddress.createUnresolved(ip, s.getPort());
                    ui.post(() -> {
                        if (done.get()) return;
                        boolean first = found.isEmpty();
                        found.put(ip + ":" + s.getPort(), address);
                        if (first) ui.postDelayed(finish, 2500);
                    });
                });
            }
        };
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener[0]);
        ui.postDelayed(finish, timeoutMs);
    }

    /** Older Android resolves one service at a time; wait and try again if another is in progress. */
    private void resolve(NsdManager nsd, NsdServiceInfo service, int tries, Consumer<NsdServiceInfo> done) {
        nsd.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo s) { done.accept(s); }
            @Override public void onResolveFailed(NsdServiceInfo s, int code) {
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE && tries > 1)
                    ui.postDelayed(() -> resolve(nsd, service, tries - 1, done), 300);
            }
        });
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

    private static String message(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }
}
