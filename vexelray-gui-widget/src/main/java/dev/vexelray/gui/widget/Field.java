package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.spi.Seams;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * A typed value behind a {@link TextField}: parse, validate, clamp, and commit-or-revert. Enter commits, focus
 * leaving commits, Escape puts back what was agreed, and a value that does not survive the trip never reaches the
 * application. {@code TextField} owns text; this owns "this text means a {@code T}".
 *
 * <h2>What is on screen and what has been agreed are two different things</h2>
 *
 * The rule {@link NumberField} found, stated for every {@code T}. Half of {@code -1.5} is {@code -1.}, half of
 * {@code #ff8800} is {@code #ff88}, and a field that judged each keystroke would refuse both and make the value
 * unreachable by typing it. So the text is left alone while it is being edited and read only when the edit
 * <b>commits</b>; until then {@link #value()} answers the last agreed value, not what the characters say. An
 * unparseable commit, or one {@link #validate} refuses, puts the agreed value's text back rather than clearing, so
 * the field always shows a value and the user always sees which one they are now holding.
 *
 * <h2>The order is fixed: parse, validate, clamp</h2>
 *
 * {@link Format#parse} says whether the characters name a {@code T} at all. {@link #validate} refuses a {@code T}
 * that is not one this field holds — refused, so the agreed value comes back. {@link #clamp} moves one that is
 * merely out of range to the nearest one that is — moved, so the user sees where it went. A programmatic
 * {@link #value(Object)} and a {@link #step} take the last two of the three, so a bound is held on every route in.
 *
 * <h2>The agreed value's type is not the arithmetic's</h2>
 *
 * {@code T} is the type the field agrees in, and it is chosen for exactness rather than for whoever listens:
 * {@code NumberField} is a {@code Field<BigDecimal>}, because ten steps of {@code 0.1} must come back to where they
 * started, and hands its callers a {@code double} because that is what they plot with. Projecting the agreed value
 * into the type a caller wants is the owner's business, and doing it does not oblige the arithmetic to lose the
 * same digits. {@link #canonical} is the third half of the same distinction: two values that print differently and
 * mean one thing ({@code 3} and {@code 3.0}) are one value to undo, or every stepped number is a conflict to undo.
 *
 * <h2>One commit, one undo step</h2>
 *
 * A typed commit is a step of its own in the tree's history ({@link ValueUndo}), never folded into the one before:
 * two numbers typed and entered are two things the user did. Arrow-key {@link #step steps} fold into one run, as a
 * slider's do. {@link #show} records nothing, because nobody agreed anything. An undo replays the agreed value the
 * way the user would have committed it, message and all.
 *
 * <p>An agreed value is published on {@link #CHANGED}, carrying the field's {@link #address() address}: the last in
 * a frame, because it is state (vexelray-framework's {@code docs/threading.md}, T3.8). A widget built on a field — a
 * {@code NumberField} — says it in its own words instead, and this topic stays quiet for it.
 *
 * @param <T> the agreed value; compared after {@link #canonical}, by {@link Object#equals}
 */
public final class Field<T> {

    /** An agreed value — committed, stepped, or set acting as the user. Never what the characters say mid-typing. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Changed> CHANGED =
            Addressed.state(Changed.class, Changed::field);

    /** The field at {@code field} now holds {@code value}: the agreed {@code T}. */
    public record Changed(String field, Object value) implements Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    /**
     * How a {@code T} is written and read back. Parsing answers with an {@link Optional} rather than an exception,
     * because half-typed input is a field's normal state, not its error case ({@code Hex.parse} is the precedent).
     */
    public interface Format<T> {

        /** The value {@code text} names, or empty if it names none. Never throws. */
        Optional<T> parse(String text);

        /** {@code value} as the field shows it. */
        String format(T value);

        /** A format from its two halves: {@code Format.of(Hex::parse, Hex::format)}. */
        static <T> Format<T> of(Function<String, Optional<T>> parse, Function<T, String> format) {
            Objects.requireNonNull(parse, "parse");
            Objects.requireNonNull(format, "format");
            return new Format<>() {
                @Override
                public Optional<T> parse(String text) {
                    return parse.apply(text);
                }

                @Override
                public String format(T value) {
                    return format.apply(value);
                }
            };
        }
    }

    /** What an arrow key does to the agreed value: Up is {@code +1}, Down {@code -1}. */
    @FunctionalInterface
    public interface Step<T> {

        /** {@code value} moved one step in {@code direction}; clamped afterwards, so it need not bound itself. */
        T step(T value, int direction);
    }

    private final Gui gui;
    private final TextField field;
    private final Format<T> format;
    private final WidgetName name;
    /** What an agreed value is said as: {@link #CHANGED}, or the owning widget's own message. */
    private final Consumer<T> announce;
    private volatile T value;
    private volatile Predicate<? super T> valid = v -> true;
    private volatile UnaryOperator<T> clamp = UnaryOperator.identity();
    private volatile UnaryOperator<T> canonical = UnaryOperator.identity();
    private volatile Step<T> step;
    private volatile Consumer<T> onChange = v -> { };
    /** The way back from each agreed value, into the tree's history; steps fold into one run, commits do not. */
    private final ValueUndo<T> undo;

    /** Build a field holding {@code initial}, written and read by {@code format}. */
    public Field(Gui gui, T initial, Format<T> format) {
        this(gui, initial, format, "field", null);
    }

    /**
     * The widget library's constructor, for a widget built on a field: {@code kind} names it on the bus until it is
     * named, and {@code announce} is how it says an agreed value — instead of {@link #CHANGED}, not as well.
     */
    Field(Gui gui, T initial, Format<T> format, String kind, Consumer<T> announce) {
        this.gui = gui;
        this.format = Objects.requireNonNull(format, "format");
        this.value = Objects.requireNonNull(initial, "initial");
        this.field = new TextField(gui, format.format(initial));
        this.name = new WidgetName(gui, kind, field.node());
        this.announce = announce != null ? announce
                : v -> gui.bus().publish(CHANGED, new Changed(name.address(), v));
        field.onSubmit(s -> commit());
        // Heard on the field rather than claimed: an up-arrow anywhere else is still whatever that place meant, and
        // an Escape something else has claimed — a dialog's — stays that thing's. The field hears it only when
        // nothing has said it wants it.
        field.keys(e -> {
            if (e.key() == Key.ESCAPE) {
                revert();
            } else if (e.key() == Key.UP) {
                nudge(1);
            } else if (e.key() == Key.DOWN) {
                nudge(-1);
            }
        });
        Seams.of(gui).onFocus(field.node(), e -> {
            if (!e.gained()) {
                commit();
            }
        });
        this.undo = new ValueUndo<>(gui, field.node(), () -> canonical.apply(value), this::put, true);
    }

    /**
     * Refuse any value {@code valid} does not accept: a typed one puts the agreed value back, a programmatic one is
     * ignored. Validation comes before {@link #clamp}, so a clamp is only ever asked about values the field holds.
     */
    public Field<T> validate(Predicate<? super T> valid) {
        this.valid = valid == null ? v -> true : valid;
        return this;
    }

    /**
     * Move every value the field agrees to into range: typed, stepped and programmatic alike. The value already held
     * is moved too, without telling anyone — the bound changed, nobody edited anything.
     */
    public Field<T> clamp(UnaryOperator<T> clamp) {
        this.clamp = clamp == null ? UnaryOperator.identity() : clamp;
        write(this.clamp.apply(value));
        return this;
    }

    /**
     * What a value is the same as, for deciding whether anything changed and whether an undo step still applies:
     * {@code BigDecimal::stripTrailingZeros}, so {@code 3} and {@code 3.0} are one number. Identity by default.
     */
    public Field<T> canonical(UnaryOperator<T> canonical) {
        this.canonical = canonical == null ? UnaryOperator.identity() : canonical;
        return this;
    }

    /** Let Up and Down step the agreed value; null (the default) leaves those keys to the text field. */
    public Field<T> step(Step<T> step) {
        this.step = step;
        return this;
    }

    /**
     * Whether agreed values are undoable: on by default — each commit a step, a run of arrow keys one step between
     * them. Off for a field that is not an edit.
     */
    public Field<T> undoable(boolean undoable) {
        undo.enabled(undoable);
        return this;
    }

    /**
     * Nothing of its own to release: its watch on the field's focus goes with the field's node. The underlying
     * {@link TextField} is the caller's to close.
     */
    public void close() {
    }

    /** The node to place in a layout. */
    public Node node() {
        return field.node();
    }

    /** The field underneath, for width, alignment, spans and the rest of what a text field can do. */
    public TextField field() {
        return field;
    }

    /** The last agreed value — not what the characters currently say. See the class note. */
    public T value() {
        return value;
    }

    /**
     * Set the value programmatically, as the user would: validated and clamped, published, and a step to undo. A
     * value {@link #validate} refuses is ignored.
     */
    public Field<T> value(T v) {
        if (v != null && valid.test(v)) {
            edit(clamp.apply(v), true);
        }
        return this;
    }

    /**
     * Show a value the field did not agree, <b>without</b> publishing it. Clamped, but not validated: the model is
     * the truth, and a field that refused to show it would be showing something else. See {@link Toggle#show}.
     */
    public Field<T> show(T v) {
        if (v != null) {
            write(clamp.apply(v));
        }
        return this;
    }

    /** Call this field {@code name} in its tree ("tint"): its {@link #address()} is the tree's name and this. */
    public Field<T> name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this field is on the bus: what its {@link Changed} carries. */
    public String address() {
        return name.address();
    }

    /**
     * The widget library's hook on an agreed value: run as it is agreed, before it is announced. Package-private,
     * because an application hears a field by its message.
     */
    Field<T> onChange(Consumer<T> handler) {
        this.onChange = handler == null ? v -> { } : handler;
        return this;
    }

    // --- the protocol ---------------------------------------------------------------------------------------

    /** Enter, or focus leaving: read the characters, once, and agree to what they mean or put the agreed value back. */
    void commit() {
        Optional<T> parsed = format.parse(field.text());
        if (parsed.isEmpty() || !valid.test(parsed.get())) {
            revert();
            return;
        }
        edit(clamp.apply(parsed.get()), true);
    }

    /** Put the agreed value's text back over whatever is being typed. */
    void revert() {
        String agreed = format.format(value);
        if (!agreed.equals(field.text())) {
            field.text(agreed);
        }
    }

    private void nudge(int direction) {
        Step<T> s = step;
        if (s == null) {
            return;
        }
        T next = s.step(value, direction);
        if (next != null && valid.test(next)) {
            edit(clamp.apply(next), false);
        }
    }

    /**
     * A value the user agreed: a step to undo, {@code alone} for a commit and folded into a run for an arrow key.
     * The text is rewritten even when the value did not move, so {@code 3.0} typed over {@code 3} reads {@code 3}.
     */
    private void edit(T v, boolean alone) {
        T from = value;
        T was = canonical.apply(from);
        T now = canonical.apply(v);
        if (Objects.equals(was, now)) {
            write(from);   // nothing agreed that was not already; show it the way it is written
            return;
        }
        put(v);
        undo.edited(was, now, alone);
    }

    /** Take the value, show it and tell the application — the user path without the record, which undo replays. */
    private void put(T v) {
        write(v);
        onChange.accept(v);
        announce.accept(v);
    }

    /** Take the value and show it, telling nobody. */
    private void write(T v) {
        this.value = v;
        String text = format.format(v);
        if (!text.equals(field.text())) {
            field.text(text);
        }
    }
}
