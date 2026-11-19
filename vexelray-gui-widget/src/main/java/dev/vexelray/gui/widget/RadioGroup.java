package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.CursorShape;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.KeyEvent;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Type;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A column of mutually exclusive options, each with a dot: one of these, chosen by clicking it or by walking to it.
 *
 * <h2>Trivial to draw, which is why it looks like application code and is not</h2>
 *
 * Three things a hand-built group gets wrong, and each is an invariant rather than a look:
 * <ul>
 *   <li><b>Exclusivity across siblings.</b> Choosing one un-chooses the others in the same act, so there is no frame
 *       in which two are on and no handler that has to remember to turn the old one off.</li>
 *   <li><b>One tab stop.</b> Tab reaches the group once, on the chosen option, and the next Tab leaves it entirely.
 *       Only the chosen option is focusable; the rest take the keyboard only by being walked to. A group of nine
 *       is one stop on the way through a form, not nine.</li>
 *   <li><b>Arrows walk within it, and walking chooses.</b> Up or Left goes to the option before, Down or Right to the
 *       one after, wrapping at the ends; the keyboard goes with the choice, so the tab stop is always where the
 *       choice is.</li>
 * </ul>
 *
 * <h2>The value is the caller's, and the label is only a label</h2>
 *
 * Options are (label, value) compared by {@link Object#equals}, exactly as {@link Segment}'s are and for the same
 * reason: what comes back out in {@link #CHANGED} is what the application already calls it, and nothing is keyed by
 * an index that silently means a different option after an insert. The first option added is chosen unless
 * {@link #select} says otherwise, so the tab stop exists from the first option on.
 *
 * <h2>Undo</h2>
 *
 * A click is a step of its own. A walk with the arrow keys is one run, however many options it passed — walking is
 * how the keyboard reaches the one it wants, and a Ctrl+Z per option passed would make the user walk back. {@link
 * #show} records nothing.
 *
 * <p>The group declares {@code radiogroup} and each option {@code radio}. Whether an option is chosen is published
 * on its dot, whose role is {@code radio.checked} or {@code radio.unchecked}: the semantic read model has no state
 * field, and a role on the part that shows the state is the honest place for it until it does.
 */
public final class RadioGroup<T> {

    /** The value chosen, when the user (or {@link #select}) chooses one. The last in a frame. */
    public static final Topic<Changed> CHANGED =
            Addressed.state(Changed.class, Changed::group);

    /** The group at {@code group} now has {@code value} chosen: the value its option was added with. */
    public record Changed(String group, Object value) implements Addressed {
        @Override
        public Object address() {
            return group;
        }
    }

    // A ring and a dot are circles, so their corners are half their sides: geometry, not a theme step
    // (docs/reference/theming.md §4). A square theme leaves a radio round, as it does a switch's knob.
    private static final Length RING = Length.rem(0.9f);
    private static final Length RING_ROUND = Length.rem(0.45f);
    private static final Length DOT = Length.rem(0.4f);
    private static final Length DOT_ROUND = Length.rem(0.2f);

    /** One option's nodes: the row that is clicked and focused, and the dot that shows the state. */
    private record Option(Node row, Node ring, Node dot) {
    }

    private final Gui gui;
    private final Node column;
    private final Map<T, Option> options = new LinkedHashMap<>();
    private final List<T> order = new ArrayList<>();
    private final WidgetName name;
    private final Subscription focusSub;
    private volatile T selected;
    /** The option whose row holds the keyboard, or null when none does. */
    private volatile T focused;
    private volatile Consumer<T> onChange = v -> { };
    /** The way back from each choice; a walk with the arrows is one run, a click a step alone. */
    private final ValueUndo<T> undo;

    /** Build an empty group on {@code gui}; add options with {@link #option}. */
    public RadioGroup(Gui gui) {
        this.gui = gui;
        this.column = gui.column().role("radiogroup")
                .width(Length.AUTO).height(Length.AUTO)
                .gap(Length.rem(0.25f))
                .scroll(false, false);
        this.name = new WidgetName(gui, "radiogroup", column);
        this.undo = new ValueUndo<>(gui, column, () -> selected, v -> {
            show(v);
            changed(v);
        }, true);
        this.focusSub = gui.bus().subscribe(gui.focusEvents(), e -> {
            T at = optionAt(e.nodeId());
            if (at != null) {
                focused = e.gained() ? at : (at.equals(focused) ? null : focused);
            }
        });
    }

    /** Add an option. The first one added is chosen unless {@link #select} or {@link #show} says otherwise. */
    public RadioGroup<T> option(String label, T value) {
        if (options.containsKey(value)) {
            return this;
        }
        // The dot is drawn whether or not it is chosen — only its fill changes — so choosing moves nothing.
        Node dot = gui.box().width(DOT).height(DOT)
                .corner(DOT_ROUND).hitInert(true);
        Node ring = gui.row().width(RING).height(RING)
                .corner(RING_ROUND)
                .border(Shape.HAIRLINE, Role.EDGE)
                .background(Role.WELL)
                .alignItems(AlignItems.CENTER).justify(dev.vexelray.gui.core.layout.LayoutEnums.Justify.CENTER)
                .scroll(false, false).hitInert(true)
                .children(dot);
        Node text = gui.text(label).textSize(Type.BODY.times(0.8125f)).wordWrap(false).hitInert(true)
                .align(dev.vexelray.text.TextLayout.HAlign.LEFT, dev.vexelray.text.TextLayout.VAlign.MIDDLE);
        Node row = gui.row().role("radio")
                .alignItems(AlignItems.CENTER)
                .gap(Length.rem(0.45f))
                .padding(Density.SMALL, Density.SMALL)
                .corner(Shape.MEDIUM)
                .scroll(false, false)
                .children(ring, text);
        options.put(value, new Option(row, ring, dot));
        order.add(value);
        gui.cursor(row, CursorShape.POINTER);
        Seams.of(gui).onClick(row, () -> {
            choose(value, true);
            gui.focus(row);
        });
        Seams.of(gui).onKey(row, e -> walk(value, e));
        Seams.of(gui).onState(row, s -> paintOne(value, s == InteractionState.HOVER));
        column.append(row);
        if (selected == null) {
            selected = value;
        }
        paint();
        return this;
    }

    /** The node to place in a layout. */
    public Node node() {
        return column;
    }

    /** The chosen value, or null if no option has been added. */
    public T selected() {
        return selected;
    }

    /** Choose a value, as the user would: publishes {@link #CHANGED}. A value with no option is ignored. */
    public RadioGroup<T> select(T value) {
        choose(value, true);
        return this;
    }

    /**
     * Show a choice the group did not make, <b>without</b> publishing {@link #CHANGED}. A value with no option is
     * ignored. A sync is not an edit; see {@link Toggle#show}.
     */
    public RadioGroup<T> show(T value) {
        if (!options.containsKey(value)) {
            return this;
        }
        T was = this.selected;
        this.selected = value;
        paint();
        // The keyboard follows the choice, wherever it came from: a focused option that stops being the tab stop
        // would leave the keyboard on a stop Tab cannot come back to.
        if (focused != null && !value.equals(was) && focused.equals(was)) {
            gui.focus(options.get(value).row());
        }
        return this;
    }

    /**
     * Whether choices are undoable: on by default. Off for a group that switches a view rather than setting a value.
     */
    public RadioGroup<T> undoable(boolean undoable) {
        undo.enabled(undoable);
        return this;
    }

    /** Call this group {@code name} in its tree ("units"): its {@link #address()} is the tree's name and this. */
    public RadioGroup<T> name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this group is on the bus: what its {@link Changed} carries. */
    public String address() {
        return name.address();
    }

    /** Release the focus subscription. The nodes go when they leave the tree. */
    public void close() {
        focusSub.close();
    }

    /**
     * The widget library's hook on a choice: run as it is made, and as well as {@link #CHANGED} rather than instead.
     * Package-private, because an application hears a group by its message.
     */
    RadioGroup<T> onChange(Consumer<T> handler) {
        this.onChange = handler == null ? v -> { } : handler;
        return this;
    }

    /** The row of the option holding {@code value}, or null: for tests in this package, which click and focus it. */
    Node row(T value) {
        Option o = options.get(value);
        return o == null ? null : o.row();
    }

    // --- choosing -------------------------------------------------------------------------------------------

    /** An arrow key on the option {@code from}: walk to the one before or after, wrapping, and choose it. */
    private void walk(T from, KeyEvent e) {
        int by = e.key() == Key.UP || e.key() == Key.LEFT ? -1
                : e.key() == Key.DOWN || e.key() == Key.RIGHT ? 1 : 0;
        int at = order.indexOf(from);
        if (by == 0 || at < 0 || order.isEmpty()) {
            return;
        }
        T to = order.get(Math.floorMod(at + by, order.size()));
        choose(to, false);
        gui.focus(options.get(to).row());
    }

    /** A choice the user made: shown, said, and a step to undo — {@code alone} for a click, in a run for a walk. */
    private void choose(T value, boolean alone) {
        if (!options.containsKey(value)) {
            return;
        }
        T was = selected;
        show(value);
        if (!value.equals(was)) {
            changed(value);
            undo.edited(was, value, alone);
        }
    }

    private void changed(T value) {
        onChange.accept(value);
        gui.bus().publish(CHANGED, new Changed(name.address(), value));
    }

    private T optionAt(long nodeId) {
        for (Map.Entry<T, Option> e : options.entrySet()) {
            if (e.getValue().row().id() == nodeId) {
                return e.getKey();
            }
        }
        return null;
    }

    // --- painting -------------------------------------------------------------------------------------------

    private void paint() {
        for (T value : order) {
            paintOne(value, false);
        }
    }

    private void paintOne(T value, boolean hover) {
        Option o = options.get(value);
        if (o == null) {
            return;
        }
        boolean on = value.equals(selected);
        // Only the chosen option is a tab stop; the others are reached by walking (see the class note).
        gui.focusable(o.row(), on);
        o.dot().background(on ? Role.ON_ACTION : Role.NONE);
        o.ring().background(on ? Role.ACCENT : Role.WELL);
        o.ring().border(Shape.HAIRLINE, on ? Role.ACCENT : hover ? Role.GRIP : Role.EDGE);
        o.dot().role(on ? "radio.checked" : "radio.unchecked");
    }
}
