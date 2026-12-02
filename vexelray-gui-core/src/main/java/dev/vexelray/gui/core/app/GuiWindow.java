package dev.vexelray.gui.core.app;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.canvas.Canvas;
import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.CanvasShader;
import dev.vexelray.canvas.CanvasVertex;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.os.Decorations;
import dev.vexelray.os.NativePlatform;
import dev.vexelray.os.NativeWindow;
import sibarum.probe.Lane;
import sibarum.probe.Probe;
import sibarum.probe.Zone;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.text.TextLayout;
import dev.vexelray.vulkan.present.AtlasTexture;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import dev.vexelray.vulkan.present.OffscreenDraw;
import dev.vexelray.vulkan.present.PresenterProvider;
import dev.vexelray.vulkan.present.SampledImage;
import dev.vexelray.vulkan.present.VertexBuffer;
import dev.vexelray.vulkan.present.VulkanRenderPass;
import dev.vexelray.vulkan.present.VulkanSwapchain;
import dev.vexelray.vulkan.present.WindowPresenter;
import dev.vexelray.vulkan.present.WindowedPresenter;
import dev.supirvast.vulkan.Vk;
import dev.supirvast.vulkan.VkLoader;
import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;

import java.io.File;

/**
 * One OS window and everything owned per-window: the {@link NativeWindow}, its Vulkan surface + swapchain +
 * render pass + pipeline + presenter, a {@link Canvas}, a dynamic vertex buffer, and the {@link Gui} tree shown
 * in it. The heavyweight engine objects — instance, device, queue, font atlas — are <b>shared</b> across windows
 * and passed in; a popup costs a window, a surface, a swapchain, and a vertex buffer, not a second GPU bring-up.
 *
 * <p>All windows live on the <b>same thread</b> (the main thread): each is pumped and presented by one
 * {@link #frame} call per host-loop iteration ({@link WindowedPresenter#frame}). That single-thread rule is not a
 * simplification but the portable contract — macOS requires window creation and event pumping on the main thread,
 * and Win32 binds a window to the thread that created it. Nothing here may be called off the main thread; thread-
 * safe popup <i>requests</i> are the host's job ({@link GuiApp#requestPopup}).
 *
 * <p><b>Application-drawn chrome.</b> A window created with {@link Decorations#CLIENT} gets two extra things per
 * frame, and only then: its tree's {@link dev.vexelray.gui.core.WindowRegion} declarations are pushed to the OS
 * ({@link ChromeRegions}) along with {@link Gui#resizeBorder} — how far into the GUI's own dead space the resize
 * grip reaches — so the window manager knows which of the GUI's own pixels are title bar and which are edge; and
 * the window is given a frame sink, so the frames Windows asks for while it runs a modal move or resize are
 * drawn instead of the window freezing for the length of the drag.
 *
 * <p><b>Input is per-window</b>, and the host attaches it: each window gets its own backend through
 * {@link WindowInput}, pumped by {@link #frame} before that window's tree is laid out, so two windows hear their
 * own pointers without either learning about the other.
 *
 * <p><b>Present support is checked per surface.</b> The shared device was selected against the <i>first</i> window's
 * surface; every real platform presents to sibling windows of the same display stack from the same queue family, but
 * each window's surface is asked as it is made ({@link SurfaceSupport}), and one the device cannot present to is
 * refused loudly rather than given a swapchain. A window a {@code PresenterProvider} presents has no surface to ask.
 */
final class GuiWindow implements AutoCloseable {

    /**
     * The per-window vertex buffer's starting size, in floats. Host-visible and rewritten once a frame.
     *
     * <p>Worth doing the arithmetic rather than picking a round number. At 27 floats a vertex and six vertices a
     * quad, a quad is 162 floats: this is about thirty-two thousand of them. An ordinary dense UI is a few hundred;
     * a plot that draws a surface out of boxes is tens of thousands, which is how the previous figure of 512K —
     * under four thousand quads — was found, by a window dying on it mid-frame. (It was 4M at 23 floats a vertex,
     * and grew with the vertex when images gained their filter and elements their record, so no window holds fewer
     * quads than it did.)
     *
     * <p>It used to be the ceiling too. Now it is where a window starts, unchanged so that nothing that fitted before
     * pays a grow: the buffer grows to fit a frame that needs more ({@link #grownCapacity}), up to
     * {@link #MAX_CAPACITY_FLOATS}.
     */
    static final int CAPACITY_FLOATS = 5 * 1024 * 1024;

    /**
     * The hard ceiling a window's vertex buffer grows to: eight times the start, 160 MB of host-visible memory and
     * about a quarter of a million quads. Past it {@link #emit} still truncates, and says so, because a picture that
     * needs more than this is drawn wrong, and a device asked for gigabytes of mapped memory fails in a way that takes
     * the frame with it.
     */
    static final int MAX_CAPACITY_FLOATS = 8 * CAPACITY_FLOATS;

    /**
     * Teardown happens once. Every object below is a GPU handle whose second destruction is undefined behaviour,
     * and the two paths that close a window — a popup releasing itself, and the application closing every window
     * it still holds — are not mutually exclusive by construction. Guarding here is what keeps that harmless.
     */
    private boolean closed;

    final NativeWindow window;
    /** The tree shown in this window. Set at creation for popups; bound by {@code run} for the main window. */
    Gui gui;
    /** Grows and shrinks this window with its tree's zoom. */
    private final ZoomSizing zoomSizing = new ZoomSizing(WindowMemory.Desktop.PLATFORM);
    private final VulkanInstance instance;
    /** Held for {@link #capture}: the offscreen pass and pipeline it needs are built on this window's device. */
    private final VulkanDevice device;
    /** The fonts, shared with every window: one atlas per face, and the faces that measure and resolve them. */
    private final FontAtlases fonts;
    /**
     * The offscreen render pass and pipeline {@link #capture} draws through, built on first use and rebuilt when
     * the window's extent changes. Lazy because most windows are never captured, and a capture path that costs
     * every window a second pipeline whether or not anyone asks for a picture is a cost with no consumer.
     */
    private VulkanRenderPass capturePass;
    private GraphicsPipeline capturePipeline;
    private int captureW;
    private int captureH;
    /** The Vulkan surface, or 0 when a {@link PresenterProvider} presents this window and Vulkan has none. */
    private final long surface;
    /** Null on a provider's path, which has no Vulkan swapchain. Sizes come from {@link #presenter} either way. */
    private final VulkanSwapchain swapchain;
    private final VulkanRenderPass renderPass;
    /** Replaced by a larger one when a frame needs more ({@link #emit}); the presenter re-reads it every frame. */
    private VertexBuffer vertexBuffer;
    /** Set 2: the device's look table and this window's element records, rewritten beside the vertices. */
    private final ShadeletTables tables;
    private GraphicsPipeline pipeline;
    private final WindowPresenter presenter;
    /** The passes for SDG groups drawn apart, recorded before each frame's own (and each capture's). */
    private final GroupPasses groupPasses;
    private final Canvas canvas;
    /** Bound at the image set for every span that draws no image -- see {@link AtlasTexture#placeholder}. */
    private final DeviceImages images;
    /** This window's bound run list, kept between frames so a still window binds without allocating (§6.6). */
    private final BoundRuns boundRuns;
    private final TextMeasurer measurer;
    private final boolean clientChrome;
    /** The floor last told to the window, so it is told only when the tree's floor moves. */
    private dev.vexelray.gui.core.layout.WindowFloor pushedFloor = dev.vexelray.gui.core.layout.WindowFloor.NONE;
    /** The host's per-frame hook, held so a platform-pulled frame runs the same step the host loop would. */
    private Runnable beforeFrame = () -> { };
    /**
     * The top of the host loop's iteration, for a frame the platform pulls instead: {@link GuiApp#post}'s queue and
     * released textures. Without it a move or resize ran no posted work for its whole length, so a texture uploaded
     * through {@code post} -- every frame of a playing video -- reached no frame, and the window showed one picture
     * until the mouse was let go.
     */
    private Runnable liveStep = () -> { };
    /** Where this window's draws are counted ({@link LoopCounters}); null until the host gives it one. */
    private LoopTally tally;
    /** The tree as the last update left it, for the draw that follows (or the one after, if this one is skipped). */
    private RetainedNode updated;
    /**
     * A draw is owed and has not happened yet. Taken from the {@link Gui} after each update and cleared only by a
     * draw that ran: the presenter may still skip a frame (minimized, out of date twice), and a change taken and
     * then not drawn would leave the window showing what it showed before, until something else changed.
     */
    private boolean drawOwed = true;
    /**
     * How many draws every window on the loop has made: the number of the last, as its {@code draw.ran} row says it.
     * One count for all of them, so a number names one draw; the loop's thread alone touches it.
     */
    private static long draws;
    /** The last pass found the GPU not ready for the owed draw; the presenter wakes the loop when it is. */
    private boolean gpuHeld;
    /** The presenter (or the slow GPU) has been asked to wake the loop and has not yet. Cleared on its thread. */
    private volatile boolean gpuArmed;
    /** When that wake came, for the frame's cost; 0 when the last frame was not waited for. */
    private volatile long gpuReadyAt;
    private Runnable gpuWake = () -> { };
    private FrameCosts frameCosts;
    /** The last draw's start and its time on this thread, until its cost is reported; 0 when there is none to report. */
    private long costStarted;
    private long costCpu;
    /**
     * The debug instrument's GPU ({@code -Dvexelray.debug.slowFrames}): busy until this after each draw, as a GPU that
     * slow would be, with the thread free meanwhile. 0 when it is not busy.
     */
    private long slowGpuUntil;
    /** The window size the last drawn frame was for. A different size is owed a draw even if the tree is not. */
    private int drawnWidth = -1;
    private int drawnHeight = -1;

    /**
     * Create a fresh OS window (popups). Must run on the main thread.
     *
     * <p>{@code windows} is the host's window factory — {@link GuiApp#GuiApp(WindowConfig,
     * java.util.function.Function)} — and it is <b>not optional</b>, because this constructor is the only
     * place in the framework a window is born after start-up. Going to the platform directly from here is what
     * made every window but the first invisible to a host that had said what its windows should be: under a
     * test harness, a popup appearing on screen mid-run and taking the keyboard from whatever the test was
     * actually measuring.
     */
    GuiWindow(NativePlatform platform, VulkanInstance instance, VulkanDevice device, FontAtlases fonts,
              DeviceImages images, Gui gui, WindowConfig config,
              java.util.function.Function<WindowConfig, NativeWindow> windows, PresenterProvider.Backend backend) {
        this(platform, instance, device, fonts, images, gui,
                windows.apply(config), 0L, config.decorations(), backend);
    }

    /**
     * Adopt an already-created window (the main window is created before the device exists, because device
     * selection needs its surface to prove present support). {@code existingSurface} of 0 creates one here.
     * {@code decorations} is the mode that window was created with — it cannot be read back off the window, and
     * this bundle needs it to know whether the tree's chrome declarations are worth publishing.
     *
     * <p>{@code backend}, when not null, presents this window instead of a Vulkan swapchain (DXGI on Windows): no
     * surface is made, and {@code existingSurface} must be 0.
     */
    GuiWindow(NativePlatform platform, VulkanInstance instance, VulkanDevice device, FontAtlases fonts,
              DeviceImages images, Gui gui, NativeWindow window,
              long existingSurface, Decorations decorations, PresenterProvider.Backend backend) {
        this.instance = instance;
        this.device = device;
        this.fonts = fonts;
        this.images = images;
        this.boundRuns = new BoundRuns(images::resolve, images.placeholder(), fonts.textures());
        this.gui = gui;
        this.measurer = fonts.faces();
        this.window = window;
        this.clientChrome = decorations == Decorations.CLIENT;
        int initialWidth;
        int initialHeight;
        if (backend != null) {
            // Presented by the provider: Vulkan only draws, so there is no surface and no swapchain to size from.
            this.surface = 0L;
            this.swapchain = null;
            this.renderPass = new VulkanRenderPass(device, backend.colorFormat(), backend.finalLayout());
            initialWidth = Math.max(1, window.width());
            initialHeight = Math.max(1, window.height());
        } else {
            this.surface = existingSurface != 0L ? existingSurface
                    : window.createVulkanSurface(instance.handleAddress(), VkLoader.getInstanceProcAddrPointer());
            // Asked of every surface, the main window's included (whose answer device selection already gave), before
            // a swapchain is made on it: one the queue cannot present to is refused here, not drawn into.
            boolean presents = SurfaceSupport.presents(instance, device, surface);
            if (!presents) {
                instance.destroySurface(surface);
                window.close();
            }
            SurfaceSupport.require(presents, "0x" + Long.toHexString(window.osHandle()));
            this.swapchain = new VulkanSwapchain(instance.handle(), device, surface, window.width(), window.height());
            this.renderPass = new VulkanRenderPass(device, swapchain.format(), Vk.IMAGE_LAYOUT_PRESENT_SRC_KHR);
            initialWidth = swapchain.width();
            initialHeight = swapchain.height();
        }
        this.canvas = new Canvas(initialWidth, initialHeight);
        this.vertexBuffer = new VertexBuffer(device, CAPACITY_FLOATS);
        this.tables = new ShadeletTables(device);
        this.groupPasses = new GroupPasses(device, images, fonts.first(), fonts.textures(), tables);
        canvas.looks(images.looks());
        ComposedShader vs = CanvasShader.vertex();
        ComposedShader fs = images.fragment();
        this.pipeline = new GraphicsPipeline(device, renderPass.handle(), initialWidth, initialHeight,
                vs.spirv(), "main", fs.spirv(), "main",
                GuiApp.canvasConfig(fonts.first(), images.placeholder(), tables.buffer(), true));
        this.presenter = backend != null
                ? backend.create(window, renderPass.handle(), pipeline)
                : new WindowedPresenter(device, swapchain, renderPass.handle(), pipeline, window);
        presenter.configureDraw(vertexBuffer.handle(), fonts.first().descriptorSet(), 0);
        presenter.configureSet2(tables.buffer().descriptorSet());
        // Windows drags and resizes a window inside a message loop of its own, which suspends the host's loop for
        // as long as the gesture lasts. Handing the window a sink lets it pull the frames that loop would have
        // drawn — the difference between a window that resizes live and one that freezes until the mouse is let
        // go. It renders without pumping, because the pump is what called it — and on the same rule as every other
        // frame: it always updates, and draws only if something changed. A drag that moves the window without
        // resizing it pulls updates and no draws. A resize inside it rebuilds the swapchain on the presenter's
        // throttle, not on every pull; the host loop's first frame after the gesture is unthrottled, so the window
        // ends at its final size (WindowedPresenter.throttleResize).
        window.setFrameSink(this::pullLive);
    }

    /** What a pulled frame runs before its own: the host's iteration top, which the modal loop has suspended. */
    void liveStep(Runnable step) {
        this.liveStep = step == null ? () -> { } : step;
    }

    /** Count this window's draws into {@code tally}, the host loop's. */
    void tally(LoopTally tally) {
        this.tally = tally;
    }

    /**
     * A frame pulled from inside the platform's live move/resize loop: the host's iteration top ({@link #liveStep}),
     * then {@link #pull}, with resizes throttled.
     */
    private void pullLive() {
        presenter.throttleResize(true);
        try {
            liveStep.run();
            pull(true);
            if (tally != null) {
                tally.close();   // a pulled frame is an iteration of its own, so it is tallied as one
            }
        } finally {
            presenter.throttleResize(false);
        }
    }

    /**
     * Pump this window's events and present one frame of its {@link Gui}. Returns {@code false} once the window
     * has been asked to close — the host then {@link #close()}es this bundle (the shared device stays up).
     */
    boolean frame(Runnable beforeFrame) {
        return frame(beforeFrame, true);
    }

    /**
     * As {@link #frame(Runnable)}, drawing only if {@code mayDraw}. A pass that may not draw still pumps, takes input,
     * drains and lays out: input and messages are answered when they arrive, and only presenting waits for the
     * ceiling's next slot, with the draw kept owed until then ({@link #drawOwed()}).
     */
    boolean frame(Runnable beforeFrame, boolean mayDraw) {
        this.beforeFrame = beforeFrame == null ? () -> { } : beforeFrame;
        if (!window.pumpEvents()) {
            return false;
        }
        if (gui != null && Seams.of(gui).zoomSizesWindow()) {
            // Before the frame, so the resize it may ask for is pumped by this frame's input and laid out once,
            // rather than drawn a frame at the new zoom in the old size and then again.
            zoomSizing.follow(window, Seams.of(gui).zoom().value());
        }
        if (window.isMinimized()) {
            // A minimized window is 0x0: there is nothing to present to, and a swapchain acquired against a
            // surface with no extent can block forever rather than fail — the loop stops, with the window not
            // even on screen to show for it. The rest of the frame still runs, so mutations from worker threads
            // keep draining and input keeps being consumed instead of piling up behind the taskbar button.
            this.beforeFrame.run();
            updated = update();
            idle();
            return true;
        }
        return pull(mayDraw);
    }

    /** Whether a draw is owed and has not happened: what a pass that was not allowed to draw left for the next slot. */
    boolean drawOwed() {
        return drawOwed;
    }

    /**
     * Whether a draw is owed and is waiting for nothing but the ceiling: not one held for the GPU, which the presenter
     * wakes the loop for ({@link #gpuWake}), and which no slot would let run sooner.
     */
    boolean drawDue() {
        return drawOwed && !gpuHeld;
    }

    /**
     * One frame: always the update, and the draw only if it is owed (docs/plans/frame-loop.md). Shared by the
     * host loop and the modal move/resize loop's frame sink.
     *
     * <p>Update is everything a wake must do whether or not it shows anything — the host hook (input pump, clock),
     * drain, reconcile, layout. Draw is emit, acquire, record, submit, present, and it needs a reason: an edit that
     * changed the tree, a layout that moved something, a requested frame, or a window that is not the size it was
     * last drawn at. Before this split, every wake was a full draw and present, so a pointer moving over a still
     * window presented a frame per move.
     *
     * <p>{@code mayDraw} false is a pass between the ceiling's slots: the update runs, and a draw it makes owed is
     * kept for the next pass that may draw. Input and messages run at their own rate; only presenting is capped.
     */
    private boolean pull(boolean mayDraw) {
        // The application edge - on a real app this is the input pump, so its cost is input's, not drawing's.
        try (Zone z = Probe.zone(Lane.FRAME, "before frame")) {
            beforeFrame.run();
        }
        updated = update();
        if (gui == null || Seams.of(gui).takeDrawNeeded()) {
            drawOwed = true;
        }
        if (window.width() != drawnWidth || window.height() != drawnHeight) {
            drawOwed = true;   // a resize the tree did not notice is still a swapchain the presenter must rebuild
        }
        if (window.takeExposed()) {
            // The platform lost what was presented (X11: an Expose, or the map that followed the first present), and
            // nothing in the tree changed to say so. Without this a popup whose open animation ended before the
            // compositor took it up showed nothing, or half a frame, until the pointer moved over it.
            drawOwed = true;
        }
        gpuHeld = false;
        if (!drawOwed) {
            Probe.count(Lane.FRAME, "draw skipped", 1);
            return true;
        }
        if (!mayDraw) {
            Probe.count(Lane.FRAME, "draw held for the ceiling", 1);
            return true;
        }
        // The GPU is a clock of its own too. A draw it is not ready for is not waited for here, inside the presenter,
        // where the thread could take no input and no messages until the GPU finished: it stays owed, and the
        // presenter tells the loop when to look again (drawDue, armGpuWake).
        if (!gpuReady()) {
            Probe.count(Lane.FRAME, "draw held for the GPU", 1);
            gpuHeld = true;
            armGpuWake();
            return true;
        }
        reportFrameCost();
        if (tally != null) {
            tally.rendering();
        }
        long started = System.nanoTime();
        boolean open = presenter.render(0, this::draw);
        if (!drawOwed) {
            costStarted = started;
            costCpu = System.nanoTime() - started;
            long slow = gui == null ? 0L
                    : gui.flatShading() ? GuiApp.DEBUG_SLOW_FLAT_FRAME_NANOS : GuiApp.DEBUG_SLOW_FRAME_NANOS;
            if (slow > 0L) {
                slowGpuUntil = System.nanoTime() + slow;
            }
        }
        return open;
    }

    /** {@link WindowPresenter#ready}, behind the debug instrument's slow GPU when there is one. */
    private boolean gpuReady() {
        if (slowGpuUntil != 0L) {
            if (System.nanoTime() < slowGpuUntil) {
                return false;
            }
            slowGpuUntil = 0L;
        }
        return presenter.ready();
    }

    /** Ask the presenter (or the slow GPU) to wake the loop when the held draw can run, unless it is already asked. */
    private void armGpuWake() {
        if (gpuArmed) {
            return;
        }
        gpuArmed = true;
        Runnable wake = () -> {
            gpuReadyAt = System.nanoTime();
            gpuArmed = false;
            gpuWake.run();
        };
        long until = slowGpuUntil;
        if (until != 0L) {
            Thread t = new Thread(() -> {
                java.util.concurrent.locks.LockSupport.parkNanos(until - System.nanoTime());
                wake.run();
            }, "vexel-slow-gpu");
            t.setDaemon(true);
            t.start();
            return;
        }
        presenter.whenReady(wake);
    }

    /**
     * What the last frame cost the machine, handed to {@link #frameCosts} when the next draw finds the GPU ready: from
     * the start of that draw to the GPU being done with it when the loop had to wait for that, and the draw's own time
     * on this thread when it did not.
     */
    private void reportFrameCost() {
        if (costStarted == 0L) {
            return;
        }
        long readyAt = gpuReadyAt;
        long cost = readyAt > costStarted ? readyAt - costStarted : costCpu;
        long started = costStarted;
        costStarted = 0L;
        gpuReadyAt = 0L;
        if (frameCosts != null) {
            frameCosts.drawn(started, cost);
        }
    }

    /** What a frame cost, start to the GPU done with it: {@link SlowFrames#drawn}'s shape. */
    interface FrameCosts {
        void drawn(long startNanos, long costNanos);
    }

    /** Hand each drawn frame's cost to {@code costs}; the main window's go to {@link SlowFrames}. */
    void frameCosts(FrameCosts costs) {
        this.frameCosts = costs;
    }

    /** What wakes the loop, from any thread, when a draw held for the GPU can run: the host's {@code postWake}. */
    void gpuWake(Runnable wake) {
        this.gpuWake = wake == null ? () -> { } : wake;
    }

    /**
     * Render this window's current tree offscreen and write it to {@code path} as a PNG.
     *
     * <p><b>Per window, and on the main thread.</b> Per window because a screenshot is of a window — the one
     * whose title bar the instrument sits in (docs/reference/automation.md §7) — and an application-level capture would
     * only ever have had to be widened into this. On the main thread because everything Vulkan here is, so this
     * is called from the frame loop's task queue and never directly.
     *
     * <p><b>It is the frame on the screen.</b> The tree <em>as it stands</em> is presented, and that frame is read
     * back from the image the presenter put on the screen ({@link WindowPresenter#readFrame}). It used to be drawn
     * a second time, offscreen, through code the screen never runs: when the DXGI presenter bound the wrong font
     * atlas, every glyph on the screen was garbled and every screenshot was perfect. Only a presenter that cannot
     * read its frames back still gets the offscreen drawing ({@link #offscreen}), and that picture vouches for the
     * tree and the canvas, not for how the window presents them. So does a <b>minimized</b> window, which presents
     * nothing at all: it is drawn offscreen at the size it is laid out at. A window that is merely covered needs
     * neither — an occluded present still draws, and its frame reads back as usual.
     *
     * <p>Unlike the static {@link GuiApp#capture} there is no warm-up frame — this window has been running, so
     * whatever an observer wanted to settle has settled.
     */
    void capture(String path) throws java.io.IOException {
        byte[] rgba;
        int w;
        int h;
        if (window.isMinimized()) {
            // Nothing is presented, so there is no frame to read back — but the tree is still laid out, at the size
            // the window will be restored to (frame() keeps updating a minimized window), and that is the picture.
            // Drawn offscreen at that size. It used to return nothing, so `shot` waited out its timeout on a window
            // someone had only put out of the way, while every other verb went on working against it.
            w = canvas.width();
            h = canvas.height();
            if (w <= 0 || h <= 0) {
                return;
            }
            rgba = offscreen(w, h);
        } else {
            try (Zone z = Probe.zone(Lane.FRAME, "capture render")) {
                updated = update();
                drawOwed = true;
                presenter.render(0, this::draw);
            }
            try (Zone z = Probe.zone(Lane.FRAME, "capture read back")) {
                rgba = presenter.readFrame();
            }
            w = presenter.width();
            h = presenter.height();
        }
        if (rgba == null) {
            if (w <= 0 || h <= 0) {
                return;
            }
            rgba = offscreen(w, h);
        }
        // Written beside the target and moved into place, never written at it. A capture is asynchronous, so
        // every consumer of one waits for the file to appear — and a PNG written in place is *visible* from its
        // first byte, so the natural way to wait produces a truncated read on a timing this test hit first try.
        // Moving atomically makes "the file is there" mean "the file is complete", for every consumer, forever.
        File target = new File(path);
        File tmp = new File(target.getAbsolutePath() + ".part");
        try (Zone z = Probe.zone(Lane.FRAME, "capture encode")) {
            PngWriter.write(rgba, w, h, tmp.toPath());
        }
        try {
            java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            // Some filesystems cannot; a plain replace is still far narrower than writing in place.
            java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Hand every frame this window presents to {@code tap}, or stop with {@code null} ({@link WindowPresenter#tap}).
     * A frame is owed at once, so a tap's first frame is the window as it is now rather than whenever something next
     * changes in it. On the main thread, between frames. False when the presenter cannot read its frames back.
     */
    boolean tap(dev.vexelray.vulkan.present.FrameTap tap) {
        boolean ok = presenter.tap(tap);
        if (ok && tap != null) {
            drawOwed = true;
        }
        return ok;
    }

    /**
     * The tree drawn again offscreen, for a presenter that cannot read its frames back: the same drain-and-lay-out,
     * the same {@link TreeRenderer} emit into the same {@link Canvas}, and the same runs. The background is the
     * theme's page colour rather than transparent: a PNG of a translucent UI over nothing is unreadable.
     */
    private byte[] offscreen(int w, int h) {
        if (capturePass == null || captureW != w || captureH != h) {
            try (Zone z = Probe.zone(Lane.FRAME, "capture pipeline")) {
                closeCapture();
                capturePass = new VulkanRenderPass(device, Vk.FORMAT_R8G8B8A8_UNORM,
                        Vk.IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                capturePipeline = new GraphicsPipeline(device, capturePass.handle(), w, h,
                        CanvasShader.vertex().spirv(), "main", images.fragment().spirv(), "main",
                        GuiApp.canvasConfig(fonts.first(), images.placeholder(), tables.buffer(), false)); // fixed viewport: offscreen never resizes mid-draw
                captureW = w;
                captureH = h;
            }
        }
        try (Zone z = Probe.zone(Lane.FRAME, "capture offscreen draw")) {
            return drawOffscreen(w, h);
        }
    }

    /** {@link #offscreen}'s drawing, into the pass and pipeline it has made sure of. */
    private byte[] drawOffscreen(int w, int h) {
        RetainedNode root = update();
        canvas.begin();
        if (root != null) {
            TreeRenderer.emit(root, canvas, fonts.faces(), gui);
        }
        int vertexCount = fit(canvas.vertexCount());
        vertexBuffer.update(canvas.vertexArray(), vertexCount * CanvasVertex.FLOATS_PER_VERTEX);
        tables.upload(images.looks(), canvas);

        Color page = Seams.of(gui).drawnTheme().color(Role.PAGE);
        dev.vexelray.vulkan.present.Recorder groups = groupPasses.prepare(canvas, vertexCount, vertexBuffer.handle());
        java.util.List<dev.vexelray.vulkan.present.WindowedPresenter.Run> captured =
                boundRuns.bind(canvas.runsView(), vertexCount);
        byte[] rgba = OffscreenDraw.toRgba(device, capturePass.handle(), capturePipeline, w, h,
                vertexBuffer.handle(), fonts.first().descriptorSet(), tables.buffer().descriptorSet(),
                captured, page.r(), page.g(), page.b(), 1f, DeviceImages.then(images.takeLandings(), groups));

        // The vertex buffer now holds the capture's geometry and the presenter's run list still describes the
        // last presented frame. Nothing reads either until the next frame rewrites both, but leaving the two
        // disagreeing is the kind of state that is only ever fine until something else is added here.
        presenter.setRuns(captured);
        return rgba;
    }

    /**
     * The device's canvas shader was composed again (runtime-themes.md R4): the window draws from its next frame with a
     * pipeline built from the new shader, on the same render pass and layout, its canvas naming the new look table.
     * The capture's and the group passes' pipelines are let go and built again when next asked for. The caller has
     * waited the device idle, so no frame in flight records with what is closed here. Main thread.
     */
    /** How long the frame before a recompose takes to fade out over the first frames after it. */
    static final long FADE_NANOS = 300_000_000L;

    /** The last frame before a recompose, as pixels, while it fades out over the new ones; null for none. */
    private LastFrame fadeFrom;
    private long fadeStarted;

    /** A frame read back, as pixels the renderer can show. */
    private record LastFrame(int width, int height, byte[] rgba) implements dev.vexelray.gui.core.Pixels {
    }

    /**
     * Keep what is on the screen now, to draw over the next frames fading out (runtime-themes.md R5): taken before a
     * recompose, so the frame kept is the last one in the old shader and the old colours, and the first ones after it
     * fade in from it — values and code together, never new colours over old lighting. The presenter's own frame if
     * it can read it back, else the tree drawn offscreen as it stands. Main thread, between frames.
     */
    void holdLastFrame() {
        byte[] rgba = presenter.readFrame();
        int w = presenter.width();
        int h = presenter.height();
        if (rgba == null && w > 0 && h > 0) {
            rgba = offscreen(w, h);
        }
        if (fadeFrom != null) {
            images.forget(fadeFrom);
        }
        fadeFrom = rgba == null || w <= 0 || h <= 0 ? null : new LastFrame(w, h, rgba);
        fadeStarted = System.nanoTime();
    }

    /** The held frame over the tree, at what is left of its fade; let go once it is gone. */
    private void fadeOver() {
        if (fadeFrom == null) {
            return;
        }
        float left = 1f - (System.nanoTime() - fadeStarted) / (float) FADE_NANOS;
        if (left <= 0f || fadeFrom.width() != canvas.width() || fadeFrom.height() != canvas.height()) {
            images.forget(fadeFrom);
            fadeFrom = null;
            return;
        }
        canvas.image(0f, 0f, canvas.width(), canvas.height(), 0f, 0f, fadeFrom, left);
        drawOwed = true;
        if (gui != null) {
            gui.requestFrame();
        }
    }

    void recompose() {
        ComposedShader vs = CanvasShader.vertex();
        ComposedShader fs = images.fragment();
        GraphicsPipeline next = new GraphicsPipeline(device, renderPass.handle(), Math.max(1, presenter.width()),
                Math.max(1, presenter.height()), vs.spirv(), "main", fs.spirv(), "main",
                GuiApp.canvasConfig(fonts.first(), images.placeholder(), tables.buffer(), true));
        presenter.pipeline(next);
        pipeline.close();
        pipeline = next;
        closeCapture();
        groupPasses.recomposed();
        canvas.looks(images.looks());
        if (gui != null) {
            gui.requestFrame();
        }
    }

    /** Release the offscreen pass and pipeline, if this window ever built them. */
    private void closeCapture() {
        if (capturePipeline != null) {
            capturePipeline.close();
            capturePipeline = null;
        }
        if (capturePass != null) {
            capturePass.close();
            capturePass = null;
        }
    }

    /** Yield while there is nothing to draw, so a minimized window costs a poll rather than a core. */
    private static void idle() {
        try {
            Thread.sleep(8L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The draw half of a frame: emit the tree {@link #pull} just updated. Called by the presenter after it has
     * acquired an image, which is after any rebuild — so if the rebuild changed the size, the tree is laid out
     * again here at the size it is about to be drawn at, rather than drawn at the size it was laid out for.
     */
    private void draw(double dt, java.lang.foreign.MemorySegment pushConstants) {
        RetainedNode root = updated;
        if (presenter.width() != canvas.width() || presenter.height() != canvas.height()) {
            root = update();
            updated = root;
            if (gui != null) {
                Seams.of(gui).takeDrawNeeded();   // this draw is the one that relayout asked for
            }
        }
        drawOwed = false;
        if (tally != null) {
            tally.drawing();
        }
        drawnWidth = window.width();
        drawnHeight = window.height();
        try (Zone z = Probe.zone(Lane.DRAW, "emit canvas")) {
            canvas.begin();
            if (root != null) {
                TreeRenderer.emit(root, canvas, fonts.faces(), gui);
            }
            fadeOver();
            // The number the truncation warning below is about, recorded every frame rather than only when it
            // overflows: a buffer that is nearly full is the frame before the one that draws wrong.
            // The canvas's own array and its own run list, neither copied (todo §6.6): both are good until it draws
            // or is asked again, and emit hands them on and lets go of them before either.
            java.util.List<Canvas.Run> runs = canvas.runsView();
            Probe.count(Lane.DRAW, "vertices", canvas.vertexCount());
            Probe.count(Lane.DRAW, "runs", runs.size());
            emit(canvas.vertexArray(), canvas.vertexCount(), runs);
            tables.upload(images.looks(), canvas);
        }
        // The draw's own row, after the zone that timed it: its number, apart from the pass's, and the causes of the
        // edits it is the first to show (Reconciler.takeDrawnCauses), so a tool can follow a click to the draw that
        // showed what it changed. The draw itself runs in the pass's cause, which says nothing of those.
        draws++;
        if (Probe.ON) {
            Probe.mark(Lane.DRAW, "draw.ran", "#" + draws + (gui == null ? "" : Seams.of(gui).takeDrawnCauses()));
        }
    }

    /**
     * Hand one frame's vertices to the GPU, growing the buffer to fit them ({@link #fit}).
     */
    private void emit(float[] vertices, int vertexCount, java.util.List<Canvas.Run> runs) {
        vertexCount = fit(vertexCount);
        vertexBuffer.update(vertices, vertexCount * CanvasVertex.FLOATS_PER_VERTEX);
        // groups first: their targets are given here, and the frame's own runs read them
        dev.vexelray.vulkan.present.Recorder groups = groupPasses.prepare(canvas, vertexCount, vertexBuffer.handle());
        java.util.List<dev.vexelray.vulkan.present.WindowedPresenter.Run> bound = boundRuns.bind(runs, vertexCount);
        // device feeds' slots shown for the first time land before the groups, which may draw them too
        presenter.prePass(DeviceImages.then(images.takeLandings(), groups));
        presenter.setRuns(bound);
    }

    /**
     * How many of a frame's {@code vertexCount} vertices this window will draw: all of them, the buffer grown first if
     * they do not fit, up to {@link #MAX_CAPACITY_FLOATS}; past that, the ones that fit.
     *
     * <p><b>Truncation is the backstop, and stays.</b> A picture too complicated to draw is a bad frame; it is not a
     * reason for the application to stop. The old behaviour threw out of the render loop and took the process with it,
     * which turns "this plot is denser than the buffer expected" into a crash with a stack trace about Vulkan.
     * Truncating loses the primitives emitted last, which are the nearest ones, so a frame over budget is visibly wrong
     * rather than quietly wrong, and it says so through {@code Diagnostics}, because a cap nobody is told about reads
     * as a rendering bug. A grow the device refuses ends the same way.
     */
    private int fit(int vertexCount) {
        long needed = (long) vertexCount * CanvasVertex.FLOATS_PER_VERTEX;
        int grown = grownCapacity(vertexBuffer.capacityFloats(), needed, MAX_CAPACITY_FLOATS);
        if (grown > vertexBuffer.capacityFloats()) {
            grow(grown);
        }
        int room = (int) (vertexBuffer.capacityFloats() / CanvasVertex.FLOATS_PER_VERTEX);
        if (vertexCount > room) {
            dev.vexelray.diag.Diagnostics.dropped("GuiWindow.emit/overCapacity",
                    "the last " + (vertexCount - room) + " of a frame's " + vertexCount + " vertices",
                    "the window's vertex buffer holds " + room + " and grows no further than"
                            + " GuiWindow.MAX_CAPACITY_FLOATS, so the tail of the frame (the nearest marks) is not"
                            + " drawn. Draw less");
            return room;
        }
        return vertexCount;
    }

    /**
     * The capacity, in floats, a buffer of {@code current} floats should become to hold {@code needed}: doubled until
     * it does, so a window that keeps growing pays a logarithmic number of grows, and never past {@code max}. The
     * current capacity when it already holds them, or when it is already at the ceiling.
     */
    static int grownCapacity(long current, long needed, int max) {
        if (needed <= current || current >= max) {
            return (int) current;
        }
        long c = Math.max(1L, current);
        while (c < needed && c < max) {
            c *= 2;
        }
        return (int) Math.min(c, max);
    }

    /**
     * Replace the vertex buffer with one of {@code floats}. Main thread, inside a frame and before anything of it is
     * recorded: the new buffer is made first, so a device that refuses it leaves the old one in place (and the frame
     * truncated, by {@link #fit}); then the device is waited idle, so no frame of this window or a capture still reads
     * the old one, which is then closed. The presenter re-reads its draw bindings every frame, so the next it records
     * binds the new one. Rare by construction — doubling, and only past the old ceiling's start — so the wait is a
     * hitch once on the frame that needed it, not a cost per frame.
     *
     * <p>The upload stays {@code VertexBuffer.update(float[], int)}: when the copy out of {@code Canvas} goes (todo
     * §6.6, upstream), the length it is handed still comes from {@link #fit}, and the buffer it writes is this one.
     */
    private void grow(int floats) {
        VertexBuffer bigger;
        try {
            bigger = new VertexBuffer(device, floats);
        } catch (RuntimeException e) {
            dev.vexelray.diag.Diagnostics.dropped("GuiWindow.emit/growFailed",
                    "a vertex buffer of " + floats + " floats for a frame that needed it",
                    "the device would not make one (" + e.getMessage() + "), so the window keeps the one it has");
            return;
        }
        device.waitIdle();
        vertexBuffer.close();
        vertexBuffer = bigger;
        presenter.configureDraw(bigger.handle(), fonts.first().descriptorSet(), 0);
        Probe.mark(Lane.DRAW, "vertex buffer grown", floats + " floats");
    }

    /**
     * Everything a frame does that is not drawing: follow the window's size, drain and lay out the tree, and —
     * for a client-decorated window — republish the regions the OS hit-tests against, derived from the very tree
     * that is about to be drawn, so the window manager and the user are never looking at different frames.
     *
     * <p>Separate from {@link #draw} because a minimized window still has to do all of it. The mutations a worker
     * posts do not stop arriving because the user pressed minimize.
     */
    private RetainedNode update() {
        // On resize, rebuild the Canvas at the new size so its pixel→NDC mapping matches the (dynamic) viewport,
        // and feed the live size to the GUI, which relays out.
        //
        // The presenter's size, not the window's: the viewport this frame is drawn through is the presenter's,
        // and laying out at the window's while the two disagree is a tree laid out for one rectangle and
        // stretched into another — squashed frames for as long as a drag kept them apart. The presenter brings
        // itself to the window's size before it draws, so the two only differ by what the surface itself decided.
        int ww = presenter.width();
        int wh = presenter.height();
        if (ww > 0 && wh > 0 && (ww != canvas.width() || wh != canvas.height())) {
            canvas.resize(ww, wh);
        }
        RetainedNode root;
        if (gui != null) {
            // Which edge a resize is running from, read off the window like its size: before the frame, so a grip
            // that lights for it does so in the frame drawn at the size the drag has reached.
            Seams.of(gui).resizing(dev.vexelray.gui.core.WindowEdge.of(window.resizing()));
        }
        // Everything between a mutation and a drawable node: dispatch, drain, reconcile, layout, publish. The
        // LAYOUT lane names the pieces; this is their sum, and the one number to compare against DRAW and GPU.
        try (Zone z = Probe.zone(Lane.LAYOUT, "tree update")) {
            root = gui == null ? null : Seams.of(gui).frame(canvas.width(), canvas.height(), measurer);
        }
        if (clientChrome) {
            // The tree's own declarations, plus how far into its dead space it hands over a resize grip — both
            // derived from the frame just laid out, so the band scales with the gutter it was set from.
            window.setHitRegions(ChromeRegions.of(root, gui == null ? 0 : Seams.of(gui).resizeBorderPx()));
        }
        // The smallest the window may be dragged, from the same frame: its docked chrome or its canvas floor. In
        // layout px, which is the client px the hit regions are already pushed in. Every window, not only a
        // client-drawn one: a system frame has chrome of its own, but its body can still carry a docked bar.
        dev.vexelray.gui.core.layout.WindowFloor floor =
                gui == null ? dev.vexelray.gui.core.layout.WindowFloor.NONE : Seams.of(gui).windowFloor();
        if (!floor.equals(pushedFloor)) {
            window.setMinClientSize(floor.width(), floor.height());
            pushedFloor = floor;
        }
        return root;
    }

    /** Whether the tree as the last update left it names {@code image} anywhere — see {@code GuiApp.release}. */
    boolean shows(SampledImage image) {
        return updated != null && GuiApp.names(updated, image);
    }

    /** Whether this window shows {@code image} as a node.s image now, not counting one fading out under its replacement. */
    boolean showsNow(SampledImage image) {
        return updated != null && GuiApp.names(updated, image, false);
    }

    /** The raw OS window handle — for attaching input at the application edge. */
    long osHandle() {
        return window.osHandle();
    }

    /** Release everything this window owns. Shared objects (device, atlas, instance) are not touched. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        window.setFrameSink(null);   // nothing may pull a frame through objects that are being torn down
        presenter.close();   // waits the device idle before tearing down per-window GPU objects
        // A recording of this window ends with it: the presenter has handed over its last frames, so the file is
        // finished now, whole, rather than left for a shutdown hook a killed process never runs.
        dev.vexelray.gui.core.WindowRecording.windowClosed(window.osHandle());
        closeCapture();
        groupPasses.close();   // after the presenter has waited the device idle: no frame reads its targets now
        pipeline.close();
        vertexBuffer.close();
        tables.close();
        renderPass.close();
        if (swapchain != null) {
            swapchain.close();
        }
        if (surface != 0L) {
            instance.destroySurface(surface);
        }
        window.close();
    }
}
