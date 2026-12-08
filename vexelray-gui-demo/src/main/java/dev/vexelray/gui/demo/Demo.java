package dev.vexelray.gui.demo;

import sibarum.atchung.Topic;
import sibarum.atchung.Sender;
import dev.vexelray.gui.widget.spi.WidgetSeams;
import dev.vexelray.gui.core.Timing;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.canvas.Color;
import dev.vexelray.runtime.automation.Capability;
import dev.vexelray.runtime.automation.Sockets;
import dev.vexelray.gui.automation.Windows;
import dev.vexelray.gui.automation.window.AutomationButton;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.TextClipboard;
import dev.vexelray.runtime.home.AppHome;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.runtime.home.Settings;
import dev.vexelray.gui.core.app.WindowInput;
import dev.vexelray.gui.core.app.WindowMemory;
import dev.vexelray.gui.core.input.Secretary;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.keymap.CommandPalette;
import dev.vexelray.gui.keymap.Keymap;
import dev.vexelray.gui.keymap.KeymapWindow;
import dev.vexelray.gui.krono.Fades;
import dev.vexelray.gui.krono.KronoGui;
import dev.vexelray.gui.nfd.SaveScreenshot;
import dev.vexelray.gui.widget.Modal;
import dev.vexelray.gui.widget.Modals;
import dev.vexelray.gui.widget.Unclip;
import dev.vexelray.os.Decorations;
import dev.vexelray.os.Icon;
import dev.vexelray.os.NativePlatform;
import dev.vexelray.text.FontSet;
import sibarum.kronometer.Dur;
import sibarum.kronometer.anim.Ease;
import sibarum.tactroller.api.BackendException;
import sibarum.tactroller.api.CoordinateSpace;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;
import sibarum.tactroller.api.Tactroller;
import sibarum.tactroller.atchung.InputPublisher;
import sibarum.tactroller.clipboard.Clipboard;
import sibarum.tactroller.clipboard.ClipboardException;

import java.io.IOException;
import java.io.InputStream;

/**
 * The vexelray-gui gallery: one chapter per part of the framework, in one window.
 *
 * <p>The demo used to be a single screen that grew a button every time the framework grew a feature, and a
 * screen that grows that way ends up demonstrating that there are many features and nothing about any of them.
 * It is now a {@link Shell} — a navigation rail, a page, an activity rail — over a list of {@link Chapter}s, and
 * adding a subsystem to the demo is adding a file to {@link Gallery}.
 *
 * <p>What is left in this class is the application edge, which is exactly the part a client application has to
 * write for itself: opening an input backend and settling the coordinate space, installing a clipboard,
 * remembering where the window was, wiring the frame loop, and deciding what closing the window means. Every
 * one of those is a decision the framework deliberately does not take.
 *
 * <p>Run: {@code Demo} (windowed, interactive), {@code Demo <frames>} (capped), {@code Demo --capture <out.png>}
 * (headless), {@code Demo --capture-zoom} (the em check, as a strip of images). Needs
 * {@code --enable-native-access=ALL-UNNAMED}.
 */
public final class Demo {

    /** The application's own name, which is what its settings directory is called. */
    private static final String APP = "vexelray-demo";

    /** Window size on a first run, in the engine's logical coordinates (see {@code attachInput}). */
    private static final int W = 1240;
    private static final int H = 780;

    /** Zoom levels the capture ladder walks; the interactive shortcuts move within {@link #look}'s range. */
    private static final float[] ZOOM_STEPS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f};

    /** vexelray-text's own faces, each falling back to the other: what {@code GuiApp} draws in when given none. */
    private static final FontSet FONTS = FontSet.standard().withFallback("sans", "mono", "symbols2", "symbols", "math");

    public static void main(String[] args) throws Exception {
        args = java.util.Arrays.stream(args).filter(s -> !s.isBlank()).toArray(String[]::new);

        Gui gui = new Gui();
        // The smallest canvas this UI is still coherent on — a *floor*, not the design size. Setting it to the
        // design size leaves no headroom, so any window even slightly smaller starts cropping; this is the point
        // below which two rails and a page stop making sense, which is a good deal lower.
        gui.minSize(Length.rem(52), Length.rem(30));
        // The look is a preference, so it lives where preferences live — and it is applied before the UI is
        // built, because a role resolves when a prop is written. One call, and every widget, every piece of the
        // renderer's own chrome and the clear colour below all follow it. Held as a value rather than applied
        // and forgotten, because the dialogs further down need the same answer this window got.
        Theme theme = "light".equalsIgnoreCase(AppHome.of(APP).settings().getString("theme", "dark"))
                ? Theme.LIGHT
                : Theme.DARK;
        look(gui, theme);
        // The frame clock. Attached before the UI is built, because a widget that animates is handed its timing
        // at construction, and ticked from the run loop's beforeFrame hook below — one tick per presented frame.
        KronoGui krono = KronoGui.attach(gui);
        // Every colour a widget writes fades instead of jumping: hover, press, selection, a theme switch. Said once
        // for the window, and no widget knows. Linear, because a colour arrives nowhere, and short, because a hover
        // that trails the pointer reads as a slow application rather than a smooth one.
        gui.paintMotion(Fades.on(krono, Dur.ms(120), Ease.LINEAR));
        // Every reveal in the window — a tree's cut-off name, a table's cut-off cell — fades the same way, said
        // once. Quick, because it is the thing itself and not help arriving, and symmetric, so it leaves the way it
        // came: an ease-out over the same time is mostly done in its first frames and reads as a snap.
        Unclip.of(gui).motion(Timing.millis(150, Timing.Curve.IN_OUT_CUBIC));

        // Undo for the whole window, bound before any chapter is built, as the framework binds one on every window:
        // every control in every chapter records into it, and Ctrl+Z reaches all of them (docs/plans/undo.md).
        gui.history(new dev.vexelray.gui.core.edit.History());
        java.util.List<Chapter> chapters = Gallery.chapters();
        Shell shell = new Shell(gui, krono, chapters);
        Keymap keys = zoomKeys(gui);
        chapterKeys(gui, keys, shell, chapters);
        // The Hold chapter's chords: holds, declared beside the commands and rebound in the same editor.
        dev.vexelray.gui.demo.chapter.HoldChapter.declare(keys);
        // Ctrl+Shift+P: every action above, by name, with the chord it has now — so each chapter is a few letters
        // away though none of them has a chord, and the palette's own chord is rebindable from the key button.
        new CommandPalette(gui, keys);
        // The Vulkan clear colour: the same role the root paints, so the frame behind the tree is never a second
        // opinion about what the page is.
        Color page = gui.theme().color(Role.PAGE);

        if (args.length >= 1 && args[0].equals("--capture-zoom")) {
            // One run, the same tree captured at each step of the ladder: the em check, as a strip of images.
            // Every length in the UI resolves through zoom, so each file should be the previous one scaled —
            // any element that holds its pixel size while the rest grow is still pinned to device pixels.
            for (float z : ZOOM_STEPS) {
                gui.zoom(z);
                GuiApp.capture(gui, FONTS, new DemoShader(), W, H, page.r(), page.g(), page.b(),
                        "gui-zoom-" + z + "x.png");
            }
            System.out.println("captured " + ZOOM_STEPS.length + " zoom levels");
            return;
        }
        if (args.length >= 1 && args[0].equals("--capture")) {
            // A capture may name the chapter it wants, so the gallery can be documented a page at a time
            // without the shot having to be taken by hand.
            if (args.length >= 3) {
                shell.selectNow(Integer.parseInt(args[2]));
            }
            // Drawn with the shader the window is, so a look's effects are in the picture as they are on screen.
            GuiApp.capture(gui, FONTS, new DemoShader(), W, H, page.r(), page.g(), page.b(),
                    args.length >= 2 ? args[1] : "gui.png");
            System.out.println("captured");
            return;
        }

        int maxFrames = args.length > 0 ? Integer.parseInt(args[0]) : 0;

        // Placement is read before the window exists, so the gallery is *created* where it was left rather than
        // appearing and then moving — and clamped on the way, because the desk may have changed shape since.
        // Every window here goes through the same three lines: config it, restore it, watch it.
        WindowMemory memory = new WindowMemory(Settings.open(APP));
        // The application's mark, set before the first window so none of them ever shows the OS default: every
        // window this process opens wears it unless it names its own. The exe links the same .ico (src/main/rc).
        NativePlatform.current().setApplicationIcon(mark());
        try (Tactroller input = openInput();
             GuiApp app = new GuiApp(memory.config("main", "VexelRay GUI", W, H)
                     // The GUI draws the frame. The window keeps every window-manager behaviour it had —
                     // dragging, snapping, Win+arrow, double-click-to-maximize, the system menu — and gains a
                     // title bar made of the same widgets as the rest of the UI.
                     .decorations(Decorations.CLIENT),
                     // The core set and every effect: what lets a look's weight and outline be drawn, here and
                     // in every window and capture this application makes.
                     FONTS, new DemoShader());
             Clipboard clipboard = openClipboard(gui)) {

            attachInput(input, gui, app);
            shell.titleBar().controls(app.controls());   // the window exists now; point the chrome at it
            // The automation sockets, made now and switched on only if a setting asks; the button below shows them.
            // The gallery is wired by hand, so it has no restart into a debug run: that is the framework's.
            Windows windows = windows(app, krono);
            Sockets driving = sockets(windows);
            captureKey(gui, keys, windows);
            // The framework's tools in the caption: a screenshot that asks where to put it, the key bindings beside
            // it, and the sockets' lamps beside those. All opt-in — a bar has none until it is handed some.
            shell.titleBar().instruments(java.util.List.of(
                    SaveScreenshot.instrument(), KeymapWindow.instrument(app, gui, keys),
                    AutomationButton.instrument(gui, driving, menu -> { })));
            if (memory.maximized("main")) {
                app.window().maximize();
            }
            // Watched with its tree, so the UI zoom is remembered too: Ctrl+= is the same kind of decision as
            // dragging the window bigger, and losing it on quit is the same loss.
            memory.watch("main", app.window(), gui);
            // One seam, and every window the framework opens from here on can hear the user: its own backend,
            // attached when the window is created, pumped by the loop, released with it.
            app.input(Demo::windowInput);
            // The dialogs get the look this window got, on this window's bus. Modals builds a tree of its own, so
            // anything not handed to it here is a window this application's look never reached — which is what a
            // dialog drawn dark inside the light theme was, before the seam existed to hand it through.
            Modals.install(app, gui.bus(), "dialogs", dialog -> look(dialog, theme));
            // Everything a chapter registered against a window it could not yet have.
            shell.stage().started(app);
            launchSwitches(driving);

            if (maxFrames > 0) {
                // A frames-capped run exercises the window verticals it would otherwise never reach: a dialog,
                // and the named popup — which is looked up by its key rather than handed over by the chapter
                // that registered it, since that is the whole point of a window having a name.
                Modals.info("Modal dialog", "Shown by a frames-capped run, over a dimmed application.");
                app.window("popup").ifPresent(dev.vexelray.gui.core.app.AppWindow::show);
            }

            // Closing the window is a *request* the application may refuse. Installed only when there is input
            // to answer it with: a dialog nobody can click would be a window that cannot be closed at all.
            if (input != null) {
                // The host's, so its buttons run code: a close request is answered by proceeding or cancelling it.
                WidgetSeams host = WidgetSeams.get();
                app.onCloseRequest(request -> {
                    Modal quit = Modal.of("Quit the gallery?", "Window placement and zoom are saved either way.");
                    host.defaultButton(quit, "Quit", request::proceed);
                    host.cancelButton(quit, "Stay", request::cancel);
                    Modals.show(quit);
                });
            }

            WindowFeed bridge = input == null ? null : new WindowFeed(input, gui);
            if (maxFrames <= 0) {
                // Render on demand: park until something says a frame is due, and only on an uncapped run — a
                // frame cap is a script, and blocking would make N frames of a still window take forever rather
                // than N presents.
                //
                // Every deadline this application holds, in one supplier. The clock knows about animations; it
                // does not know that the window placement is 700ms from being written, and a loop that parks has
                // no next frame on which to discover that.
                app.pacing(() -> Math.min(krono.kron().sleepTimeout().nanos(), memory.nanosUntilSettle()));
                app.idleRefresh(200_000_000L)   // 5 Hz floor while focused: a missed wake is late, never lost
                        .maxFrameRate(16_666_666L);   // 60 Hz ceiling while animating
                // And the wakes, without which the parking above is a hang rather than a saving: a worker's
                // mutation and a timeline's tick are not OS input, so each has to nudge the message queue.
                Seams.of(gui).onWork(app::postWake);
                krono.kron().onWork(app::postWake);
            }
            try {
                // Input first, then the clock: the tick returns with its batch complete, so anything an
                // animation posts this frame is on the bus before Gui.frame reconciles it — the frame that
                // presents a value is the frame that computed it.
                app.run(gui, maxFrames, () -> {
                    pump(bridge);
                    krono.tick();
                    memory.poll();
                });
            } finally {
                // The debounce has no next frame to fire on once the loop is over, so the last move of the
                // session is written here or not at all.
                memory.save();
                driving.close();
            }
        }
        krono.close();   // the clock outlives the window but not the process: closed with the GUI it drove
        gui.close();
        System.out.println("clean shutdown");
    }

    /** Every window, with the clock and the loop's counters: what the sockets and the capture chord both read. */
    private static Windows windows(GuiApp app, KronoGui krono) {
        return new Windows(app::windows,
                dev.vexelray.runtime.automation.Timeline.of(krono::quiescentAtLastTick, krono::whyBusyAtLastTick), app);
    }

    /**
     * {@code debug.capture}, Ctrl+Shift+E, declared only in a debug run: here, a launch that asked for an automation
     * socket, which is what turns the probe on. It freezes the last stretch of time and the tree (docs/plans/export.md,
     * *Capture*), on a thread of its own so the copy is not the frame's. Outside a debug run it is not declared, so it
     * takes no chord from the application.
     */
    private static void captureKey(Gui gui, Keymap keys, Windows windows) {
        if (!Sockets.anyRequested(System::getProperty) || windows.recorder() == null) {
            return;
        }
        Topic<Long> capture = Topic.edge("demo.capture", Long.class);
        java.util.concurrent.ExecutorService copier = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "vexelray-capture");
            t.setDaemon(true);
            return t;
        });
        gui.bus().subscribeAsync(capture, reach -> System.out.println("capture: "
                + windows.capture(reach, "chord")), copier);
        Sender<Long> to = gui.bus().tick(() -> { }).inbox("capture-key").sender(capture);
        keys.action("debug.capture", "Capture the last stretch of time",
                Shortcut.of(Key.E, Modifier.CONTROL, Modifier.SHIFT))
                .sends(to, dev.vexelray.gui.recorder.Capture.DEFAULT_REACH_MS);
    }

    /**
     * The automation sockets, nothing listening yet: remote control and diagnostics over every window, with the
     * Inspector's link started beside whichever socket serves diagnostics.
     *
     * <p>The clock goes with the windows, so {@code settle} waits out a card still landing rather than
     * photographing it in flight and saying ok.
     */
    private static Sockets sockets(Windows windows) {
        return new Sockets(windows, "demo", "VexelRay GUI Demo")
                .attach(Capability.DIAGNOSTICS, server -> dev.vexelray.gui.inspector.link.InspectorLink.start(server, windows));
    }

    /**
     * What the launch asked for: {@code -Dautomation} for both on one port, {@code -Dautomation.control} and
     * {@code -Dautomation.diagnostics} for each — {@code on}, {@code 0} for any free port, or a port. A port that
     * cannot be had is said and skipped: a gallery that will not open because a debugging port was busy is worse
     * than one nobody can drive.
     */
    private static void launchSwitches(Sockets sockets) {
        try {
            sockets.enableRequested(System::getProperty);
        } catch (java.io.IOException | NumberFormatException e) {
            System.out.println("automation socket unavailable (" + e.getMessage() + "); " + sockets.describe());
        }
    }

    /**
     * This application's look, applied to a tree: the theme, and how far that tree may zoom. One method with
     * two callers, which is the whole point — the main window and the dialogs are separate trees, and a look
     * applied to one of them is a look the other never heard about. The framework's {@code Appearance.applyTo}
     * is this method, generalised; an application on the framework passes that instead.
     */
    private static Gui look(Gui gui, Theme theme) {
        // The wheel glides rather than jumping a notch at a time: each notch is still a fixed distance, delivered
        // over a few frames, closing half of what is left every 45 ms.
        return gui.theme(theme).zoomRange(0.5f, 3f, 1.25f).scrollGlide(java.time.Duration.ofMillis(45))
                .focusFade(java.time.Duration.ofMillis(120));
    }

    /**
     * Ctrl+= / Ctrl+- / Ctrl+0 — zoom in, out, reset — as actions the user can rebind from the title bar's key
     * button. Registered here rather than in core because which chord zooms (or whether zooming exists at all) is
     * an application decision; each is an ordinary {@code GLOBAL} claim, so a focused element that wants these
     * chords can outrank it. The range these move within is part of the look, and set in {@link #look}.
     *
     * <p>Kept in a store of their own ({@code keys.properties}) rather than beside the window placement: two
     * {@link Settings} over one file each write back everything they hold, so the second save would undo the
     * first.
     */
    /** A zoom key's message. */
    private enum Zoom {
        IN, OUT, RESET;

        void apply(Gui gui) {
            if (this == IN) {
                gui.zoomIn();
            } else if (this == OUT) {
                gui.zoomOut();
            } else {
                gui.resetZoom();
            }
        }
    }

    private static Keymap zoomKeys(Gui gui) {
        Keymap keys = new Keymap(gui).persist(AppHome.of(APP).settings("keys"));
        // A chord sends a message, and the gallery hears it, as an application's view would: a key is never code run in
        // the frame by the keymap.
        Topic<Zoom> zoom = Topic.edge("demo.zoom", Zoom.class);
        gui.bus().subscribe(zoom, z -> z.apply(gui));
        Sender<Zoom> to = gui.bus().tick(() -> { }).inbox("zoom-keys").sender(zoom);
        // Numpad equivalents too, for keyboards where the main row needs a modifier to reach + at all.
        keys.action("view.zoom-in", "Zoom in", Shortcut.of(Key.EQUAL, Modifier.CONTROL),
                Shortcut.of(Key.NUMPAD_ADD, Modifier.CONTROL)).sends(to, Zoom.IN);
        keys.action("view.zoom-out", "Zoom out", Shortcut.of(Key.MINUS, Modifier.CONTROL),
                Shortcut.of(Key.NUMPAD_SUBTRACT, Modifier.CONTROL)).sends(to, Zoom.OUT);
        keys.action("view.zoom-reset", "Actual size", Shortcut.of(Key.DIGIT_0, Modifier.CONTROL),
                Shortcut.of(Key.NUMPAD_0, Modifier.CONTROL)).sends(to, Zoom.RESET);
        return keys;
    }

    /**
     * A "Go to" action per chapter, with no chord: what the command palette exists for. An action needs no chord to
     * be reachable from the keyboard once there is a palette, and the person may still give one a chord of its own.
     */
    private static void chapterKeys(Gui gui, Keymap keys, Shell shell, java.util.List<Chapter> chapters) {
        Topic<Integer> go = Topic.edge("demo.chapter", Integer.class);
        gui.bus().subscribe(go, shell::select);
        Sender<Integer> to = gui.bus().tick(() -> { }).inbox("chapter-keys").sender(go);
        for (int i = 0; i < chapters.size(); i++) {
            String title = chapters.get(i).title();
            String id = "chapter." + title.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
            keys.action(id, "Go to " + title).sends(to, i);
        }
    }

    /**
     * The demo's mark, every size of it, from the class path. {@code null} if it is missing, which leaves the OS
     * default: a cosmetic resource never fails a launch.
     */
    private static Icon mark() {
        try (InputStream in = Demo.class.getResourceAsStream("/demo/vexelray-demo.ico")) {
            return in == null ? null : Icon.fromIco(in.readAllBytes());
        } catch (IOException e) {
            System.err.println("no application icon: " + e.getMessage());
            return null;
        }
    }

    /**
     * Open tactroller. Returns {@code null} (input disabled) if no backend is present, so the gallery still
     * renders headless and in CI — a window nobody can click is a degraded window rather than a failed launch.
     */
    private static Tactroller openInput() {
        try {
            Tactroller t = Tactroller.open();
            System.out.println("input: " + t.backendName());
            return t;
        } catch (BackendException e) {
            System.out.println("input unavailable (" + e.getMessage() + "); running without pointer input");
            return null;
        }
    }

    /**
     * Attach input to the window and settle the coordinate space.
     *
     * <p><b>{@code CLIENT}, and density deliberately left at 1.0.</b> Both follow from one fact: the engine's
     * window and {@code Canvas} are in <em>logical</em> (client) coordinates, not framebuffer pixels. On a 125%
     * display that has two consequences, and getting either wrong is visible immediately:
     *
     * <ul>
     *   <li>{@code FRAMEBUFFER} coordinates are {@code CLIENT × contentScale}, so input would arrive 25% further
     *       right and further down than the cursor actually is, and every press would land past its target.</li>
     *   <li>The OS is already scaling a logical-space window's output. Feeding {@code contentScale()} into
     *       {@code Seams.dpi} scales the content <em>again</em> — 1.56x in total — which reads as "everything is
     *       too big" and overflows the window.</li>
     * </ul>
     *
     * <p>So the framework's density support is correct and tested and cannot be switched on here yet: it becomes
     * live only once the process is DPI-aware and the engine reports a real framebuffer extent, at which point
     * the canvas is in pixels and both settings above flip together.
     */
    private static void attachInput(Tactroller input, Gui gui, GuiApp app) {
        if (input == null) {
            return;
        }
        try {
            input.attach(app.windowHandle());
            input.setCoordinateSpace(CoordinateSpace.CLIENT);
            // The GUI may carry the pointer along with something it animates — a cancelled card flying home with
            // the hand on it. Positions are in the CLIENT space just configured, the same space they arrive in.
            if (input.supportsPointerWarp()) {
                Seams.of(gui).onPointerWarp((x, y) -> {
                    try {
                        input.warpPointer(Math.round(x), Math.round(y));
                    } catch (BackendException e) {
                        // Best effort: a pointer that stays put is a ride that yields, not a failure.
                    }
                });
            }
            System.out.println("display scale: " + input.contentScale()
                    + "x (not applied — see attachInput; the canvas is logical, the OS already scales it)");
        } catch (BackendException e) {
            System.out.println("input attach failed (" + e.getMessage() + "); pointer input disabled");
        }
    }

    /**
     * Open the OS clipboard and install it on the GUI so text widgets can cut, copy and paste. Returns
     * {@code null} — leaving the GUI's in-memory default in place — if no clipboard backend is present.
     */
    private static Clipboard openClipboard(Gui gui) {
        try {
            Clipboard clip = Clipboard.open();
            gui.clipboard(new TextClipboard() {

                @Override
                public String get() {
                    try {
                        return clip.getText().orElse("");
                    } catch (ClipboardException e) {
                        return "";
                    }
                }

                @Override
                public void set(String text) {
                    try {
                        clip.setText(text);
                    } catch (ClipboardException e) {
                        // Best effort — a transient clipboard failure just drops the copy.
                    }
                }

                // The HTML beside the text (rich-text.md §3): a styled copy pastes into a browser or Word with its
                // formatting, and into Notepad as text.
                @Override
                public Clip clip() {
                    try {
                        return new Clip(clip.getText().orElse(""), clip.getHtml().orElse(null));
                    } catch (ClipboardException e) {
                        return Clip.plain("");
                    }
                }

                @Override
                public void set(Clip c) {
                    try {
                        clip.setFormats(c.plain(), c.html());
                    } catch (ClipboardException e) {
                        // Best effort, as above.
                    }
                }
            });
            return clip;
        } catch (ClipboardException e) {
            System.out.println("clipboard unavailable (" + e.getMessage() + "); cut/copy/paste use a buffer");
            return null;
        }
    }

    /**
     * Input for a window the framework opened on its own — a dialog, a named window: its own tactroller backend,
     * attached to that window's handle, bridged onto that window's bus, and pumped by the frame loop. This is
     * the whole of what an application has to say about input for every window it does not create itself; the
     * main window is still wired by hand above because it exists before the app does.
     */
    private static WindowInput windowInput(dev.vexelray.os.NativeWindow window, Gui windowGui) {
        Tactroller backend;
        try {
            backend = Tactroller.open();
            backend.attach(window.osHandle());
            backend.setCoordinateSpace(CoordinateSpace.CLIENT);
        } catch (BackendException e) {
            System.out.println("input unavailable for this window (" + e.getMessage() + ")");
            return WindowInput.NONE;
        }
        WindowFeed bridge = new WindowFeed(backend, windowGui);
        return new WindowInput() {

            @Override
            public void pump() {
                Demo.pump(bridge);
            }

            @Override
            public void close() {
                backend.close();
            }
        };
    }

    /** Snapshot input onto the bus for this frame; a transient backend poll failure just skips the frame. */
    private static void pump(WindowFeed bridge) {
        if (bridge == null) {
            return;
        }
        try {
            bridge.pump();
        } catch (BackendException e) {
            // Transient poll failure — drop this frame's input rather than tear down the loop.
        }
    }

    /**
     * One window's device input, published on that window's tree's input topic ({@link Gui#input()}): what
     * tactroller-atchung's {@code TactrollerInputBridge} does, on a topic named by the tree rather than the shared
     * default, so each window on the bus hears only its own.
     */
    private record WindowFeed(Tactroller backend, InputPublisher publisher, Secretary secretary) {
        WindowFeed(Tactroller backend, Gui gui) {
            this(backend, new InputPublisher(gui.bus(), gui.input().name()), gui.secretary());
        }

        void pump() throws BackendException {
            // The points between two samples are kept only if the tree wants every move (frame-loop.md step 5):
            // asked each frame, since an application may change its mind, and the answer is a field read.
            backend.pointerHistory(secretary.deliversEvery(sibarum.tactroller.api.InputEvent.PointerMoved.class));
            publisher.publish(backend.snapshot());
        }
    }

    private Demo() {
    }
}
