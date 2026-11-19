package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;

import java.util.HashMap;
import java.util.Map;

/**
 * A strip of small facts along the bottom of a window: {@code 16 items - 9 selected - 6.5 GB}.
 *
 * <h2>Slots are declared, and a slot's place never changes</h2>
 * Each fact has a key and a side, and exists from the moment it is declared whether or not it has anything to
 * say. Changing what a slot says is {@link #text}; it never adds, removes or reorders a node, so nothing on the
 * bar jumps when a count changes. That is the reason to have a widget rather than a text node with a string
 * built by the caller: joined into one string, the second fact moves every time the first one gains a digit.
 * {@link #minWidth} reserves room for a slot that is known to grow.
 *
 * <p>Like {@link Breadcrumb} this is a projection of state that already exists, and holds none of its own: the
 * application writes a whole snapshot's worth of slots when the model changes.
 *
 * <p>{@link #text} may be called from any thread — a prop written off the GUI thread is queued and applied by
 * the next drain.
 */
public final class StatusBar {

    /** The bar's sides: wide, so its first and last words clear a window's rounded corners. The bar's own. */
    private static final Length SIDES = Length.rem(1.25f);

    /** Which end of the bar a slot sits at. */
    public enum Side { LEFT, RIGHT }

    private final Gui gui;
    private final Node bar;
    private final Node left;
    private final Node right;
    private final Map<String, Node> slots = new HashMap<>();
    private volatile int face = 0;

    /** An empty bar. Declare slots with {@link #slot}. */
    public StatusBar(Gui gui) {
        this.gui = gui;
        this.left = gui.row().alignItems(AlignItems.CENTER).gap(Length.rem(1f)).scroll(false, false);
        this.right = gui.row().alignItems(AlignItems.CENTER).gap(Length.rem(1f)).scroll(false, false);
        Node spacer = gui.box().width(Length.grow(1f)).height(Length.FILL);
        this.bar = gui.row().role("status")
                .alignItems(AlignItems.CENTER)
                .padding(Length.ZERO, SIDES)
                .scroll(false, false)
                .children(left, spacer, right);
    }

    /** The node to place in a layout. Give it a height. */
    public Node node() {
        return bar;
    }

    /** The font face for every slot declared after this call. */
    public StatusBar font(int face) {
        this.face = face;
        return this;
    }

    /** Declare a slot. Slots on a side read in the order they were declared. */
    public synchronized StatusBar slot(String key, Side side, String initial) {
        if (slots.containsKey(key)) {
            throw new IllegalArgumentException("slot already declared: " + key);
        }
        Node text = gui.text(initial).font(face).role("statusitem")
                .textSize(Type.SMALL)
                .textColor(Role.DIM)
                .wordWrap(false);
        slots.put(key, text);
        (side == Side.LEFT ? left : right).append(text);
        return this;
    }

    /** The node behind a slot, or null — for a landmark, a test, or an agent to address. */
    public synchronized Node slot(String key) {
        return slots.get(key);
    }

    /** Reserve at least {@code width} for a slot that will grow, so the slots after it do not move. */
    public synchronized StatusBar minWidth(String key, Length width) {
        Node slot = slots.get(key);
        if (slot != null) {
            slot.width(width);
        }
        return this;
    }

    /** The slot {@link #following} says what has the keyboard in: its role and its name. */
    public static final String FOCUS = "focus";
    /** The slot {@link #following} says where the caret is in: line, column, and how much is selected. */
    public static final String CARET = "caret";

    /**
     * A bar fed from the semantic read model alone: {@link #FOCUS} on the left says what has the keyboard
     * ({@code textfield · Search}), {@link #CARET} on the right where its caret is ({@code Ln 3, Col 14 (5 selected)})
     * when it is editable text. More slots may be declared on it and written by the application as on any bar.
     *
     * <p><b>Built to answer whether the read model could have supplied a status bar</b> (todo.md §4.6), and this is
     * all of what it could: what a node is, its focus and its caret. The facts a status bar is usually for are not in
     * the model, so they stay the application's to write: how many items a list or a table holds (a virtualised body
     * has nodes for the rows on screen and says nothing of the rest, todo.md §4.9) and how many are selected (no node
     * says it is selected); a control's value (a slider's position, a switch's state, a chip's pressed); and how far a
     * job has got. Each is state the widget holds and publishes on the bus, not something a node is.
     */
    public static StatusBar following(Gui gui) {
        StatusBar bar = new StatusBar(gui)
                .slot(FOCUS, Side.LEFT, "")
                .slot(CARET, Side.RIGHT, "")
                .minWidth(CARET, Length.rem(9f));
        Seams.of(gui).semantics().onCommit(v -> bar.follow(v.value()));
        return bar;
    }

    /** What {@link #following} last wrote, so a snapshot that changes neither writes nothing. Guarded by this. */
    private String focusSaid = "";
    private String caretSaid = "";

    private synchronized void follow(SemanticSnapshot snapshot) {
        SemanticNode focused = SemanticNode.ABSENT;
        for (SemanticNode n : snapshot.nodes().values()) {
            if (n.focused()) {
                focused = n;
                break;
            }
        }
        String what = focused == SemanticNode.ABSENT ? ""
                : focused.role().isEmpty() ? focused.name()
                : focused.name().isEmpty() ? focused.role()
                : focused.role() + " · " + focused.name();
        String where = focused.editable() && focused.caret() >= 0 && focused.text() != null
                ? caret(focused.text(), focused.caret(), focused.selectStart(), focused.selectEnd()) : "";
        if (!what.equals(focusSaid)) {
            focusSaid = what;
            text(FOCUS, what);
        }
        if (!where.equals(caretSaid)) {
            caretSaid = where;
            text(CARET, where);
        }
    }

    /** {@code Ln 3, Col 14}, and {@code (5 selected)} after it while there is a selection; both counted from 1. */
    static String caret(String text, int caret, int selectStart, int selectEnd) {
        int at = Math.min(caret, text.length());
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < at; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        String s = "Ln " + line + ", Col " + (at - lineStart + 1);
        int selected = selectStart < 0 || selectEnd < 0 ? 0 : Math.abs(selectEnd - selectStart);
        return selected == 0 ? s : s + " (" + selected + " selected)";
    }

    /** Say something in a slot. An undeclared key is ignored: a status line is never worth an exception. */
    public synchronized StatusBar text(String key, String value) {
        Node slot = slots.get(key);
        if (slot != null) {
            slot.text(value);
        }
        return this;
    }
}
