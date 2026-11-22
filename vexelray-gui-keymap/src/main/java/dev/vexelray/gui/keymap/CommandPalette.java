package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.edit.History;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.input.Trigger;
import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.widget.ListView;
import dev.vexelray.gui.widget.SelectionModel;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Subscription;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;
import sibarum.tactroller.api.MouseButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Every command an application has declared, one chord away: a strip that is not there until Ctrl+Shift+P asks for
 * it, a query, and the actions that answer it, each with the chord that would have done the same.
 *
 * {@snippet :
 * Keymap keys = new Keymap(gui);
 * keys.action("file.save", "Save", Shortcut.of(Key.S, Modifier.CONTROL)).sends(commands, new Save());
 * new CommandPalette(gui, keys);   // Ctrl+Shift+P, rebindable as "Command palette"
 * }
 *
 * <p><b>The commands are the keymap's.</b> There is no second list to keep: a palette reads {@link Keymap#actions()}
 * when it opens, so an action declared is an action offered, with the chord the person gave it rather than the one the
 * code started with. Choosing one is {@link Action#run()}, which is what its chord runs — the same handler, the same
 * message, the same entry in the history, because it is the same call. The palette's own typing goes into a history
 * of its own and never into the window's, so a Ctrl+Z after a command undoes the command.
 *
 * <p><b>What is offered is what a chord would reach.</b> An application-wide action always; one narrowed to a node
 * ({@link Action#within}) only where its chord would reach it from where the keyboard was when the palette opened —
 * while its node held focus, for {@link ClaimScope#FOCUSED}, or while it is in the tree, for
 * {@link ClaimScope#VISIBLE} — and never while that node is disabled. An action nothing handles yet is not offered,
 * as its chord is not claimed. The palette's own action is not offered either: choosing it would open what is open.
 *
 * <p><b>The keyboard.</b> {@code FindBar}'s shape, over a {@link ListView}: typing filters and ranks
 * ({@link CommandMatch}), the best match is the one under the cursor, Up and Down move it, Enter runs it, Escape puts
 * the palette away and hands the keyboard back to whatever had it. Up, Down, Enter and Escape are claimed at
 * {@link ClaimScope#VISIBLE} while the palette is up and released when it goes, as {@code Select}'s popup claims them:
 * a hidden node keeps its claims, and a palette that kept Escape would shadow whatever the page wants it for. Focus
 * going anywhere else, or a click outside, puts it away too.
 *
 * <p><b>Nothing here moves under the pointer.</b> The palette opens on a chord, never on the pointer arriving; its list
 * is the same height holding one match as holding thirty, and the line under it is reserved whether or not it has
 * anything to say, so typing a query never moves the strip it is typed into.
 *
 * <p>One palette per keymap: it declares {@link #OPEN} on it. It opens in the {@link Gui} it was built for.
 */
public final class CommandPalette implements AutoCloseable {

    /** The id of the action that opens a palette — rebindable like any other, and named so a profile can keep it. */
    public static final String OPEN = "palette.open";

    /** The chord {@link #OPEN} starts with. */
    public static final Shortcut DEFAULT_CHORD = Shortcut.of(Key.P, Modifier.CONTROL, Modifier.SHIFT);

    /** One command as the list shows it: the action, and the chord that reaches it now (or none). */
    record Entry(Action action, Trigger chord) {
    }

    private static final Shortcut UP = Shortcut.of(Key.UP);
    private static final Shortcut DOWN = Shortcut.of(Key.DOWN);
    private static final Shortcut ENTER = Shortcut.of(Key.ENTER);
    private static final Shortcut ESCAPE = Shortcut.of(Key.ESCAPE);
    private static final List<Shortcut> HELD = List.of(UP, DOWN, ENTER, ESCAPE);

    /** How many rows the list shows; the list is always this tall, which is the reservation. */
    private static final int VISIBLE_ROWS = 10;
    /** A row, in rem: a menu line's, since a row here is the same command a menu line is. */
    private static final float ROW_REM = 1.8f;
    /** A row's label, as a fraction of the theme's body text (theming.md §2). */
    private static final float TEXT_REM = 0.95f;
    /** The panel's edge: the palette's own, between {@code Density.medium} and {@code large}, as a menu's is. */
    private static final Length EDGE = Length.rem(0.4f);
    /** The status line's height, reserved: a {@code Type.small} line with its leading. */
    private static final Length STATUS_H = Length.rem(1.4f);
    private static final float CHORD_REM = 0.85f;
    /** How wide the palette is, at most, in rem; narrower windows get the window less a margin each side. */
    private static final float WIDTH_REM = 34f;
    /** The margin kept each side and above, in rem. */
    private static final float MARGIN_REM = 1f;
    /** How far below the top of the window the palette floats, in rem. */
    private static final float TOP_REM = 3f;

    private final Gui gui;
    private final Keymap keymap;
    private final Action opener;
    private final TextField field;
    private final ListView<Entry> list;
    private final Node status;
    private final Node panel;
    private final List<Subscription> subs = new ArrayList<>();

    private volatile boolean open;
    private volatile boolean attached;
    /** What had the keyboard when the palette opened: where it goes back to. */
    private volatile long before = -1L;
    /** The actions a chord would reach from where the keyboard was when the palette opened, in declared order. */
    private volatile List<Entry> offered = List.of();
    /** The status line as last written, so writing it again can be skipped. */
    private volatile String said = "";
    /** The query the list was last ranked against; null when it must be ranked afresh, as at each opening. */
    private volatile String filtered;

    /** A palette over {@code keymap}'s actions in {@code gui}, opened by {@link #DEFAULT_CHORD}. */
    public CommandPalette(Gui gui, Keymap keymap) {
        this(gui, keymap, DEFAULT_CHORD);
    }

    /**
     * A palette opened by {@code chords} until the person says otherwise — none at all is fine: they may give it one,
     * or the application may open it from a menu with {@link #open()}.
     *
     * @throws IllegalStateException if an application-wide action already defaults to one of {@code chords}
     */
    public CommandPalette(Gui gui, Keymap keymap, Trigger... chords) {
        this.gui = Objects.requireNonNull(gui, "gui");
        this.keymap = Objects.requireNonNull(keymap, "keymap");

        this.field = new TextField(gui);
        // A history of the palette's own: what is typed into a query is not work, and must never be what the
        // window's Ctrl+Z reaches after the command it chose.
        field.history(new History());
        field.node().role("command-query").width(Length.FILL);

        this.list = new ListView<Entry>(gui, ROW_REM, (nodes, entry) -> {
            Node label = nodes.text(entry.action().label())
                    .width(Length.grow(1))
                    .wordWrap(false)
                    .textSize(Type.BODY.times(TEXT_REM))
                    .textColor(Role.INK)
                    .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE);
            Node row = nodes.row().width(Length.FILL).alignItems(AlignItems.CENTER).gap(Length.rem(0.5f))
                    .padding(Length.ZERO, Density.ROW_INSET).scroll(false, false).clip(true).children(label);
            if (entry.chord() != null) {
                row.append(nodes.chord(entry.chord(), CHORD_REM, Role.DIM));
            }
            return row;
        }, SelectionModel.single())
                .roles("listbox", "option")
                // Shut, and not attached yet: a list that has never been laid out would otherwise build a
                // screenful of rows behind a palette nobody opened.
                .showing(false);
        // Always this tall, however many match: the strip never moves under the query being typed into it.
        list.node().height(Length.rem(ROW_REM * VISIBLE_ROWS));

        this.status = gui.text("").role("command-status")
                .width(Length.FILL)
                .height(STATUS_H)
                .wordWrap(false)
                .textSize(Type.SMALL)
                .textColor(Role.DIM)
                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE);

        this.panel = gui.column().role("command-palette")
                .visible(false)
                .background(Role.PANEL)
                .border(Shape.HAIRLINE, Role.LINE)
                .corner(Shape.MEDIUM)
                .lit(Finish.LIT)
                .elevation(gui.theme().elevation(Relief.FLOATING))
                .padding(EDGE)
                .gap(Length.rem(0.3f))
                .scroll(false, false)
                .children(field.node(), list.node(), status);

        // The palette hears its own controls as any view does, by their messages, in the frame they happened.
        subs.add(gui.mailbox(TextField.CHANGED, field.address(), changed -> filter(changed.text())));
        subs.add(gui.mailbox(ListView.CLICKED, list.address(), clicked -> {
            if (clicked.item() instanceof Entry e) {
                choose(e);
            }
        }));
        // Out of the way when the person goes elsewhere: by the keyboard, or by a click outside.
        subs.add(gui.bus().subscribe(gui.focusEvents(), e -> left()));
        subs.add(gui.bus().subscribe(gui.clicks(), this::clickedAnywhere));
        // A palette floats against the window, so a window that changes size or zoom moves where it belongs.
        subs.add(Seams.of(gui).viewport().onCommit(v -> place()));
        subs.add(Seams.of(gui).zoom().onCommit(z -> place()));

        // Declared last, with everything it opens built: a chord pressed the instant it is claimed finds a palette.
        Action a = keymap.action(OPEN, "Command palette", chords);
        a.on(this::open);
        this.opener = a;
    }

    // ------------------------------------------------------------------ what it is

    /** The action that opens this palette: rebind it as any other, or {@link Action#run()} it from a menu. */
    public Action opener() {
        return opener;
    }

    /** Whether the palette is up — the {@code isOpen} every transient overlay here answers. */
    public boolean isOpen() {
        return open;
    }

    /** The floating panel: the query, the list and the line under it. For tests, and styling beyond the defaults. */
    public Node node() {
        return panel;
    }

    /** The query field's node — where the keyboard is while the palette is up. */
    Node queryNode() {
        return field.node();
    }

    /** The list of matches. */
    ListView<Entry> list() {
        return list;
    }

    /** The matches, as the list holds them now: best first. */
    List<Entry> matches() {
        return entries();
    }

    /** The line under the list. */
    Node statusNode() {
        return status;
    }

    // ------------------------------------------------------------------ opening and shutting

    /**
     * Put the palette up, empty, with every command a chord would reach from here on offer and the keyboard in the
     * query. Pressing the opening chord again while it is up selects the query, as Ctrl+F does in a find bar: the
     * chord means "find a command", and what is typed next replaces what is there.
     */
    public void open() {
        if (open) {
            field.select(0, field.text().length());
            return;
        }
        before = Seams.of(gui).focusState().nodeId();
        offered = reachable();
        filtered = null;
        if (!attached) {
            attached = true;
            gui.root().append(panel);
        }
        open = true;
        place();
        panel.visible(true);
        list.showing(true);
        arm();
        field.text("");
        filter("");
        gui.focus(field.node());
        // The keys typed straight after the chord are for the query, which reaches the tree only when this frame's
        // edits are drained: held to the next frame, they arrive at a palette that is there and drawn, rather than at
        // whatever had the keyboard or at a field the tree does not hold yet.
        Seams.of(gui).holdRest();
    }

    /** Put the palette away without running anything, and hand the keyboard back — Escape. */
    public void dismiss() {
        shut(true);
    }

    /**
     * Put the palette away, then run {@code entry}'s action as its chord would: the keyboard is back where it was
     * first, so the action finds the window as it would have found it had the chord been pressed there.
     */
    private void choose(Entry entry) {
        if (!open) {
            return;
        }
        shut(true);
        entry.action().run();
    }

    /** Enter: the match under the cursor, if there is one. With none, Enter does nothing and the palette stays. */
    private void chooseLead() {
        if (!panel.layout().present()) {
            return;   // not laid out since it opened: never run a command the person could not have seen offered
        }
        caughtUp();
        Entry lead = list.selection().one();
        if (lead != null) {
            choose(lead);
        }
    }

    /**
     * Hide, release the keys, and — when the keyboard is still in the palette — give it back to what had it. When
     * focus has already gone somewhere else, that is where the person put it, and it stays.
     */
    private synchronized void shut(boolean giveBack) {
        if (!open) {
            return;
        }
        open = false;
        disarm();
        panel.visible(false);
        list.showing(false);
        long now = Seams.of(gui).focusState().nodeId();
        if (giveBack && (now == field.node().id() || now == list.node().id())) {
            long to = before;
            boolean there = to >= 0 && gui.semanticSnapshot().node(to).id() == to;
            Seams.of(gui).focus(there ? to : -1L);
        }
    }

    /** Focus moved: put the palette away if it went somewhere that is not the palette, leaving it there. */
    private void left() {
        long now = Seams.of(gui).focusState().nodeId();
        if (open && now != field.node().id() && now != list.node().id()) {
            shut(false);
        }
    }

    /** A left click outside the palette puts it away; one inside is the palette's own business. */
    private void clickedAnywhere(ClickEvent e) {
        if (open && e.button() == MouseButton.LEFT && !within(e.nodeId(), panel.id())) {
            shut(true);
        }
    }

    /** Whether {@code nodeId} is {@code ancestorId} or under it: a walk up the semantic read-model's parents. */
    private boolean within(long nodeId, long ancestorId) {
        SemanticSnapshot snapshot = gui.semanticSnapshot();
        long at = nodeId;
        while (at >= 0) {
            if (at == ancestorId) {
                return true;
            }
            long parent = snapshot.node(at).parentId();
            if (parent == at) {
                return false;
            }
            at = parent;
        }
        return false;
    }

    // ------------------------------------------------------------------ the keyboard

    private void arm() {
        Seams.of(gui).claim(panel, DOWN, ClaimScope.VISIBLE, () -> step(1));
        Seams.of(gui).claim(panel, UP, ClaimScope.VISIBLE, () -> step(-1));
        Seams.of(gui).claim(panel, ENTER, ClaimScope.VISIBLE, this::chooseLead);
        Seams.of(gui).claim(panel, ESCAPE, ClaimScope.VISIBLE, this::dismiss);
    }

    private void disarm() {
        for (Shortcut chord : HELD) {
            gui.releaseClaim(panel, chord);
        }
    }

    /** Move the cursor {@code by} rows, stopping at either end, and keep it in sight. */
    private void step(int by) {
        caughtUp();
        SelectionModel.Order<Entry> order = list.order();
        if (order.size() == 0) {
            return;
        }
        int at = order.indexOf(list.selection().lead());
        Entry target = order.at(Math.clamp(at < 0 ? 0 : (long) at + by, 0, order.size() - 1));
        list.selection().lead(target);   // one may be chosen, so the lead is the choice
        list.reveal(target);
    }

    // ------------------------------------------------------------------ what is on offer

    /**
     * Rank against the query as the field holds it now, if the list was ranked against anything else. Keys typed in
     * one burst reach the field in the dispatch, but its change is heard after the dispatch, so an Enter or a Down in
     * the same burst would otherwise act on the list as it stood before the letters: Enter would run the top of a
     * list nobody had narrowed.
     */
    private void caughtUp() {
        String now = field.text();
        if (!now.equals(filtered)) {
            filter(now);
        }
    }

    /** The query changed: rank what is on offer against it, and put the cursor on the best. */
    private void filter(String query) {
        if (!open || query.equals(filtered)) {
            return;   // already ranked against this: hearing it again must not move the cursor back to the top
        }
        filtered = query;
        List<Entry> matches = CommandMatch.ranked(query, offered, e -> e.action().label(), e -> e.action().id());
        list.items(matches);
        if (matches.isEmpty()) {
            say(offered.isEmpty() ? "This application has no commands to offer here."
                    : "No command matches “" + query.strip() + "”.");
            return;
        }
        say("");
        Entry best = matches.getFirst();
        list.selection().lead(best);
        list.reveal(best);
    }

    /** The actions a chord would reach from where the keyboard is, each with the first chord that reaches it now. */
    private List<Entry> reachable() {
        SemanticSnapshot snapshot = gui.semanticSnapshot();
        List<Entry> out = new ArrayList<>();
        for (Action a : keymap.actions()) {
            if (a == opener || !a.handled() || a.holds() || !reaches(a.context(), snapshot)) {   // a hold has no release here
                continue;
            }
            List<Trigger> chords = a.chords();
            out.add(new Entry(a, chords.isEmpty() ? null : chords.getFirst()));
        }
        return List.copyOf(out);
    }

    /**
     * Whether a claim made in {@code place} would apply now, as the dispatcher judges one: application-wide always;
     * otherwise never on a node that is disabled, and then by its scope — focused, in the tree, or anywhere.
     */
    private boolean reaches(Keymap.Context place, SemanticSnapshot snapshot) {
        if (place.equals(Keymap.Context.APPLICATION)) {
            return true;
        }
        if (place.gui() != gui) {
            return false;   // another window's: its chord reaches it only from there
        }
        SemanticNode n = snapshot.node(place.node().id());
        if (n.disabled()) {
            return false;
        }
        if (place.scope() == ClaimScope.GLOBAL) {
            return true;
        }
        boolean inTree = n.id() == place.node().id();
        return inTree && (place.scope() == ClaimScope.VISIBLE || place.node().id() == before);
    }

    private List<Entry> entries() {
        SelectionModel.Order<Entry> order = list.order();
        List<Entry> out = new ArrayList<>(order.size());
        for (int i = 0; i < order.size(); i++) {
            out.add(order.at(i));
        }
        return out;
    }

    private void say(String text) {
        if (!text.equals(said)) {
            said = text;
            status.text(text);
        }
    }

    // ------------------------------------------------------------------ where it floats

    /**
     * Centre the palette near the top of the window, as wide as {@link #WIDTH_REM} or the window less a margin each
     * side. Worked out in pixels from the read-models and written in {@code dp}, the conversion {@code Select} makes.
     */
    private void place() {
        if (!open) {
            return;
        }
        Seams seams = Seams.of(gui);
        float dpi = Math.max(0.0001f, seams.dpi().value());
        float vw = seams.viewport().value().width();
        float vh = seams.viewport().value().height();
        float zoom = seams.zoom().value();
        LayoutContext ctx = new LayoutContext(seams.rootEmPx(), zoom, dpi, vw, vh, seams.rootEmPx() * zoom * dpi,
                gui.theme());
        float margin = Length.rem(MARGIN_REM).scalarPx(ctx, 0f);
        float width = Math.max(0f, Math.min(Length.rem(WIDTH_REM).scalarPx(ctx, 0f), vw - 2f * margin));
        float x = Math.max(0f, (vw - width) / 2f);
        float y = Length.rem(TOP_REM).scalarPx(ctx, 0f);
        panel.width(Length.dp(width / dpi));
        panel.floatAt(Length.dp(x / dpi), Length.dp(y / dpi));
    }

    /** Release the opener's action handler, the controls, and every claim the palette holds. */
    @Override
    public void close() {
        subs.forEach(Subscription::close);
        subs.clear();
        shut(false);
        opener.on(null);
        field.close();
        list.close();
        gui.releaseNode(panel);
        if (attached) {
            panel.remove();
        }
    }
}
