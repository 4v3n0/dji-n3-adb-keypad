// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * Watch setup as a fixed checklist. Each step runs only after the previous one passes;
 * a failed step stops the flow and "Retry" resumes from that step.
 *
 *   1. Watch connected          (Wear OS / Bluetooth)
 *   2. Wireless debugging found (IP:port found or typed, then verified: reachable, and really a watch)
 *   3. Phone paired             (one-time 6-digit code)
 *   4. Watch app installed      (bundled APK; an older or incompatible copy is uninstalled first)
 *   5. Watch app connected      (opened on the watch and checked in with the phone)
 *
 * If the watch app is connected and up to date after step 1, steps 2-4 are skipped. If it is older
 * than the copy bundled in the phone app, setup runs steps 2-4 to replace it.
 * The Wireless debugging address can be changed at any point before setup finishes.
 * Pure Java on purpose: the Android side lives in {@link WatchSetup}, so this logic can be tested.
 */
final class PairingFlow {
    enum Step {
        WATCH("Watch connected"),
        DEBUGGING("Wireless debugging address"),
        PAIRED("Phone paired with watch"),
        INSTALLED("Watch app installed"),
        CONNECTED("Watch app connected");

        final String label;
        Step(String label) { this.label = label; }
    }

    enum State { WAITING, RUNNING, DONE, FAILED, SKIPPED }

    /**
     * What the setup screen should ask for next. ADDRESS: Wireless debugging IP:port.
     * CODE: pairing code. PAIR_ADDRESS: code plus the pairing screen's IP:port.
     * CONFIRM: the address answered but doesn't look like a watch; install anyway or change it.
     */
    enum Need { NONE, RETRY, ADDRESS, CODE, PAIR_ADDRESS, CONFIRM, DONE }

    interface Callback<T> { void ok(T value); void fail(String message); }

    /** Device actions. Implementations must call back on the same thread the flow runs on. */
    interface Env {
        void watchName(Callback<String> cb);                            // null = no watch connected
        void appConnected(Callback<Boolean> cb);                        // watch app reachable right now
        void findDebugging(Callback<List<InetSocketAddress>> cb);       // every Wireless debugging service found
        void reachable(InetSocketAddress address, Callback<Boolean> cb); // TCP port answers
        void connect(InetSocketAddress address, Callback<Boolean> cb);  // false = not paired yet
        void identify(Callback<String> cb);  // "model\ncharacteristics\nhas-watch-feature" of the connected device
        void findPairing(Callback<InetSocketAddress> cb);               // null = pairing screen not found
        void pair(InetSocketAddress address, String code, Callback<Boolean> cb);
        void watchAppVersion(Callback<Long> cb);   // version the watch app reports over Wear OS; -1 = unknown
        void installedVersion(Callback<Long> cb);  // version installed on the watch, via ADB; -1 = not installed
        void bundledVersion(Callback<Long> cb);    // version of the watch APK inside this phone app; -1 = unknown
        void install(Callback<String> cb);                              // package manager output
        void uninstall(Callback<String> cb);
        void openAndWait(Callback<Boolean> cb);                         // open on watch, wait for check-in
        String lastAddress();                                           // last verified IP:port, or ""
        void remember(String address);
        void close();                                                   // drop the ADB connection
    }

    interface Screen {
        void show(Step step, State state, String detail);
        /** {@code address} pre-fills the address box; {@code canChange} shows "Change address". */
        void ask(Need need, String help, String address, boolean canChange);
    }

    static final String WHERE_TO_LOOK =
        "On the watch: Settings > Developer options > Wireless debugging. "
        + "The IP address and port are shown at the top. The port changes every time Wireless debugging "
        + "is turned off and on.";
    static final String DEBUGGING_HELP =
        "On the watch (one time):\n"
        + "1. Settings > About watch > Software information: tap Software version 5 times.\n"
        + "2. Settings > Developer options: turn on ADB debugging and Wireless debugging.\n"
        + "3. Turn on the watch's Wi-Fi and join the same network as this phone.\n\n"
        + "Then tap Retry, or type the IP:port shown under Wireless debugging.";
    static final String CODE_HELP =
        "One-time pairing. On the watch: Developer options > Wireless debugging > Pair new device.\n"
        + "Keep that screen open and type the 6-digit code here.";
    static final String PAIR_ADDRESS_HELP =
        "Couldn't find the watch's pairing screen automatically. Type the code and the IP address "
        + "and port shown on the watch's Pair new device screen (not the main Wireless debugging port).";

    private final Env env;
    private final Screen screen;
    private int run;            // bumps on every new action so late callbacks are ignored
    private Step failed;        // where Retry resumes
    private InetSocketAddress debugging, pairingAddress;
    private List<InetSocketAddress> candidates = new ArrayList<>();
    private boolean force;      // reinstall even if the app is already connected
    private boolean manualPair; // pairing screen wasn't discovered; user types its address
    private boolean finished;

    PairingFlow(Env env, Screen screen) {
        this.env = env;
        this.screen = screen;
    }

    /** Starts from the top. {@code reinstall} pushes the watch app even if it is already connected. */
    void start(boolean reinstall) {
        run++;
        force = reinstall;
        finished = false;
        failed = null;
        debugging = null;
        pairingAddress = null;
        manualPair = false;
        candidates = new ArrayList<>();
        for (Step s : Step.values()) screen.show(s, State.WAITING, "");
        checkWatch();
    }

    /** Resumes from the step that failed. */
    void retry() {
        run++;
        Step from = failed == null ? Step.WATCH : failed;
        for (Step s : Step.values()) if (s.ordinal() >= from.ordinal()) screen.show(s, State.WAITING, "");
        switch (from) {
            case WATCH: checkWatch(); break;
            case DEBUGGING: findDebugging(); break;
            case PAIRED: connect(); break;
            case INSTALLED: install(false); break; // re-checks the installed version
            default: verify(); break;
        }
    }

    /** "Change address": stops whatever is running and lets the user edit the IP:port. */
    void changeAddress() {
        run++;
        env.close();
        for (Step s : Step.values()) if (s.ordinal() > Step.DEBUGGING.ordinal()) screen.show(s, State.WAITING, "");
        screen.show(Step.DEBUGGING, State.RUNNING, "Edit the address below");
        failed = Step.DEBUGGING;
        screen.ask(Need.ADDRESS, WHERE_TO_LOOK, prefill(), false);
    }

    /** The user confirmed or typed the Wireless debugging IP:port. Empty text searches again. */
    void useAddress(String text) {
        if (text == null || text.trim().isEmpty()) { run++; findDebugging(); return; }
        InetSocketAddress address = parseAddress(text);
        if (address == null) {
            screen.ask(Need.ADDRESS, "Type it as IP:port, for example 192.168.1.50:37123.\n\n" + WHERE_TO_LOOK,
                text.trim(), false);
            return;
        }
        run++;
        checkAddress(address);
    }

    /** CONFIRM: the device answered but didn't report being a watch; the user chose to continue. */
    void installAnyway() {
        run++;
        screen.show(Step.DEBUGGING, State.DONE, format(debugging) + " (not confirmed as a watch)");
        install(false);
    }

    /** The user typed the pairing code, and optionally the pairing screen's IP:port. */
    void pairWith(String code, String addressText) {
        String pin = code == null ? "" : code.trim();
        if (!pin.matches("\\d{6}")) {
            screen.ask(manualPair ? Need.PAIR_ADDRESS : Need.CODE, "The code is 6 digits.\n\n" + CODE_HELP,
                addressText, true);
            return;
        }
        run++;
        int id = run;
        if (addressText != null && !addressText.trim().isEmpty()) {
            InetSocketAddress typed = parseAddress(addressText);
            if (typed == null) {
                screen.ask(Need.PAIR_ADDRESS, "Type the pairing address as IP:port.\n\n" + PAIR_ADDRESS_HELP,
                    addressText, true);
                return;
            }
            pairingAddress = typed;
        }
        busy();
        if (pairingAddress != null) { doPair(id, pin); return; }
        screen.show(Step.PAIRED, State.RUNNING, "Looking for the Pair new device screen...");
        env.findPairing(new Cb<InetSocketAddress>(id, Step.PAIRED) {
            @Override void got(InetSocketAddress address) {
                if (address == null) {
                    screen.show(Step.PAIRED, State.FAILED, "Pairing screen not found");
                    failed = Step.PAIRED;
                    pairingAddress = null;
                    manualPair = true;
                    screen.ask(Need.PAIR_ADDRESS, PAIR_ADDRESS_HELP, host(debugging) + ":", true);
                    return;
                }
                pairingAddress = address;
                doPair(id, pin);
            }
        });
    }

    void cancel() {
        run++;
        env.close();
    }

    boolean isFinished() { return finished; }

    // --- Steps --------------------------------------------------------------------------

    private void checkWatch() {
        int id = run;
        busy();
        screen.show(Step.WATCH, State.RUNNING, "Checking...");
        env.watchName(new Cb<String>(id, Step.WATCH) {
            @Override void got(String name) {
                if (name == null) {
                    stop(Step.WATCH, "No watch found",
                        "Connect the watch in the Galaxy Wearable app, then tap Retry.");
                    return;
                }
                screen.show(Step.WATCH, State.DONE, name);
                if (force) { findDebugging(); return; }
                env.appConnected(new Cb<Boolean>(id, Step.WATCH) {
                    @Override void got(Boolean connected) {
                        if (Boolean.TRUE.equals(connected)) checkVersion(id);
                        else findDebugging();
                    }
                });
            }
        });
    }

    /** Watch app is connected: skip ahead only if it's at least as new as the bundled copy. */
    private void checkVersion(int id) {
        screen.show(Step.INSTALLED, State.RUNNING, "Checking version...");
        env.watchAppVersion(new Cb<Long>(id, Step.INSTALLED) {
            @Override void got(Long onWatch) {
                env.bundledVersion(new Cb<Long>(id, Step.INSTALLED) {
                    @Override void got(Long bundled) {
                        long w = onWatch == null ? -1 : onWatch, b = bundled == null ? -1 : bundled;
                        if (b < 0 || w >= b) {
                            screen.show(Step.DEBUGGING, State.SKIPPED, "Not needed");
                            screen.show(Step.PAIRED, State.SKIPPED, "Not needed");
                            screen.show(Step.INSTALLED, State.DONE, "Up to date" + (w >= 0 ? " (v" + w + ")" : ""));
                            screen.show(Step.CONNECTED, State.DONE, "Ready");
                            finish();
                        } else {
                            // Older copy (builds before v9 don't report a version): replace it.
                            screen.show(Step.INSTALLED, State.WAITING, (w >= 0 ? "Watch has v" + w : "Watch has an older version")
                                + ", updating to v" + b);
                            findDebugging();
                        }
                    }
                });
            }
        });
    }

    private void findDebugging() {
        int id = run;
        debugging = null;
        busy();
        screen.show(Step.DEBUGGING, State.RUNNING, "Searching Wi-Fi...");
        env.findDebugging(new Cb<List<InetSocketAddress>>(id, Step.DEBUGGING) {
            @Override void got(List<InetSocketAddress> found) {
                candidates = found == null ? new ArrayList<>() : new ArrayList<>(found);
                if (candidates.isEmpty()) {
                    screen.show(Step.DEBUGGING, State.FAILED, "Not found on this Wi-Fi");
                    failed = Step.DEBUGGING;
                    screen.ask(Need.ADDRESS, DEBUGGING_HELP, env.lastAddress(), false);
                    return;
                }
                if (candidates.size() == 1) { checkAddress(candidates.get(0)); return; }
                // Several devices have Wireless debugging on. Prefer the IP that worked last time.
                String lastHost = host(parseAddress(env.lastAddress()));
                for (InetSocketAddress c : candidates)
                    if (host(c).equals(lastHost)) { checkAddress(c); return; }
                StringBuilder list = new StringBuilder();
                for (InetSocketAddress c : candidates) list.append("\n  ").append(format(c));
                screen.show(Step.DEBUGGING, State.RUNNING, candidates.size() + " devices found");
                failed = Step.DEBUGGING;
                screen.ask(Need.ADDRESS, "More than one device has Wireless debugging on:" + list
                    + "\n\nCheck which one is the watch and confirm or edit it below.\n" + WHERE_TO_LOOK,
                    format(candidates.get(0)), false);
            }
        });
    }

    /** Verify 1 of 2: the port answers. Verify 2 of 2 (it's a watch) happens once connected. */
    private void checkAddress(InetSocketAddress address) {
        int id = run;
        debugging = address;
        busy();
        screen.show(Step.DEBUGGING, State.RUNNING, "Checking " + format(address) + "...");
        env.reachable(address, new Cb<Boolean>(id, Step.DEBUGGING) {
            @Override void got(Boolean ok) {
                if (!Boolean.TRUE.equals(ok)) {
                    screen.show(Step.DEBUGGING, State.FAILED, "No answer at " + format(address));
                    failed = Step.DEBUGGING;
                    screen.ask(Need.ADDRESS, "Nothing answered at " + format(address)
                        + ". Compare it with the watch and fix it below.\n" + WHERE_TO_LOOK, format(address), false);
                    return;
                }
                screen.show(Step.DEBUGGING, State.DONE, format(address) + " (answering)");
                connect();
            }
        });
    }

    private void connect() {
        if (debugging == null) { findDebugging(); return; }
        int id = run;
        busy();
        screen.show(Step.PAIRED, State.RUNNING, "Connecting...");
        env.connect(debugging, new Cb<Boolean>(id, Step.PAIRED) {
            @Override void got(Boolean connected) {
                if (Boolean.TRUE.equals(connected)) {
                    screen.show(Step.PAIRED, State.DONE, "Connected");
                    identify();
                } else {
                    screen.show(Step.PAIRED, State.RUNNING, "Needs the pairing code");
                    failed = Step.PAIRED;
                    pairingAddress = null;
                    screen.ask(Need.CODE, CODE_HELP, "", true);
                }
            }
        });
    }

    private void doPair(int id, String pin) {
        screen.show(Step.PAIRED, State.RUNNING, "Pairing...");
        env.pair(pairingAddress, pin, new Cb<Boolean>(id, Step.PAIRED) {
            @Override void got(Boolean paired) {
                if (!Boolean.TRUE.equals(paired)) {
                    screen.show(Step.PAIRED, State.FAILED, "Code not accepted");
                    failed = Step.PAIRED;
                    pairingAddress = null;
                    screen.ask(manualPair ? Need.PAIR_ADDRESS : Need.CODE, "Wrong or expired code. Codes change "
                        + "each time Pair new device opens; use the one on screen now.\n\n" + CODE_HELP,
                        manualPair ? host(debugging) + ":" : "", true);
                    return;
                }
                // The pairing screen is definitely on the watch. If the chosen address is a different
                // device, switch to the Wireless debugging service on the watch's IP.
                String watchHost = host(pairingAddress);
                if (!watchHost.isEmpty() && !watchHost.equals(host(debugging))) {
                    InetSocketAddress match = null;
                    for (InetSocketAddress c : candidates) if (host(c).equals(watchHost)) match = c;
                    if (match == null) {
                        screen.show(Step.PAIRED, State.DONE, "Paired");
                        screen.show(Step.DEBUGGING, State.FAILED, format(debugging) + " isn't the watch");
                        failed = Step.DEBUGGING;
                        screen.ask(Need.ADDRESS, "Paired with the watch at " + watchHost + ", but the address "
                            + "above is a different device. Add the watch's Wireless debugging port below.\n"
                            + WHERE_TO_LOOK, watchHost + ":", false);
                        return;
                    }
                    debugging = match;
                    screen.show(Step.DEBUGGING, State.DONE, format(match) + " (matches pairing screen)");
                }
                screen.show(Step.PAIRED, State.RUNNING, "Paired, connecting...");
                env.connect(debugging, new Cb<Boolean>(id, Step.PAIRED) {
                    @Override void got(Boolean connected) {
                        if (Boolean.TRUE.equals(connected)) {
                            screen.show(Step.PAIRED, State.DONE, "Paired");
                            identify();
                        } else {
                            screen.show(Step.PAIRED, State.DONE, "Paired");
                            screen.show(Step.DEBUGGING, State.FAILED, "Can't connect to " + format(debugging));
                            failed = Step.DEBUGGING;
                            screen.ask(Need.ADDRESS, "Paired, but " + format(debugging) + " didn't accept the "
                                + "connection. Check the port on the watch and fix it below.\n" + WHERE_TO_LOOK,
                                format(debugging), false);
                        }
                    }
                });
            }
        });
    }

    /** Verify 2 of 2: ask the connected device what it is before installing anything. */
    private void identify() {
        int id = run;
        busy();
        screen.show(Step.DEBUGGING, State.RUNNING, format(debugging) + ": checking device...");
        // Not fatal: if the device can't be identified, let the user decide instead of stopping.
        env.identify(new Callback<String>() {
            @Override public void fail(String message) {
                if (id == run) ok("unknown device (" + (message == null ? "no answer" : message) + ")");
            }
            @Override public void ok(String output) {
                if (id != run) return;
                String[] lines = (output == null ? "" : output).trim().split("\\r?\\n");
                String model = lines.length > 0 && !lines[0].trim().isEmpty() ? lines[0].trim() : "unknown device";
                boolean watch = false;
                for (int i = 1; i < lines.length; i++) {
                    String line = lines[i].trim().toLowerCase();
                    if (line.contains("watch") || line.equals("true")) watch = true;
                }
                if (watch) {
                    screen.show(Step.DEBUGGING, State.DONE, format(debugging) + ", verified: " + model);
                    env.remember(format(debugging));
                    install(false);
                } else {
                    screen.show(Step.DEBUGGING, State.FAILED, format(debugging) + " is " + model);
                    failed = Step.DEBUGGING;
                    screen.ask(Need.CONFIRM, format(debugging) + " answered as \"" + model + "\", which doesn't "
                        + "report being a watch. Change the address, or install anyway if you're sure.\n"
                        + WHERE_TO_LOOK, format(debugging), true);
                }
            }
        });
    }

    /** Step 4: if the watch has an older copy, uninstall it first; then install the bundled one. */
    private void install(boolean replaced) {
        if (replaced) { doInstall(true); return; }
        int id = run;
        busy();
        screen.show(Step.INSTALLED, State.RUNNING, "Checking installed version...");
        env.installedVersion(new Callback<Long>() {
            @Override public void fail(String message) { ok(-1L); } // can't tell: plain install
            @Override public void ok(Long installed) {
                if (id != run) return;
                env.bundledVersion(new Cb<Long>(id, Step.INSTALLED) {
                    @Override void got(Long bundled) {
                        long i = installed == null ? -1 : installed, b = bundled == null ? -1 : bundled;
                        if (i >= 0 && b >= 0 && i < b) {
                            screen.show(Step.INSTALLED, State.RUNNING, "Removing older v" + i + "...");
                            env.uninstall(new Cb<String>(id, Step.INSTALLED) {
                                @Override void got(String ignored) { doInstall(true); }
                            });
                        } else {
                            doInstall(false);
                        }
                    }
                });
            }
        });
    }

    private void doInstall(boolean replaced) {
        int id = run;
        busy();
        screen.show(Step.INSTALLED, State.RUNNING, replaced ? "Installing new version..." : "Installing...");
        env.install(new Cb<String>(id, Step.INSTALLED) {
            @Override void got(String result) {
                String out = result == null ? "" : result;
                if (out.contains("Success")) {
                    screen.show(Step.INSTALLED, State.DONE, replaced ? "Old version replaced" : "Installed");
                    verify();
                } else if (!replaced && (out.contains("UPDATE_INCOMPATIBLE") || out.contains("VERSION_DOWNGRADE"))) {
                    // Old copy signed with a different key or newer version: remove it and try once more.
                    screen.show(Step.INSTALLED, State.RUNNING, "Removing old copy...");
                    env.uninstall(new Cb<String>(id, Step.INSTALLED) {
                        @Override void got(String ignored) { doInstall(true); }
                    });
                } else {
                    stop(Step.INSTALLED, "Install failed", out.isEmpty() ? "No response from the watch." : out);
                }
            }
        });
    }

    private void verify() {
        int id = run;
        busy();
        screen.show(Step.CONNECTED, State.RUNNING, "Opening on the watch...");
        env.openAndWait(new Cb<Boolean>(id, Step.CONNECTED) {
            @Override void got(Boolean connected) {
                if (Boolean.TRUE.equals(connected)) {
                    screen.show(Step.CONNECTED, State.DONE, "Ready");
                    finish();
                } else {
                    stop(Step.CONNECTED, "Not responding yet", "Open N3 Keypad on the watch, then tap Retry.");
                }
            }
        });
    }

    private void finish() {
        failed = null;
        finished = true;
        env.close();
        screen.ask(Need.DONE, "All set. You can turn off Wireless debugging on the watch to save battery.", "", false);
    }

    private void busy() {
        screen.ask(Need.NONE, "", "", debugging != null);
    }

    private void stop(Step step, String detail, String help) {
        screen.show(step, State.FAILED, detail);
        failed = step;
        screen.ask(Need.RETRY, help, "", debugging != null && step != Step.WATCH);
    }

    private String prefill() {
        return debugging != null ? format(debugging) : env.lastAddress();
    }

    static String format(InetSocketAddress a) {
        return a == null ? "" : a.getHostString() + ":" + a.getPort();
    }

    private static String host(InetSocketAddress a) {
        return a == null ? "" : a.getHostString();
    }

    static InetSocketAddress parseAddress(String text) {
        if (text == null) return null;
        String t = text.trim();
        int colon = t.lastIndexOf(':');
        if (colon <= 0 || colon == t.length() - 1) return null;
        String host = t.substring(0, colon);
        if (!host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return null;
        for (String part : host.split("\\.")) if (Integer.parseInt(part) > 255) return null;
        try {
            int port = Integer.parseInt(t.substring(colon + 1));
            if (port < 1 || port > 65535) return null;
            return InetSocketAddress.createUnresolved(host, port);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Drops results from superseded runs and turns errors into a failed step. */
    private abstract class Cb<T> implements Callback<T> {
        private final int id;
        private final Step step;
        Cb(int id, Step step) { this.id = id; this.step = step; }
        abstract void got(T value);
        @Override public final void ok(T value) { if (id == run) got(value); }
        @Override public final void fail(String message) {
            if (id == run) stop(step, "Error", message == null ? "Something went wrong." : message);
        }
    }
}
