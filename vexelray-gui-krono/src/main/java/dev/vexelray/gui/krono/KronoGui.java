package dev.vexelray.gui.krono;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import sibarum.kronometer.Cell;
import sibarum.kronometer.Clock;
import sibarum.kronometer.Curve;
import sibarum.kronometer.Driven;
import dev.vexelray.gui.core.spi.Seams;
import sibarum.kronometer.Dur;
import sibarum.kronometer.Effect;
import sibarum.kronometer.Interp;
import sibarum.kronometer.Kron;
import sibarum.kronometer.Metro;
import sibarum.kronometer.Moment;
import sibarum.kronometer.Rate;

import sibarum.kronometer.Signal;
import sibarum.kronometer.Tempo;
import sibarum.kronometer.Time;
import sibarum.kronometer.anim.Animator;
import sibarum.kronometer.anim.Ease;
import sibarum.kronometer.anim.Tween;
import sibarum.probe.Cause;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.DoubleConsumer;
import java.util.function.Supplier;

/**
 * Kronometer, attached to a VexelRay GUI.
 *
 * <p>Everything in this module hangs off one idea: the GUI already has a frame loop and a bus, so the
 * timing framework should slot into them rather than replace them.
 *
 * <pre>{@code
 * Atchung bus = Atchung.create();
 * Gui gui = new Gui(bus);
 * try (GuiApp app = new GuiApp("demo", 1280, 800);
 *      KronoGui krono = KronoGui.attach(gui)) {
 *
 *     krono.bind(card, Node::elevation, krono.lift());       // a signal drives a property
 *     Seams.of(gui).onClick(button, () -> krono.animate(               // callable from a worker thread
 *             card, Node::elevation, dp(2), dp(8), ms(200), Ease.OUT_CUBIC));
 *
 *     app.run(gui, 0, krono::tick);                          // one tick per presented frame
 * }
 * }</pre>
 *
 * <h2>Where it attaches, and why there</h2>
 *
 * {@code GuiApp.run}'s {@code beforeFrame} hook is documented as the app-edge place to pump input onto
 * the bus <em>before</em> {@link dev.vexelray.gui.core.spi.Seams#frame} drains and dispatches. That is exactly the right moment for
 * {@link #tick()}: a {@linkplain Driven.Mode#INLINE driven} clock returns with its batch complete, so
 * every mutation an animation posts this frame is already on the bus when the reconciler runs. Nothing
 * is drawn out of phase with what was computed, and the frame that presents it is the frame that
 * computed it.
 *
 * <h2>Off the timeline, which is where your handlers are</h2>
 *
 * A click handler runs on the GUI's worker executor, not on the timeline — so a bare
 * {@code Time.spork} from inside one would be refused, and starting an animation from a click is the
 * single most common thing anyone wants to do. Every scheduling method here therefore routes through
 * {@link #onTimeline}: it runs the work immediately if you are already on the timeline, and posts it to
 * the next observed moment if you are not. You can call {@link #animate} from anywhere and it does the
 * right thing.
 */
public final class KronoGui implements AutoCloseable {

    private final Gui gui;
    private final Kron kron;
    private final Rate frames;
    private final Animator animator;

    /**
     * Work posted to the timeline from off it, counted — so a sample taken before a post can be told from one
     * taken after it. See {@link #quiescentAtLastTick()}.
     */
    private final java.util.concurrent.atomic.AtomicLong posted = new java.util.concurrent.atomic.AtomicLong();

    /**
     * {@link #isQuiescent()} as the last tick left it, and how many posts that tick had seen, in one word so the
     * two are read together: {@code seen << 1 | (quiescent ? 1 : 0)}.
     */
    private volatile long quiescentAtLastTick;

    /** Set by {@link #whyBusyAtLastTick()}, taken by the next tick: the reasons cost a walk, so only on request. */
    private volatile boolean reasonsWanted;

    /** {@link #whyBusy()} as the last tick that was asked for it left it. */
    private volatile java.util.List<String> busyAtLastTick = java.util.List.of();

    /** This clock as the tree's, installed at attach and taken away at close. */
    private final dev.vexelray.gui.core.spi.Clock clock;

    private KronoGui(Gui gui, Kron kron) {
        this.gui = gui;
        this.kron = kron;
        this.frames = kron.dynamic("frames");
        this.animator = new Animator(kron);
        // A dynamic domain steps once per tick, after everything else scheduled in that window — the
        // right order for a pass that reads what the rest of the frame just produced.
        this.frames.each(step -> { });
        // On the thread that will tick, which is the one entitled to ask.
        sample(0L);
        // So a headless capture, which has no beforeFrame to tick from, can carry what is animating to rest. Only
        // a driven clock is stepped from outside; any other keeps its own time and has nothing to offer here.
        if (kron.clock() instanceof sibarum.kronometer.Driven) {
            registerClock();
        }
        // The tree's clock: what runs a widget's Timing, which a view states and never drives.
        // Its time is the tree's present time too: what a frame is drawn for (dev.vexelray.gui.core.Frame), so a fade
        // or a slide and a widget's Timing advance on the one clock, stepped together by a test or a capture.
        this.clock = new dev.vexelray.gui.core.spi.Clock() {
            @Override
            public void run(dev.vexelray.gui.core.Timing timing, java.util.function.DoubleConsumer progress,
                            Runnable done) {
                ramp(new Dur(timing.duration().toNanos()), ease(timing.curve()), progress, done);
            }

            @Override
            public long nanos() {
                return KronoGui.this.nanos();
            }

            @Override
            public Runnable after(String name, java.time.Duration delay, Runnable body) {
                return KronoGui.this.after(name, new Dur(Math.max(0L, delay.toNanos())), body)::cancel;
            }
        };
        Seams.of(gui).clock(clock);
    }

    /**
     * The present time on this clock, in nanoseconds: logical time as the last tick left it. The tree draws for it
     * ({@code Frame.presentNanos}), and what is told a change between ticks starts from it.
     */
    public long nanos() {
        return kron.now().nanos();
    }

    /** The curve a widget's {@link dev.vexelray.gui.core.Timing.Curve} names, on this clock. */
    static Ease ease(dev.vexelray.gui.core.Timing.Curve curve) {
        return CURVES.get(curve);
    }

    /** Every curve a timing can name. {@code KronoGuiTest} holds that none is missing. */
    private static final java.util.Map<dev.vexelray.gui.core.Timing.Curve, Ease> CURVES = new java.util.EnumMap<>(
            java.util.Map.of(
                    dev.vexelray.gui.core.Timing.Curve.LINEAR, Ease.LINEAR,
                    dev.vexelray.gui.core.Timing.Curve.OUT_CUBIC, Ease.OUT_CUBIC,
                    dev.vexelray.gui.core.Timing.Curve.IN_OUT_CUBIC, Ease.IN_OUT_CUBIC));

    private void registerClock() {
        Seams.of(gui).animationClock(new dev.vexelray.gui.core.AnimationClock() {
            @Override
            public void advance(java.time.Duration step) {
                // Elapsed is measured from the origin and logical time trails it by the slip, so the slip is
                // added back: without it a clock that has ever been forgiven a gap would not move at all.
                tick(new Dur(kron.now().nanos() + kron.slip().nanos() + step.toNanos()));
            }

            @Override
            public boolean quiet() {
                return quiescentAtLastTick();
            }
        });
    }

    /** Attach a driven Kronometer to {@code gui}. Tick it from {@code GuiApp.run}'s {@code beforeFrame}. */
    public static KronoGui attach(Gui gui) {
        return new KronoGui(Objects.requireNonNull(gui, "gui"), Kron.driven());
    }

    /**
     * Attach with a supplied runtime — for a headless run.
     *
     * <p>Use {@link Kron#driven()} for that, not {@link Clock#virtual()}: because the harness supplies
     * every tick value itself, a driven run is <em>already</em> fully deterministic. The virtual clock
     * exists to invent moments when nobody else will, and a test that ticks by hand is the one inventing
     * them. This is also the shape a Tactroller scenario harness wants.
     */
    public static KronoGui attach(Gui gui, Kron kron) {
        return new KronoGui(Objects.requireNonNull(gui, "gui"), Objects.requireNonNull(kron, "kron"));
    }

    // ------------------------------------------------------------ the clock

    /**
     * Advance logical time to now and run everything due. Hand this to
     * {@code GuiApp.run(gui, maxFrames, beforeFrame)}.
     *
     * <p>Returns with the batch complete, so the mutations this frame's animations produce are on the bus
     * before {@link dev.vexelray.gui.core.spi.Seams#frame} reconciles.
     */
    public void tick() {
        // Read before the tick, so a post that lands during it counts as unseen: this tick may or may not place
        // it, and "not quiet" is the answer that is safe to be wrong in.
        long seen = posted.get();
        kron.tick();
        sample(seen);
    }

    /** Advance to an explicit logical moment — for a scripted or headless run. */
    public void tick(Dur elapsed) {
        long seen = posted.get();
        kron.tick(elapsed.nanos());
        sample(seen);
    }

    private void sample(long seen) {
        boolean quiet = kron.isQuiescent();
        quiescentAtLastTick = seen << 1 | (quiet ? 1L : 0L);
        if (reasonsWanted) {
            reasonsWanted = false;
            busyAtLastTick = quiet ? java.util.List.of() : kron.whyBusy();
        }
    }

    /**
     * The earliest moment the runtime has anything to do — {@code Moment.FOREVER} if it has nothing.
     *
     * <p>What a render-on-demand loop blocks on: {@code waitEvents(isQuiescent() ? forever :
     * nextDeadline() - now)}. Ask it after {@link #tick()} has returned, which in {@code INLINE} is
     * what publishes the kernel's writes to the calling thread.
     */
    public Moment nextDeadline() {
        return kron.nextDeadline();
    }

    /** Whether nothing is scheduled and nothing is animating, so the loop may sleep indefinitely. */
    public boolean isQuiescent() {
        return kron.isQuiescent();
    }

    /**
     * {@link #isQuiescent()} as the last {@link #tick()} left it — the one form of the question that is safe from
     * a thread that does not tick.
     *
     * <p><b>Why a copy rather than the question.</b> {@code Kron.isQuiescent} walks every live effect's
     * dependencies, which the timeline mutates as effects run, and {@code Kron.nextDeadline} says to ask it from
     * the timeline or from the host thread once {@code tick} has returned. An automation driver is neither: it
     * answers a socket on a thread of its own. So the answer is taken where it is exact — at the end of each tick,
     * with the batch complete — and published here. It is a frame old at worst, which is what a caller waiting
     * for a fade to finish can afford.
     *
     * <p><b>Work posted since that tick counts as not quiescent</b>, and that is the case this exists for rather
     * than an edge of it. A click handler runs on a worker, and starting a fade from one posts it through
     * {@link #onTimeline} to be placed at the next tick — so for the moment between the click and that tick, the
     * last sample says quiet and the fade is already on its way. A handler that starts a fade and changes nothing
     * else leaves no frame owed either, so nothing else would have caught it. Every post through this class is
     * counted, and a sample stands only while no post has arrived since the tick that took it. Posting straight to
     * {@link #kron()} from off the timeline is not counted; route it through {@link #onTimeline}.
     *
     * <p>A repeating cue ({@link #every}) is never quiescent, by definition, so neither is this while one runs.
     */
    public boolean quiescentAtLastTick() {
        long sample = quiescentAtLastTick;
        return (sample & 1L) == 1L && posted.get() == sample >>> 1;
    }

    /**
     * {@link #whyBusy()} as a recent tick left it — the form that is safe from any thread, for the reason
     * {@link #quiescentAtLastTick()} is.
     *
     * <p>Asking is also the request: the walk is proportional to the effects, so a tick takes it only when somebody
     * has asked since the last one. The first call therefore answers from an older tick, or empty if none was ever
     * asked; a caller that waits (an automation {@code settle} does, for seconds) asks at the start and reads at
     * the end.
     */
    public java.util.List<String> whyBusyAtLastTick() {
        reasonsWanted = true;
        return busyAtLastTick;
    }

    /** One line per reason the runtime is not quiescent. For "why is my loop never idle". */
    public java.util.List<String> whyBusy() {
        return kron.whyBusy();
    }

    public Gui gui() {
        return gui;
    }

    public Kron kron() {
        return kron;
    }

    /** The root time context. Nest a child to run a region of the UI at a different rate. */
    public Tempo tempo() {
        return kron.tempo();
    }

    /** The per-frame domain: steps once per {@link #tick()}, with the real frame interval as its {@code dt}. */
    public Rate frames() {
        return frames;
    }

    public Animator animator() {
        return animator;
    }

    /** How many frames have been ticked. */
    public long ticks() {
        return kron.ticks();
    }

    // ------------------------------------------------------------ motion off

    /**
     * Whether motion is off for this tree: the GUI's reduced motion ({@link Gui#reducedMotion()}), on its own or as
     * part of simplified graphics. Every animation this class times then takes one frame ({@link #extent}) —
     * {@link #ramp} delivers 1 on the next frame and arrives the frame after, {@link #retarget} and {@link #animate}
     * are at the target from the next frame — and {@link Transitions} and {@link Fades} time nothing, through
     * {@link #paced}. Asked at each call, so switching it takes effect from the next animation without a restart;
     * one already running finishes as it began.
     *
     * <p><b>One frame, not none.</b> An animation that arrived at once ran its {@code done} inside the call that
     * started it, so a consumer that starts the next from {@code done} — the Inspector's show clock — recursed
     * within one frame until the stack overflowed, and took the clock's frame hook down with it. With one frame
     * an animation is still a thing that happens over time, whatever the setting.
     *
     * <p>Timing that is not motion is left alone: {@link #after}, {@link #every} and {@link #spork} are schedules,
     * and a tooltip's delay is a wait, not a movement.
     */
    public boolean still() {
        return gui.reducedMotion();
    }

    /**
     * {@code over}, or {@link Dur#ZERO} while {@link #still()}: the duration a motion should take now. For a
     * consumer that already treats zero as "arrive at once" — {@code Dur.ZERO} is the honest reduced-motion
     * setting throughout this module — so it decides before it has written a start it would have to take back.
     */
    public Dur paced(Dur over) {
        return still() ? Dur.ZERO : over;
    }

    /**
     * The shortest extent there is, which on the {@link #frames} domain ends on the next frame: what
     * {@link #ramp}, {@link #retarget} and {@link #animate} take while {@link #still()}.
     */
    static final Dur ONE_FRAME = Dur.ns(1);

    /** {@code over}, or {@link #ONE_FRAME} while {@link #still()}. */
    private Dur extent(Dur over) {
        return still() ? ONE_FRAME : over;
    }

    // ------------------------------------------------------------ scheduling

    /**
     * Run {@code work} on the timeline: now if you are already there, otherwise at the next moment the
     * kernel observes.
     *
     * <p>The reason every other method here goes through it — GUI handlers run off the timeline, and
     * making that the caller's problem would mean every click handler needed to know about the baton.
     */
    public void onTimeline(Runnable work) {
        if (!kron.isOnTimeline()) {
            // Counted before it is posted, so no tick can take a sample that has placed it and not counted it.
            posted.incrementAndGet();
        }
        // In the cause it was posted in: a click's handler that starts an animation hands the click on with it.
        kron.onTimeline(Cause.carry(work));
    }

    /** A shred: ordinary code that can advance time. Safe to call from a handler. */
    public Scheduled spork(String name, Runnable body) {
        Objects.requireNonNull(body, "body");
        Scheduled handle = new Scheduled();
        onTimeline(() -> handle.bind(Time.spork(name, body)));
        return handle;
    }

    /** The source of {@link #after}'s causes. */
    private static final Cause.Source AFTER = Cause.source("krono.after", Cause.Kind.TIMER);

    /**
     * Run {@code body} once, {@code delay} from now, in a new cause of its own: a timer firing is something that
     * happened, not the tail of whatever set it (atchung's {@code docs/correlation.md}).
     */
    public Scheduled after(Dur delay, Runnable body) {
        return after("after", delay, body);
    }

    /**
     * {@link #after(Dur, Runnable)} under a name: the one {@link #whyBusy()} gives while the wait is pending, and so
     * the one an automation {@code settle} reports. What the tree's clock does for a widget's timed wait (a toast's
     * timeout), which is bounded, unlike {@link #every}, but can still outlast a settle's patience.
     */
    public Scheduled after(String name, Dur delay, Runnable body) {
        Objects.requireNonNull(body, "body");
        return spork(Objects.requireNonNull(name, "name"), () -> {
            Time.advance(delay);
            Cause.begin(AFTER, body);
        });
    }

    /**
     * Run {@code body} every {@code period}, forever, drift-free.
     *
     * <p>Uses a {@link Metro}, so the n-th run is at exactly {@code n · period} from the start rather
     * than accumulating a rounding error per tick. Cancel it with the returned handle.
     */
    public Scheduled every(Dur period, Runnable body) {
        return every("every", period, body);
    }

    /**
     * {@link #every(Dur, Runnable)} under a name — the one {@link #whyBusy()} gives when this is what keeps the
     * timeline from going quiet, and so the one an automation {@code settle} reports. A loop runs forever, so it
     * is the reason that most wants a name. Each run is a new cause of the source {@code krono.<name>}, so a loop's
     * runs are told apart and still grouped by the loop.
     */
    public Scheduled every(String name, Dur period, Runnable body) {
        Objects.requireNonNull(body, "body");
        Cause.Source source = Cause.source("krono." + Objects.requireNonNull(name, "name"), Cause.Kind.TIMER);
        return spork(name, () -> {
            Metro metro = Metro.of(period);
            while (true) {
                metro.tick();
                Cause.begin(source, body);
            }
        });
    }

    // ------------------------------------------------------------ automation

    /**
     * Drive a node property from a signal, once per frame.
     *
     * <p>The signal is the source of truth and the node is just where it lands, which is the shape that
     * makes the value precomputable: if the signal descends only from curves, the whole visible future of
     * this property can be evaluated ahead, off the frame thread.
     */
    public <T> Effect bind(Node node, BiConsumer<Node, T> setter, Signal<T> signal) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(setter, "setter");
        return kron.bind(frames, signal, value -> setter.accept(node, value));
    }

    /** A cell whose value lands on a node property every frame. The usual way to start. */
    public <T> Cell<T> bound(String name, T initial, Node node, BiConsumer<Node, T> setter) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(setter, "setter");
        return kron.bound(frames, name, initial, value -> setter.accept(node, value));
    }

    /**
     * Animate {@code cell} to {@code target}, continuing from wherever it currently is.
     *
     * <p>Interruption-safe: retargeting mid-flight reverses from the current value rather than snapping,
     * and the result is still a curve, so it stays precomputable. Safe from a handler thread.
     */
    public <T> void retarget(Cell<T> cell, T target, Dur over, Ease ease, Interp<T> interp) {
        Dur extent = extent(over);
        onTimeline(() -> animator.retarget(cell, target, extent, ease, interp));
    }

    public void retarget(Cell<Length> cell, Length target, Dur over, Ease ease) {
        retarget(cell, target, over, ease, Lengths.LERP);
    }

    public void retarget(Cell<Color> cell, Color target, Dur over, Ease ease) {
        retarget(cell, target, over, ease, Colors.OKLAB);
    }

    /**
     * Drive a bare 0→1 ramp over {@code over}: {@code progress} is called once per frame for the duration, then
     * {@code done} exactly once. Safe from a handler thread.
     *
     * <p>The lowest-common-denominator animation, and deliberately so. Everything else here binds a value to a
     * node, which means naming the node's type — and a consumer that only wants <em>timing</em> should not have
     * to hand this module its widgets to get it. A {@link DoubleConsumer} and a {@link Runnable} are both JDK
     * types, so a widget can declare a seam of exactly this shape and be satisfied by this method without either
     * side depending on the other: that is what lets {@code Tabs.crossfade} be timed by Kronometer while
     * {@code gui-widget} stays clock-free, and it is reusable by anything else with the same problem.
     *
     * <p><b>Both endpoints are delivered exactly.</b> The per-frame effect can only sample the curve at frame
     * boundaries, and by the first of those the ramp is already a frame into its duration — so a consumer driven
     * only by samples would start at 0.25 on a four-frame ramp and jump there from wherever it was. Whatever the
     * frame rate, 0 is delivered before any time passes and 1 at the end, so a consumer that treats the first
     * call as "this is where the animation begins" is right, and so is one that treats arrival as "this was left
     * at its end state".
     *
     * <p><b>And the end value is on screen before {@code done}.</b> {@code done} is deferred to the frame
     * <em>after</em> the one that carried 1, which sounds like a detail and is the difference between a fade and
     * a cut: a consumer that tears down on arrival — hides the node, drops the overlay — runs in the same batch
     * as the final sample, so without the extra frame the end value is written and then overwritten before
     * anything is presented, and the last thing the eye actually saw was the second-to-last sample. At 60fps over
     * 200ms that is a fifth of the animation still showing at the moment it vanishes.
     *
     * <p>Both properties are now {@code Tween.rampOn}'s, upstream, so this is the adapter it always should have
     * been: {@code Sink} takes a float and {@link DoubleConsumer} a double, and that is the entire difference.
     * The forty lines this used to be are in the roadmap's §2 if anyone wants the archaeology.
     */
    public void ramp(Dur over, Ease ease, DoubleConsumer progress, Runnable done) {
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(done, "done");
        Objects.requireNonNull(ease, "ease");
        if (over.nanos() <= 0) {
            // Refused here, to the caller, as Tween would have: deferred, it would surface on the timeline instead.
            throw new IllegalArgumentException("extent must be positive: " + over);
        }
        // Motion off is one frame (see still()), never a done inside this call: a consumer that starts the next ramp
        // from done would otherwise recurse without a frame passing.
        Dur extent = extent(over);
        // Through onTimeline rather than straight to Tween, which would post to the kernel itself: this is the
        // seam every widget crossfade arrives by, so it is the post quiescentAtLastTick most needs to count. On
        // the timeline, rampOn begins at once, so nothing else about it changes.
        onTimeline(() -> Tween.rampOn(frames, extent, ease, progress::accept, done));
    }

    /**
     * A one-shot animation of a node property, from an explicit start to an explicit end.
     *
     * <p>The blunt instrument, for a property with no cell behind it. {@link #bound} plus
     * {@link #retarget} is better whenever the property has a resting value worth naming, because it
     * survives interruption; this restarts from {@code from} every time.
     */
    public <T> void animate(
            Node node, BiConsumer<Node, T> setter, T from, T to, Dur over, Ease ease, Interp<T> interp) {

        Dur extent = extent(over);
        Curve<T> curve = Tween.curve(from, to, extent, ease, interp);
        onTimeline(() -> {
            Cell<T> cell = kron.cell("animate", from);
            Effect effect = bind(node, setter, cell);
            Time.spork("animate", () -> {
                cell.drive(curve);
                Time.advance(extent);
                effect.cancel();          // the property has arrived; stop paying for it every frame
                // and write where it arrived: no frame may have sampled the end, as none does in a one-frame extent
                setter.accept(node, to);
            });
        });
    }

    public void animate(Node node, BiConsumer<Node, Length> setter,
                        Length from, Length to, Dur over, Ease ease) {
        animate(node, setter, from, to, over, ease, Lengths.LERP);
    }

    public void animate(Node node, BiConsumer<Node, Color> setter,
                        Color from, Color to, Dur over, Ease ease) {
        animate(node, setter, from, to, over, ease, Colors.OKLAB);
    }

    /** Read a GUI value into the graph as a volatile source — something the app writes, not a curve. */
    public <T> Cell<T> live(String name, Supplier<T> initial) {
        Cell<T> cell = kron.cell(name, initial.get());
        onTimeline(cell::live);
        return cell;
    }

    @Override
    public void close() {
        if (Seams.of(gui).clock() == clock) {
            Seams.of(gui).clock(null);   // a later attach installed its own: that one stays
        }
        kron.close();
    }

    @Override
    public String toString() {
        return "KronoGui(" + kron + ")";
    }
}
