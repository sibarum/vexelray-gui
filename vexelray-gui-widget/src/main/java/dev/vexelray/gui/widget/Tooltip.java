package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.text.TextLayout;

import java.util.Timer;
import java.util.TimerTask;

/**
 * Tooltips: a short line of help that appears near a control after the pointer has rested on it, and vanishes the
 * moment the pointer leaves or presses.
 *
 * <p><b>A tooltip is never the thing under the pointer.</b> The bubble is a floating, {@code hitInert} last child
 * of the root: it draws over the page but hit-testing passes straight through it, so its appearance changes
 * <em>nothing</em> about what the pointer is on — no hover flicker, no stolen click, no shifted target. That is
 * the framework's rule about hover (chrome must never alter the pointer target), honored by construction rather
 * than by careful placement. It is also anchored to the control's box, not the pointer, so once shown it never
 * moves; and it floats, so showing it reflows nothing.
 *
 * <p><b>One bubble per instance, many targets.</b> {@link #attach} registers an interaction-state observer on the
 * target — observers accumulate, so a button's own hover restyle and its tooltip coexist without knowing about
 * each other. HOVER arms a delay timer; NORMAL or PRESSED disarms it and hides the bubble. The delay rides a
 * shared daemon {@link Timer}; at {@code delayMillis(0)} the bubble shows synchronously in the state handler,
 * which is what makes the widget deterministic under a headless harness.
 *
 * <p><b>Quiet while a menu is open.</b> A context menu is the person choosing, and help about the page around it is
 * noise over the choice: opening one closes every bubble on the window, and none shows until it closes
 * ({@link #menuOpen}). Per window rather than per instance, since a window has many tooltips and one menu; and checked
 * at the moment a bubble would show, so a delay armed before the right click lapses into nothing.
 */
public final class Tooltip implements AutoCloseable {

    /** How far below the control the bubble sits, in px at density 1. */
    private static final float GAP_PX = 6f;

    /**
     * The tip's own (docs/reference/theming.md, "what stays a literal"): an outline finer than the theme's stroke, as
     * befits something that floats over everything, and padding tighter than the theme's inset top and bottom.
     */
    private static final Length EDGE = Length.rem(0.08f);
    private static final Length PAD_Y = Length.dp(4);
    private static final Length PAD_X = Length.dp(10);

    private final Gui gui;
    private final Node bubble;

    private volatile long delayMillis = 500L;
    private volatile boolean attachedToRoot;
    private volatile boolean shown;
    /** What each target attached by text says, by node id: the latest text it was attached with. */
    private final java.util.Map<Long, String> texts = new java.util.concurrent.ConcurrentHashMap<>();

    /** The source of the causes the delay's firings begin. */
    private static final sibarum.probe.Cause.Source TIMER =
            sibarum.probe.Cause.source("tooltip.delay", sibarum.probe.Cause.Kind.TIMER);

    /** The timer is created on first use and shared by every arm/disarm; daemon, so it never holds the JVM. */
    private Timer timer;
    private TimerTask pending;

    /**
     * What one window's tooltips share: whether a menu is open on it, and the tooltips to close when one opens. Its
     * lock is what keeps a delay firing on the timer's thread from showing a bubble past a menu that has just opened.
     */
    private static final class Quiet {
        boolean menuOpen;
        final java.util.Set<Tooltip> tips = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    }

    /** Each window's {@link Quiet}, weakly, so a closed window's goes with it. Guarded by itself. */
    private static final java.util.Map<Gui, Quiet> QUIET = new java.util.WeakHashMap<>();

    private static Quiet quiet(Gui gui) {
        synchronized (QUIET) {
            return QUIET.computeIfAbsent(gui, g -> new Quiet());
        }
    }

    /**
     * A menu opened ({@code true}) or closed ({@code false}) on {@code gui}: opening closes every tooltip on it and
     * holds them closed; closing lets them show again at the next hover. Told by {@link ContextMenu}.
     */
    static void menuOpen(Gui gui, boolean open) {
        Quiet q = quiet(gui);
        java.util.List<Tooltip> close;
        synchronized (q) {
            if (q.menuOpen == open) {
                return;
            }
            q.menuOpen = open;
            close = open ? java.util.List.copyOf(q.tips) : java.util.List.of();
        }
        for (Tooltip tip : close) {
            tip.disarm();
            tip.hide();
        }
    }

    /** Build a tooltip bubble on {@code gui}; wire it to controls with {@link #attach}. */
    public Tooltip(Gui gui) {
        this.gui = gui;
        Quiet q = quiet(gui);
        synchronized (q) {
            q.tips.add(this);
        }
        this.bubble = gui.text("")
                .role("tooltip")
                .visible(false)
                .hitInert(true)
                .background(Role.RAISED)
                .corner(Shape.MEDIUM)
                .border(EDGE, Role.EDGE)
                .elevation(gui.theme().elevation(Relief.FLOATING))
                .textSize(Type.BODY.times(0.9375f))
                .textColor(Role.INK)
                .padding(PAD_Y, PAD_X)
                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE);
    }

    /** How long the pointer must rest on a target before the bubble shows. Zero shows immediately (tests). */
    public Tooltip delayMillis(long millis) {
        this.delayMillis = Math.max(0L, millis);
        return this;
    }

    /**
     * Show {@code text} for {@code target}: after the pointer rests on it for the delay, the bubble appears just
     * below the target's box — kept inside the window, and above the target where below has no room, never over
     * it — and hides on leave or press. Registration
     * is an added state observer, so the target's own hover styling keeps working.
     *
     * <p><b>Attach again to change what it says</b>: the target keeps its one observer and the bubble shows the latest
     * text, so a button that says why it is unavailable <em>now</em> is told so when that changes, as a label is.
     * Null or blank says nothing. The text is data rather than a function asked at hover, which would be the caller's
     * code run in the frame (vexelray-framework's threading.md, T7.2).
     */
    public Tooltip attach(Node target, String text) {
        boolean first = texts.put(target.id(), text == null ? "" : text) == null;
        if (first) {
            attach(target, () -> texts.get(target.id()));
        }
        return this;
    }

    /**
     * The widget library's form, for a target whose help is a fact about the moment rather than about the control — a swatch that
     * says which colour it currently holds, a button that says why it is unavailable <em>now</em>. The supplier is
     * asked once per hover, at the moment the bubble would show, exactly as a context menu's source is asked once
     * per click and for the same reason: only the caller knows what is true, and it is true at hover time or not
     * at all.
     *
     * <p>Answering null or blank shows nothing, which is how a control that sometimes has nothing to say says so
     * without the caller having to attach and detach.
     *
     * <p>Attach <b>once</b> per target: each call adds a state observer, so re-attaching to say something new is
     * a leak. This overload exists so that there is never a reason to.
     */
    Tooltip attach(Node target, java.util.function.Supplier<String> text) {
        // Only a *fresh* entry arms the bubble: HOVER reached from NORMAL. HOVER reached from PRESSED is the
        // release half of a click — the user just acted on the control, and a tooltip popping up over the result
        // would be help arriving after the decision. It stays away until the pointer leaves and comes back.
        var last = new java.util.concurrent.atomic.AtomicReference<>(InteractionState.NORMAL);
        Seams.of(gui).onState(target, state -> {
            InteractionState previous = last.getAndSet(state);
            if (state == InteractionState.HOVER && previous == InteractionState.NORMAL) {
                arm(() -> showFor(target, text));
            } else if (state != InteractionState.HOVER) {
                disarm();
                hide();
            }
        });
        return this;
    }

    /** The bubble node — for tests and styling beyond the defaults. */
    public Node node() {
        return bubble;
    }

    /** Whether the bubble is currently up &mdash; the {@code isOpen} every transient overlay here answers. */
    public boolean isOpen() {
        return shown;
    }

    /** Release the bubble and stop the timer. Attached observers lapse with their target nodes. */
    @Override
    public void close() {
        synchronized (this) {
            if (pending != null) {
                pending.cancel();
                pending = null;
            }
            if (timer != null) {
                timer.cancel();
                timer = null;
            }
        }
        Quiet q = quiet(gui);
        synchronized (q) {
            q.tips.remove(this);
        }
        gui.releaseNode(bubble);
        if (attachedToRoot) {
            bubble.remove();
        }
    }

    // --- internals ---

    /** Schedule {@code show} after the delay, replacing any armed timer. Zero delay runs it here and now. */
    private synchronized void arm(Runnable show) {
        if (pending != null) {
            pending.cancel();
            pending = null;
        }
        if (delayMillis == 0L) {
            show.run();
            return;
        }
        if (timer == null) {
            timer = new Timer("vexelray-tooltip", true);
        }
        pending = new TimerTask() {
            @Override
            public void run() {
                // A timer firing: a cause of its own, not the hover's (atchung's docs/correlation.md).
                sibarum.probe.Cause.begin(TIMER, show);
            }
        };
        timer.schedule(pending, delayMillis);
    }

    private synchronized void disarm() {
        if (pending != null) {
            pending.cancel();
            pending = null;
        }
    }

    /** Place the bubble just below {@code target}'s published box and show it. Anchored to the box, not the
     *  pointer, so it appears once and stays put. The box is also the bubble's keep-clear rectangle: kept inside the
     *  window, it never slides back over the control it describes, but shows above it, or beside it, instead. */
    private void showFor(Node target, java.util.function.Supplier<String> source) {
        Quiet q = quiet(gui);
        synchronized (q) {
            if (!q.menuOpen) {
                place(target, source);
            }
        }
    }

    private void place(Node target, java.util.function.Supplier<String> source) {
        String text = source.get();
        if (text == null || text.isBlank()) {
            return;   // nothing to say about this target right now
        }
        var rect = target.layout().rect();
        if (rect.w() <= 0f || rect.h() <= 0f) {
            return;   // not laid out (or hidden since): nothing to anchor to
        }
        if (!attachedToRoot) {
            attachedToRoot = true;
            gui.root().append(bubble);
        }
        float dpi = Math.max(0.0001f, Seams.of(gui).dpi().value());
        bubble.text(text);
        bubble.floatAt(Length.dp(rect.x() / dpi), Length.dp((rect.y() + rect.h() + GAP_PX) / dpi))
                .keepClear(Length.dp(rect.x() / dpi), Length.dp(rect.y() / dpi),
                        Length.dp(rect.w() / dpi), Length.dp(rect.h() / dpi));
        bubble.visible(true);
        shown = true;
    }

    private void hide() {
        if (shown) {
            shown = false;
            bubble.visible(false);
        }
    }
}
