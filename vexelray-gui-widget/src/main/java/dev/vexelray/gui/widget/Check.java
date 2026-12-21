package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.CursorShape;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.icons.IconView;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * A checkbox with three states: checked, unchecked, and indeterminate — "some of what this stands for is checked
 * and some is not", the state of a <em>select all</em> over a half-ticked list.
 *
 * <h2>Indeterminate resolves to checked, never to unchecked</h2>
 *
 * A click on a mixed box checks it. The other way round would make the one click that is meant to finish the
 * job — tick the rest — throw away the ticks that are already there, and a user who meant that has a second click
 * to make. The rule lives on {@link State#toggled()}, which is the only place a click reads, so there is no path by
 * which a click on {@link State#MIXED} lands on {@link State#OFF}.
 *
 * <p><b>The user can only make two of the three.</b> Clicking and Space go between checked and unchecked; mixed is
 * something the application says ({@link #state(State)} or {@link #show}), because it is a fact about other
 * controls that only the application can see. A checkbox that could be clicked <em>into</em> mixed would be a
 * checkbox stating something about its children that nobody computed.
 *
 * <p>The mark is a different shape for each state — a tick, a bar, nothing — rather than one tick in two weights,
 * because a checkbox is read at a glance ({@link TreeView}'s boxes say the same, with the same icons). The box is
 * the same size in every state, so nothing moves when it changes.
 *
 * <p>A change is published on {@link #CHANGED}, carrying the box's {@link #address() address}: the last in a frame,
 * because it is state. A click undoes as a {@link Toggle} flip does; an undo of the click that resolved a mixed box
 * puts it back to mixed. The box declares {@code checkbox}; its mark declares {@code checkbox.checked},
 * {@code checkbox.unchecked} or {@code checkbox.mixed}, because the semantic read model has no state field and the
 * part that shows the state is the honest place to publish it.
 */
public final class Check {

    /** Whether a box is checked, whenever a click (or {@link #state(State)}) changes it. The last in a frame. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Changed> CHANGED =
            Addressed.state(Changed.class, Changed::check);

    /** The box at {@code check} is now {@code state}. */
    public record Changed(String check, State state) implements Addressed {
        @Override
        public Object address() {
            return check;
        }
    }

    /** What a checkbox can say. Each state knows what a click makes of it, what it draws, and what it is called. */
    public enum State {

        /** Not checked. A click checks it. */
        OFF(null, "unchecked"),

        /** Checked. A click unchecks it. */
        ON(Icon.CHECK, "checked"),

        /** Some of what it stands for is checked. A click checks it — never unchecks it. */
        MIXED(Icon.CHECK_MIXED, "mixed");

        private final Icon mark;
        private final String word;

        State(Icon mark, String word) {
            this.mark = mark;
            this.word = word;
        }

        /** What a click on a box in this state makes it: {@code ON} from {@code OFF} and from {@code MIXED}. */
        public State toggled() {
            return this == ON ? OFF : ON;
        }

        /** The read model's word for this state: {@code checked}, {@code unchecked} or {@code mixed}. */
        public String word() {
            return word;
        }
    }

    private static final Shortcut SPACE = Shortcut.of(Key.SPACE);
    /** The box: {@link TreeView}'s check box, the same side and corner, so a tree's ticks and a form's match. */
    private static final Length BOX = Length.rem(0.95f);
    /** Not a step, for {@code TreeView.CHECK_CORNER}'s reason (docs/reference/theming.md §4): chosen by eye. */
    private static final Length BOX_CORNER = Length.rem(0.2f);

    private final Gui gui;
    private final Node row;
    private final Node box;
    private final IconView mark;
    private final WidgetName name;
    private volatile State state;
    private volatile Consumer<State> onChange = v -> { };
    /** The way back from each click, into the tree's history. */
    private final ValueUndo<State> undo;

    /** A box with no label, in {@code initial}. */
    public Check(Gui gui, State initial) {
        this(gui, "", initial);
    }

    /** A box labelled {@code label}, in {@code initial}. The label is part of what is clicked. */
    public Check(Gui gui, String label, State initial) {
        this.gui = gui;
        this.state = Objects.requireNonNull(initial, "initial");
        this.mark = IconView.of(gui, null).size(Length.rem(0.8f)).tint(Role.ACCENT);
        mark.node().hitInert(true);
        this.box = gui.row()
                .width(BOX).height(BOX)
                .corner(BOX_CORNER)
                .background(Role.WELL)
                .justify(LayoutEnums.Justify.CENTER)
                .alignItems(LayoutEnums.AlignItems.CENTER)
                .scroll(false, false)
                .hitInert(true)
                .children(mark.node());
        Node text = gui.text(label == null ? "" : label).textSize(Type.BODY.times(0.8125f)).wordWrap(false)
                .hitInert(true)
                .align(dev.vexelray.text.TextLayout.HAlign.LEFT, dev.vexelray.text.TextLayout.VAlign.MIDDLE)
                .visible(label != null && !label.isEmpty());
        this.row = gui.row().role("checkbox")
                .alignItems(LayoutEnums.AlignItems.CENTER)
                .gap(Length.rem(0.45f))
                .padding(Density.SMALL, Density.SMALL)
                .corner(Shape.MEDIUM)
                .scroll(false, false)
                .children(box, text);
        this.name = new WidgetName(gui, "check", row);
        gui.focusable(row, true);
        gui.cursor(row, CursorShape.POINTER);
        Seams.of(gui).onClick(row, this::click);
        // Space is a claim, not a key: claims do not auto-repeat, so a held Space is one click, not a stutter.
        Seams.of(gui).claim(row, SPACE, ClaimScope.FOCUSED, this::click);
        Seams.of(gui).onState(row, s -> paint(s == InteractionState.HOVER));
        paint(false);
        this.undo = new ValueUndo<>(gui, row, () -> state, this::set, false);
    }

    /** The node to place in a layout: the box and its label. */
    public Node node() {
        return row;
    }

    /** What the box says now. */
    public State state() {
        return state;
    }

    /** Whether the box is checked: {@link State#ON}, and not mixed. */
    public boolean checked() {
        return state == State.ON;
    }

    /**
     * Set the state programmatically, as the user would: publishes {@link #CHANGED} and is a step to undo. Mixed is
     * set this way (or by {@link #show}), never by a click.
     */
    public Check state(State value) {
        Objects.requireNonNull(value, "value");
        State was = state;
        if (was != value) {
            set(value);
            undo.edited(was, value);
        }
        return this;
    }

    /**
     * Show a state the box did not choose, <b>without</b> publishing {@link #CHANGED}: the model changed under it.
     * A sync is not an edit; see {@link Toggle#show}.
     */
    public Check show(State value) {
        this.state = Objects.requireNonNull(value, "value");
        paint(false);
        return this;
    }

    /**
     * Whether clicks are undoable: on by default. Off for a box that is not an edit.
     */
    public Check undoable(boolean undoable) {
        undo.enabled(undoable);
        return this;
    }

    /** Call this box {@code name} in its tree ("all"): its {@link #address()} is the tree's name and this. */
    public Check name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this box is on the bus: what its {@link Changed} carries. */
    public String address() {
        return name.address();
    }

    /**
     * The widget library's hook on a change: run as it is made, and as well as {@link #CHANGED} rather than instead.
     * Package-private, because an application hears a box by its message.
     */
    Check onChange(Consumer<State> handler) {
        this.onChange = handler == null ? v -> { } : handler;
        return this;
    }

    private void click() {
        state(state.toggled());
    }

    /** Change state, then say so. */
    private void set(State value) {
        this.state = value;
        paint(false);
        onChange.accept(value);
        gui.bus().publish(CHANGED, new Changed(name.address(), value));
    }

    private void paint(boolean hover) {
        State s = state;
        mark.icon(s.mark);
        mark.node().role("checkbox." + s.word());
        box.border(Shape.STROKE, s == State.OFF ? (hover ? Role.GRIP : Role.EDGE) : Role.ACCENT);
    }
}
