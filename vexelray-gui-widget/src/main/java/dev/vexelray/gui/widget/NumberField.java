package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import sibarum.atchung.Topic;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.function.DoubleConsumer;

/**
 * A number, typed or stepped: a {@link Field} of {@link BigDecimal} that only ever hands out a {@code double}, and
 * arrow keys that walk it by a step.
 *
 * <h2>What is on screen and what has been agreed are two different things</h2>
 *
 * Half of {@code -1.5} is {@code -1.}, and {@code -} alone is half of every negative number there is. A field that
 * validated on every keystroke would refuse both and make the number unreachable by typing it, so the text is left
 * alone while it is being edited and read only when the edit <b>commits</b> — Enter, or focus leaving. Until then
 * {@link #value()} answers the last agreed number, not what the characters currently say. That is also why an
 * unparseable commit does not clear the field: it puts the last agreed number back, so the field always shows a
 * number and the user always sees which one they are now holding. Escape puts it back too, without committing.
 * This is {@link Field}'s contract; it was found here first.
 *
 * <h2>The step is exact</h2>
 *
 * Stepping is {@link BigDecimal} rather than {@code double} addition, because {@code 0.1} ten times is famously not
 * {@code 1.0} and a field the user has stepped up and down ten times should read what it read before. The value
 * handed out is a {@code double} because that is what the callers of this are plotting with; the arithmetic
 * getting there is not obliged to lose the same digits. That is the whole reason this is a {@code Field<BigDecimal>}
 * with a {@code double} face rather than a {@code Field<Double>}.
 */
public final class NumberField {

    /**
     * An agreed number — committed, stepped, or set acting as the user — carrying the field's {@link #address()
     * address}. Never what the characters say mid-typing. The last in a frame (vexelray-framework's
     * {@code docs/threading.md}, T3.8).
     */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Changed> CHANGED =
            Addressed.state(Changed.class, Changed::field);

    /** The number field at {@code field} now holds {@code value}. */
    public record Changed(String field, double value) implements Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    private static final MathContext MC = new MathContext(17, RoundingMode.HALF_EVEN);

    /** How a number is written and read back: as typed, and with no trailing zeros or exponent on the way out. */
    private static final Field.Format<BigDecimal> DECIMAL = Field.Format.of(NumberField::parse, NumberField::plain);

    private final Gui gui;
    private final Field<BigDecimal> number;
    private final double min;
    private final double max;
    private volatile DoubleConsumer onChange = v -> { };

    /** Build an unbounded field stepping by {@code step}. */
    public NumberField(Gui gui, double initial, double step) {
        this(gui, initial, step, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
    }

    /** Build a field stepping by {@code step} and clamped to {@code [min, max]}. */
    public NumberField(Gui gui, double initial, double step, double min, double max) {
        this.min = min;
        this.max = max;
        BigDecimal by = BigDecimal.valueOf(step);
        // The number says itself in its own words, as a double; Field.CHANGED stays quiet for it.
        this.gui = gui;
        this.number = new Field<>(gui, clamp(BigDecimal.valueOf(initial)), DECIMAL, "numberfield", this::announce);
        number.clamp(this::clamp)
                .step((v, direction) -> v.add(by.multiply(BigDecimal.valueOf(direction), MC), MC))
                // The number is the step, not the characters: compared by value, not by scale. A step of 1.0 makes
                // 3.0, focus leaving re-reads the text "3" as 3, and BigDecimal.equals calls those two different,
                // which would make every stepped number a conflict to undo.
                .canonical(BigDecimal::stripTrailingZeros);
        number.node().width(Length.rem(4f)).align(
                dev.vexelray.text.TextLayout.HAlign.RIGHT, dev.vexelray.text.TextLayout.VAlign.MIDDLE);
    }

    /**
     * Whether agreed numbers are undoable: on by default — each commit a step, a run of arrow keys one step between
     * them. Off for a field that is not an edit.
     */
    public NumberField undoable(boolean undoable) {
        number.undoable(undoable);
        return this;
    }

    /** Release the focus subscription. The underlying {@link TextField} is the caller's to close. */
    public void close() {
        number.close();
    }

    /** The node to place in a layout. */
    public Node node() {
        return number.node();
    }

    /** The field underneath, for spans, context menus and the rest of what a text field can do. */
    public TextField field() {
        return number.field();
    }

    /** The last agreed number — not what the characters currently say. See the class note. */
    public double value() {
        return number.value().doubleValue();
    }

    /** Call this field {@code name} in its tree ("width"): its {@link #address()} is the tree's name and this. */
    public NumberField name(String name) {
        number.name(name);
        return this;
    }

    /** Where this field is on the bus: what its {@link Changed} carries. */
    public String address() {
        return number.address();
    }

    /** Set the number programmatically, as the user would: publishes {@link #CHANGED}. */
    public NumberField value(double v) {
        number.value(BigDecimal.valueOf(v));
        return this;
    }

    /**
     * Show a number the field did not take, <b>without</b> publishing {@link #CHANGED}.
     *
     * <p>A sync is not an edit. Where a panel re-reads its model and writes what it finds back into its rows,
     * {@link #value(double)} tells the application the user just typed this — so it writes to the model, the
     * model republishes the panel, and the panel syncs again, without bound. See {@link Toggle#show}.
     */
    public NumberField show(double v) {
        number.show(BigDecimal.valueOf(v));
        return this;
    }

    /**
     * The widget library's hook on an agreed number, for a widget built from number fields (a colour picker): run as
     * it is agreed, and as well as {@link #CHANGED} rather than instead. Package-private, because an application
     * hears a field by its message.
     */
    NumberField onChange(DoubleConsumer handler) {
        this.onChange = handler == null ? v -> { } : handler;
        return this;
    }

    /** An agreed number, said in this field's words: the hook, then the message, as a double. */
    private void announce(BigDecimal v) {
        onChange.accept(v.doubleValue());
        gui.bus().publish(CHANGED, new Changed(number.address(), v.doubleValue()));
    }

    private BigDecimal clamp(BigDecimal v) {
        if (Double.isFinite(min) && v.doubleValue() < min) {
            return BigDecimal.valueOf(min);
        }
        if (Double.isFinite(max) && v.doubleValue() > max) {
            return BigDecimal.valueOf(max);
        }
        return v;
    }

    private static Optional<BigDecimal> parse(String text) {
        try {
            return Optional.of(new BigDecimal(text.trim()));
        } catch (NumberFormatException | ArithmeticException e) {
            return Optional.empty();
        }
    }

    /** Trailing zeros carry no information here, and {@code 1E+2} is not what anyone typed. */
    private static String plain(BigDecimal v) {
        BigDecimal stripped = v.stripTrailingZeros();
        return (stripped.scale() < 0 ? stripped.setScale(0, RoundingMode.UNNECESSARY) : stripped).toPlainString();
    }
}
