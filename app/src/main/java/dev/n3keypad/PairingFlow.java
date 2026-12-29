// SPDX-License-Identifier: AGPL-3.0-only
package dev.n3keypad;

import java.net.InetSocketAddress;

/**
 * Watch setup as a fixed checklist. Each step runs only after the previous one passes;
 * a failed step stops the flow and "Retry" resumes from that step.
 *
 *   1. Watch connected        (Wear OS / Bluetooth)
 *   2. Wireless debugging     (found on the watch over Wi-Fi)
 *   3. Phone paired           (one-time 6-digit code)
 *   4. Watch app installed    (bundled APK; an incompatible old copy is replaced automatically)
 *   5. Watch app connected    (opened on the watch and checked in with the phone)
 *
 * If the watch app is already connected after step 1, steps 2-4 are skipped.
 * Pure Java on purpose: the Android side lives in {@link WatchSetup}, so this logic can be tested.
 */
final class PairingFlow {
    enum Step {
        WATCH("Watch connected"),
        DEBUGGING("Wireless debugging found"),
        PAIRED("Phone paired with watch"),
        INSTALLED("Watch app installed"),
        CONNECTED("Watch app connected");

        final String label;
        Step(String label) { this.label = label; }
    }

    enum State { WAITING, RUNNING, DONE, FAILED, SKIPPED }

    /** What the setup screen should ask the user for next. */
    /** CODE: pairing code. ADDRESS: Wireless debugging IP:port. PAIR_ADDRESS: code plus pairing IP:port. */
    enum Need { NONE, RETRY, CODE, ADDRESS, PAIR_ADDRESS, DONE }

    interface Callback<T> { void ok(T value); void fail(String message); }

    /** Device actions. Implementations must call back on the same thread the flow runs on. */
    interface Env {
        void watchName(Callback<String> cb);                       // null = no watch connected
        void appConnected(Callback<Boolean> cb);                   // watch app reachable right now
        void findDebugging(Callback<InetSocketAddress> cb);        // null = not found
        void connect(InetSocketAddress address, Callback<Boolean> cb); // false = not paired yet
        void findPairing(Callback<InetSocketAddress> cb);          // null = pairing screen not found
        void pair(InetSocketAddress address, String code, Callback<Boolean> cb);
        void install(Callback<String> cb);                         // package manager output
        void uninstall(Callback<String> cb);
        void openAndWait(Callback<Boolean> cb);                    // open on watch, wait for check-in
        void close();                                              // drop the ADB connection
    }

    interface Screen {
        void show(Step step, State state, String detail);
        void ask(Need need, String help);
    }

    static final String DEBUGGING_HELP =
        "On the watch (one time):\n"
        + "1. Settings > About watch > Software information: tap Software version 5 times.\n"
        + "2. Settings > Developer options: turn on ADB debugging and Wireless debugging.\n"
        + "3. Turn on the watch's Wi-Fi and join the same network as this phone.\n\n"
        + "Then tap Retry. If it still isn't found, type the IP address and port shown under "
        + "Wireless debugging on the watch.";
    static final String CODE_HELP =
        "One-time pairing. On the watch: Developer options > Wireless debugging > Pair new device.\n"
        + "Keep that screen open and type the 6-digit code here.";
    static final String PAIR_ADDRESS_HELP =
        "Couldn't find the watch's pairing screen automatically. Type the code and the IP address "
        + "and port shown on the watch's Pair new device screen.";

    private final Env env;
    private final Screen screen;
    private int run;            // bumps on cancel so late callbacks are ignored
    private Step failed;        // where Retry resumes
    private InetSocketAddress debugging, pairingAddress;
    private boolean force;      // reinstall even if the app is already connected
    private boolean manualPair; // pairing screen wasn't discovered; user types its address

    PairingFlow(Env env, Screen screen) {
        this.env = env;
        this.screen = screen;
    }

    /** Starts from the top. {@code reinstall} pushes the watch app even if it is already connected. */
    void start(boolean reinstall) {
        run++;
        force = reinstall;
        debugging = null;
        pairingAddress = null;
        manualPair = false;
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
            case INSTALLED: install(false); break;
            default: verify(); break;
        }
    }

    /** User typed the watch's Wireless debugging address (shown under Wireless debugging). */
    void useAddress(String text) {
        InetSocketAddress address = parseAddress(text);
        if (address == null) {
            screen.ask(Need.ADDRESS, "Type it as IP:port, for example 192.168.1.50:37123.\n\n" + DEBUGGING_HELP);
            return;
        }
        run++;
        debugging = address;
        screen.show(Step.DEBUGGING, State.DONE, "Using " + text.trim());
        connect();
    }

    /** User typed the pairing code, and optionally the pairing screen's IP:port. */
    void pairWith(String code, String addressText) {
        String pin = code == null ? "" : code.trim();
        if (!pin.matches("\\d{6}")) {
            screen.ask(manualPair ? Need.PAIR_ADDRESS : Need.CODE, "The code is 6 digits.\n\n" + CODE_HELP);
            return;
        }
        run++;
        int id = run;
        if (addressText != null && !addressText.trim().isEmpty()) {
            InetSocketAddress typed = parseAddress(addressText);
            if (typed == null) {
                screen.ask(Need.PAIR_ADDRESS, "Type the pairing address as IP:port.\n\n" + PAIR_ADDRESS_HELP);
                return;
            }
            pairingAddress = typed;
        }
        screen.ask(Need.NONE, "");
        if (pairingAddress != null) { doPair(id, pin); return; }
        screen.show(Step.PAIRED, State.RUNNING, "Looking for the Pair new device screen...");
        env.findPairing(new Cb<InetSocketAddress>(id, Step.PAIRED) {
            @Override void got(InetSocketAddress address) {
                if (address == null) {
                    screen.show(Step.PAIRED, State.FAILED, "Pairing screen not found");
                    failed = Step.PAIRED;
                    pairingAddress = null;
                    manualPair = true;
                    screen.ask(Need.PAIR_ADDRESS, PAIR_ADDRESS_HELP);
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

    // --- Steps --------------------------------------------------------------------------

    private void checkWatch() {
        int id = run;
        screen.ask(Need.NONE, "");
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
                        if (Boolean.TRUE.equals(connected)) {
                            screen.show(Step.DEBUGGING, State.SKIPPED, "Not needed");
                            screen.show(Step.PAIRED, State.SKIPPED, "Not needed");
                            screen.show(Step.INSTALLED, State.DONE, "Already installed");
                            screen.show(Step.CONNECTED, State.DONE, "Ready");
                            finish();
                        } else {
                            findDebugging();
                        }
                    }
                });
            }
        });
    }

    private void findDebugging() {
        int id = run;
        screen.ask(Need.NONE, "");
        screen.show(Step.DEBUGGING, State.RUNNING, "Searching Wi-Fi...");
        env.findDebugging(new Cb<InetSocketAddress>(id, Step.DEBUGGING) {
            @Override void got(InetSocketAddress address) {
                if (address == null) {
                    screen.show(Step.DEBUGGING, State.FAILED, "Not found on this Wi-Fi");
                    failed = Step.DEBUGGING;
                    screen.ask(Need.ADDRESS, DEBUGGING_HELP);
                    return;
                }
                debugging = address;
                screen.show(Step.DEBUGGING, State.DONE, address.getHostString() + ":" + address.getPort());
                connect();
            }
        });
    }

    private void connect() {
        if (debugging == null) { findDebugging(); return; }
        int id = run;
        screen.ask(Need.NONE, "");
        screen.show(Step.PAIRED, State.RUNNING, "Connecting...");
        env.connect(debugging, new Cb<Boolean>(id, Step.PAIRED) {
            @Override void got(Boolean connected) {
                if (Boolean.TRUE.equals(connected)) {
                    screen.show(Step.PAIRED, State.DONE, "Connected");
                    install(false);
                } else {
                    screen.show(Step.PAIRED, State.RUNNING, "Needs the pairing code");
                    failed = Step.PAIRED;
                    pairingAddress = null;
                    screen.ask(Need.CODE, CODE_HELP);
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
                    screen.ask(manualPair ? Need.PAIR_ADDRESS : Need.CODE, "Wrong or expired code. Codes change each time Pair new device "
                        + "opens; use the one on screen now.\n\n" + CODE_HELP);
                    return;
                }
                screen.show(Step.PAIRED, State.RUNNING, "Paired, connecting...");
                env.connect(debugging, new Cb<Boolean>(id, Step.PAIRED) {
                    @Override void got(Boolean connected) {
                        if (Boolean.TRUE.equals(connected)) {
                            screen.show(Step.PAIRED, State.DONE, "Paired");
                            install(false);
                        } else {
                            screen.show(Step.PAIRED, State.DONE, "Paired");
                            // Wireless debugging uses a new port when it is toggled; look it up again.
                            debugging = null;
                            stop(Step.DEBUGGING, "Paired, but the connection dropped",
                                "Make sure Wireless debugging is still on, then tap Retry.");
                        }
                    }
                });
            }
        });
    }

    private void install(boolean replaced) {
        int id = run;
        screen.ask(Need.NONE, "");
        screen.show(Step.INSTALLED, State.RUNNING, replaced ? "Reinstalling..." : "Installing...");
        env.install(new Cb<String>(id, Step.INSTALLED) {
            @Override void got(String result) {
                String out = result == null ? "" : result;
                if (out.contains("Success")) {
                    screen.show(Step.INSTALLED, State.DONE, replaced ? "Old copy replaced" : "Installed");
                    verify();
                } else if (!replaced && (out.contains("UPDATE_INCOMPATIBLE") || out.contains("VERSION_DOWNGRADE"))) {
                    // Old copy signed with a different key or newer version: remove it and try once more.
                    screen.show(Step.INSTALLED, State.RUNNING, "Removing old copy...");
                    env.uninstall(new Cb<String>(id, Step.INSTALLED) {
                        @Override void got(String ignored) { install(true); }
                    });
                } else {
                    stop(Step.INSTALLED, "Install failed", out.isEmpty() ? "No response from the watch." : out);
                }
            }
        });
    }

    private void verify() {
        int id = run;
        screen.ask(Need.NONE, "");
        screen.show(Step.CONNECTED, State.RUNNING, "Opening on the watch...");
        env.openAndWait(new Cb<Boolean>(id, Step.CONNECTED) {
            @Override void got(Boolean connected) {
                if (Boolean.TRUE.equals(connected)) {
                    screen.show(Step.CONNECTED, State.DONE, "Ready");
                    finish();
                } else {
                    stop(Step.CONNECTED, "Not responding yet",
                        "Open N3 Keypad on the watch, then tap Retry.");
                }
            }
        });
    }

    private void finish() {
        failed = null;
        env.close();
        screen.ask(Need.DONE, "All set. You can turn off Wireless debugging on the watch to save battery.");
    }

    private void stop(Step step, String detail, String help) {
        screen.show(step, State.FAILED, detail);
        failed = step;
        screen.ask(Need.RETRY, help);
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

    /** Drops results from cancelled runs and turns errors into a failed step. */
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
