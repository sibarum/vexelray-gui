package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.Addressed;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.ScrollAxes;
import dev.vexelray.gui.core.TextClipboard;
import dev.vexelray.gui.core.edit.Change;
import dev.vexelray.gui.core.edit.History;
import dev.vexelray.gui.core.edit.Target;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.CursorShape;
import dev.vexelray.gui.core.input.DragEvent;
import dev.vexelray.gui.core.input.FocusCause;
import dev.vexelray.gui.core.input.FocusEvent;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.KeyEvent;
import dev.vexelray.gui.core.input.MenuSink;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Dock;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.scroll.Scrollbar;
import dev.vexelray.gui.core.nav.Address;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.core.text.Attribute;
import dev.vexelray.gui.core.text.ClipReader;
import dev.vexelray.gui.core.text.Document;
import dev.vexelray.gui.core.text.Edit;
import dev.vexelray.gui.core.text.Link;
import dev.vexelray.gui.core.text.Span;
import dev.vexelray.gui.core.text.TextEdit;
import dev.vexelray.gui.core.text.TextMetrics;
import dev.vexelray.gui.core.text.Whitespace;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Committer;
import sibarum.atchung.State;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;
import sibarum.atchung.Versioned;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * An editable text field — single-line by default, {@link #multiline} on request.
 *
 * <p><b>The content is an Atchung {@code State<Document>}, not a private buffer.</b> Text, caret, selection anchor
 * and formatting spans are one immutable value carrying one version, changed by committing a relative
 * {@link Edit} that the reducer resolves against whatever the document is at commit time. Readers on any thread
 * get a coherent snapshot lock-free; a concurrent programmatic change costs a CAS retry rather than a lost edit;
 * and the three-property mirror that could previously be split by a frame boundary is now a single atomic value.
 *
 * <p><b>Edits are committed in the dispatch; the application is told by message.</b> Those are two different
 * requirements and the field treats them as such. Applying a keystroke to a document depends on arrival order and is
 * bounded model work, so it runs as an ordered stage ({@link dev.vexelray.gui.core.spi.Seams#onChar}, {@link dev.vexelray.gui.core.spi.Seams#onKey},
 * {@link dev.vexelray.gui.core.spi.Seams#onDrag}, {@link Gui#claim}) where a total order already exists. Telling the application what changed
 * is a message ({@link #CHANGED}) carrying the document's version, so a reply computed from an older text is
 * detectably stale rather than silently out of sequence. Handing each input event to
 * a worker pool separately, as this widget used to, orders the invocations but not their effects: a typed burst
 * could apply scrambled, and because every individual edit stayed coherent the result read as a dropped keystroke
 * (see {@code HandlerOrderingTest}).
 *
 * <p>Everything geometric — where a click lands, where the line above is, how far a page scrolls — remains a pure
 * lookup on this node's published layout read-model ({@code node.layout().text()}, docs/reference/layout-read-model.md). The
 * widget never sees a measurer or a glyph atlas, which is what lets the identical code drive a field on screen,
 * headless in a test, or on a remote client with no fonts of its own.
 *
 * <p><b>A multiline field can be searched.</b> Ctrl+F floats a {@link FindBar} over the top of it: typing runs
 * an incremental search from the caret, Enter and Shift+Enter step through the matches either way, and Escape
 * puts the bar away leaving the match selected — so find-then-type is a replace and nothing had to be built for
 * it. The document is already in memory, so unlike the tree's walk the search is a pure function over an
 * immutable snapshot and can afford to know <em>every</em> match: the bar counts them ("3 of 17") and the ones
 * you are not on carry a wash. That wash is added where the document is mirrored onto the node, never committed
 * into it — the document's spans are the application's statement about its text, and a search is this widget's
 * statement about a query, so a highlighter and a find bar cannot overwrite each other.
 *
 * <p>Selection spans {@code [min(anchor,caret), max(anchor,caret))}; {@code anchor == caret} means no selection.
 * Clipboard cut/copy/paste go through {@link Gui#clipboard()}. Call {@link #close()} to release the field's
 * subscriptions, claims and blink registration when it is removed from the tree.
 */
public final class TextField implements AutoCloseable {

    // ------------------------------------------------------------------------------------------- on the bus

    /*
     * The message model (vexelray-framework docs/threading.md, T3.8 and T3.9): a field is a component of the GUI's
     * own kind. Typing, the caret, selection and undo stay in here, on the GUI thread, and cost no message. What the
     * application must know leaves as a message (CHANGED, SUBMITTED); what the application wants done arrives as one
     * (COMMANDS), applied in the frame's drain. A field is addressed by its address (#address: the tree's name and the
     * field's), which is what every record on these topics carries first.
     */

    /**
     * What a field now says: published whenever its document changes, typed or written. A state topic keyed by the
     * field's address, so a component that ran once a frame sees the last text of the frame and not each keystroke.
     */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Changed> CHANGED =
            Addressed.state(Changed.class, Changed::field);

    /**
     * Where a field's caret is: published whenever it moves, by typing, the keys or a click. A state topic keyed by
     * the field's address, so a status line hears where it ended up in a frame, and never runs anything in the field's.
     */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Caret> CARET =
            Addressed.state(Caret.class, Caret::field);

    /**
     * Enter in a single-line field: every one, in order. It carries the text, which is what to act on: the field's last
     * {@link #CHANGED} is a message of its own, and a flow on each may hear this one first.
     */
    public static final Topic<Submitted> SUBMITTED = Addressed.edge(Submitted.class);

    /** What the application asks a field to do, applied on the GUI thread in the frame's drain. In order. */
    public static final Topic<Command> COMMANDS = Addressed.edge(Command.class);

    /**
     * {@code field} now says {@code text}. {@code version} is its document's version, which a {@link Replace} names
     * to say which text it was computed from.
     */
    public record Changed(String field, String text, long version) implements dev.vexelray.gui.core.Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    /**
     * The caret in {@code field} is at character {@code offset}: on line {@code line} and column {@code column},
     * both counted from 1.
     */
    public record Caret(String field, int offset, int line, int column) implements dev.vexelray.gui.core.Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    /** Enter was pressed in {@code field}, which said {@code text}. */
    public record Submitted(String field, String text) implements dev.vexelray.gui.core.Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    /** A link was followed in {@code field}, to {@code target}: every one, in order. */
    public static final Topic<LinkFollowed> LINK_FOLLOWED =
            Addressed.edge(LinkFollowed.class);

    /**
     * A link in {@code field} was followed to {@code target}. The field has navigated to it as an address of this
     * application already; a target that is anything else (a URL, a file) is the application's to act on.
     */
    public record LinkFollowed(String field, String target) implements dev.vexelray.gui.core.Addressed {
        @Override
        public Object address() {
            return field;
        }
    }

    /**
     * Something the application asks of a field. Each kind says what it does to the field itself, so the field never
     * switches over the kinds (vexelray-gui's style rule).
     */
    public sealed interface Command extends dev.vexelray.gui.core.Addressed
            permits SetText, Replace, Insert, Select, ReadOnly {
        /** The address of the field this is for. */
        String field();

        /** Routed by the field's address: see {@link Gui#mailbox(Topic, Object, sibarum.atchung.Subscriber)}. */
        @Override
        default Object address() {
            return field();
        }

        /** Do it, on the GUI thread. */
        void applyTo(TextField target);
    }

    /** {@link #text(String)}: content the field has no past with, a file loaded or a reset. */
    public record SetText(String field, String text) implements Command {
        @Override
        public void applyTo(TextField target) {
            target.text(text);
        }
    }

    /**
     * {@link #replace(String)}: an edit, undoable, computed from what the field said at {@code basedOn}. If the field
     * has changed since (the person kept typing while the logic worked), the replacement is stale and is dropped,
     * and the field says again what it says now, so the logic can compute from that instead. A {@code basedOn} of
     * {@link #ANY} replaces whatever is there.
     */
    public record Replace(String field, String text, long basedOn) implements Command {
        @Override
        public void applyTo(TextField target) {
            target.replaceIfCurrent(text, basedOn);
        }
    }

    /** The version that matches any: a {@link Replace} that is not computed from the field's text. */
    public static final long ANY = -1;

    /** {@link #insert(String)}: as if typed at the caret. */
    public record Insert(String field, String text) implements Command {
        @Override
        public void applyTo(TextField target) {
            target.insert(text);
        }
    }

    /** {@link #select(int, int)}. */
    public record Select(String field, int start, int end) implements Command {
        @Override
        public void applyTo(TextField target) {
            target.select(start, end);
        }
    }

    /** {@link #readOnly(boolean)}. */
    public record ReadOnly(String field, boolean readOnly) implements Command {
        @Override
        public void applyTo(TextField target) {
            target.readOnly(readOnly);
        }
    }

    /** Cap on retained undo history, so a long editing session can't grow the stacks without bound. */
    private static final int UNDO_LIMIT = 1000;

    /** Spaces inserted by Tab in a multiline field (soft tabs — the document holds no tab characters). */
    private static final int SOFT_TAB_WIDTH = 4;

    private final Gui gui;
    private final Node node;

    /** The document: one versioned value, read lock-free from any thread, written only by committing an Edit. */
    private final State<Document> document;
    private final Committer<Document, Edit> commit;

    /** Watches the held-modifier state, which is what makes a link show itself (see {@link #links}). */
    private final Subscription modifierSub;
    private final CaretBlink.Registration blink;

    /**
     * Undo/redo over the edit-diff (keyboard-focus-text.md §4.3). The stacks, the coalescing rules and the saved
     * position are the framework's general {@link History}; what stays here is the only part that is about text —
     * a {@link TextChange}, which knows how to replay one {@link TextEdit} absolutely and when two of them are the
     * same typing run. The monitor spans commit-and-record so the diff handed to the history is the one that
     * commit produced. The document itself needs no lock: it is a {@code State}.
     *
     * <p><b>Which history</b> is decided per edit by {@link #history()}: this field's own when it is a document
     * ({@link #history(History)}), else the one its tree binds nearest above it — the window's, in a framework
     * application — so typing undoes with everything else the user did (docs/plans/undo.md §5). This one is the
     * last resort, for a tree that binds none.
     */
    private final History fallback = new History(UNDO_LIMIT);
    /** This field's own history when it is a document, or null to record where its tree says. */
    private volatile History own;

    /**
     * Vertical navigation's sticky desired column (absolute px). NaN means "recompute from the caret": every
     * horizontal move invalidates it, and Up/Down deliberately does not, so a run of Up/Down through short lines
     * returns to the original column instead of walking left. Touched only on the ordered stage (GUI thread).
     */
    private float desiredX = Float.NaN;

    /**
     * The word or line the pointer gesture in progress picked, which its drags extend away from; null when the
     * gesture is by characters. Set by the press and read by its drags, on the ordered stage only.
     */
    private Document.Range gestureOrigin;
    /** Whether {@link #gestureOrigin} is a line (a triple-click) rather than a word. */
    private boolean gestureLines;
    /** The press followed a link instead of starting a gesture, so its drags select nothing. */
    private boolean gestureIgnored;

    /**
     * The find bar, built by the first Ctrl+F and never before (see {@link #findBar()}), and the query it is
     * searching for — empty whenever nobody is searching, which is what the mirror checks before adding a wash.
     * The spans are the widget's own, kept apart from the document's for the reason the class doc gives.
     */
    private volatile FindBar find;
    private volatile String findQuery = "";
    private volatile List<Span> findSpans = List.of();
    private volatile Matches findCache;

    /**
     * The hyperlinks in this text, and whether the modifier that arms them is down.
     *
     * <p>Widget-side rather than in the document, and deliberately: a link is a statement about what a piece of
     * text <em>is for</em>, made by whoever built the view — a compiler error pointing at a line, a cross
     * reference, a landmark in another window — and the document is the text. The underline is not stored at all;
     * it is derived from these two, in {@link #mirror()}, on every mirror, which is the only way a decoration
     * that exists exactly while a key is held can work.
     */
    private volatile List<Link> links = List.of();
    private volatile boolean linksArmed;


    private volatile boolean multiline;
    /** Whether the field grows over its neighbours while focused. See {@link #overhang}. */
    private volatile boolean overhang = true;
    /** Whether a press that focused the field is waiting for its release to grow it. See {@link #onFocus}. */
    private volatile boolean growOnRelease;
    /** Whether the text wraps; with {@link #multiline}, what decides which bars the field carries. See {@link #bars}. */
    private volatile boolean wrap = false;   // an editable field wraps only when told to (RetainedNode.wrapsText)
    /** The text node's own scroll, and the bars bound to it, while the field is multi-line. Guarded by this. */
    private ScrollAxes axes;
    private Scrollbar vbar;
    private Scrollbar hbar;
    private volatile boolean autoIndent;
    private volatile boolean readOnly;
    private volatile boolean focused;
    /** The widget library's hooks start as nothing: see {@link #onChange}. */
    private static final Consumer<String> NONE = s -> { };
    private volatile Consumer<String> onChange = NONE;
    private volatile Consumer<String> onSubmit = NONE;
    private volatile boolean emptiesOnSubmit;
    private volatile Consumer<KeyEvent> keys = e -> { };

    /** What this field is called on the bus: see {@link #name(String)}. */
    private final WidgetName name;
    /** This field's mailbox for {@link #COMMANDS}, routed by its address; replaced when the name is. GUI thread. */
    private Subscription commandsSub;

    /** Build an empty text field on {@code gui}. Size it via {@link #node()} (e.g. {@code .width(...)}). */
    public TextField(Gui gui) {
        this(gui, "");
    }

    /** Build a text field on {@code gui} pre-filled with {@code initial}; the caret starts at the end. */
    public TextField(Gui gui, String initial) {
        this.gui = gui;

        State.Builder<Document> builder = State.of(Document.of(initial));
        // One reducer for every change: the Edit is relative and Document.apply resolves it against the current
        // value, so a retry under contention re-resolves rather than re-imposing a stale absolute result.
        this.commit = builder.mutation("edit", Document::apply);
        this.document = builder.build();

        this.node = gui.text(text())
                .role("textfield")
                .editable(true)
                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE)
                .textColor(Role.INK)
                .height(Length.rem(2.5f))
                .background(Role.WELL)
                .corner(Shape.LARGE)
                .border(Shape.STROKE, Role.LINE)
                .caret(-1);

        // The edit path, all of it ordered: typed text, edit commands, and pointer caret placement are the three
        // ways this document changes from input, and all three must sequence against each other.
        Seams.of(gui).onChar(node, this::onCodePoint);
        Seams.of(gui).onKey(node, e -> {
            onKey(e);
            keys.accept(e);   // a node has one key handler, so a widget built on the field hears its keys here
        });
        Seams.of(gui).onDrag(node, this::onPointer);
        // Undo is claimed, not heard as a key: the window's history holds Ctrl+Z as a claim, and a claim outranks
        // delivery, so a field that only listened for the key would have its own Ctrl+Z taken by the window's.
        // FOCUSED outranks it in turn, and routes to whichever history this field records into.
        Seams.of(gui).claim(node, Shortcut.of(Key.Z, Modifier.CONTROL), ClaimScope.FOCUSED, this::undo);
        Seams.of(gui).claim(node, Shortcut.of(Key.Z, Modifier.CONTROL, Modifier.SHIFT), ClaimScope.FOCUSED, this::redo);
        Seams.of(gui).claim(node, Shortcut.of(Key.Y, Modifier.CONTROL), ClaimScope.FOCUSED, this::redo);
        Seams.of(gui).claim(node, COPY_PLAIN, ClaimScope.FOCUSED, this::copyPlain);

        // Clipboard actions on the right button, and a presenter to show them: a field with no menu is a field
        // that answers the keyboard and not the mouse, which is not a decision an application should have to make.
        ContextMenu.presentOn(gui);
        Seams.of(gui).onContextMenu(node, this::defaultMenu);

        // Links are armed by a held modifier, and a held modifier is a condition rather than an event, so this
        // watches the state rather than the key edges. It is also why this is the only place the field asks
        // about the keyboard outside its own focus: a document shows its links whether or not it is the focused
        // field, exactly as every editor and browser does — you hold Ctrl and look.

        this.modifierSub = Seams.of(gui).modifiers().onCommit(held -> armLinks(held.value()));

        Seams.of(gui).onFocus(node, this::onFocus);
        // A press that focused the field grows it on release (see onFocus): the release is the state leaving PRESSED.
        Seams.of(gui).onState(node, state -> {
            if (state != InteractionState.PRESSED && growOnRelease) {
                growOnRelease = false;
                node.overhang(focused && overhang);
            }
        });
        this.blink = CaretBlink.register(gui, node, () -> focused);

        this.name = new WidgetName(gui, "textfield", node);
        this.commandsSub = gui.mailbox(COMMANDS, name.address(), this::command);
    }

    /**
     * Call this field {@code name} in its tree ("path", "search"): its {@link #address()} is the tree's name and this,
     * which {@link #COMMANDS} are routed by and its {@link #CHANGED} and {@link #SUBMITTED} carry. Until it is given
     * one it is {@code textfield-<node id>}. On the GUI thread, where the field was built.
     *
     * @throws IllegalStateException when another field of this tree already has the name
     */
    public TextField name(String name) {
        java.util.Objects.requireNonNull(name, "name");
        if (!name.equals(this.name.name())) {
            Subscription next = gui.mailbox(COMMANDS, gui.address(name), this::command);
            commandsSub.close();
            commandsSub = next;
            this.name.name(name);
        }
        return this;
    }

    /** Where this field is on the bus: {@code "<tree>.<name>"}, which its messages carry and its commands name. */
    public String address() {
        return name.address();
    }

    /** A command from {@link #COMMANDS} for this field, on the GUI thread. */
    private void command(Command c) {
        c.applyTo(this);
    }

    /**
     * {@link #replace(String)} if the document is still at {@code basedOn} (or {@code basedOn} is {@link #ANY});
     * otherwise drop it and say again what the field says now, so whoever computed it computes from that. On the
     * GUI thread, where nothing else edits the document between the check and the edit.
     */
    private void replaceIfCurrent(String text, long basedOn) {
        Versioned<Document> now = document.current();
        if (basedOn != ANY && now.version() != basedOn) {
            announce(now.value(), now.version());
            return;
        }
        replace(text);
    }

    /** Tell the bus what the field says, at which version. */
    private void announce(Document d, long version) {
        gui.bus().publish(CHANGED, new Changed(address(), d.text(), version));
    }

    /** The node to place in a layout (style/size it further through this handle). */
    public Node node() {
        return node;
    }

    /**
     * The document as a versioned bus {@code State}: the widget library's, since its listeners run on whoever commits,
     * in the frame (vexelray-framework's threading.md, T7.2). A view hears {@link #CHANGED} and {@link #CARET}.
     */
    State<Document> document() {
        return document;
    }

    /** Current text content — a lock-free read of the latest committed document. */
    public String text() {
        return document.value().text();
    }

    /** Current caret offset. */
    public int caret() {
        return document.value().caret();
    }

    /**
     * The history this field's edits are recorded in, and the one Ctrl+Z in it undoes: its own if it was given one
     * ({@link #history(History)}); otherwise the one bound nearest above it in the tree — in a framework
     * application, the window's — so typing is undone with everything else the user did; otherwise, in a tree that
     * binds none, a history private to the field.
     *
     * <p>Exposed because the questions an application asks of it are not this widget's to answer: whether the
     * work is saved, whether a menu item should be live, whether some larger command should land as one entry.
     * A field that is a document and tracks its own save should be given its own history first — the window's
     * says whether the <em>window</em> is saved.
     */
    public History history() {
        History mine = own;
        if (mine != null) {
            return mine;
        }
        History bound = Seams.of(gui).historyFor(node);
        return bound != null ? bound : fallback;
    }

    /**
     * Make this field a <b>document</b>: record into {@code history} and nothing else, and have Ctrl+Z while it
     * has focus undo that first. For an editor's buffer, whose past is its own and whose save is its own — undoing
     * in one file must not reach into another the user switched away from (docs/plans/undo.md §5). Once the
     * document's own past is used up, Ctrl+Z (and Ctrl+Y, once its redo is) goes to the history the tree binds
     * above it, so a field with nothing left to undo never swallows the key. An ordinary field in a form never
     * needs this. Set it before the user types: entries already recorded elsewhere stay there.
     */
    public TextField history(History history) {
        this.own = java.util.Objects.requireNonNull(history, "history");
        return this;
    }

    /**
     * Replace the whole content as an <b>edit</b>: one undo entry, spans remapped through it, and the caret at
     * the end of what was put there.
     *
     * <p>The one to reach for whenever the new content is something the user just did — a completion, a
     * template, a keypad key that rewrites the line, a command that reformats what is in the field.
     * {@link #text(String)} is the other case and only the other case: content this field has no past with, a
     * file loaded over the top or a reset, where the previous line is not a state anyone should be able to get
     * back to. Choosing {@code text} for the first kind is how an application ends up with an undo that covers
     * typing and silently stops at every command — which is a harder bug to see than it sounds, because the
     * stack is not broken, it is empty.
     *
     * <p>Replacing the content with what it already says does nothing at all: no entry, and the caret stays
     * where it is. A command that is a fixed point on this input should not cost a Ctrl+Z that appears to do
     * nothing.
     */
    public TextField replace(String s) {
        apply(new Edit.ReplaceAll(s == null ? "" : s), true);   // its own entry: a command is never a typing run
        return this;
    }

    /**
     * Replace the content programmatically; the caret moves to the end, selection clears, and <b>history
     * resets</b> — the field is being handed content it has no past with. See {@link #replace(String)} for the
     * other case, which is most of them. In a history the field shares, only <em>this field's</em> entries are
     * forgotten; everything else the user did in the window still undoes.
     */
    public TextField text(String s) {
        // The history first, and outside this field's monitor: text() is also called from inside an undo — a
        // number field putting back its number — which holds the history's monitor, while typing takes this
        // field's and then the history's. Taking both here, in that order, would be the other half of a deadlock.
        History h = history();
        if (h == own || h == fallback) {
            h.clear();
        } else {
            h.forget(c -> c instanceof TextChange t && t.owner() == this);
        }
        synchronized (this) {
            document.commit(commit, new Edit.SetText(s));
        }
        published();
        return this;
    }

    /**
     * Insert {@code s} at the caret, replacing the selection if there is one, exactly as typing it would — the
     * caret lands after the insertion and the edit joins the undo history. This is the programmatic entry a
     * palette, keypad or completion popup wants; {@link #replace(String)} rewrites the whole line instead, and
     * {@link #text(String)} hands the field content it has no past with.
     */
    public TextField insert(String s) {
        if (s != null && !s.isEmpty()) {
            apply(new Edit.Insert(s), true);   // its own undo entry: a programmatic insert is not a typing run
        }
        return this;
    }

    /** Delete backwards from the caret, or delete the selection — the Backspace key's edit, driven programmatically. */
    public TextField deleteBack() {
        apply(new Edit.DeleteBack(false), true);
        return this;
    }

    /** Move the caret to {@code offset} (clamped into the content) and collapse any selection. */
    public TextField caret(int offset) {
        moveCaret(offset, false);
        return this;
    }

    /**
     * Open {@code menu} under the character at {@code offset}, as a menu the keyboard opened: hung from the bottom of
     * that character's line at its left edge, with the first line that can be chosen under the keyboard, so Up, Down,
     * Enter and Escape work on it at once. What a chooser, a completion or a quick fix at the caret opens, where a
     * right click's menu hangs from the pointer and Shift+F10's from the field's corner.
     *
     * <p>The place is the field's laid-out text, which has the scroll in it, so a field scrolled to show the caret
     * hangs the menu where the caret is seen. A field whose text has no metrics yet hangs it from its own lower left,
     * as Shift+F10 would, and a field not laid out at all opens nothing. {@code offset} is clamped into the content.
     * An empty menu opens nothing. On the GUI thread, as everything on a field is.
     *
     * @return whether a menu is open now
     */
    public boolean menuAt(int offset, dev.vexelray.gui.core.input.Menu menu) {
        if (menu == null || menu.isEmpty()) {
            return false;
        }
        dev.vexelray.gui.core.layout.NodeLayout l = node.layout();
        if (!l.present()) {
            return false;
        }
        float x = l.rect().x();
        float y = l.rect().y() + l.rect().h();
        TextMetrics m = l.text();
        if (m != null) {
            int at = Math.max(0, Math.min(offset, document.value().length()));
            x = m.caretX(at);
            y = m.caretTop(at) + m.caretHeight(at);
        }
        ContextMenu.dropAt(gui, node, x, y, null, menu);
        return Seams.of(gui).menus() instanceof ContextMenu open && open.isOpen();
    }

    /**
     * Select {@code [start, end)} — offsets clamped into the content, caret at {@code end}, and the range washed
     * exactly as a dragged selection is. What a search does with the match it found, and what a palette or a
     * completion does with the word it is about to replace.
     */
    public TextField select(int start, int end) {
        apply(new Edit.Select(start, end), true);   // its own undo boundary: a jump is never part of a typing run
        return this;
    }

    /**
     * The widget library's hook on the text changing, for a widget built from a field (a find bar, a number field):
     * run on the GUI thread as the change is made, and as well as {@link #CHANGED} rather than instead.
     * Package-private, because an application hears a field by its messages.
     */
    TextField onChange(Consumer<String> handler) {
        this.onChange = handler == null ? NONE : handler;
        return this;
    }

    /**
     * Frame the field in a well, the default, or {@link Framing#FLUSH flush} with what is around it: for a field that
     * is the whole of a card, whose card is already its edge. Either way the field takes the same room.
     */
    public TextField frame(Framing framing) {
        Framing f = framing == null ? Framing.WELL : framing;
        node.background(f.fill()).border(Shape.STROKE, f.edge());
        return this;
    }

    /**
     * Close the <b>user's</b> edit channel: typing, Backspace/Delete, Enter, cut, paste, undo and redo stop
     * arriving, while the caret, selection, Ctrl+C and every motion key keep working — a field to read out of
     * rather than write into (a log, a transcript, a computed result).
     *
     * <p>The node stays {@code editable} at the core level, because that prop is about being a <em>text input</em>
     * — it is what gives the field an I-beam, a caret gutter and its own scrolling — and all of that is still true
     * of something you can select in. Whether an edit is <em>accepted</em> is this widget's policy, not the
     * model's shape.
     *
     * <p>The application's own writes ({@link #text}, {@link #insert}, {@link #deleteBack}) are unaffected: this
     * says the user may not edit, not that the content cannot change.
     */
    public TextField readOnly(boolean readOnly) {
        this.readOnly = readOnly;
        return this;
    }

    /** Whether the user's edits are refused (see {@link #readOnly(boolean)}). */
    public boolean readOnly() {
        return readOnly;
    }

    /**
     * Whether Enter in a single-line field empties it once it is {@link #SUBMITTED}, as a command line or a message box
     * does; false unless said. It empties in the dispatch, before the next key is heard, so what is typed straight after
     * Enter is the next line's whole beginning however fast it comes. An application that empties the field when it hears
     * the submission does so a frame later, by when more may be in it. The text is in the submission and nowhere else:
     * undo does not bring it back, and an application that could not use it puts it back with {@link #text(String)}.
     */
    public TextField emptiesOnSubmit(boolean empties) {
        this.emptiesOnSubmit = empties;
        return this;
    }

    /** The widget library's hook on Enter in a single-line field, as {@link #onChange} is on a change. */
    TextField onSubmit(Consumer<String> handler) {
        this.onSubmit = handler == null ? NONE : handler;
        return this;
    }

    /**
     * The widget library's hook on every key the field hears, after the field has done what it does with it: for a
     * widget built on a field that adds keys of its own (a number field's arrows). A node has one key handler, and
     * this field's is the field's.
     */
    TextField keys(Consumer<KeyEvent> handler) {
        this.keys = handler == null ? e -> { } : handler;
        return this;
    }

    /**
     * Let the field hold multiple lines: Enter inserts a newline instead of submitting, pasted newlines survive,
     * and the field scrolls vertically to keep the caret in view. Size it with {@code node().height(...)} — a
     * multiline field does not grow to fit its content.
     *
     * <p>It also becomes searchable: Ctrl+F opens the find bar. A single-line field does not, and not merely
     * because there would be nothing to scroll to — a bar is a strip of chrome as tall as the field it would sit
     * on, and a search over one line is what reading it already is.
     */
    public TextField multiline(boolean multiline) {
        this.multiline = multiline;
        node.multiline(multiline);
        if (multiline) {
            // Seeded from the selection: a user who selected a word and asked to find has said which word.
            Seams.of(gui).claim(node, FindBar.FIND, ClaimScope.FOCUSED, this::openFind);
        } else {
            gui.releaseClaim(node, FindBar.FIND);
            FindBar bar = find;
            if (bar != null && bar.isOpen()) {
                bar.dismiss();   // a field that stopped being searchable is not left with a bar over its first line
            }
        }
        // Tab indents inside a multiline editor, and traverses focus everywhere else. Expressed as a claim on the
        // chord while this field has focus, which outranks the framework's global Tab claim — rather than core
        // deciding on the field's behalf. Shift+Tab is deliberately left unclaimed, so it is still the way out.
        // Ordered, because indenting edits the same document typing does.
        Shortcut tab = Shortcut.of(Key.TAB);
        if (multiline) {
            Seams.of(gui).claim(node, tab, ClaimScope.FOCUSED, this::insertSoftTab);
        } else {
            gui.releaseClaim(node, tab);
        }
        bars();
        return this;
    }

    /**
     * Whether the field, while it holds focus, grows over its neighbours to show text that is cut off (on by
     * default). It keeps its slot, so nothing moves; it grows only along an axis whose size is its own (declared, or
     * its content), only as far as the room it is in, and only while the text is larger than the box; past the room
     * it scrolls as it always has. An editor its parent sizes never grows. Turn it off for a field that should scroll
     * inside its box whatever room there is around it (docs/plans/scrolling.md §7.3).
     */
    public TextField overhang(boolean overhang) {
        this.overhang = overhang;
        node.overhang(focused && overhang);
        return this;
    }

    /**
     * Start each new line with the indentation of the line Enter split, as a code editor does. Off by default:
     * a field of prose has no indentation to keep, and a field that starts a line with blanks the user did not
     * type is surprising anywhere but in code. Only meaningful together with {@link #multiline}.
     */
    public TextField autoIndent(boolean autoIndent) {
        this.autoIndent = autoIndent;
        return this;
    }

    /**
     * Wrap long lines at the field's content width instead of scrolling horizontally. Only meaningful together
     * with {@link #multiline}; a wrapped field never scrolls horizontally.
     */
    public TextField wordWrap(boolean wrap) {
        this.wrap = wrap;
        node.wordWrap(wrap);
        bars();
        return this;
    }

    /**
     * Give a multi-line field the scrollbars its text can need, and take them away from one that is not: a vertical
     * bar docked inside its right edge, and a horizontal one along its bottom when it does not wrap. Each is a real
     * {@link Scrollbar} bound to the text node's own scroll ({@code Seams.scrollAxes}), floating, so {@link #node()}
     * stays the text node, and docked, so the text stops short of it. They take no room until the text overflows
     * (collapsing): a field still growing over its neighbours (overhang) has nothing to scroll, and one stopped at
     * the room's edge has (docs/plans/scrolling.md §7.3). A single-line field never has a bar.
     */
    private synchronized void bars() {
        boolean wantY = multiline;
        boolean wantX = multiline && !wrap;
        if ((wantY || wantX) && axes == null) {
            axes = Seams.of(gui).scrollAxes(node);
        }
        vbar = bar(vbar, wantY, true);
        hbar = bar(hbar, wantX, false);
    }

    /** {@code bar} as {@code want} says: built, docked and attached, or detached and closed. */
    private Scrollbar bar(Scrollbar bar, boolean want, boolean vertical) {
        if (want && bar == null) {
            Scrollbar made = (vertical ? Scrollbar.vertical(gui, axes.y()) : Scrollbar.horizontal(gui, axes.x()))
                    .collapsing();
            made.node().floatAt(vertical ? Length.percent(100) : Length.ZERO,
                            vertical ? Length.ZERO : Length.percent(100))
                    .dock(vertical ? Dock.RIGHT : Dock.BOTTOM);
            node.append(made.node());
            return made;
        }
        if (!want && bar != null) {
            bar.close();
            bar.node().remove();
            return null;
        }
        return bar;
    }

    /**
     * Show a gutter of hard-line numbers. Numbers count newlines, not wrapped rows, so a line that wraps onto
     * three rows is numbered once — and the gutter narrows the text area, so turning it on reflows the wrap.
     */
    public TextField lineNumbers(boolean show) {
        node.lineNumbers(show);
        return this;
    }

    /**
     * Show whitespace as faint dots — {@link Whitespace#BOUNDARY} for indentation, trailing blanks and runs, as a
     * code editor does. Drawn over the text, so it moves nothing.
     */
    public TextField whitespace(Whitespace mode) {
        node.whitespace(mode);
        return this;
    }

    /** Show a faint mark at the end of every line a newline ends. */
    public TextField lineEnds(boolean show) {
        node.lineEnds(show);
        return this;
    }

    /** Release this field's subscriptions, claims and blink registration. Call when removing it from the tree. */
    @Override
    public void close() {
        commandsSub.close();
        modifierSub.close();
        blink.close();
        FindBar bar = find;
        if (bar != null) {
            bar.close();   // takes its query field's claims with it; the strip goes with this node below
        }
        synchronized (this) {
            for (Scrollbar s : new Scrollbar[]{vbar, hbar}) {
                if (s != null) {
                    s.close();   // stops following the text's scroll; the node goes with this one below
                }
            }
        }
        gui.releaseNode(node);
    }

    // --- formatting spans (§4.4) ---

    /** Replace the whole span set (bulk refresh — e.g. re-running a highlighter). Empty/null clears them. */
    public TextField setSpans(List<Span> newSpans) {
        document.commit(commit, new Edit.SetSpans(newSpans == null ? List.of() : List.copyOf(newSpans)));
        published();
        return this;
    }

    /** Add a single span, keeping the rest (§4.4 single-span update). */
    public TextField addSpan(Span span) {
        if (span != null) {
            List<Span> next = new ArrayList<>(document.value().spans());
            next.add(span);
            document.commit(commit, new Edit.SetSpans(next));
            published();
        }
        return this;
    }

    /** Remove all spans. */
    public TextField clearSpans() {
        return setSpans(List.of());
    }

    /** A snapshot of the current spans. */
    public List<Span> spans() {
        return document.value().spans();
    }

    // --- effects (docs/plans/rich-text.md §1) ---

    /**
     * Say what draws the spans that name {@code key} ({@link Span#effect}); null forgets the key, and its spans draw
     * as plain text. A write to the node, not an edit: the document, its version and the undo history are untouched,
     * and nothing relays out.
     */
    public synchronized TextField effect(String key, dev.vexelray.gui.core.text.Effect effect) {
        java.util.Map<String, dev.vexelray.gui.core.text.Effect> next = new java.util.HashMap<>(effects);
        if (effect == null) {
            next.remove(java.util.Objects.requireNonNull(key, "key"));
        } else {
            next.put(java.util.Objects.requireNonNull(key, "key"), effect);
        }
        effects = java.util.Map.copyOf(next);
        node.effects(effects);
        return this;
    }

    /** The effects this field's spans may name, by key. */
    public java.util.Map<String, dev.vexelray.gui.core.text.Effect> effects() {
        return effects;
    }

    private volatile java.util.Map<String, dev.vexelray.gui.core.text.Effect> effects = java.util.Map.of();

    /**
     * Draw the effect {@code key}'s span quads with {@code values} from the next frame: its look's per-instance floats,
     * in look order (docs/plans/rich-text.md §2). Not an edit: the document and its history never see it, so an
     * application animating a word writes this once a frame, from a {@link dev.vexelray.gui.core.Timing} through
     * {@link #effectValues(String, dev.vexelray.gui.core.Timing, float[], float[])} or from a clock of its own (a
     * song's beat grid). A shadelet named by {@link dev.vexelray.gui.core.text.Effect#spanOffset} has its two floats
     * written over these. Null clears them, and the effect is drawn with zeros.
     *
     * <p>The per-glyph values join these when an effect has a glyph placement, which waits on the engine's
     * {@code canvas-looks.md} §1.
     */
    public synchronized TextField effectValues(String key, float... values) {
        java.util.Objects.requireNonNull(key, "key");
        java.util.Map<String, float[]> next = new java.util.HashMap<>(effectValues);
        if (values == null) {
            next.remove(key);
        } else {
            next.put(key, values.clone());
        }
        effectValues = java.util.Map.copyOf(next);
        node.effectValues(effectValues);
        return this;
    }

    /**
     * Move the effect {@code key}'s values from {@code from} to {@code to} over {@code timing}, on the tree's clock: one
     * write a frame while it runs, and none once it has arrived, so a finished transition wakes no frames. A later call
     * for the same key takes over from wherever this one was; with no timing, or no clock, the values land at once.
     */
    public TextField effectValues(String key, dev.vexelray.gui.core.Timing timing, float[] from, float[] to) {
        if (from.length != to.length) {
            throw new IllegalArgumentException("a transition's two ends carry " + from.length + " and " + to.length
                    + " floats");
        }
        float[] a = from.clone();
        float[] b = to.clone();
        Ramp ramp = Ramp.of(gui, timing);
        if (ramp == null) {
            return effectValues(key, b);
        }
        Object run = new Object();
        effectRuns.put(key, run);
        ramp.run(p -> {
            if (effectRuns.get(key) == run) {
                float[] at = new float[a.length];
                for (int i = 0; i < at.length; i++) {
                    at[i] = (float) (a[i] + (b[i] - a[i]) * p);
                }
                effectValues(key, at);
            }
        }, () -> effectRuns.remove(key, run));
        return this;
    }

    // --- formatting (docs/plans/rich-text.md §4) ---

    /** The chords of {@link #formatting}: Ctrl+B, Ctrl+I, Ctrl+U. */
    public static final Shortcut BOLD = Shortcut.of(Key.B, Modifier.CONTROL);
    public static final Shortcut ITALIC = Shortcut.of(Key.I, Modifier.CONTROL);
    public static final Shortcut UNDERLINE = Shortcut.of(Key.U, Modifier.CONTROL);

    /**
     * What a field's formatting is at its caret: the attributes the next typed character will carry. A state topic
     * keyed by the field's address, so a toolbar shows bold as pressed without reading the spans itself.
     */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Format> FORMAT = Addressed.state(Format.class, Format::field);

    /** The next character typed in {@code field} carries {@code attributes}. */
    public record Format(String field, java.util.Set<Attribute> attributes) implements dev.vexelray.gui.core.Addressed {
        public Format {
            attributes = java.util.Set.copyOf(attributes);
        }

        @Override
        public Object address() {
            return field;
        }
    }

    /**
     * Make this a WYSIWYG field, or stop: Ctrl+B, Ctrl+I and Ctrl+U are claimed while it has focus ({@link #BOLD},
     * {@link #ITALIC}, {@link #UNDERLINE}; an application rebinds one by releasing the claim and claiming its own), typed
     * text carries the typing attributes, and each formatting command is an undo entry of its own. Off by default, so
     * a plain field leaves those chords to the window and types as it always has. One size per field (§4's scope).
     */
    public TextField formatting(boolean on) {
        if (on == formatting) {
            return this;
        }
        formatting = on;
        if (on) {
            Seams.of(gui).claim(node, BOLD, ClaimScope.FOCUSED, () -> toggle(Attribute.BOLD));
            Seams.of(gui).claim(node, ITALIC, ClaimScope.FOCUSED, () -> toggle(Attribute.ITALIC));
            Seams.of(gui).claim(node, UNDERLINE, ClaimScope.FOCUSED, () -> toggle(Attribute.UNDERLINE));
        } else {
            gui.releaseClaim(node, BOLD);
            gui.releaseClaim(node, ITALIC);
            gui.releaseClaim(node, UNDERLINE);
        }
        return this;
    }

    /** Whether this is a WYSIWYG field: see {@link #formatting(boolean)}. */
    public boolean formatting() {
        return formatting;
    }

    /**
     * Turn {@code attribute} on over the selection, or off when all of it has it already: one undo entry. With no
     * selection it changes the typing attributes instead, so the next character typed carries it (or does not). A
     * read-only field does neither.
     */
    public TextField toggle(Attribute attribute) {
        if (readOnly) {
            return this;
        }
        Document d = document.value();
        if (d.hasSelection()) {
            apply(new Edit.Toggle(attribute), true);
            return this;
        }
        java.util.Set<Attribute> next = new java.util.LinkedHashSet<>(typing(d));
        if (!next.remove(attribute)) {
            next.add(attribute);
        }
        synchronized (this) {
            explicitTyping = java.util.Set.copyOf(next);
            explicitAt = d.caret();
        }
        barrier();   // what is typed in other attributes is a step of its own
        announceFormat(d);
        return this;
    }

    /**
     * The attributes the next character typed at the caret will carry: those of the character left of the caret, or a
     * formatting command's with no selection, made since the caret last moved.
     */
    public java.util.Set<Attribute> typing() {
        return typing(document.value());
    }

    /** The attributes in force at {@code offset}: every one some span over that character carries. */
    public java.util.Set<Attribute> formatAt(int offset) {
        return Attribute.at(document.value().spans(), offset);
    }

    private java.util.Set<Attribute> typing(Document d) {
        synchronized (this) {
            if (explicitTyping != null && explicitAt == d.caret()) {
                return explicitTyping;
            }
        }
        int caret = d.caret();
        int from = caret > 0 ? caret - 1 : 0;
        return from < d.length() ? Attribute.at(d.spans(), from) : java.util.Set.of();
    }

    /** Say on {@link #FORMAT} what the next typed character will carry, when that changed. */
    private void announceFormat(Document d) {
        if (!formatting) {
            return;
        }
        java.util.Set<Attribute> now = typing(d);
        if (!now.equals(lastFormat)) {
            lastFormat = now;
            gui.bus().publish(FORMAT, new Format(address(), now));
        }
    }

    private volatile boolean formatting;
    /** A formatting command's typing attributes with no selection, and the caret they were made at. Guarded by this. */
    private java.util.Set<Attribute> explicitTyping;
    private int explicitAt = -1;
    private volatile java.util.Set<Attribute> lastFormat;

    /** The values each effect is drawn with now, by key. */
    public java.util.Map<String, float[]> effectValues() {
        return effectValues;
    }

    private volatile java.util.Map<String, float[]> effectValues = java.util.Map.of();
    /** The transition each key's values are on, so a later one for the key stops the earlier one's writes. */
    private final java.util.Map<String, Object> effectRuns = new java.util.concurrent.ConcurrentHashMap<>();

    // --- hyperlinks ---

    /**
     * Replace this field's hyperlinks. A link is a range of the text that stands for something else
     * ({@link Link}); hold Ctrl (Command on macOS) and every one of them underlines itself, Ctrl+click follows
     * the one under the pointer, and Ctrl+Enter follows the one under the caret.
     *
     * <p>They remap through edits like spans do, so a field whose text is being typed in keeps its links attached
     * to their words with nothing asked of the caller.
     *
     * <p><b>Holding a modifier is the whole of the affordance, and that is on purpose.</b> Nothing appears,
     * moves, or grows under the pointer as it passes over a link, because a control that changes shape when the
     * pointer is merely near it moves the target out from under the click that was already on its way. A held key
     * is a thing the user chose to do, and it reveals every link at once rather than the one the pointer happened
     * to find.
     */
    public TextField links(List<Link> newLinks) {
        this.links = newLinks == null || newLinks.isEmpty() ? List.of() : List.copyOf(newLinks);
        applyLinkCursor();
        mirror();
        return this;
    }

    /** A snapshot of this field's links, in the order they were given. */
    public List<Link> links() {
        return links;
    }

    /** Add one link, keeping the rest. */
    public TextField addLink(Link link) {
        if (link != null) {
            List<Link> next = new ArrayList<>(links);
            next.add(link);
            links(next);
        }
        return this;
    }

    /** Remove every link. */
    public TextField clearLinks() {
        return links(List.of());
    }

    /** The link covering {@code offset}, or null. The first one that covers it, if two overlap. */
    public Link linkAt(int offset) {
        for (Link l : links) {
            if (l.covers(offset)) {
                return l;
            }
        }
        return null;
    }

    /** The modifier state changed: arm or disarm the links, and redraw them if that changed anything. */
    private void armLinks(java.util.Set<Modifier> held) {
        boolean armed = held.contains(Modifier.CONTROL) || held.contains(Modifier.SUPER);
        if (armed == linksArmed) {
            return;
        }
        linksArmed = armed;
        applyLinkCursor();
        mirror();   // a mirror, not a change: the text is the same text, it is only drawn differently
    }

    /**
     * The pointer over an armed field with links in it is over something clickable, so it says so. Cleared back
     * to nothing (the I-beam the field gets for being editable) the moment the modifier is released.
     */
    private void applyLinkCursor() {
        gui.cursor(node, linksArmed && !links.isEmpty() ? CursorShape.POINTER : null);
    }

    /**
     * Follow {@code link}: the target is read as an {@link Address} and {@code Gui.navigate} takes the user there, so
     * a link to {@code "prefs/theme.accent"} opens the preferences window, selects the tab the swatch is on, scrolls to
     * it and focuses it. And it is published on {@link #LINK_FOLLOWED}, which is where an application acts on a target
     * that is not a place in it: a URL to hand to the OS, a file to open, an identifier in its own model. Nothing here
     * interprets a target beyond handing it on, which is what keeps a document unable to make the framework do
     * anything by containing the right string.
     */
    private void activate(Link link) {
        gui.navigate(Address.parse(link.target()));
        gui.bus().publish(LINK_FOLLOWED, new LinkFollowed(address(), link.target()));
    }

    /** The underline the armed links are drawn with — one span each, derived fresh on every mirror. */
    private List<Span> underlineSpans() {
        List<Link> current = links;
        if (current.isEmpty()) {
            return List.of();
        }
        List<Span> out = new ArrayList<>(current.size());
        for (Link l : current) {
            out.add(l.underline());
        }
        return out;
    }

    /** Remap the links through an edit that has just been applied, dropping any whose text was deleted. */
    private void remapLinks(TextEdit diff) {
        List<Link> current = links;
        if (current.isEmpty()) {
            return;
        }
        List<Link> next = new ArrayList<>(current.size());
        for (Link l : current) {
            Link moved = l.remap(diff);
            if (moved != null) {
                next.add(moved);
            }
        }
        links = List.copyOf(next);
    }

    // --- ordered stages: these run on the GUI thread during the input drain, in arrival order ---

    private void onCodePoint(int cp) {
        if (readOnly) {
            return; // a read-only field hears the keyboard for motion and copying, never for content
        }
        if (cp < 0x20 || cp == 0x7F) {
            return; // control characters ride the key channel, never the text channel
        }
        String typed = new String(Character.toChars(cp));
        // A WYSIWYG field types in its typing attributes (rich-text.md §4); a plain one inserts, as it always has.
        apply(formatting ? new Edit.Type(typed, typing(document.value())) : new Edit.Insert(typed), false);
    }

    private void onKey(KeyEvent e) {
        boolean ctrl = e.has(Modifier.CONTROL);
        boolean shift = e.has(Modifier.SHIFT);
        Key k = e.key() == Key.NUMPAD_ENTER ? Key.ENTER : e.key();   // the keypad's Enter is Enter

        // The older clipboard chords, still in a great many Windows hands: Ctrl+Insert copies, Shift+Insert
        // pastes, Shift+Delete cuts. Ahead of motion and deletion, since plain Delete must not also run.
        if (k == Key.INSERT && (ctrl || shift)) {
            if (ctrl) {
                copy();
            } else {
                paste();
            }
            return;
        }
        if (k == Key.DELETE && shift && !ctrl) {
            cut();
            return;
        }

        if (ctrl) {
            switch (k) {
                case A -> { apply(new Edit.SelectAll(), true); return; }
                case C -> { copy(); return; }
                case X -> { cut(); return; }
                case V -> { paste(); return; }
                // Ctrl+Enter follows the link the caret is in. Without it links would be a mouse-only feature,
                // which is not a feature — it is a part of the document only some users can reach.
                case ENTER -> {
                    Link hit = linkAt(document.value().caret());
                    if (hit != null) {
                        activate(hit);
                        return;
                    }
                }
                default -> { /* Ctrl+other falls through to motion (word-jump) below */ }
            }
        }

        Document d = document.value();
        // A plain Left or Right over a selection lands on that side of it rather than stepping from the caret:
        // the selection is what the user is looking at, and stepping would leave the caret one past its edge.
        boolean collapse = !ctrl && !shift && d.hasSelection();
        switch (k) {
            case LEFT -> moveCaret(collapse ? d.selectionStart()
                    : ctrl ? d.previousWord(d.caret()) : d.stepLeft(d.caret()), shift);
            case RIGHT -> moveCaret(collapse ? d.selectionEnd()
                    : ctrl ? d.nextWord(d.caret()) : d.stepRight(d.caret()), shift);
            // Home/End are *visual* line ends on the read-model, so they stop at a wrap, not at a newline.
            // With Ctrl they address the whole document instead, as everywhere else.
            case HOME -> moveCaret(ctrl ? 0 : home(d), shift);
            case END -> moveCaret(ctrl ? d.length() : visualLineEnd(d), shift);
            case UP -> moveByLines(-1, shift);
            case DOWN -> moveByLines(1, shift);
            case PAGE_UP -> moveByLines(-pageLines(), shift);
            case PAGE_DOWN -> moveByLines(pageLines(), shift);
            case BACKSPACE -> { if (!readOnly) { apply(new Edit.DeleteBack(ctrl), ctrl); } }
            case DELETE -> { if (!readOnly) { apply(new Edit.DeleteForward(ctrl), ctrl); } }
            case ENTER -> {
                if (readOnly) {
                    return;   // no newline to insert, and nothing to submit from a field the user cannot fill
                }
                if (multiline) {
                    // A newline is an undo boundary on both sides: without the barriers it is just another
                    // one-character insert continuing the typing run, and a whole multi-line burst collapses
                    // into a single Ctrl+Z. Undo steps read "cd", then the newline, then "ab".
                    apply(new Edit.Insert("\n" + carriedIndent(d)), true);
                    barrier();
                } else {
                    String current = d.text();
                    onSubmit.accept(current);
                    gui.bus().publish(SUBMITTED, new Submitted(address(), current));
                    if (emptiesOnSubmit && !current.isEmpty()) {
                        text("");
                    }
                }
            }
            // Escape lets go of a selection. Anything that owns Escape for itself — a find bar, a dialog — claims
            // it, and a claim is heard before this.
            case ESCAPE -> { if (d.hasSelection()) { moveCaret(d.caret(), false); } }
            default -> { /* not an edit command; typed text arrives via onCodePoint */ }
        }
    }

    /**
     * Where Home goes. In a multiline field it is the code editor's Home: to where the line's indentation ends,
     * and from there to the very start, so one press reaches the text and a second the margin. Only on a hard
     * line's first row — a wrapped continuation has no indentation of its own — and never in a single-line
     * field, where leading blanks are content rather than layout.
     */
    private int home(Document d) {
        int visual = visualLineStart(d);
        if (!multiline || visual != d.lineStart(d.caret())) {
            return visual;
        }
        int indent = d.indentEnd(d.caret());
        return d.caret() == indent ? visual : indent;
    }

    /**
     * The indentation a new line starts with: the line it was split from's, up to the caret — so Enter inside
     * the indentation carries only what is left of the caret. Nothing unless {@link #autoIndent} is on.
     */
    private String carriedIndent(Document d) {
        if (!autoIndent) {
            return "";
        }
        int at = d.selectionStart();
        int start = d.lineStart(at);
        return d.text().substring(start, Math.min(d.indentEnd(at), at));
    }

    /**
     * Map a pointer press/drag to a caret offset via this node's published text metrics, then place/extend.
     *
     * <p>What a press selects depends on which press of a sequence it is ({@link DragEvent#clicks()}): one places
     * the caret, two select the word under the pointer, three the line. Holding the button after a double or a
     * triple and dragging extends by that unit — whole words, whole lines — away from the one first selected, in
     * either direction, so the selection always keeps what the press picked and never ends half way through a
     * word. Shift+press extends the selection that is already there, from its anchor, as Shift+arrow would.
     */
    private void onPointer(DragEvent e) {
        TextMetrics m = node.layout().text();
        if (m == null) {
            return; // not laid out yet, or no glyph metrics available
        }
        int offset = m.offsetAt(e.x(), e.y());
        if (linksArmed && e.phase() == DragEvent.Phase.START) {
            Link hit = linkAt(offset);
            if (hit != null) {
                // Following a link is not a text gesture: the caret does not move and no selection starts, so
                // going somewhere and coming back leaves the document exactly as it was found.
                activate(hit);
                gestureOrigin = null;
                gestureIgnored = true;   // and the rest of the gesture is not one either: no drag-select after it
                return;
            }
        }
        switch (e.phase()) {
            case START -> press(offset, glyphAt(m, offset, e.x()), e.clicks(), e.has(Modifier.SHIFT));
            case MOVE -> drag(offset, glyphAt(m, offset, e.x()));
            case END -> { }
        }
    }

    /**
     * The character the pointer is on, from the caret offset nearest to it: the one before that offset when the
     * pointer is left of it, unless the offset begins its row — left of a row's first character is the margin,
     * not the end of the row above. Word and line gestures ask this; placing a caret asks for the offset.
     */
    private static int glyphAt(TextMetrics m, int offset, float x) {
        return offset > m.lineStart(offset) && x < m.caretX(offset) ? offset - 1 : offset;
    }

    private void press(int offset, int glyph, int clicks, boolean shift) {
        gestureIgnored = false;
        Document d = document.value();
        if (clicks >= 3) {
            gestureLines = true;
            gestureOrigin = lineAt(d, offset);
        } else if (clicks == 2) {
            gestureLines = false;
            gestureOrigin = d.wordAt(glyph);
        } else {
            gestureOrigin = null;
            moveCaret(offset, shift);   // press positions the caret, collapsing any selection — Shift keeps it
            return;
        }
        selectRange(gestureOrigin.start(), gestureOrigin.end());
    }

    private void drag(int offset, int glyph) {
        if (gestureIgnored) {
            return;
        }
        Document.Range origin = gestureOrigin;
        if (origin == null) {
            moveCaret(offset, true);    // drag extends the selection to the pointer
            return;
        }
        Document d = document.value();
        Document.Range under = gestureLines ? lineAt(d, offset) : d.wordAt(glyph);
        if (offset < origin.start()) {
            selectRange(origin.end(), Math.min(under.start(), origin.start()));      // backwards: anchor at its far end
        } else {
            selectRange(origin.start(), Math.max(under.end(), origin.end()));
        }
    }

    /** The hard line at {@code offset}, with its newline: what a triple-click selects, and what a line is to move. */
    private static Document.Range lineAt(Document d, int offset) {
        int end = d.lineEnd(offset);
        return new Document.Range(d.lineStart(offset), end < d.length() ? end + 1 : end);
    }

    /** Select from {@code anchor} to {@code caret}, which may lie on either side of it. */
    private void selectRange(int anchor, int caret) {
        desiredX = Float.NaN;
        apply(new Edit.Select(anchor, caret), false);   // no diff, so this ends the typing run like any caret move
    }

    /**
     * Soft tabs: {@value #SOFT_TAB_WIDTH} spaces, so the document contains no tab characters to disagree over.
     * Over a selection that spans lines, Tab indents those lines instead of replacing them with four spaces —
     * a selection of lines given a Tab is a block being indented, never one being thrown away.
     */
    private void insertSoftTab() {
        Document d = document.value();
        if (d.selectedText().indexOf('\n') >= 0) {
            indentLines(d);
            return;
        }
        apply(new Edit.Insert(" ".repeat(SOFT_TAB_WIDTH)), true);
        barrier();
    }

    /**
     * Indent every line the selection touches by one soft tab, as one undo entry, and keep the selection over the
     * same text. Empty lines are left empty. A selection ending at the very start of a line, as a triple-click
     * leaves it, does not reach into that line.
     */
    private void indentLines(Document d) {
        String text = d.text();
        int from = d.lineStart(d.selectionStart());
        int last = d.selectionEnd();
        if (last > from && text.charAt(last - 1) == '\n') {
            last--;
        }
        int to = d.lineEnd(last);
        String tab = " ".repeat(SOFT_TAB_WIDTH);
        StringBuilder out = new StringBuilder(to - from + SOFT_TAB_WIDTH * 8);
        List<Integer> indented = new ArrayList<>();
        for (int line = from; line <= to; ) {
            int end = text.indexOf('\n', line);
            end = end < 0 || end > to ? to : end;
            if (end > line) {
                indented.add(line);
                out.append(tab);
            }
            out.append(text, line, end);
            if (end < to) {
                out.append('\n');
            }
            line = end + 1;
        }
        int anchor = shifted(d.anchor(), indented);
        int caret = shifted(d.caret(), indented);
        apply(new Edit.Replace(from, to - from, out.toString()), true);
        selectRange(anchor, caret);
        barrier();
    }

    /** Where {@code offset} lands once a soft tab is put at each of {@code lineStarts}: after every one before it. */
    private static int shifted(int offset, List<Integer> lineStarts) {
        int moved = offset;
        for (int start : lineStarts) {
            if (start < offset) {
                moved += SOFT_TAB_WIDTH;
            }
        }
        return moved;
    }

    // --- vertical navigation, as pure widget code over the layout read-model (docs/reference/layout-read-model.md §11.5) ---

    /** Move the caret {@code lines} visual lines (negative = up), keeping the sticky desired column. */
    private void moveByLines(int lines, boolean extend) {
        TextMetrics m = node.layout().text();
        if (m == null || lines == 0) {
            return;
        }
        Document d = document.value();
        if (Float.isNaN(desiredX)) {
            desiredX = m.caretX(d.caret());
        }
        float column = desiredX;   // moveCaret clears it; vertical motion must keep it
        int target = d.caret();
        for (int i = 0; i < Math.abs(lines); i++) {
            int next = lines < 0 ? m.offsetAbove(target, column) : m.offsetBelow(target, column);
            if (next == target) {
                break;   // already at the first/last visual line
            }
            target = next;
        }
        moveCaret(target, extend);
        desiredX = column;   // re-assert after moveCaret cleared it: this move was vertical
    }

    /** How many visual lines fit in the field, for PageUp/PageDown. At least one, so a tiny field still moves. */
    private int pageLines() {
        TextMetrics m = node.layout().text();
        if (m == null) {
            return 1;
        }
        float lineH = m.caretHeight(document.value().caret());
        // viewH is already the text area — inset by the padding, less whatever the scrollbars reserved.
        float viewH = node.layout().viewH();
        return lineH > 0f ? Math.max(1, (int) Math.floor(viewH / lineH)) : 1;
    }

    /** Start of the caret's visual line, falling back to the string start when metrics aren't published yet. */
    private int visualLineStart(Document d) {
        TextMetrics m = node.layout().text();
        return m == null ? 0 : m.lineStart(d.caret());
    }

    /** End of the caret's visual line, falling back to the string end when metrics aren't published yet. */
    private int visualLineEnd(Document d) {
        TextMetrics m = node.layout().text();
        return m == null ? d.length() : m.lineEnd(d.caret());
    }

    // --- find: Ctrl+F over a document that is already here ---

    /** The find bar as it stands, or null before the first Ctrl+F — package-private, so a test can read it. */
    FindBar finder() {
        return find;
    }

    /** Ctrl+F: put the bar up, seeded from the selection when it is one line's worth of text to look for. */
    private void openFind() {
        String selected = document.value().selectedText();
        findBar().open(selected.indexOf('\n') < 0 ? selected : "");
    }

    /** How far in the find bar stands from the field's border box: past the border, with a hair to spare. */
    private static final Length FIND_INSET = Length.rem(0.25f);
    /**
     * The find bar's corner: the field's ({@link Shape#LARGE}) less the bar's inset, so the two curves run parallel
     * in any theme, and a theme that squares the field squares the bar (docs/reference/theming.md).
     */
    private static final Length FIND_CORNER = Shape.LARGE.less(FIND_INSET);

    /**
     * The bar, built on the first ask and kept.
     *
     * <p><b>Lazy by necessity, not by taste.</b> A find bar's query field is itself a {@code TextField}, so a
     * field that built its bar in its constructor would build a bar for the bar's field, and one for that field's,
     * without end. Building it when the chord asks is what terminates the recursion — the bar's own field is
     * single-line, so it is never asked — and it is the honest arrangement anyway: a field nobody searches carries
     * nothing at all, which is the same rule the bar's own hidden-until-asked-for strip follows.
     *
     * <p><b>Floating over the text, not stacked above it.</b> A field is one node, placed and sized by the
     * application; a bar in the flow would need a wrapper the application never asked for and cannot see. So the
     * bar is a floating child of the field itself: it takes nothing from the layout, moves and hides with the box
     * it is anchored to, and opening it reflows nothing — which matters more here than in a tree, because
     * reflowing a wrapped editor re-wraps every line under the caret.
     *
     * <p><b>Docked, so it covers nothing.</b> A float alone lies over the first lines and over the top of the
     * scrollbar, the × on it included. Docked, the field's text area and its scrollbar both start below the bar:
     * the text moves down by the bar's height and is not re-wrapped, since the width is untouched.
     */
    private synchronized FindBar findBar() {
        if (find == null) {
            FindBar bar = new FindBar(gui, node, new Finder());
            // Inset past the field's border, its corners the well's radius less the inset so the two curves run
            // parallel — a bar laid on the border box squared off the well.
            bar.strip()
                    .corner(FIND_CORNER)
                    .elevation(gui.theme().elevation(Relief.RAISED));  // lifted off the well, because it covers the first line
            node.append(bar.inset(FIND_INSET).floatAt(Length.ZERO, Length.ZERO).dock(true));
            find = bar;
        }
        return find;
    }

    /**
     * What the bar asks of the field. Every one of these is a lookup over an immutable snapshot plus one commit:
     * the text is already in memory, so a search here costs nothing worth interrupting — the opposite of the
     * tree's, which fetches the hierarchy it walks and stops at the first answer it can. That is what lets this
     * one know every match, and Shift+Enter step back through them without a second way of searching.
     */
    private final class Finder implements FindBar.Search {

        /**
         * A new query, answered from the caret rather than from the top: the text is in front of the user and the
         * match they mean is the next one from where they are looking. Inclusive of a match starting exactly at
         * the caret, so extending a query keeps the answer it has already found instead of stepping off it.
         */
        @Override
        public void first(String query) {
            List<int[]> all = searchFor(query);
            go(all, from(all, document.value().selectionStart(), true));
        }

        @Override
        public void next(String query) {
            List<int[]> all = searchFor(query);
            go(all, from(all, document.value().selectionStart(), false));
        }

        @Override
        public void previous(String query) {
            List<int[]> all = searchFor(query);
            go(all, before(all, document.value().selectionStart()));
        }

        /**
         * The bar is away. The washes go with it, and the selection deliberately does not: the caret is left on
         * the match, so Escape hands back a field ready to have that word typed over.
         */
        @Override
        public void closed() {
            findQuery = "";
            findSpans = List.of();
            mirror();
        }
    }

    /** Adopt {@code q} as what is being searched for, and answer every place it occurs. */
    private List<int[]> searchFor(String q) {
        findQuery = q == null ? "" : q;
        return matches(document.value().text());
    }

    /**
     * Select match {@code i}, or answer the miss — either way the bar is told, because a search that found
     * nothing has still answered and a search that landed where it already was has still been asked.
     */
    private void go(List<int[]> all, int i) {
        if (i >= 0) {
            int[] m = all.get(i);
            apply(new Edit.Select(m[0], m[1]), true);
        }
        mirror();   // a no-op commit publishes nothing, and the count and the washes are due regardless
    }

    /**
     * Recompute what the search says about the document as it now is: a wash on every match except the one the
     * selection is sitting on, and a count on the bar.
     *
     * <p>Derived at the mirror rather than stored, which is what makes an edit under an open bar safe: there is no
     * match list to go stale, no highlight left attached to text that moved. The matches are a pure function of
     * the text and the query, the current one a pure function of the selection, and all of it is re-read here
     * whenever anything about the document changes.
     */
    private void refreshFind(Document d) {
        FindBar bar = find;
        if (bar == null) {
            return;
        }
        if (findQuery.isEmpty()) {
            findSpans = List.of();
            bar.status("");
            return;
        }
        List<int[]> all = matches(d.text());
        if (all.isEmpty()) {
            findSpans = List.of();
            bar.status("No match");
            return;
        }
        List<Span> washes = new ArrayList<>(all.size());
        int current = -1;
        for (int i = 0; i < all.size(); i++) {
            int[] m = all.get(i);
            if (m[0] == d.selectionStart() && m[1] == d.selectionEnd()) {
                current = i;   // the one the caret is on wears the selection, so it does not also wear a wash
            } else {
                washes.add(Span.background(m[0], m[1], Role.SELECTION));
            }
        }
        findSpans = washes;
        bar.status(current >= 0
                ? (current + 1) + " of " + all.size()
                : all.size() + (all.size() == 1 ? " match" : " matches"));
    }

    /** A match list, together with the exact text and query it was read from. */
    private record Matches(String text, String query, List<int[]> found) { }

    /**
     * Every place the current query occurs in {@code text}, in document order.
     *
     * <p>Cached on the <em>identity</em> of the text, not its value: a caret move publishes a new document over
     * the same {@code String}, so the list survives every motion key and every step between matches, and is
     * recomputed only when the characters actually change. Which is also why it can be recomputed at the mirror
     * without a thought — the expensive case is the one that happens once per edit.
     */
    private List<int[]> matches(String text) {
        String q = findQuery;
        Matches cached = findCache;
        if (cached != null && cached.text() == text && cached.query().equals(q)) {
            return cached.found();
        }
        List<int[]> found = occurrences(text, q);
        findCache = new Matches(text, q, found);
        return found;
    }

    /**
     * Every non-overlapping, case-insensitive occurrence of {@code query} in {@code text}.
     *
     * <p>Compared region by region rather than by lower-casing both sides. Case mapping can change a string's
     * length — {@code İ} folds to two characters — so an offset found in a folded copy can point somewhere else
     * in the real text, and a highlight one character out is a highlight over the wrong word.
     */
    private static List<int[]> occurrences(String text, String query) {
        int q = query.length();
        if (q == 0 || text.length() < q) {
            return List.of();
        }
        List<int[]> found = new ArrayList<>();
        for (int i = 0; i + q <= text.length(); i++) {
            if (text.regionMatches(true, i, query, 0, q)) {
                found.add(new int[]{i, i + q});
                i += q - 1;   // matches do not overlap, so "aa" occurs twice in "aaaa" and not three times
            }
        }
        return found;
    }

    /** The first match at (or, when stepping, after) {@code offset}, wrapping to the first; -1 if there are none. */
    private static int from(List<int[]> all, int offset, boolean inclusive) {
        for (int i = 0; i < all.size(); i++) {
            int at = all.get(i)[0];
            if (inclusive ? at >= offset : at > offset) {
                return i;
            }
        }
        return all.isEmpty() ? -1 : 0;
    }

    /** The last match before {@code offset}, wrapping round to the last of all; -1 if there are none. */
    private static int before(List<int[]> all, int offset) {
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i)[0] < offset) {
                return i;
            }
        }
        return all.isEmpty() ? -1 : all.size() - 1;
    }

    // --- context menu ---

    /**
     * The field's own contribution to a right click: the clipboard, in the order every platform puts it, with each
     * action greyed when it cannot apply — Copy and Cut without a selection, Paste with an empty clipboard. A
     * read-only field offers Copy alone, because the other two are exactly the channel it closed.
     *
     * <p>Runs on the GUI thread at the moment of the click, which is what lets it read the selection and the
     * clipboard rather than guess: the menu is a statement about the field as it is right now.
     * It is the widget library's, so it may (T7.5). An application adds to it by declaring the node's menu,
     * {@code gui.menu(field.node(), menu)}, whose lines follow these behind a rule and each send a message.
     */
    private void defaultMenu(MenuSink menu) {
        boolean hasSelection = !document.value().selectedText().isEmpty();
        menu.item(dev.vexelray.gui.icons.Icon.COPY, "Copy", hasSelection, this::copy);
        if (!readOnly) {
            String clip = gui.clipboard().get();
            menu.item(dev.vexelray.gui.icons.Icon.CUT, "Cut", hasSelection, this::cut)
                    .item(dev.vexelray.gui.icons.Icon.PASTE, "Paste", clip != null && !clip.isEmpty(), this::paste);
        }
    }

    // --- clipboard (I/O kept off the commit) ---

    /**
     * Ctrl+C: the selection as text and, when any span is over it, as HTML beside it (docs/plans/rich-text.md §3), so a
     * rich editor keeps its formatting and a terminal gets the text.
     */
    private void copy() {
        TextClipboard.Clip clip = selectionClip(true);
        if (clip != null) {
            gui.clipboard().set(clip);
        }
    }

    /** Ctrl+Shift+C ({@link #COPY_PLAIN}): the selection as text alone. */
    private void copyPlain() {
        TextClipboard.Clip clip = selectionClip(false);
        if (clip != null) {
            gui.clipboard().set(clip);
        }
    }

    /** The selection as a clip, with its HTML when {@code formatted} and it has formatting; null when empty. */
    private TextClipboard.Clip selectionClip(boolean formatted) {
        Document d = document.value();
        String sel = d.selectedText();
        if (sel.isEmpty()) {
            return null;
        }
        int lo = d.selectionStart();
        int hi = d.selectionEnd();
        boolean styled = false;
        for (Span sp : d.spans()) {
            styled |= sp.start() < hi && sp.end() > lo;
        }
        return new TextClipboard.Clip(sel, formatted && styled
                ? dev.vexelray.gui.core.text.SpanHtml.write(d.text(), lo, hi, d.spans(), gui.theme()) : null);
    }

    private void cut() {
        if (readOnly) {
            return;
        }
        TextClipboard.Clip clip = selectionClip(true);
        if (clip == null) {
            return;
        }
        gui.clipboard().set(clip);
        apply(new Edit.Insert(""), true);   // Insert("") over a selection deletes it
    }

    /**
     * Ctrl+V: what {@link #clipReader} makes of the clipboard, its text inserted as one undo entry and its spans laid
     * over what was inserted.
     */
    private void paste() {
        if (readOnly) {
            return;
        }
        ClipReader.Pasted pasted = clipReader.read(gui.clipboard().clip());
        String clip = pasted.text();
        if (clip == null || clip.isEmpty()) {
            return;
        }
        // A single-line field flattens embedded newlines; a multiline one keeps them (normalising CRLF first). Spans
        // come only with text the reader made, which has no CR, so their offsets survive both.
        String insert = multiline
                ? clip.replace("\r\n", "\n").replace('\r', '\n')
                : clip.replace('\n', ' ').replace('\r', ' ');
        // A paste is its own undo entry, never merged with typing; its spans ride in the same edit, so one undo takes
        // both away and one redo brings both back.
        List<Span> spans = insert.length() == clip.length() ? pasted.spans() : List.of();
        apply(new Edit.Paste(insert, spans), true);
    }

    /**
     * Read pastes through {@code reader}: {@link ClipReader#SPANS} (the default) keeps what spans can hold of a copy's
     * HTML, {@link ClipReader#PLAIN} takes the text alone, and an application's own parser can keep more.
     */
    public TextField clipReader(ClipReader reader) {
        this.clipReader = reader == null ? ClipReader.SPANS : reader;
        return this;
    }

    private volatile ClipReader clipReader = ClipReader.SPANS;

    /**
     * Copy without formatting: claimed while the field has focus, so an application rebinds it by releasing this claim
     * on {@link #node()} ({@code gui.releaseClaim}) and claiming its own chord.
     */
    public static final Shortcut COPY_PLAIN = Shortcut.of(Key.C, Modifier.CONTROL, Modifier.SHIFT);

    // --- commit + history ---

    /**
     * Commit {@code edit} and record it for undo. The monitor spans commit-and-record so the diff pushed onto the
     * history is the one this commit produced — it guards the <em>history</em>, not the document, which readers
     * reach lock-free through the {@code State}.
     *
     * @param barrierBefore start a fresh undo entry rather than merging into the run in progress
     */
    private void apply(Edit edit, boolean barrierBefore) {
        synchronized (this) {
            History history = history();
            if (barrierBefore) {
                history.barrier();
            }
            Document before = document.value();
            document.commit(commit, edit);
            Document after = document.value();
            if (after == before) {
                return;   // a no-op edit burns no version and no history entry
            }
            TextEdit diff = after.lastEdit();
            if (diff != null) {
                remapLinks(diff);   // links follow their text, exactly as the document's own spans do
                // The way back from what was just applied. Its spans too, when the edit laid any of its own (a
                // paste's, typing attributes) that a remap of the inverse could not take off again.
                boolean formats = formatting || edit instanceof Edit.Paste p && !p.spans().isEmpty();
                history.record(new TextChange(diff.inverse(), formats ? before.spans() : null));
            } else if (after.lastFormat() != null) {
                // The user's formatting (rich-text.md §4): an entry of its own, which no typing run continues.
                history.barrier();
                history.record(new FormatChange(after.lastFormat().inverse(), after.text()));
                history.barrier();
            } else {
                history.barrier();   // a caret/selection move ends the current typing run
            }
        }
        published();
    }

    /** Move the caret (or extend the selection), which also ends the current undo run. */
    private void moveCaret(int to, boolean extend) {
        desiredX = Float.NaN;
        apply(new Edit.Caret(to, extend), false);
    }

    /** Force the next edit to start its own undo entry. */
    private void barrier() {
        history().barrier();
    }

    /**
     * One history entry: the {@link TextEdit} to replay, in absolute coordinates. An entry is always the way
     * <em>back</em> from something already applied, so the edit it holds is the inverse of the one the user made;
     * applying it hands back the edit that redoes it, and the two directions cannot drift apart.
     */
    private final class TextChange implements Change {

        private final TextEdit edit;
        /** The spans this entry puts back, or null to leave them as the edit's remap makes them. */
        private final List<Span> spans;

        TextChange(TextEdit edit, List<Span> spans) {
            this.edit = edit;
            this.spans = spans;
        }

        /** The field this entry edits: entries from two fields in one shared history are never one run. */
        TextField owner() {
            return TextField.this;
        }

        @Override
        public Change apply() {
            // Absolute, not re-resolved: an undo restores a specific prior state, so unlike an input edit it must
            // not be resolved against wherever the caret has since moved to.
            List<Span> was = document.value().spans();
            document.commit(commit, spans == null
                    ? new Edit.Replace(edit.at(), edit.removed().length(), edit.inserted())
                    : new Edit.Restore(edit.at(), edit.removed().length(), edit.inserted(), spans));
            // Published here rather than by whoever asked: in a shared history the asker is the window's undo, on
            // a handler thread, and knows nothing about text.
            published();
            return new TextChange(edit.inverse(), spans == null ? null : was);
        }

        /** The field itself, so an undo in a shared history takes the user to the text it is about to change. */
        @Override
        public Target target() {
            return Target.node(node.id());
        }

        /**
         * A diff applies only to the text it was computed against: the span it replaces must still read what this
         * edit left there. Anything else — the content was set over the top, or a program edited it — is a
         * conflict, because replaying the diff would corrupt the document rather than restore it. A read-only
         * field refuses, as it refuses the user's own typing.
         */
        @Override
        public Check check() {
            if (readOnly) {
                return Check.REFUSED;
            }
            String text = document.value().text();
            int end = edit.at() + edit.removed().length();
            if (edit.at() < 0 || end > text.length() || !text.startsWith(edit.removed(), edit.at())) {
                return Check.CONFLICT;
            }
            return Check.OK;
        }

        @Override
        public Change coalesce(Change following) {
            if (!(following instanceof TextChange next) || next.owner() != TextField.this) {
                return null;   // not this field's entry; nothing here can speak for it
            }
            // Both entries are inverses, so the run test — which is about what the user did — reads them forward.
            TextEdit first = edit.inverse();
            TextEdit second = next.edit.inverse();
            return canCoalesce(first, second) ? new TextChange(merge(first, second).inverse(), spans) : null;
        }
    }

    /**
     * One formatting entry (rich-text.md §4): the spans to put back over a text the formatting did not change. Like
     * {@link TextChange}, always the way back, so applying it hands back the entry that redoes it.
     */
    private final class FormatChange implements Change {

        private final dev.vexelray.gui.core.text.SpanEdit back;
        /** The text it was made over: a formatting entry applies to that text and no other. */
        private final String text;

        FormatChange(dev.vexelray.gui.core.text.SpanEdit back, String text) {
            this.back = back;
            this.text = text;
        }

        @Override
        public Change apply() {
            document.commit(commit, new Edit.Reformat(back.after()));
            published();
            return new FormatChange(back.inverse(), text);
        }

        @Override
        public Target target() {
            return Target.node(node.id());
        }

        /** The text it formatted must still be the text; a read-only field refuses, as it refuses Ctrl+B. */
        @Override
        public Check check() {
            if (readOnly) {
                return Check.REFUSED;
            }
            return document.value().text().equals(text) ? Check.OK : Check.CONFLICT;
        }
    }

    private static boolean isInsert(TextEdit t) {
        return t.removed().isEmpty() && !t.inserted().isEmpty();
    }

    private static boolean isDelete(TextEdit t) {
        return t.inserted().isEmpty() && !t.removed().isEmpty();
    }

    /** Whether {@code e} continues {@code top}'s run: contiguous single-char typing, or backspace/forward-delete. */
    private static boolean canCoalesce(TextEdit top, TextEdit e) {
        if (isInsert(top) && isInsert(e) && e.inserted().length() == 1 && e.at() == top.insertedEnd()) {
            return true; // typing run: "a" then "b" at the caret
        }
        if (isDelete(top) && isDelete(e) && e.removed().length() == 1 && e.removedEnd() == top.at()) {
            return true; // backspace run: deletions extending leftward
        }
        return isDelete(top) && isDelete(e) && e.removed().length() == 1 && e.at() == top.at();
        // forward-delete run: repeated deletions at the same caret
    }

    private static TextEdit merge(TextEdit top, TextEdit e) {
        if (isInsert(top)) {
            return new TextEdit(top.at(), "", top.inserted() + e.inserted());
        }
        if (e.removedEnd() == top.at()) {
            return new TextEdit(e.at(), e.removed() + top.removed(), ""); // backspace: e is left of top
        }
        return new TextEdit(top.at(), top.removed() + e.removed(), "");    // forward-delete: e at the caret
    }

    /**
     * Ctrl+Z in this field: the history it records into, through the window's two-press undo, so an entry for
     * another control is revealed before it is undone and a refusal is shown rather than swallowed. A read-only
     * field's own entries refuse in their check.
     *
     * <p><b>A past of its own that is empty falls through.</b> A document or an inline editor claims Ctrl+Z while it
     * has focus, and a claim cannot decline — so without this, a name field focused just after the command that made
     * it would swallow Ctrl+Z with nothing to undo, and the user's last step stayed out of reach until they clicked
     * away. With nothing of its own left, the press goes to the history its tree binds above it, as it would had this
     * field no history of its own.
     */
    private void undo() {
        gui.undo(pressed(own, History::canUndo));
    }

    private void redo() {
        gui.redo(pressed(own, History::canRedo));
    }

    /** The history a press here goes to: this field's own while {@code has} something there, else the one above. */
    private History pressed(History mine, java.util.function.Predicate<History> has) {
        if (mine != null && has.test(mine)) {
            return mine;
        }
        History above = Seams.of(gui).historyFor(node);
        return above != null ? above : mine != null ? mine : fallback;
    }

    // --- publication: mirror to the retained node, then notify the application ---

    /**
     * Mirror the document onto the retained node and notify the application.
     *
     * <p>The mirror is one atomic value going onto three node props — the node model still carries them
     * separately, but they are written from a single immutable snapshot, so they can no longer describe different
     * versions of the document. The notification is a message: whatever the application does about it runs where its
     * logic runs, never in the frame.
     */
    private void published() {
        Document d = mirror();   // the document the node was just given, so the notification carries that one
        // The version read after the mirror can be newer than d when another writer committed in between, which
        // only makes a Replace computed from this text stale sooner: it is never older than the text it is sent with.
        announce(d, document.version());
        onChange.accept(d.text());
        if (d.caret() != lastCaret) {
            lastCaret = d.caret();
            gui.bus().publish(CARET, caret(address(), d));
        }
        announceFormat(d);
    }

    /** Where the caret was last announced, so a commit that moved nothing of it announces nothing. */
    private volatile int lastCaret = -1;

    /** {@code d}'s caret, as line and column counted from 1. */
    static Caret caret(String field, Document d) {
        String text = d.text();
        int at = Math.min(d.caret(), text.length());
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < at; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        return new Caret(field, at, line, at - lineStart + 1);
    }

    /**
     * The mirror alone, with no notification: the node says what the document says.
     *
     * <p>Separate from {@link #published()} because a search changes what the widget shows about a document
     * without changing the document — a miss, or a step that landed where the caret already was. That is a mirror
     * and not a change, and telling the application its text changed when it did not is a lie it would act on.
     *
     * @return the document that was mirrored, so a caller that also notifies names the same one
     */
    private Document mirror() {
        Versioned<Document> v = document.current();
        Document d = v.value();
        refreshFind(d);   // before the spans below are written, since it decides what is added to them
        node.text(d.text());
        node.caret(placedCaret(d));
        node.selection(d.anchor(), d.caret());
        List<Span> washes = findSpans;
        // The link underlines are derived here and nowhere else: they exist for exactly as long as the modifier
        // is held, so storing them would mean a link that could not stop being underlined. Added on top of the
        // document's own spans for the same reason the find wash is — the document says how its text is
        // formatted, and this is the widget saying what is currently reachable.
        List<Span> underlines = linksArmed ? underlineSpans() : List.of();
        if (washes.isEmpty() && underlines.isEmpty()) {
            node.spans(d.spans());
        } else {
            List<Span> all = new ArrayList<>(d.spans().size() + washes.size() + underlines.size());
            all.addAll(d.spans());
            all.addAll(washes);
            all.addAll(underlines);
            node.spans(all);
        }
        blink.wake();
        return d;
    }

    private void onFocus(FocusEvent e) {
        focused = e.gained();
        // While it is being worked in, a field whose text is cut off grows over its neighbours to show it whole, as
        // far as the room it is in, and gives the room back when it loses focus. One that fits does not change
        // (Node.overhang; docs/plans/scrolling.md §7.3).
        //
        // Focus that a press brought grows the field when that press is released, not before: growing moves what
        // is under the pointer (a find bar's x at the field's right edge, text near the window's edge), and a press
        // and its release must land on the same thing. Keyboard and program focus grow at once.
        // A pointer focus always comes from a press, and it is announced before the press is: so this waits for the
        // pointer to leave PRESSED rather than asking whether it is in it now.
        if (focused && e.cause() == FocusCause.POINTER) {
            growOnRelease = true;
        } else {
            growOnRelease = false;
            node.overhang(focused && overhang);
        }
        if (focused) {
            node.caret(document.value().caret());
            node.caretOn(true);
        } else {
            node.caret(placedCaret(document.value()));
            node.caretOn(false);
            // Leaving ends the run: typing here, going elsewhere and coming back to type more is two steps.
            barrier();
        }
    }

    /**
     * Where the node is told the caret is: nowhere when the field is neither focused nor being searched. While its
     * find bar is up the keyboard is in the bar, but the caret still places the view — it is what the layout
     * follows, so a step to a match below the fold scrolls to it. Not drawn there: the blink runs only on focus.
     */
    private int placedCaret(Document d) {
        FindBar bar = find;
        return focused || (bar != null && bar.isOpen()) ? d.caret() : -1;
    }
}
