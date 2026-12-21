package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.spi.Seams;
import sibarum.atchung.Topic;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.drop.DragState;
import dev.vexelray.gui.core.drop.DragWatch;
import dev.vexelray.gui.core.drop.Drop;
import dev.vexelray.gui.core.drop.DropEffect;
import dev.vexelray.gui.core.drop.Payload;
import dev.vexelray.gui.core.drop.PayloadType;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.KeyEvent;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.scroll.Scrollbar;
import dev.vexelray.gui.scroll.Scrollbars;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Subscription;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A list whose retained tree holds <b>viewport-many rows however long the list is</b>. The invariant, and the
 * reason this is a component rather than a column an application fills: a hundred thousand items must cost a
 * screenful of nodes, and everything that addresses a row — selection, the keyboard, revealing one — has to keep
 * working for the rows that consequently do not exist.
 *
 * <h2>How the window is kept</h2>
 * Three children, always in this order: a top spacer, the realized rows, a bottom spacer. The spacers stand in for
 * the rows above and below the window, so the scroller's content height is the full list's from the first frame —
 * the scrollbar is the right size and the right place before anything has been built, and scrolling to the end
 * does not walk the list into existence.
 *
 * <p>The window itself is recomputed from the layout read-model ({@code Gui.layout()}), which publishes this
 * node's own scroll offset and viewport height each frame. Rows that stay in the window are <b>kept</b>, not
 * rebuilt: a scroll of one row builds one row. That is what keeps a drag of the scrollbar from being a rebuild
 * per frame.
 *
 * <h2>Row height is uniform, and stated in rem</h2>
 * Uniform, because mapping a scroll offset to an index without measuring is what makes the window O(1) rather
 * than a walk of the items. In rem, because the spacers need <i>n</i> times a row and nothing in this framework
 * multiplies a {@link Length} — the same reason {@link Relief} is a ladder of rungs. A row therefore scales with
 * the root em, zoom and density like everything else, and the arithmetic stays on the ratio.
 *
 * <h2>Selection</h2>
 * A {@link SelectionModel} — the same one a tree or a table uses, which is the point of it being a type. The list
 * translates gestures into its three operations and nothing more: a click is {@code at}, Ctrl-click is
 * {@code toggle}, Shift-click and Shift+Arrow are {@code extendTo}. Nothing here decides what a range <i>is</i>.
 *
 * {@snippet :
 * ListView<String> list = new ListView<>(gui, 2.0f, (g, item) -> g.text(item));
 * list.items(names);
 * list.name("names");
 * panel.append(list.node());
 * gui.mailbox(ListView.SELECTED, list.address(), sel -> status.text(sel.chosen().size() + " selected"));
 * }
 *
 * <p>What the user does is a message carrying the list's {@link #address() address}: the selection on
 * {@link #SELECTED}, a row clicked on {@link #CLICKED} (after the click has been applied to the selection), and a row
 * activated on {@link #ACTIVATED} (vexelray-framework's {@code docs/threading.md}, T3.8).
 *
 * @param <T> the item type
 */
public final class ListView<T> implements AutoCloseable {

    /** What is selected, whenever it changes. The last in a frame. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Selected> SELECTED =
            Addressed.state(Selected.class, Selected::list);

    /** A row clicked, after the click has changed the selection. Every one, in order. */
    public static final Topic<Clicked> CLICKED = Addressed.edge(Clicked.class);

    /** A row activated: double-clicked, or Enter on a selection of one. Every one, in order. */
    public static final Topic<Activated> ACTIVATED = Addressed.edge(Activated.class);

    /**
     * Something dropped on a {@link #droppable} list: on a row, or on the list itself. The list changes nothing for
     * it; what landing means is the application's. Every one, in order.
     */
    public static final Topic<Landed> LANDED = Addressed.edge(Landed.class);

    /**
     * One of the list's {@link #action actions} chosen from a row's menu, with the row's item. The list does nothing else
     * for it. Every one, in order.
     */
    public static final Topic<Chosen> CHOSEN = Addressed.edge(Chosen.class);

    /**
     * The user chose the {@link MenuAction} {@code action} from the menu of {@code item} in the list at {@code at}:
     * what {@link #CHOSEN} carries, addressed to the list. A type of the list's own, so it names one channel
     * (vexelray-framework's threading.md, T4.1).
     *
     * @param at     the list's address
     * @param action the action's id
     * @param item   the row's item
     */
    public record Chosen(String at, String action, Object item) implements dev.vexelray.gui.core.Addressed {
        public Chosen {
            java.util.Objects.requireNonNull(at, "at");
            java.util.Objects.requireNonNull(action, "action");
            java.util.Objects.requireNonNull(item, "item");
        }

        @Override
        public Object address() {
            return at;
        }
    }

    /**
     * {@code held}, the payload, was dropped with {@code effect} (the declared one, or what the keys held made it) on
     * the row of the list at {@code list} showing {@code onto}, or on the list itself when {@code onto} is null: below
     * the last row. A row whose item cannot take
     * it is the application's to treat as the list, the way a file dropped on a file in an explorer pane lands in the
     * folder the pane shows (transfer.md §4).
     */
    public record Landed(String list, Object held, Object onto, DropEffect effect) implements Addressed {
        @Override
        public Object address() {
            return list;
        }
    }

    /** The list at {@code list} has {@code chosen} selected. */
    public record Selected(String list, Set<Object> chosen) implements Addressed {
        public Selected {
            chosen = Set.copyOf(chosen);
        }

        @Override
        public Object address() {
            return list;
        }
    }

    /** A row of the list at {@code list}, showing {@code item}, was clicked. */
    public record Clicked(String list, Object item) implements Addressed {
        @Override
        public Object address() {
            return list;
        }
    }

    /** A row of the list at {@code list}, showing {@code item}, was activated. */
    public record Activated(String list, Object item) implements Addressed {
        @Override
        public Object address() {
            return list;
        }
    }

    /** Rows kept beyond each edge of the viewport, so a scroll of a few pixels does not build anything. */
    private static final int OVERSCAN = 2;

    private static final Shortcut SELECT_ALL = Shortcut.of(Key.A, Modifier.CONTROL);

    /** The carried label's fill where releasing would place it, and where it would not: barely see-through. */
    private static final Paint CARRY_ACCEPTS = Role.ACTION.alpha(0.92f);
    private static final Paint CARRY_REFUSES = Role.DANGER.alpha(0.92f);

    private final Gui gui;
    /** Draws the contents of one row. The row's box, its height and its selected look are the list's business. */
    private final Face<T> builder;
    private final float rowRem;
    private final SelectionModel<T> selection;

    /** The Scroller's node: the list's box, view and offset, and where drags start and land. */
    private final Node root;
    /** What the Scroller moves: the spacers and the realized rows between them. */
    private final Node content;
    /** The Scroller and its bar. */
    private final Scrollbars scrolling;
    /** What is placed in a layout: the list and its bar. */
    private final Node box;
    private final Node spacerTop;
    private final Node spacerBottom;
    private final List<Subscription> subs = new ArrayList<>();

    private final List<T> items = new ArrayList<>();

    /** The realized window: {@code rows.get(i)} shows {@code items.get(windowStart + i)}. */
    private final List<Node> rows = new ArrayList<>();
    private int windowStart;

    /** The row box currently showing an item, for restyling on selection change without rebuilding. */
    private final Map<T, Node> shown = new HashMap<>();

    private volatile Consumer<T> onRowClicked = t -> { };
    private final WidgetName name;
    /** What is on every row's menu, in the order declared. A list with none has no menu, and a right click on it selects nothing. */
    private final MenuActions actions = new MenuActions();

    /** Rows that are marked without being selected, and how selected and marked rows look. See {@link #marks}. */
    private volatile Set<Object> marked = Set.of();
    private volatile Role selectedLook = Role.SELECTION;
    private volatile Role markedLook = Role.HIGHLIGHT;

    /** Whether a plain click flips a row's membership instead of replacing the selection. See {@link #clickToggles}. */
    private volatile boolean clickToggles;

    /** Whether this list has ever had a published layout — what distinguishes "not yet" from "hidden". */
    private boolean laidOut;

    /** Whether the list is somewhere a user could see it. See {@link #showing}. */
    private volatile boolean showing = true;

    /** What this list and its rows call themselves in the semantic read-model. See {@link #roles}. */
    private String containerRole = "list";
    private String itemRole = "listitem";

    /** The drag subscription, opened by droppable() and closed with the list. */
    private Subscription dropSub;
    /** Whether a drop indicator is painted on the list now. */
    private volatile boolean painting;
    /** The label that rides with the pointer while rows are carried; built at the first carry. Guarded by this. */
    private Node carried;
    /** What the carried label last showed, and where: written only when it changes. Guarded by this. */
    private Object carriedAs;

    public ListView(Gui gui, float rowRem, Face<T> builder) {
        this(gui, rowRem, builder, SelectionModel.range());
    }

    public ListView(Gui gui, float rowRem, Face<T> builder, SelectionModel<T> selection) {
        this.gui = Objects.requireNonNull(gui, "gui");
        this.builder = Objects.requireNonNull(builder, "builder");
        this.selection = Objects.requireNonNull(selection, "selection");
        if (rowRem <= 0f) {
            throw new IllegalArgumentException("row height must be positive: " + rowRem);
        }
        this.rowRem = rowRem;

        // Rows are realized and dropped as the user scrolls, and the spacers shift the rest: none of it may fade or
        // slide under a window-wide motion.
        this.content = gui.column().width(Length.FILL).childMotion(false);
        // The rows scroll in a Scroller with a bar beside it. The Scroller's node is the list's geometry — the box
        // that stays put, its view and offset, where a drag starts and lands, the drop overlay — which is what the
        // old scrolling column was; the rows go in the content it moves. The list's identity — its role, its keys,
        // its focus — is what an application places and focuses: the box with the bar.
        this.scrolling = Scrollbars.vertical(gui, content);
        this.root = scrolling.scroller().node();
        // The count rides on the node that says what the list is: an empty list is a list of none, said rather than
        // left for a reader to infer from there being no rows, which is also what a list scrolled far enough says.
        this.box = scrolling.node().role(containerRole).itemCount(0).width(Length.FILL).height(Length.FILL)
                .background(Role.WELL);
        this.spacerTop = gui.box().width(Length.FILL).height(Length.ZERO);
        this.spacerBottom = gui.box().width(Length.FILL).height(Length.ZERO);
        content.children(spacerTop, spacerBottom);

        // The window follows the scroll offset, which the read-model republishes on every changed frame. This is
        // the whole of the virtualisation trigger: no polling, and no frame callback of our own.
        subs.add(Seams.of(gui).layout().onCommit(snapshot -> update()));
        this.name = new WidgetName(gui, "list", box);
        selection.onChange(sel -> {
            restyleAll();
            gui.bus().publish(SELECTED, new Selected(name.address(), Set.copyOf(sel)));
        });
        selection.onLeadChange(lead -> restyleAll());

        // One tab stop for the whole list, as a tree is: registering the key stage is what makes the root
        // focusable, and rows are pointer targets rather than tab stops.
        Seams.of(gui).onKey(box, this::onKey);
        Seams.of(gui).claim(box, SELECT_ALL, ClaimScope.FOCUSED, () -> selection.all(order()));
    }

    /** The node to place in a layout: the list, with its scrollbar beside it. */
    public Node node() {
        return box;
    }

    /** The box the rows are seen through: the Scroller's node, narrower than {@link #node()} by the bar. */
    Node view() {
        return root;
    }

    /**
     * What this list and its rows are called in the semantic read-model — {@code list} and {@code listitem}
     * unless something composing it says otherwise.
     *
     * <p>This exists because a {@link Table}'s body <em>is</em> one of these and is not a list: its rows are
     * rows, and an agent told they are list items has been told the wrong thing about the one structure it
     * came here to address. The alternative was for the composing widget to declare a second role over the
     * top, which is two nodes claiming to be the same row — so the list takes the words it uses as an
     * argument instead, and there is still exactly one declaration per node.
     *
     * <p>Set it before the items: rows already realized keep the role they were built with, and this rebuilds
     * the window rather than pretending otherwise.
     */
    public ListView<T> roles(String container, String item) {
        this.containerRole = Objects.requireNonNull(container, "container");
        this.itemRole = Objects.requireNonNull(item, "item");
        box.role(container);
        synchronized (this) {
            clearWindow();
        }
        update();
        return this;
    }

    /** What is selected — wire handlers to it, or hand it a mode at construction. */
    public SelectionModel<T> selection() {
        return selection;
    }

    /**
     * What a <b>plain</b> click on a row means: replace the selection (the default), or flip that row's membership.
     *
     * <p>This is the difference between an explorer pane and a tick list, and it is a real one rather than a
     * preference. In a pane, clicking a file and getting the previous one <em>as well</em> would be wrong, so a
     * plain click replaces and Ctrl is how you add. In a list whose whole purpose is to build a set — the options
     * inside a multi-select drop-down — requiring Ctrl for the ordinary case means the ordinary case silently
     * throws away everything ticked so far. Ctrl-click and Shift-click are unaffected either way.
     *
     * <p>Nothing here checks the mode: {@code toggle} already degrades to {@code at} where only one item may be
     * held, so a single-select list told to toggle behaves exactly as one told to replace.
     */
    public ListView<T> clickToggles(boolean toggles) {
        this.clickToggles = toggles;
        return this;
    }

    /**
     * Rows that are <b>marked</b>: wearing a fill of their own without being selected.
     *
     * <p>A mark is a fact about a row that is not a choice — a search hit, a file a suggestion would reach, a row
     * that differs from the other folder — and it exists because the alternative is to make it a selection, which
     * is a claim about what the user chose. A preview that <em>is</em> the selection cannot be ignored for free:
     * the user who wanted only the file they clicked has to undo it. The marks are told as data, the whole set each
     * time they change, rather than asked of a predicate: a predicate is asked on every paint, in the frame, and reads
     * whatever it captured (vexelray-framework's threading.md, T7.2). A row realized by a later scroll wears what the
     * set says, as the rows already on screen do.
     *
     * <p>Selected outranks marked.
     */
    public ListView<T> marks(java.util.Collection<? extends T> marked) {
        this.marked = marked == null ? Set.of() : Set.copyOf(marked);
        restyleAll();
        return this;
    }

    /**
     * What a selected row and a marked row look like, as roles — {@code SELECTION} and {@code HIGHLIGHT} unless
     * an application says otherwise. A role rather than a colour, so a look change stays an edit to the theme.
     */
    public ListView<T> looks(Role selected, Role marked) {
        this.selectedLook = selected == null ? Role.SELECTION : selected;
        this.markedLook = marked == null ? Role.HIGHLIGHT : marked;
        restyleAll();
        return this;
    }

    /**
     * Whether the list is somewhere a user could see it. A list that is not holds <b>no rows at all</b>.
     *
     * <p>Hiding is usually detected rather than declared: a list that has been laid out and then loses its
     * layout has been put away, and this class notices. The case it cannot notice is a list that has
     * <em>never</em> been laid out, because "hidden since birth" and "waiting for its first frame" are the same
     * absence, and the first-frame fallback below deliberately guesses in favour of the second — it bounds the
     * window by the application's own height so the list arrives full rather than empty.
     *
     * <p>That guess is wrong exactly once: for a list built inside something that starts hidden and is not even
     * attached yet — the popup of a shut {@link Select} is the case that found this. Left alone it would build a
     * screenful of rows behind a closed drop-down, which is the one thing this class exists not to do. The owner
     * is the only party that knows, so the owner says.
     */
    public ListView<T> showing(boolean showing) {
        boolean was = this.showing;
        this.showing = showing;
        if (was != showing) {
            update();
        }
        return this;
    }

    /** The items, in order. Replaces what was there; the selection keeps whatever survives. */
    public ListView<T> items(List<T> items) {
        Objects.requireNonNull(items, "items");
        synchronized (this) {
            this.items.clear();
            this.items.addAll(items);
            // Rows are rebuilt against the new items rather than reused: a row's position no longer implies its
            // item, and reusing by position is precisely how a list comes to show the wrong row's contents.
            clearWindow();
            // The list's count, not the window's: the one fact about a virtualised list a reader cannot get by
            // counting what is in the tree (semantic-read-model.md §8). Written under the lock with the items, so a
            // count and the rows built against it never come from two different lists.
            box.itemCount(this.items.size());
        }
        selection.retainAll(items);
        update();
        return this;
    }

    /** How many items the list holds — not how many rows exist, which is the point of the type. */
    public synchronized int count() {
        return items.size();
    }

    /** The rows that currently exist. For tests and tools: an application has no reason to care. */
    public synchronized int realizedRows() {
        return rows.size();
    }

    /**
     * The row box showing {@code item}, or null when it has none — which is the ordinary case for an item outside
     * the window, and the thing every other API here has to keep working in spite of.
     */
    public synchronized Node rowNode(T item) {
        return shown.get(item);
    }

    /**
     * The items that currently have a row, as a snapshot. For anything that hangs state off a realized row and
     * therefore has to drop it when the row goes — a table keeping its cells, say. Prune against this rather than
     * asking to be notified: the set is a window's worth, so re-deriving is cheaper than a subscription and cannot
     * drift from what actually exists.
     */
    public synchronized Set<T> realizedItems() {
        return Set.copyOf(shown.keySet());
    }

    /** Call this list {@code name} in its tree ("files"): its {@link #address()} is the tree's name and this. */
    public ListView<T> name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this list is on the bus: what its messages carry. */
    public String address() {
        return name.address();
    }

    /** A row activated. */
    private void activated(T item) {
        gui.bus().publish(ACTIVATED, new Activated(name.address(), item));
    }

    /** A row clicked: the hook, then the message. */
    private void clicked(T item) {
        onRowClicked.accept(item);
        gui.bus().publish(CLICKED, new Clicked(name.address(), item));
    }

    /**
     * The widget library's hook on a row clicked, for a widget built from a list (a drop-down): run <b>after</b> the
     * click has been applied to the selection, and as well as {@link #CLICKED} rather than instead. Package-private,
     * because an application hears a list by its messages.
     */
    ListView<T> onRowClicked(Consumer<T> handler) {
        this.onRowClicked = handler == null ? t -> { } : handler;
        return this;
    }

    /**
     * Put {@code action} on every row's menu, in the order actions are declared, as a tree does. Choosing it publishes
     * {@link Chosen} on {@link #CHOSEN} with the row's item; nothing of the application's runs at the right click
     * (vexelray-framework's threading.md, T7.5). A list with no actions has no menu.
     *
     * <p><b>The right click selects first</b>, the convention every explorer follows, so the menu's commands visibly
     * have a subject: an unselected row becomes the selection, as a plain click would make it. A row that is already
     * selected leaves the selection alone, so a menu opened on one of several selected rows is about all of them:
     * the selection was published on {@link #SELECTED} before the menu opened, and whoever hears the choice knows
     * which case it is from that.
     *
     * @throws IllegalArgumentException when another action already has the id
     */
    public ListView<T> action(MenuAction action) {
        actions.add(action);
        ContextMenu.presentOn(gui);   // installs a presenter on the tree if there is none, so the menu is shown
        return this;
    }

    // ------------------------------------------------------------------ transfer

    /**
     * Let rows be dragged out of this list, offered as {@code type}: the whole selection, in the order shown, when
     * the row grabbed is part of it, and otherwise that row alone, which becomes the selection — the same thing a
     * click would do, so the menu and the keyboard agree with what the pointer just picked up.
     *
     * <p>The type is the caller's rather than the list's own, unlike {@code TreeView.itemType}: two lists of the same
     * things are the ordinary case here (two folders side by side), and a type both are told about is the one way
     * they can accept one another's rows without either knowing the other exists.
     *
     * <p>A press becomes a drag only once it has travelled far enough and been held long enough, so an ordinary click
     * still selects. What rides with the pointer is the list's: a label saying what is held, from {@code label},
     * coloured by whether releasing would place it (transfer.md §0).
     */
    public ListView<T> draggable(PayloadType<List<T>> type, Function<List<T>, String> label) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(label, "label");
        Seams.of(gui).onDragSource(root, (x, y) -> {
            T from = itemAt(x, y);
            if (from == null) {
                return null;   // the space below the last row is somewhere to drop, not something to pick up
            }
            if (!selection.isSelected(from)) {
                selection.at(from);
                clicked(from);
                return Payload.of(type, List.of(from));
            }
            List<T> held = new ArrayList<>();
            synchronized (this) {
                for (T item : items) {
                    if (selection.isSelected(item)) {
                        held.add(item);
                    }
                }
            }
            return Payload.of(type, List.copyOf(held));
        });
        // Watched rather than read from the published drag, because it follows the pointer and the published drag
        // is a frame behind it (transfer.md §12.3).
        Seams.of(gui).watchDrag(root, new DragWatch() {
            @Override
            public void moved(DragState now) {
                carry(now, type, label);
            }

            @Override
            public void ended(DragState last, DropEffect performed) {
                carry(DragState.NONE, type, label);
            }
        });
        return this;
    }

    /**
     * Let something dragged as {@code type} be dropped on this list, meaning {@code effect}: on a row, or below the
     * last one on the list itself. Every point in the list resolves, so there is no crack between two rows where a
     * drop silently fails. Which drops are offered is declared here, by type, and decided in the frame; what landing
     * means is the application's, told on {@link #LANDED} (vexelray-framework's threading.md, T7.5).
     *
     * <p>A copy or a move follows the keys held, as a desktop's file drop does ({@link DropEffect#byKeys}): Control
     * copies and Shift moves, shown before the release, and {@link Landed#effect} is what the drop became. So an
     * application reads the effect it is told rather than the one it declared.
     */
    public <P> ListView<T> droppable(PayloadType<P> type, DropEffect effect) {
        Objects.requireNonNull(type, "type");
        if (!effect.accepts()) {
            throw new IllegalArgumentException("a drop has an effect: " + effect);
        }
        Seams.of(gui).onDrop(root, (payload, x, y) -> payload.as(type)
                .map(held -> resolve(held, effect, x, y))
                .orElse(Drop.NONE));
        synchronized (this) {
            if (dropSub == null) {
                dropSub = Seams.of(gui).drag().onCommit(v -> showDrop(v.value()));
                subs.add(dropSub);
            }
        }
        return this;
    }

    /** Which row the pointer is over, or the list below the last one: where the drop is shown, and what it says. */
    private Drop resolve(Object held, DropEffect effect, float x, float y) {
        T onto = itemAt(x, y);
        Node row = onto == null ? null : rowNode(onto);
        Rect at = (row == null ? root : row).layout().rect();
        if (at == null) {
            return Drop.NONE;
        }
        Object on = row == null ? null : onto;
        DropEffect chosen = effect.byKeys(Seams.of(gui).modifiers().value());
        return new Drop(chosen, at, () -> gui.bus().publish(LANDED, new Landed(name.address(), held, on, chosen)));
    }

    /**
     * The item whose row the pointer is over, or null below the last row or outside the list. The row is the last
     * one whose top the pointer has reached, not the one whose rect contains it, so a sub-pixel gap between two
     * rows is never a place a drop silently fails (transfer.md §4).
     */
    private T itemAt(float x, float y) {
        Rect box = root.layout().rect();
        if (box == null || x < box.x() || x >= box.x() + box.w() || y < box.y() || y >= box.y() + box.h()) {
            return null;
        }
        synchronized (this) {
            T found = null;
            Rect foundAt = null;
            for (int i = 0; i < rows.size(); i++) {
                Rect r = rows.get(i).layout().rect();
                if (r == null || r.h() <= 0f) {
                    continue;
                }
                if (y < r.y()) {
                    break;
                }
                found = items.get(windowStart + i);
                foundAt = r;
            }
            return foundAt != null && y < foundAt.y() + foundAt.h() ? found : null;
        }
    }

    /**
     * Paint, move or clear the drop indicator. Guarded by whether anything is painted, because a drag over some other
     * widget still commits a state on every move, and clearing an overlay that is not there is a mutation per frame.
     */
    private void showDrop(DragState drag) {
        Rect box = root.layout().rect();
        boolean mine = drag.accepts() && box != null
                && drag.x() >= box.x() && drag.x() < box.x() + box.w()
                && drag.y() >= box.y() && drag.y() < box.y() + box.h();
        if (!mine) {
            if (painting) {
                painting = false;
                root.overlay(null);
            }
            return;
        }
        Rect at = drag.indicator();
        // In the node's own frame: a Picture is drawn in the box it is attached to. A ring around the whole list is
        // pulled in by its stroke, or half of it would be clipped by the list's own edge.
        Rect local = at.equals(box)
                ? new Rect(1f, 1f, Math.max(0f, at.w() - 2f), Math.max(0f, at.h() - 2f))
                : new Rect(at.x() - box.x(), at.y() - box.y(), at.w(), at.h());
        painting = true;
        root.overlay(DropIndicator.of(Role.ACCENT).paint(local, drag.effect()));
    }

    /**
     * Show, move or put away the label riding with the pointer while this list's rows are carried, wherever they are
     * carried: beside the hotspot, so it never hides what the pointer aims at; floating last on the root and
     * hit-inert, so it is over everything and a target for nothing. Accent while releasing would place it, danger
     * where it would not. {@code TreeView}'s carry, for a list.
     */
    private void carry(DragState drag, PayloadType<List<T>> type, Function<List<T>, String> label) {
        List<T> held = drag.active() ? drag.payload().as(type).orElse(null) : null;
        Node shownLabel;
        synchronized (this) {
            if (held == null && carried == null) {
                return;
            }
            if (carried == null) {
                carried = gui.text("").width(Length.AUTO).height(Length.rem(2))
                        .padding(Length.ZERO, Density.ROW_INSET).corner(Shape.MEDIUM)
                        .textSize(Type.BODY.times(0.9375f)).align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE)
                        .lit(Finish.LIT).elevation(gui.theme().elevation(Relief.FLOATING))
                        .hitInert(true).visible(false);
                gui.root().append(carried);
            }
            shownLabel = carried;
        }
        // Told every frame of a drag, moved or not; a write that changes nothing would still owe a frame, and that
        // frame another, so the window would never be idle while anything was carried.
        String text = held == null ? null : label.apply(held);
        Object now = held == null ? null : List.of(text, drag.x(), drag.y(), drag.accepts());
        synchronized (this) {
            if (Objects.equals(now, carriedAs)) {
                return;
            }
            carriedAs = now;
        }
        if (held == null) {
            shownLabel.visible(false);
            return;
        }
        float dpi = Math.max(0.0001f, Seams.of(gui).dpi().value());
        shownLabel.text(text).visible(true)
                .floatAt(Length.dp(drag.x() / dpi + 14f), Length.dp(drag.y() / dpi + 12f))
                .background(drag.accepts() ? CARRY_ACCEPTS : CARRY_REFUSES)
                .textColor(drag.accepts() ? Role.ON_ACTION : Role.ON_DANGER);
    }

    /**
     * Scroll {@code item} into view, building its row if it does not have one.
     *
     * <p><b>This is the half an application gets wrong,</b> and the reason it cannot be left to one: an item
     * outside the window has no node, so there is nothing to scroll to and nothing to select. The list realizes
     * the window around the item first — which is geometrically consistent whatever the scroll offset is, because
     * the spacers put the row exactly where its index says — and only then asks the row to scroll itself in. The
     * next frame's read-model recomputes the window from where the scroller actually landed.
     *
     * <p>A landmark <em>inside</em> an unrealized row is a different matter and deliberately not solved here: it
     * does not exist, so {@code Gui.navigate} cannot resolve it and no {@code Reveal} on this node would ever be
     * consulted (see {@code Reveal}'s own scope — a container whose hidden children have no nodes at all declares
     * nothing). Reaching one means asking the list for the item first.
     */
    public ListView<T> reveal(T item) {
        Node row;
        synchronized (this) {
            int index = items.indexOf(item);
            if (index < 0) {
                return this;
            }
            realize(Math.max(0, index - OVERSCAN), Math.min(items.size() - 1, index + OVERSCAN));
            row = rows.get(index - windowStart);
        }
        row.scrollIntoView();
        return this;
    }

    /**
     * The order a range runs along: the items as they stand. Read live, so a range is never computed on stale.
     *
     * <p>Public because {@link SelectionModel}'s range operations take one, so anything wiring a gesture of its
     * own — a select-all button, a command that extends the selection — needs <em>this</em> order rather than a
     * list of its own that a sort may since have reordered.
     */
    public SelectionModel.Order<T> order() {
        return SelectionModel.Order.of(items);
    }

    // ------------------------------------------------------------------ the window

    /** The height of one row in pixels, at the current basis — what turns a scroll offset into an index. */
    private float rowPx() {
        return Length.rem(rowRem).scalarPx(
                new dev.vexelray.gui.core.layout.LayoutContext(
                        Seams.of(gui).rootEmPx(), Seams.of(gui).zoom().value(), Seams.of(gui).dpi().value(),
                        Seams.of(gui).viewport().value().width(), Seams.of(gui).viewport().value().height()),
                0f);
    }

    /**
     * Recompute the window from where the scroller is, and realize it. Called on every published layout, so it
     * must be cheap when nothing moved — which it is: an unchanged window realizes nothing.
     */
    private void update() {
        int first;
        int last;
        synchronized (this) {
            if (items.isEmpty()) {
                clearWindow();
                sizeSpacers();
                return;
            }
            float rowPx = rowPx();
            NodeLayout l = root.layout();
            // A list nobody can see holds no rows. "Cannot be seen" and "has not been laid out yet" arrive as the
            // same absence — no published layout — so the flag is what tells them apart: before the first layout
            // this is a list waiting for its first frame, and after it, one that has been hidden (a tab page put
            // away, a drop-down shut) or scrolled entirely out of an ancestor. Without the distinction a hidden
            // list falls through to the viewport fallback below and holds a screenful of rows it cannot show,
            // which is the one thing this class exists not to do.
            if (!showing || (laidOut && (!l.present() || l.clippedAway()))) {
                clearWindow();
                sizeSpacers();
                return;
            }
            laidOut |= l.present();
            // Before the first layout the list's own viewport is unknown, and the window it will need cannot be
            // larger than the one the whole application is drawn in. Bounding by that fills the first frame with
            // rows rather than with nothing, and the real viewport replaces it a frame later.
            float viewH = l.present() && l.viewH() > 0f ? l.viewH() : Seams.of(gui).viewport().value().height();
            float scrollY = l.present() ? l.scrollY() : 0f;

            int visible = (int) Math.ceil(viewH / rowPx) + 1;
            first = Math.max(0, (int) Math.floor(scrollY / rowPx) - OVERSCAN);
            last = Math.min(items.size() - 1, first + visible + 2 * OVERSCAN);
            realize(first, last);
        }
    }

    /**
     * Make the window exactly {@code [first, last]}, keeping every row already in it. The overlap is why a scroll
     * builds a row rather than a screenful; when there is none, this degenerates to a rebuild, which is correct
     * for a jump.
     */
    private void realize(int first, int last) {
        if (!rows.isEmpty() && windowStart == first && windowStart + rows.size() - 1 == last) {
            return;
        }
        int oldFirst = windowStart;
        int oldLast = windowStart + rows.size() - 1;
        if (rows.isEmpty() || last < oldFirst || first > oldLast) {
            clearWindow();                       // no overlap: a jump, not a scroll
        } else {
            for (int i = oldFirst; i < first; i++) {
                dropRow(0);                      // scrolled down: shed the rows above
            }
            for (int i = oldLast; i > last; i--) {
                dropRow(rows.size() - 1);        // scrolled up: shed the rows below
            }
            windowStart = Math.max(oldFirst, first);
        }
        if (rows.isEmpty()) {
            windowStart = first;
        }
        for (int i = windowStart - 1; i >= first; i--) {
            rows.add(0, buildRow(i, 1));         // after the top spacer
            windowStart = i;
        }
        for (int i = windowStart + rows.size(); i <= last; i++) {
            rows.add(buildRow(i, 1 + rows.size()));
        }
        sizeSpacers();
    }

    /** Build the row for {@code index} and put it at {@code at} among the content's children. */
    private Node buildRow(int index, int at) {
        T item = items.get(index);
        // Not a scroller: overflow scrolling is on by default, and a row that scrolled would draw a scrollbar
        // over its own contents the moment they were too wide for it.
        Node row = gui.box().width(Length.FILL).height(Length.rem(rowRem)).scroll(false, false);
        paint(item, row);
        // The role goes on what the application built, not on the box around it. Both are "the row" — this one
        // carries the click and the selected look, that one carries the contents — and only one of them can be
        // declared without the other becoming a second, anonymous row in the tree. The contents win, because a
        // node's accessible name is derived from the text below it and the wrapper is one level too far up:
        // declared here, every row in a table reads as `row "3 item-00023 binary"` instead of `row ""`.
        // Its index goes on the same node, for the same reason: it is the row a reader addresses. Written once, at
        // build, and true for as long as the row lives, because a row outlives nothing that moves its item — a scroll
        // keeps it at the same index, and a sort, an insert or any other new list goes through items(), which drops
        // every row and builds them again against the new positions (semantic-read-model.md §8).
        // A press on a row's button is the row's item chosen, announced as the menu's lines are.
        Nodes nodes = new Nodes(gui, "list", action -> gui.bus().publish(CHOSEN, new Chosen(name.address(), action, item)));
        row.append(builder.build(nodes, item).role(itemRole).itemIndex(index));
        Seams.of(gui).onClick(row, e -> onRowClick(item, e));
        // The second click has already selected the row, so this activates what a click just chose.
        Seams.of(gui).onDoubleClick(row, () -> activated(item));
        Seams.of(gui).onContextClick(row, e -> onRowContextClick(item));
        Seams.of(gui).onContextMenu(row, menu -> actions.offer(menu, gui, CHOSEN, Chosen::new, name.address(), item,
                Set.of(), Set.of(), () -> { }));
        Seams.of(gui).onState(row, state -> row.background(look(item).at(state)));
        content.insert(row, at);
        shown.put(item, row);
        return row;
    }

    private void dropRow(int at) {
        Node row = rows.remove(at);
        shown.values().remove(row);
        gui.releaseNode(row);
        row.remove();
    }

    private void clearWindow() {
        while (!rows.isEmpty()) {
            dropRow(rows.size() - 1);
        }
        windowStart = 0;
    }

    /** The spacers stand in for the rows that do not exist, so the scrollbar never learns the window's size. */
    private void sizeSpacers() {
        int above = windowStart;
        int below = Math.max(0, items.size() - (windowStart + rows.size()));
        spacerTop.height(Length.rem(rowRem * above));
        spacerBottom.height(Length.rem(rowRem * below));
    }

    // ------------------------------------------------------------------ selection, as gestures

    /** A click is one of the operations; which one is what the modifiers say — and what a plain one means. */
    private void onRowClick(T item, ClickEvent e) {
        if (e.has(Modifier.SHIFT)) {
            selection.extendTo(item, order());
        } else if (e.has(Modifier.CONTROL) || clickToggles) {
            selection.toggle(item);
        } else {
            selection.at(item);
        }
        clicked(item);
    }

    /**
     * A right click on a list with a menu: select the row as a plain click would, unless it is already part of the
     * selection. Without a menu it means nothing, so a drop-down's options are not chosen by one.
     */
    private void onRowContextClick(T item) {
        if (!actions.isEmpty() && !selection.isSelected(item)) {
            selection.at(item);
            clicked(item);
        }
    }

    private void onKey(KeyEvent e) {
        boolean extend = e.modifiers().contains(Modifier.SHIFT);
        switch (e.key()) {
            case UP -> moveBy(-1, extend);
            case DOWN -> moveBy(1, extend);
            case PAGE_UP -> moveBy(-pageRows(), extend);
            case PAGE_DOWN -> moveBy(pageRows(), extend);
            case HOME -> moveTo(0, extend);
            case END -> moveTo(Integer.MAX_VALUE, extend);
            case ENTER -> activate();
            default -> { }
        }
    }

    /**
     * An arrow key is the same pair of operations a click is, one row along: Shift extends the range from the
     * anchor, and a bare arrow starts a new one. Stated once here rather than per key, which is what keeps
     * Shift+Down and Shift-click from drifting apart.
     */
    private void moveBy(int by, boolean extend) {
        T from = selection.lead();
        int at;
        synchronized (this) {
            at = from == null ? -1 : items.indexOf(from);
        }
        moveTo(at < 0 ? (by > 0 ? 0 : Integer.MAX_VALUE) : at + by, extend);
    }

    private void moveTo(int index, boolean extend) {
        T target;
        synchronized (this) {
            if (items.isEmpty()) {
                return;
            }
            target = items.get(Math.max(0, Math.min(items.size() - 1, index)));
        }
        if (extend) {
            selection.extendTo(target, order());
        } else {
            selection.at(target);
        }
        reveal(target);   // the keyboard never leaves the selection somewhere the user cannot see
    }

    /** How many rows a page key moves — what fits in the viewport, and at least one. */
    private int pageRows() {
        NodeLayout l = root.layout();
        float viewH = l.present() && l.viewH() > 0f ? l.viewH() : Seams.of(gui).viewport().value().height();
        return Math.max(1, (int) Math.floor(viewH / rowPx()));
    }

    private void activate() {
        T one = selection.one();
        if (one != null) {
            activated(one);
        }
    }

    // ------------------------------------------------------------------ looks

    private void restyleAll() {
        synchronized (this) {
            for (Map.Entry<T, Node> e : shown.entrySet()) {
                paint(e.getKey(), e.getValue());
            }
        }
    }

    /**
     * A row wears two independent facts: whether it is selected (the fill) and whether the cursor is on it (the
     * outline). They are drawn separately because {@code SelectionModel.lead} moves one without the other — in a
     * multi-select list the cursor is routinely on a row that is <em>not</em> chosen, and that row is the one
     * Space is about to flip. In a single-select list the two always coincide, so the outline reads as the focus
     * ring it would have been anyway and nothing looks different.
     */
    private void paint(T item, Node row) {
        row.background(look(item));
        row.border(Shape.HAIRLINE, Objects.equals(selection.lead(), item) ? Role.ACCENT : Role.NONE);
    }

    /** The fill an item wears: selected outranks marked, because being chosen is the stronger fact. */
    private Role look(T item) {
        return selection.isSelected(item) ? selectedLook : marked.contains(item) ? markedLook : Role.NONE;
    }

    @Override
    public void close() {
        for (Subscription s : subs) {
            s.close();
        }
        subs.clear();
        synchronized (this) {
            clearWindow();
        }
        scrolling.verticalBar().ifPresent(Scrollbar::close);
        gui.releaseNode(root);
    }
}
