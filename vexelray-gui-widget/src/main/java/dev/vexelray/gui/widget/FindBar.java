package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.icons.Icon;
import dev.vexelray.gui.icons.IconView;
import dev.vexelray.text.TextLayout;
import sibarum.tactroller.api.Key;
import sibarum.atchung.Subscription;
import sibarum.tactroller.api.Modifier;

import java.util.function.Supplier;

/**
 * The bar a find gesture is: a strip that is not there until Ctrl+F asks for it, carrying one query field and one
 * line of status about the answer — where typing searches, Enter steps to the next match, Shift+Enter to the
 * previous one, and Escape (or the × at its end) puts the bar away and hands the keyboard back.
 *
 * <p><b>The second thing to be searched is what makes this a widget.</b> The tree grew this bar first, and a
 * multiline field wants the same one: the same chord, the same keys, the same strip in the same place. What the
 * two do <em>not</em> share is what a search costs — walking a lazy hierarchy fetches it, so the tree stops at
 * the first match and reports "No match" only after reaching the end, while a field's text is already in memory
 * and can afford to count every match and say "3 of 17". That difference is the whole of {@link Search}: this
 * class owns the bar and the gesture, and knows nothing about what a match is or how dearly it was bought.
 *
 * <p><b>Hidden is not merely invisible.</b> A hidden node takes no space, draws nothing and is no Tab stop, so a
 * thing nobody searches is the thing there was before there was searching — which is the only honest way to add a
 * bar that appears. Asking for it is a chord, never a hover: chrome that arrives because the pointer came near
 * would move the target out from under it.
 */
final class FindBar implements AutoCloseable {

    /** The bar's padding: tight, so it covers as little of the field's first line as it can. The bar's own. */
    private static final Length PAD = Length.dp(3);

    /**
     * The chord that opens a bar. Package-visible because an owner that stops being searchable has to hand it
     * back ({@code gui.releaseClaim(node, FindBar.FIND)}) — a claim outlives the reason it was made otherwise.
     */
    static final Shortcut FIND = Shortcut.of(Key.F, Modifier.CONTROL);

    /** Escape shuts the bar; Shift+Enter steps backwards, which plain Enter (a submit) cannot express. */
    private static final Shortcut ESCAPE = Shortcut.of(Key.ESCAPE);
    private static final Shortcut STEP_BACK = Shortcut.of(Key.ENTER, Modifier.SHIFT);

    /**
     * What the thing being searched has to be able to do. All four run on the GUI thread, and none may block: a
     * search that needs more than a frame walks a step at a time (the tree's waits on each level). None of them may
     * assume it is the only one in flight: a bar that supersedes searches is a bar whose owner can be asked twice.
     */
    interface Search {

        /** Search for {@code query} afresh — a query nobody has seen, so the answer is the first one there is. */
        void first(String query);

        /** Step to the answer after the current one, wrapping past the last. */
        void next(String query);

        /** Step to the answer before the current one, wrapping past the first. */
        void previous(String query);

        /**
         * The bar is away: stop showing whatever the search was showing. The bar itself decides where the keyboard
         * goes — back to the owner when it was put away, wherever it already went when it was left.
         */
        void closed();
    }

    private final Gui gui;
    private final Node owner;
    private final Subscription focusSub;
    private final Node bar;
    private final TextField field;
    private final Node statusLine;
    private final Search search;

    /** What showing and hiding the bar toggles: the strip itself, or the frame {@link #inset} put round it. */
    private volatile Node toggled;

    /** Whether the bar is up. Kept here because a {@link Node} handle is write-only — it is told, never asked. */
    private volatile boolean shown;

    /** The status last written, for the same reason: so writing it again can be skipped. */
    private volatile String reported = "";

    /**
     * Build a bar, shut, searching {@code owner} through {@code search}. The owner places {@link #node()} and
     * opens it with {@link #openOn} or {@link #open}.
     */
    FindBar(Gui gui, Node owner, Search search) {
        this.gui = gui;
        this.owner = owner;
        this.search = search;
        this.field = new TextField(gui);
        this.field.node().width(Length.grow(1)).height(Length.rem(2f));
        this.statusLine = gui.text("")
                .width(Length.rem(7))
                .textSize(Type.BODY.times(0.85f))
                .textColor(Role.DIM)
                .align(TextLayout.HAlign.RIGHT, TextLayout.VAlign.MIDDLE);
        // The way out that does not need the keyboard: Escape is the gesture, this is the same thing for a hand
        // already on the mouse. Not a Tab stop — Tab from the query would land on a button whose only job Escape
        // already does from where the caret is.
        Node exit = new IconButton(gui, Icon.CLOSE, "Close find")
                .size(Length.rem(1.5f), Length.rem(0.875f))
                .ink(Role.FAINT)
                .onPress(this::dismiss)
                .node();
        gui.focusable(exit, false);
        // Stepping for a hand on the mouse, as Enter and Shift+Enter are for one on the keys; not Tab stops either.
        Node previous = new IconButton(gui, Icon.CHEVRON_UP, "Previous match")
                .size(Length.rem(1.5f), Length.rem(0.875f)).onPress(() -> search.previous(query())).node();
        Node next = new IconButton(gui, Icon.CHEVRON_DOWN, "Next match")
                .size(Length.rem(1.5f), Length.rem(0.875f)).onPress(() -> search.next(query())).node();
        gui.focusable(previous, false);
        gui.focusable(next, false);
        // A magnifier before the query says what the field is for, the way every find bar does.
        Node lens = IconView.of(gui, Icon.SEARCH).size(Length.rem(0.875f)).tint(Role.DIM).node();
        this.bar = gui.row()
                .width(Length.FILL)
                .visible(false)
                .gap(Length.dp(6))
                .padding(PAD, PAD)
                .alignItems(AlignItems.CENTER)
                .background(Role.CHROME)
                .scroll(false, false)
                .children(lens, field.node(), statusLine, previous, next, exit);
        this.toggled = bar;

        // Every edit of the query is a search of its own, which is what makes it incremental: typing "src" is
        // three searches, and the owner is free to abandon the first two. Enter is the same query asked again from
        // where the last answer left off, so the two together are find and find-next.
        field.onChange(search::first);
        field.onSubmit(search::next);
        // Shift+Enter cannot arrive as a submit — a submit carries no modifiers — so it is a claim, like the two
        // below. Claims rather than key handlers throughout: they preempt, so Escape here never also reaches the
        // field as a keystroke, and the query field keeps Enter for stepping instead of for anything else.
        Seams.of(gui).claim(field.node(), STEP_BACK, ClaimScope.FOCUSED, () -> search.previous(query()));
        Seams.of(gui).claim(field.node(), ESCAPE, ClaimScope.FOCUSED, this::dismiss);
        // Ctrl+F again, with the caret already in the bar, selects the query rather than opening a second bar:
        // the chord means "search for something", and the something you would type replaces what is there.
        Seams.of(gui).claim(field.node(), FIND, ClaimScope.FOCUSED, () -> field.select(0, field.text().length()));
        // A bar belongs to the conversation between its owner and its query: focus anywhere else is the user
        // having left both, and a bar left up over a field nobody is in is chrome covering text for no one.
        this.focusSub = gui.bus().subscribe(gui.focusEvents(), e -> left());
    }

    /**
     * Open this bar with Ctrl+F while the owner holds focus, seeded with whatever {@code seed} supplies.
     *
     * <p>{@link ClaimScope#FOCUSED}, so the chord belongs to the owner only while the owner is the thing being
     * keyboarded — an application's own Ctrl+F keeps working everywhere else, and this outranks nothing.
     */
    FindBar openOn(Supplier<String> seed) {
        Seams.of(gui).claim(owner, FIND, ClaimScope.FOCUSED, () -> open(seed == null ? "" : seed.get()));
        return this;
    }

    /**
     * What the owner places — in flow above the thing it searches, or floating over it — and what shows and hides:
     * the strip, or the frame round it once {@link #inset} has made one.
     */
    Node node() {
        return toggled;
    }

    /** The strip itself, framed or not — for an owner styling its shape, and a test measuring where it landed. */
    Node strip() {
        return bar;
    }

    /**
     * Wrap the strip in a transparent frame {@code by} in from every edge, and return the frame for the owner to
     * place instead of {@link #node()}. For an owner that floats the bar over itself: a float is placed against
     * the parent's border box, so a bar that fills it sits on the parent's border and squares off its rounded
     * corners. The frame is what shows and hides from here on, so a shut bar leaves no empty margin to be hit,
     * and it is what {@link #node()} answers.
     */
    Node inset(Length by) {
        bar.visible(true);
        Node frame = gui.row()
                .width(Length.FILL)
                .padding(by)
                .visible(shown)
                .scroll(false, false)
                .children(bar);
        toggled = frame;
        return frame;
    }

    /** The status line, for an owner that wants to restyle it and for a test that wants to read it. */
    Node statusNode() {
        return statusLine;
    }

    /** The query field's node — where the caret goes while the bar is up. */
    Node queryNode() {
        return field.node();
    }

    /** What is being searched for right now. */
    String query() {
        return field.text();
    }

    /** Whether the bar is up &mdash; the {@code isOpen} every transient overlay here answers. */
    boolean isOpen() {
        return shown;
    }

    /**
     * Put the bar up with {@code seed} in it and the caret after it.
     *
     * <p>Setting the query <em>is</em> a search: the field publishes the change, so a seeded bar arrives with its
     * first answer already found and an empty one arrives having cleared the last. Ctrl+F therefore starts a
     * search rather than resuming one, and an owner that seeds from the selection has said "this, then" in one
     * gesture.
     */
    void open(String seed) {
        status("");
        shown = true;   // before the seed, whose search is the first an open bar answers
        toggled.visible(true);
        field.text(seed == null ? "" : seed);
        gui.focus(field.node());
    }

    /** Shut the bar, tell the owner, and give the keyboard back to the thing being searched. */
    void dismiss() {
        if (hide()) {
            gui.focus(owner);
        }
    }

    /**
     * Focus moved: shut the bar if it went somewhere that is neither the owner nor the query — leaving the
     * keyboard where it went. Read from the focus as it stands rather than from the event, so the two halves of
     * one move, and a move that has since been overtaken, all ask the same question and get the same answer.
     */
    private void left() {
        long now = Seams.of(gui).focusState().nodeId();
        if (shown && now != owner.id() && now != field.node().id()) {
            hide();
        }
    }

    /** Put the bar away and tell the owner, once: false when it was already away. */
    private synchronized boolean hide() {
        if (!shown) {
            return false;
        }
        shown = false;
        toggled.visible(false);
        status("");
        search.closed();
        return true;
    }

    /**
     * Report the last answer — "3 of 17", "No match", "Searching…". Empty says nothing at all.
     *
     * <p>Written only when it changes. A node handle is told, never asked, so nothing downstream can notice that a
     * prop was set to what it already held — and an owner that recomputes its answer every time the caret moves
     * would otherwise post a mutation per keystroke saying the same thing.
     */
    void status(String text) {
        String next = text == null ? "" : text;
        if (!next.equals(reported)) {
            reported = next;
            statusLine.text(next);
        }
    }

    /** Release the query field (and with it every claim registered on it). The strip goes with its owner's tree. */
    @Override
    public void close() {
        focusSub.close();
        field.close();
    }
}
