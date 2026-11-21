package dev.vexelray.gui.core.input;

import sibarum.probe.Lane;
import sibarum.probe.Probe;
import sibarum.tactroller.api.InputEvent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The message secretary (docs/plans/frame-loop.md §D): what a tree does with each kind of device input that arrives
 * between two drains. One per {@code Gui}, standing where input enters the tree, which is the only door there is: the
 * OS through tactroller, the automation socket and the test harness all publish on the tree's input topic, and
 * everything drained from it comes through here first. So a test sees what a user's hand produces.
 *
 * <pre>{@code
 * gui.secretary()
 *    .every(PointerMoved.class)                         // a drawing app: no move merged into the next
 *    .accumulate(Scrolled.class)
 *    .filter(KeyPressed.class, k -> k.key() != Key.F1);  // or any rule of the app's own
 * }</pre>
 *
 * <p><b>Discrete events are delivered, in order, always:</b> keys, buttons, typed characters and focus. They cannot be
 * set to merge, and asking is refused when asked, not when the first one arrives. An application's own
 * {@link #filter} may drop one; that is its decision, and the framework makes no such decision for it.
 *
 * <p><b>Continuous events wait for the end of the drain, merged by their rule:</b> by default a pointer move keeps the
 * latest position and adds up the deltas, and a scroll adds up its offsets at the latest position. A continuous event
 * waiting is delivered before any discrete one that arrives after it, so a click lands where the pointer was when it
 * was pressed. Kinds this class does not know (a kind tactroller adds later) are delivered every one until told.
 *
 * <p>Configured from any thread; rules are replaced whole, so a drain sees one set or the next. Used on the GUI thread.
 */
public final class Secretary {

    /** The kinds that are never merged: an edge that nothing after it can stand in for. */
    private static final Set<Class<?>> DISCRETE = Set.of(InputEvent.KeyPressed.class, InputEvent.KeyReleased.class,
            InputEvent.ButtonPressed.class, InputEvent.ButtonReleased.class, InputEvent.CharTyped.class,
            InputEvent.FocusChanged.class);

    /** What adding up means, for the kinds where it means something. */
    private static final Map<Class<?>, BinaryOperator<InputEvent>> SUMS = Map.of(
            InputEvent.PointerMoved.class, (a, b) -> {
                InputEvent.PointerMoved p = (InputEvent.PointerMoved) a;
                InputEvent.PointerMoved n = (InputEvent.PointerMoved) b;
                return new InputEvent.PointerMoved(n.x(), n.y(), p.dx() + n.dx(), p.dy() + n.dy(), n.timestampNanos());
            },
            InputEvent.Scrolled.class, (a, b) -> {
                InputEvent.Scrolled p = (InputEvent.Scrolled) a;
                InputEvent.Scrolled n = (InputEvent.Scrolled) b;
                return new InputEvent.Scrolled(p.xOffset() + n.xOffset(), p.yOffset() + n.yOffset(), n.x(), n.y(),
                        n.timestampNanos());
            });

    private static final BinaryOperator<InputEvent> LATEST = (a, b) -> b;

    /** A kind's handling: kept or not, then merged (by {@code merge}) or delivered as it is ({@code merge} null). */
    private record Rule(Predicate<InputEvent> keep, BinaryOperator<InputEvent> merge) {
        static final Rule EVERY = new Rule(null, null);
    }

    /** The defaults, for every kind not set: moves and scrolls add up, the rest are delivered every one. */
    private static final Map<Class<?>, Rule> DEFAULTS = Map.of(
            InputEvent.PointerMoved.class, new Rule(null, SUMS.get(InputEvent.PointerMoved.class)),
            InputEvent.Scrolled.class, new Rule(null, SUMS.get(InputEvent.Scrolled.class)));

    private volatile Map<Class<?>, Rule> rules = DEFAULTS;

    /** Continuous events waiting for the end of the drain, one per kind, in the order each kind first arrived. */
    private final LinkedHashMap<Class<?>, InputEvent> waiting = new LinkedHashMap<>();
    /** Events that arrived this drain and went out inside another: what the probe counts as coalesced. */
    private int merged;
    /** What {@link #flush} is delivering, kept so a flush allocates nothing. */
    private final java.util.ArrayList<InputEvent> flushing = new java.util.ArrayList<>();

    /** Deliver every event of {@code kind} as it arrives, in order. The only setting a discrete kind accepts. */
    public synchronized Secretary every(Class<? extends InputEvent> kind) {
        return set(kind, rule(kind).keep(), null);
    }

    /** Keep only the latest event of {@code kind} until the end of the drain. Refused for a discrete kind. */
    public synchronized Secretary latest(Class<? extends InputEvent> kind) {
        return set(kind, rule(kind).keep(), continuous(kind, LATEST));
    }

    /**
     * Add up the events of {@code kind} until the end of the drain: a move's deltas at the latest position, a
     * scroll's offsets. Refused for a discrete kind, and for one without a sum (use {@link #merge}).
     */
    public synchronized Secretary accumulate(Class<? extends InputEvent> kind) {
        BinaryOperator<InputEvent> sum = SUMS.get(kind);
        if (sum == null) {
            throw new IllegalArgumentException(kind.getSimpleName() + " has no sum: give merge(...) the rule");
        }
        return set(kind, rule(kind).keep(), continuous(kind, sum));
    }

    /** Merge the events of {@code kind} by the application's own rule until the end of the drain: (waiting, new) to one. */
    @SuppressWarnings("unchecked")
    public synchronized <E extends InputEvent> Secretary merge(Class<E> kind, BinaryOperator<E> rule) {
        Objects.requireNonNull(rule, "rule");
        return set(kind, rule(kind).keep(), continuous(kind, (a, b) -> rule.apply((E) a, (E) b)));
    }

    /**
     * Keep only the events of {@code kind} that {@code keep} accepts, ahead of whatever else the kind does. Any kind,
     * discrete ones included: a filter is the application dropping its own input, deliberately. A second filter on
     * the same kind replaces the first.
     */
    @SuppressWarnings("unchecked")
    public synchronized <E extends InputEvent> Secretary filter(Class<E> kind, Predicate<? super E> keep) {
        Objects.requireNonNull(keep, "keep");
        return set(kind, e -> keep.test((E) e), rule(kind).merge());
    }

    /** Put {@code kind} back to what it does by default, filter and all. */
    public synchronized Secretary byDefault(Class<? extends InputEvent> kind) {
        Map<Class<?>, Rule> next = new HashMap<>(rules);
        next.remove(kind);
        Rule d = DEFAULTS.get(kind);
        if (d != null) {
            next.put(kind, d);
        }
        rules = Map.copyOf(next);
        return this;
    }

    /**
     * Whether every event of {@code kind} is delivered as it is, unmerged: what an input source asks to decide how
     * much to keep. A source that samples the pointer once a frame keeps the points between samples (tactroller's
     * pointer history) only when this says every {@code PointerMoved} is wanted (docs/plans/frame-loop.md step 5).
     */
    public boolean deliversEvery(Class<? extends InputEvent> kind) {
        return rule(kind).merge() == null;
    }

    private Rule rule(Class<?> kind) {
        return rules.getOrDefault(Objects.requireNonNull(kind, "kind"), Rule.EVERY);
    }

    private static BinaryOperator<InputEvent> continuous(Class<?> kind, BinaryOperator<InputEvent> merge) {
        if (DISCRETE.contains(kind)) {
            throw new IllegalArgumentException(kind.getSimpleName()
                    + " is discrete: it is always delivered, in order, and cannot be merged (filter it instead)");
        }
        return merge;
    }

    private synchronized Secretary set(Class<?> kind, Predicate<InputEvent> keep, BinaryOperator<InputEvent> merge) {
        Map<Class<?>, Rule> next = new HashMap<>(rules);
        next.put(kind, new Rule(keep, merge));
        rules = Map.copyOf(next);
        return this;
    }

    // --- the GUI thread's half ---

    /** Take one event as it is drained: drop it, deliver it to {@code out} now, or hold it to merge. */
    void offer(InputEvent e, Consumer<InputEvent> out) {
        Rule r = rules.getOrDefault(e.getClass(), Rule.EVERY);
        if (r.keep() != null && !r.keep().test(e)) {
            Probe.count(Lane.INPUT, "input filtered", 1);
            return;
        }
        if (r.merge() == null) {
            flush(out);   // what was waiting happened first
            out.accept(e);
            return;
        }
        InputEvent prior = waiting.get(e.getClass());
        if (prior == null) {
            waiting.put(e.getClass(), e);
        } else {
            waiting.put(e.getClass(), r.merge().apply(prior, e));
            merged++;
        }
    }

    /** Deliver what is waiting, in the order each kind first arrived. The end of every drain. */
    void flush(Consumer<InputEvent> out) {
        if (waiting.isEmpty()) {
            return;
        }
        if (merged > 0) {
            Probe.count(Lane.INPUT, "input coalesced", merged);
            merged = 0;
        }
        // Copied out first: a handler that publishes input reaches the mailbox, not here, so this cannot re-enter,
        // but a delivery must not see the map it is being delivered from change under it either way.
        flushing.addAll(waiting.values());
        waiting.clear();
        for (int i = 0; i < flushing.size(); i++) {
            out.accept(flushing.get(i));
        }
        flushing.clear();
    }
}
