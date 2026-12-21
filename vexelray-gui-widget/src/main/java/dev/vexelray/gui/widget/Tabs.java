package dev.vexelray.gui.widget;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.Timing;
import dev.vexelray.gui.core.spi.Seams;
import sibarum.atchung.Topic;
import dev.vexelray.gui.core.Addressed;
import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.style.Finish;
import dev.vexelray.gui.core.style.Relief;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Density;
import dev.vexelray.gui.core.style.Type;
import dev.vexelray.gui.core.style.Shape;
import dev.vexelray.gui.draw.Picture;
import dev.vexelray.gui.scroll.Scrollbar;
import dev.vexelray.gui.scroll.Scrollbars;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.text.TextLayout;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * A tabbed panel: a row of headers over a stack of pages, one shown at a time.
 *
 * <p><b>Pages are hidden, never removed.</b> That is the load-bearing choice. Rebuilding the content by removing
 * and inserting children would look equivalent and is not: registrations are keyed by node id and released when a
 * node leaves the tree, so a {@link TextField} on a page would come back inert — still drawn, no longer able to
 * receive a keystroke. Hiding keeps identity, and with it the handlers, the focusability and the widget state, so
 * switching away and back returns a page exactly as it was, caret and all.
 *
 * <p>Selection is ordinary framework machinery rather than anything new: headers are clickable, so they take the
 * pointer cursor by inference (§8.3); they are focusable, so Tab reaches them; and each claims Left/Right at
 * {@link ClaimScope#FOCUSED} while it holds focus, so the arrow keys walk the bar without core knowing what a tab
 * is. Nothing here reaches past a {@link Node} handle.
 *
 * <p>What changes is a message carrying the panel's {@link #address() address}: the tab selected on {@link #SELECTED}
 * and a tab removed on {@link #REMOVED} (vexelray-framework's {@code docs/threading.md}, T3.8).
 */
public final class Tabs {

    /** The tab selected, including the first. The last in a frame. */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Selected> SELECTED =
            Addressed.state(Selected.class, Selected::tabs);

    /**
     * A tab removed, whoever removed it — the application's own {@link #remove} call, or the <b>Close</b> item the bar
     * puts on every header's context menu without being asked. That second source is the reason it exists: an
     * application that keeps anything alongside the bar (a parallel list of documents) is otherwise never told, and
     * every index it computes afterwards points a tab off. Every one, in order.
     *
     * <p>The index is the tab's when it was removed. Tabs are only ever appended, so a view that drops its own entry
     * for each of these in the order they arrive, and adds one for each tab it adds, stays in step with the bar.
     */
    public static final Topic<Removed> REMOVED = Addressed.edge(Removed.class);

    /**
     * One of the bar's {@link #action actions} chosen from a tab's menu, with the tab's index as it was when the menu
     * opened. The bar does nothing else for it. Every one, in order.
     */
    public static final Topic<Chosen> CHOSEN = Addressed.edge(Chosen.class);

    /**
     * The user chose the {@link MenuAction} {@code action} from the menu of {@code item} in the tab bar at {@code at}:
     * what {@link #CHOSEN} carries, addressed to the tab bar. A type of the tab bar's own, so it names one channel
     * (vexelray-framework's threading.md, T4.1).
     *
     * @param at     the tab bar's address
     * @param action the action's id
     * @param item   the tab's index as it was when the menu opened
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

    /** The id of the bar's own Close, which no action of the application's may take. */
    public static final String CLOSE = "close";

    /** The panel at {@code tabs} now shows tab {@code index}. */
    public record Selected(String tabs, int index) implements Addressed {
        @Override
        public Object address() {
            return tabs;
        }
    }

    /** Tab {@code index} of the panel at {@code tabs} was removed. */
    public record Removed(String tabs, int index) implements Addressed {
        @Override
        public Object address() {
            return tabs;
        }
    }

    private final Gui gui;
    private final Node root;
    private final Node bar;
    /** The bar with its scrollbar under it: everything above the pages. */
    private final Node strip;
    private final Node pages;
    private final List<Node> headers = new ArrayList<>();
    private final List<Node> bodies = new ArrayList<>();
    /**
     * The pointer state each header was last seen in, parallel to {@link #headers}.
     *
     * <p>Kept because a skin is told the selection and the state <em>together</em>, and the two arrive from
     * different places: the pointer from a state handler, the selection from {@link #select}. Without this, a
     * tab selected while the pointer is over it repaints as though the pointer were elsewhere, and stays wrong
     * until it moves — which is exactly the class of bug a whole-header skin exists to make unwritable.
     */
    private final List<InteractionState> states = new ArrayList<>();

    private volatile int selected = -1;
    private volatile boolean closable = true;
    private volatile HeaderSkin skin = this::themeSkin;
    private final WidgetName name;
    /** What is on every tab's menu after Close, in the order declared. */
    private final MenuActions actions = new MenuActions(CLOSE);
    private volatile TabTransition transition = TabTransition.NONE;

    /** The two pages a transition currently has hold of, or null when the panel is at rest. Guarded by {@code this}. */
    private Node fadingOut;
    private Node fadingIn;

    /**
     * The indicator: what times its glide, or null for no indicator (the default). The rest is where it is drawn, in
     * the bar's own pixels, NaN before it has been placed; and which glide, if any, has the right to move it, so a
     * glide superseded by a later selection writes nothing. All guarded by {@code indicatorLock}, never by
     * {@code this}: a glide's samples arrive on the clock's thread while a selection holds {@code this}.
     */
    private final Object indicatorLock = new Object();
    private Ramp indicatorRamp;
    private float indicatorLeft = Float.NaN;
    private float indicatorRight = Float.NaN;
    private int indicatorGlide;
    private boolean indicatorGliding;
    /**
     * How soft each end of the indicator is drawn, px: {@link #SHUTTER} of how far that edge went since the indicator
     * was last drawn. The edges of that last place, to measure the next from. Zero at rest. Guarded by
     * {@code indicatorLock}.
     */
    private float indicatorSoftLeft;
    private float indicatorSoftRight;
    private float indicatorDrawnLeft = Float.NaN;
    private float indicatorDrawnRight = Float.NaN;

    /**
     * The share of each step a gliding end is spread over: a film camera's half-open (180°) shutter, which blurs a
     * moving thing over half the way it went between two frames. Measured in steps and not in time on purpose: a
     * clock's steps are delivered later than the moments they stand for, sometimes two together after a stalled frame,
     * so a speed taken from when they arrive is wildly wrong (a prototype measured one and drew a bar smeared across
     * the whole tab strip). What a step moved is exact, and a step that jumped further, after a stall, gets the longer
     * blur that hides the jump.
     */
    private static final float SHUTTER = 0.5f;


    /**
     * The motion of one tab change: the outgoing page is on its way out, the incoming one is already visible, and
     * for the duration both occupy the whole content area — the outgoing one floats over the incoming one, so
     * nothing reflows while they overlap and the pointer passes straight through the one that is leaving.
     *
     * <p>Call {@code done} when the outgoing page may be hidden. Until then the panel is mid-transaction; after
     * it, {@code Tabs} restores the resting state and a second call is ignored, so a transition that finishes
     * after it was superseded is harmless rather than a page that never comes back.
     *
     * <p><b>The transition surface is the visual-transform layer</b> (architecture.md §7) — today, {@code opacity}.
     * {@code Tabs} resets those, along with the float and hit-inertness it applied itself, whenever it returns to
     * rest, including when a fast second click cuts a transition short. That is the whole reason the surface is
     * named: every property on it has an identity value the framework can restore without being told. A
     * transition that reaches outside it — animating a page's own background, say — owns putting that back.
     *
     * <p>Nothing here mentions time, which is what keeps this module free of any clock: a {@code Tabs} in a test
     * with no frame loop behaves exactly like one in a running application that never installed a transition.
     */
    @FunctionalInterface
    interface TabTransition {

        /** Move the pages. Safe to call {@code done} inline, from a frame loop, or from another thread. */
        void run(Change change, Runnable done);

        /**
         * Change tabs instantly — the default, and the shape the reduced-motion setting collapses to. A panel
         * that never installs a transition does exactly what it did before there were any.
         */
        TabTransition NONE = (change, done) -> done.run();
    }

    /**
     * The two pages of one tab change, and — the part that is not obvious and that only the panel knows — which
     * of them the renderer paints last.
     *
     * <p>Paint order is child order, decided when the pages were added and never changed afterwards, because
     * reordering means removing and re-inserting and that releases every registration on the page (see
     * {@link #remove}). There is no z-index to reach for either: overlays in this framework are ordinary
     * last-children, which is what buys "no second tree and no z-order bookkeeping". So the arriving page is on
     * top when the selection moves <em>right</em> along the bar and underneath when it moves left, and a
     * transition that assumed one of those would be compositing backwards half the time.
     *
     * <p>Which matters because of how alpha composites. With the top layer at {@code a} over the bottom at
     * {@code b}, what reaches the screen is {@code a·top + (1-a)·b·bottom + (1-a)(1-b)·backdrop}. That last term
     * is the whole design problem, and it admits no clean solution: it vanishes only when {@code a} or {@code b}
     * is exactly 1, so <b>a transition cannot both fade the two pages and keep them covering the box</b>.
     *
     * <p>Neither horn is free. Holding the bottom page opaque gives a perfect {@code p·In + (1-p)·Out} blend —
     * but only if the top page actually covers it, and a page that is just text covers nothing, so the page
     * underneath stays at full strength for the whole transition and then vanishes the instant it is hidden.
     * Fading both never snaps, but lets the backdrop through in between. What makes the second the better trade
     * here is that the backdrop is no longer an accident: the panel paints its own content surface, so the term
     * resolves to a deliberate, stationary colour a shade off the pages themselves rather than to whatever the
     * application happened to put behind the widget.
     *
     * <p>{@link #crossfade} therefore fades both and does not consult the paint order at all — which is what
     * makes the two directions the same transition. What {@code incomingOnTop} is still for is
     * <em>orientation</em>: it is exactly "the selection moved right along the bar", which is the direction
     * {@link #slide} sends the arriving page in from.
     */
    public record Change(Node outgoing, Node incoming, boolean incomingOnTop) { }


    /**
     * How much faster the leaving page goes than the arriving one comes: it is gone by {@code 1/LEAVE_RATE} of
     * the transition, while the arriving page takes all of it.
     *
     * <p>Not symmetric, and deliberately. A page leaving and a page arriving are not the same event to watch —
     * the one you are done with should get out of the way, and the one you asked for should take its time
     * appearing. Fading them at matching rates is the obvious thing and it reads as the old page loitering,
     * because for the whole first half it is still the more solid of the two.
     *
     * <p>What it costs is the backdrop. Src-over leaves {@code (1-a)(1-b)} of the panel's content surface on
     * screen, and clearing the leaving page early means neither is near opaque around the crossing point: the
     * leak peaks at {@code 1 - 1/(2·LEAVE_RATE) - ...} — 50% here at the halfway mark, against 10% for a leaving
     * page that holds on and drops late. That is the whole trade, and it is a judgement about what reads better
     * rather than a number to minimise. It is bounded, symmetric in both directions, and this is the dial.
     */
    private static final float LEAVE_RATE = 2f;

    /**
     * A dissolve from one page to the other, timed by {@code ramp}: the arriving page fades up across the whole
     * transition while the leaving one clears in a fraction of it. No layout runs for the duration, and nothing
     * is created or destroyed.
     *
     * <p>Both endpoints are exact: at 0 the outgoing page is untouched, and at 1 the incoming one is — and the
     * outgoing one reached zero long before it is hidden, so hiding it is the end of a fade rather than a cut.
     * That last part is not free; see the clock seam on why the end value has to be presented before the
     * consumer tears down, and {@link Change} for the compositing that decides everything in between.
     *
     * <p>Neither rate depends on which page the renderer paints last, so the transition looks the same in both
     * directions. It did not always: holding the page underneath opaque made the timing depend on paint order,
     * which meant moving left and moving right along the bar were visibly different transitions for no reason
     * anyone could have named.
     *
     * <p><b>Give this ramp a linear ease.</b> Easing exists for something arriving at a <em>place</em>, where
     * decelerating into it reads as weight; a dissolve has no place to arrive at, and the eye reads opacity
     * about as it is given. An {@code OUT_CUBIC} ramp is 87% faded at the halfway point of its own duration, so
     * the visible part of the transition finishes in the first third and the remainder is a stall with nothing
     * moving — which does not read as a slow fade, it reads as a delay followed by a jump. The failure is
     * invisible to a test that only checks the endpoints, because the endpoints are perfect either way.
     */
    static TabTransition crossfade(Ramp ramp) {
        return (change, done) -> {
            dissolve(change, 0f);
            ramp.run(p -> dissolve(change, clamp(p)), done);
        };
    }

    /** How tall a header is, and so how tall the bar is. */
    private static final Length HEADER_HEIGHT = Length.rem(2.25f);
    /** A header's sides: wider than the inset above and below it, so a short title still reads as a tab. */
    private static final Length HEADER_PAD_X = Length.dp(14);

    /** How far the arriving page travels, in multiples of the root em. */
    private static final float TRAVEL = 1.25f;

    /**
     * The dissolve, with the arriving page travelling a short distance into place — from the side you moved
     * toward, so the bar's left-to-right order is something the content agrees with rather than merely labels.
     *
     * <p><b>Why motion and not more fade.</b> A dissolve alone has nothing in it that moves, and things in the
     * world do not dissolve, they travel — which is most of what makes a pure crossfade read as mechanical
     * however well it is timed. A short displacement is the cheapest thing that reads as physical, and 1.25em is
     * deliberately small: far enough to have a direction, near enough that nothing appears to fly.
     *
     * <p><b>Two curves, and that is the point.</b> The fade stays linear, because opacity has no place to arrive
     * at and the eye reads it about as it is given. The travel is eased out, because displacement <em>does</em>
     * have a place to arrive at and decelerating into it is what reads as weight. Easing was the wrong answer for
     * the fade and is the right one here; running both off one ramp with one curve is what makes a transition
     * feel like a slideshow.
     *
     * <p><b>Only the arriving page moves.</b> The leaving one holds still and dissolves underneath. Sliding it
     * out as well is the more obvious "swipe", and it would drag a strip of bare panel across the content area
     * behind its trailing edge — the leaving page is what covers the box while the arriving one is still faint,
     * so it is the one thing here that cannot go anywhere.
     */
    static TabTransition slide(Ramp ramp) {
        return (change, done) -> {
            // The arriving page enters from the side you moved toward; leftward selections come from the left.
            float from = change.incomingOnTop() ? TRAVEL : -TRAVEL;
            dissolve(change, 0f);
            change.incoming().translate(from, 0f);
            ramp.run(p -> {
                float t = clamp(p);
                dissolve(change, t);
                // Out-cubic: most of the distance is covered early and it settles into place rather than
                // stopping. The fade underneath stays linear — see above.
                float eased = 1f - (1f - t) * (1f - t) * (1f - t);
                change.incoming().translate(from * (1f - eased), 0f);
            }, done);
        };
    }

    private static float clamp(double p) {
        return (float) Math.max(0d, Math.min(1d, p));
    }

    /**
     * Set both pages' opacity for progress {@code t}: the arriving page fades up across the whole duration, the
     * leaving one clears {@link #LEAVE_RATE} times faster. Stated in terms of arriving and leaving rather than
     * top and bottom, so the transition does not depend on paint order and looks the same both ways along the
     * bar.
     */
    private static void dissolve(Change change, float t) {
        change.incoming().opacity(t);
        change.outgoing().opacity(Math.max(0f, 1f - t * LEAVE_RATE));
    }

    /** Build an empty tab panel; add pages with {@link #add}. */
    public Tabs(Gui gui) {
        this.gui = gui;
        ContextMenu.presentOn(gui);   // every header gets a Close menu; something has to be able to show it
        // The row the headers sit in, as tall as they are (HEADER_HEIGHT), in a Scroller along x so a bar with more
        // headers than width still has every header somewhere it can be brought to: select() reveals the one it
        // lands on, and the scrollbar under the row is the pointer's way to the rest. Never vertical -- the bar is
        // one row tall by design. The Scroller clips whether or not it overflows, so every header's focus ring is
        // judged against the strip, and comes inside the same way for all of them.
        this.bar = gui.row().gap(Length.dp(2)).alignItems(AlignItems.STRETCH);
        Scrollbars scrolling = Scrollbars.horizontal(gui, bar);
        // The scrollbar takes no room until the headers overflow, and then the strip grows by it and the pages move
        // down: the headers keep their whole height. A declared bar height used to give the scrollbar 38% of it,
        // over the titles and taking their clicks (docs/plans/scrollbar-room.md §2).
        scrolling.horizontalBar().ifPresent(Scrollbar::collapsing);
        this.strip = scrolling.node().width(Length.FILL).background(Role.CHROME);
        // The content area is a surface, not a hole. Two reasons, and they arrived independently.
        //
        // It looks right: the bar and the area under it are one piece of chrome framing the content, so a page
        // that is just text reads as sitting in the panel rather than floating on whatever happens to be behind
        // the whole widget. CHROME is the role for exactly this — "the frame around the content: a title bar, a
        // tab bar" — so the two halves of the frame name the same surface instead of matching by coincidence.
        //
        // And it is what makes a transition well defined. Blending two pages is only meaningful against a known
        // backdrop; with none, a page that does not paint its own background has nothing behind it but whatever
        // the application put there, and a dissolve either bleeds through to it or refuses to fade at all. The
        // wrapper is that backdrop, and it is opaque, and it never moves.
        this.pages = gui.column().width(Length.FILL).height(Length.FILL)
                .background(Role.CHROME)
                .corner(Length.ZERO, Shape.LARGE)    // flat where it meets the bar, rounded where it ends
                // And it is where the content area ends, which a page sliding through it has to be told. A
                // translated child adds no overflow, so the automatic clipping that comes with scrolling would
                // never notice one leaving.
                .clip(true)
                // How a page arrives, goes and trades places is this panel's TabTransition, NONE included: a window's
                // own motion fading a new page in as well made "no tab animation" still animate (MainFrame's setting).
                .childMotion(false);
        this.root = gui.column().role("tabs").width(Length.FILL).height(Length.FILL).children(strip, pages);
        this.name = new WidgetName(gui, "tabs", root);
    }

    /** The node to place in a layout. */
    public Node node() {
        return root;
    }

    /** The index of the selected tab, or -1 when there are none. */
    public int selected() {
        return selected;
    }

    /** How many tabs there are. */
    public int count() {
        return headers.size();
    }

    /** Call this panel {@code name} in its tree ("documents"): its {@link #address()} is the tree's name and this. */
    public Tabs name(String name) {
        this.name.name(name);
        return this;
    }

    /** Where this panel is on the bus: what its messages carry. */
    public String address() {
        return name.address();
    }

    /**
     * Add a page under {@code title}. {@code body} is placed in the content area and hidden until selected; the
     * first page added is selected automatically, so a freshly built panel is never blank.
     */
    public Tabs add(String title, Node body) {
        int index = headers.size();
        // Only the height is the panel's: every header is HEADER_HEIGHT, and the bar is as tall as they are. Not FILL,
        // which in a bar sized to its headers sizes nothing. Everything else a header looks like is the skin's, so
        // that one function is the whole answer to "what does a tab look like here".
        Node header = gui.text(title).role("tab").height(HEADER_HEIGHT);

        // Handlers resolve the header to its index at event time, not add time: tabs can be removed, so a
        // baked-in index would aim every surviving closure one tab off. The node's identity is the stable key.
        Seams.of(gui).onClick(header, () -> select(headers.indexOf(header)));
        gui.focusable(header, true);
        // Arrow keys walk the bar while a header holds focus. A claim rather than a key handler, so it preempts
        // anything else bound to those chords for exactly as long as this header is focused.
        // Focus goes with the selection: the claims are scoped to the focused header, so a walk that left focus
        // behind would answer every further press from where it started and never get past the next tab.
        Seams.of(gui).claim(header, Shortcut.of(Key.LEFT), ClaimScope.FOCUSED,
                () -> select(headers.indexOf(header) - 1).focus());
        Seams.of(gui).claim(header, Shortcut.of(Key.RIGHT), ClaimScope.FOCUSED,
                () -> select(headers.indexOf(header) + 1).focus());
        // Hover shading. Recorded as well as painted, so that a selection landing on this header later knows
        // whether the pointer is still on it -- see the states list.
        Seams.of(gui).onState(header, state -> {
            int at = headers.indexOf(header);
            if (at >= 0) {
                states.set(at, state);
                paint(at);
            }
        });
        // The one thing every tab bar's menu has, and the same index-at-event-time rule as the handlers above:
        // Close aims at wherever this header sits when the item is chosen, not where it sat when it was built.
        // It is also the only structural change an application does not itself call for, which is what REMOVED
        // is for -- an owner that keeps anything per tab hears about this one exactly as it hears about its own.
        Seams.of(gui).onContextMenu(header, menu -> {
            int at = headers.indexOf(header);
            if (closable) {
                menu.item(dev.vexelray.gui.icons.Icon.CLOSE, "Close", () -> remove(at));
            }
            actions.offer(menu, gui, CHOSEN, Chosen::new, name.address(), at, Set.of(), Set.of(), () -> { });
        });

        // A hidden page is the plainest kind of concealment there is, so the panel says how to undo it: anything
        // navigated to inside this body selects the tab it is on, first. Index at reveal time, like every other
        // closure here — the page can have been dragged elsewhere in the bar since it was added.
        Seams.of(gui).reveals(body, descendant -> {
            int at = bodies.indexOf(body);
            if (at < 0 || at == selected) {
                return false;   // already showing, or no longer a page of this panel: nothing to reveal
            }
            select(at);
            return true;
        });

        // A header that moves or resizes (a rename, a neighbour removed, the bar scrolled) takes the indicator with it.
        Seams.of(gui).onResize(header, layout -> restIndicator());
        bar.append(header);
        pages.append(body.width(Length.FILL).height(Length.FILL).visible(false));
        headers.add(header);
        bodies.add(body);
        states.add(InteractionState.NORMAL);
        paint(index);

        if (selected < 0) {
            select(0);
        }
        return this;
    }

    /**
     * Slide the arriving page in over {@code timing} on a tab change, the leaving one dissolving under it; null to cut.
     * The default is a cut, instant and identical to how the panel behaved before transitions existed.
     */
    public Tabs slide(Timing timing) {
        return transition(timing == null ? null : slide(Ramp.of(gui, timing)));
    }

    /** Dissolve one page into the next over {@code timing} on a tab change; null to cut. Give it a linear curve. */
    public Tabs crossfade(Timing timing) {
        return transition(timing == null ? null : crossfade(Ramp.of(gui, timing)));
    }

    /** Install the motion for a tab change, or none for a cut: the widget library's and its tests'. */
    Tabs transition(TabTransition transition) {
        this.transition = transition == null ? TabTransition.NONE : transition;
        return this;
    }

    /**
     * Underline the selected header with a bar of the accent that <b>glides</b> to the next one when the selection
     * moves, timed by {@code ramp}. One mark travelling from where the selection was to where it is says which way
     * it went, which two headers changing colour at once does not. {@code null} removes it (the default is none).
     *
     * <p>The ramp's own curve is the glide's: give it an eased-out one ({@code OUT_CUBIC}, around 200ms), since the
     * indicator is arriving somewhere. The leading edge goes first and the trailing one follows a little behind, so
     * the bar stretches toward where it is going and closes up when it gets there. A selection mid-glide turns round
     * from where the bar is drawn. While it glides, each end is blurred along the bar by how fast it is going
     * ({@link Picture.Soft}), so a quick move reads as motion rather than as a bar redrawn a little further on.
     *
     * <p>It is drawn over the bar, in the bar's overlay; the headers themselves are painted as before. For reduced
     * motion, pass a ramp that arrives at once, and the indicator still marks the selection.
     */
    public Tabs indicator(Timing timing) {
        Ramp ramp = Ramp.of(gui, timing);
        synchronized (indicatorLock) {
            indicatorRamp = ramp;
            indicatorGlide++;   // whatever was gliding has lost
            indicatorGliding = false;
            indicatorLeft = Float.NaN;
            indicatorRight = Float.NaN;
        }
        if (ramp == null) {
            bar.overlay(null);
            return this;
        }
        // The bar resizing moves no header relative to it, but it does move its bottom edge, where the bar sits.
        Seams.of(gui).onResize(bar, layout -> restIndicator());
        restIndicator();
        return this;
    }

    /** Where header {@code index} is across the bar, as {@code {left, right}} in the bar's pixels; null if unplaced. */
    private synchronized float[] span(int index) {
        if (index < 0 || index >= headers.size()) {
            return null;
        }
        NodeLayout h = headers.get(index).layout();
        NodeLayout b = bar.layout();
        if (!h.present() || !b.present() || h.rect().w() <= 0f) {
            return null;
        }
        float left = h.rect().x() - b.rect().x();
        return new float[] {left, left + h.rect().w()};
    }

    /** Put the indicator under the selected header, unless a glide is on its way there. */
    private void restIndicator() {
        float[] to = span(selected);
        synchronized (indicatorLock) {
            if (indicatorRamp == null || indicatorGliding) {
                return;
            }
            if (to == null) {
                return;   // nothing laid out yet; the header's first resize places it
            }
            indicatorLeft = to[0];
            indicatorRight = to[1];
            indicatorSoftLeft = 0f;    // at rest: a fill's own edges
            indicatorSoftRight = 0f;
        }
        drawIndicator();
    }

    /**
     * Put the gliding indicator at {@code (left, right)}, each end spread over {@link #SHUTTER} of how far it went since
     * it was last drawn. Called with {@code indicatorLock} held.
     */
    private void placeGliding(float left, float right) {
        if (!Float.isNaN(indicatorDrawnLeft)) {
            indicatorSoftLeft = Math.abs(left - indicatorDrawnLeft) * SHUTTER;
            indicatorSoftRight = Math.abs(right - indicatorDrawnRight) * SHUTTER;
        }
        indicatorLeft = left;
        indicatorRight = right;
    }

    /** Glide the indicator from where it is drawn to header {@code index}. */
    private void glideIndicator(int index) {
        float[] to = span(index);
        Ramp ramp;
        float fromLeft;
        float fromRight;
        int glide;
        synchronized (indicatorLock) {
            ramp = indicatorRamp;
            if (ramp == null) {
                return;
            }
            glide = ++indicatorGlide;
            if (to == null || Float.isNaN(indicatorLeft)) {
                // Nowhere to come from, or nowhere yet to go: be there. The header's resize places it when it can.
                indicatorGliding = false;
                indicatorSoftLeft = 0f;
                indicatorSoftRight = 0f;
                if (to != null) {
                    indicatorLeft = to[0];
                    indicatorRight = to[1];
                }
                fromLeft = Float.NaN;
                fromRight = Float.NaN;
            } else {
                indicatorGliding = true;
                fromLeft = indicatorLeft;
                fromRight = indicatorRight;
            }
        }
        if (Float.isNaN(fromLeft)) {
            drawIndicator();
            return;
        }
        boolean rightward = to[0] >= fromLeft;
        ramp.run(progress -> {
            float lead = (float) progress;
            // The trailing edge runs a little behind the leading one: the bar stretches, then closes up.
            float trail = lead * lead;
            float l = fromLeft + (to[0] - fromLeft) * (rightward ? trail : lead);
            float r = fromRight + (to[1] - fromRight) * (rightward ? lead : trail);
            synchronized (indicatorLock) {
                if (indicatorGlide != glide) {
                    return;   // superseded: a later selection owns the indicator now
                }
                placeGliding(l, Math.max(l, r));
            }
            drawIndicator();
        }, () -> {
            synchronized (indicatorLock) {
                if (indicatorGlide != glide) {
                    return;
                }
                indicatorGliding = false;
            }
            // Landed: where the header is now, which a resize during the glide may have moved.
            restIndicator();
        });
    }

    /**
     * Paint the indicator where it is, along the bottom of the bar: at rest a pill of the accent, and gliding the same
     * pill with each end spread over half of how far it went since the last. The leading end, ahead, is the softer while
     * the bar stretches, and the trailing one while it closes up. Nothing changes on screen as it comes to rest: a
     * softness under a pixel is a fill's own edge.
     */
    private void drawIndicator() {
        float left;
        float right;
        float softLeft;
        float softRight;
        synchronized (indicatorLock) {
            if (indicatorRamp == null || Float.isNaN(indicatorLeft)) {
                return;
            }
            left = indicatorLeft;
            right = indicatorRight;
            softLeft = indicatorSoftLeft;
            softRight = indicatorSoftRight;
            indicatorDrawnLeft = left;
            indicatorDrawnRight = right;
        }
        NodeLayout b = bar.layout();
        if (!b.present()) {
            return;
        }
        float barH = b.rect().h();
        float thick = Math.max(2f, Math.round(barH * 0.07f));
        Role accent = Role.ACCENT;   // a name: the indicator follows a theme swap
        bar.overlay(Picture.of(new Picture.Fill(left, barH - thick, Math.max(0f, right - left), thick,
                thick * 0.5f, 0f, Picture.Soft.across(softLeft, softRight), accent, "tab-indicator")));
    }

    /**
     * Show tab {@code index}, clamped into range so an arrow key at either end simply stays put. No node is
     * created, destroyed, or re-registered: the change is prop writes, and with no transition installed it is the
     * same two it always was.
     *
     * <p>With one installed the panel is briefly mid-transaction, and the rule that keeps that from turning into
     * a mess is that <b>a new selection settles the previous one first</b>. The alternative — letting a stale
     * transition finish on its own terms — loses a page: click A→B→C quickly and the callback for A→B arrives
     * after C is showing, with no honest thing left for it to do. Settling first means the only page any
     * in-flight transition can still be holding is one this call is about to take charge of anyway.
     *
     * <p><b>The whole change is one batch.</b> It is a dozen prop writes on two pages and two headers, and the
     * renderer drains concurrently with whatever thread is selecting: published one at a time, a frame that lands
     * midway shows the incoming page visible while the outgoing one is still in flow — the column splits the
     * content area between them, both at full opacity, under headers that still name the old tab. Batched, the
     * first frame after a click is either the old tab at rest or the transition's start state, never a mixture.
     */
    public synchronized Tabs select(int index) {
        int next = Math.max(0, Math.min(headers.size() - 1, index));
        if (headers.isEmpty() || next == selected) {
            return this;
        }
        gui.batch(() -> change(next));
        gui.bus().publish(SELECTED, new Selected(name.address(), next));
        return this;
    }

    /** The body of {@link #select}: every write of one tab change, run inside a single batch. */
    private void change(int next) {
        // Before anything else, and in particular before the incoming page is shown: settling hides the page that
        // was on its way out, and going back to it (A→B then B→A mid-fade) would otherwise hide the one arriving.
        settle();

        int previous = selected;
        selected = next;
        Node incoming = bodies.get(next).visible(true);
        // Both headers repainted from the skin, each at the pointer state it is actually in. The bar restyles
        // instantly whatever the pages are doing — the transition is the pages moving, and a header that faded
        // along with them would leave the click the user just made unacknowledged for the length of the motion.
        if (previous >= 0) {
            paint(previous);
        }
        paint(next);
        glideIndicator(next);
        // The header that says which tab this is has to be on screen, or a bar narrower than its headers can be
        // walked onto a selection nobody can see. Least scrolling, resolved this frame (Node.scrollIntoView).
        headers.get(next).scrollIntoView();

        if (previous >= 0) {
            Node outgoing = bodies.get(previous);
            fadingOut = outgoing;
            fadingIn = incoming;
            // Lift the outgoing page over the incoming one so both fill the content area at once without the
            // column splitting it between them, and make it pointer-transparent: a page on its way out must not
            // be what a click lands on, however solid it still looks. Its size is left alone — a floated FILL
            // fills its parent, so the page keeps the size the panel gave it when it was added.
            outgoing.floatAt(Length.ZERO, Length.ZERO).hitInert(true);
            // Both pages go pointer-transparent for the duration, not just the one leaving. A translated node is
            // still hit where layout put it, so a page in motion is a page whose pointer target disagrees with
            // where it is drawn — and rather than let the two differ, neither takes the pointer until they stop.
            // Which is also the better behaviour: a moving target is not something to ask anyone to click.
            incoming.hitInert(true);
            // Paint order is child order, and `bodies` is in that order, so the arriving page is on top exactly
            // when the selection moved right along the bar. Floating does not change this — a floating node is an
            // ordinary child for painting, which is the whole reason overlays here are last-children.
            transition.run(new Change(outgoing, incoming, next > previous), this::settle);
        }
    }

    /**
     * Return both pages of a transition to rest: the outgoing one hidden, back in flow, opaque and hittable
     * again; the incoming one opaque. Idempotent, and that is the whole interruption story — a {@code done} from
     * a transition that has already been superseded finds nothing to settle and does nothing, so it needs no
     * generation token and a transition never has to learn that it lost.
     *
     * <p>Batched for the same reason {@link #select} is: unfloating the outgoing page before hiding it puts it
     * back in flow beside the incoming one, and a frame between those two writes would show the split.
     */
    private synchronized void settle() {
        Node out = fadingOut;
        Node in = fadingIn;
        fadingOut = null;
        fadingIn = null;
        gui.batch(() -> {
            if (out != null) {
                out.unfloat().hitInert(false).opacity(1f).translate(0f, 0f).visible(false);
            }
            if (in != null) {
                in.hitInert(false).opacity(1f).translate(0f, 0f);
            }
        });
    }

    /** Rename tab {@code index}'s header (e.g. an editor tab following a save-as). */
    public Tabs title(int index, String title) {
        if (index >= 0 && index < headers.size()) {
            headers.get(index).text(title);
        }
        return this;
    }

    /**
     * Remove tab {@code index}: header and body leave the tree via {@link Node#remove()} — the one real removal
     * primitive. (Re-setting the parents' child lists with {@code children(...)} would be wrong twice over: that
     * method only <em>appends</em>, and an insert of an already-parented node leaves it in both parents, so the
     * survivors would render duplicated.) Removal releases every input registration in both subtrees, so the
     * page's widgets come back dead, not dormant — the caller closes them, it cannot re-home them. Selection
     * moves to the nearest surviving tab.
     *
     * <p>{@link #REMOVED} is published, whichever way the removal was asked for — including the header menu's own
     * <b>Close</b>, which is a caller the application never wrote and so is the one it will otherwise miss.
     */
    public synchronized Tabs remove(int index) {
        if (index < 0 || index >= headers.size()) {
            return this;
        }
        // A page about to leave the tree must not still be a transition's outgoing half: settling first puts both
        // pages back in a state the removal can reason about, whichever of them is the one going.
        settle();
        headers.remove(index).remove();
        bodies.remove(index).remove();
        states.remove(index);

        int previous = selected;
        selected = -1;   // force select() to restyle: surviving indices shifted under the old value
        // Here, and not a line later: whatever the owner keeps alongside the bar loses the tab at the same
        // moment the bar does, so no index can be resolved against a pair of lists that disagree. See REMOVED.
        gui.bus().publish(REMOVED, new Removed(name.address(), index));
        if (!headers.isEmpty()) {
            select(Math.min(previous > index ? previous - 1 : previous, headers.size() - 1));
        }
        return this;
    }

    /**
     * Whether the bar offers <b>Close</b> on a header's own menu. True by default, which is a bar of documents.
     *
     * <p>False is a bar of <em>panes</em> — a fixed set the application chose, where the tabs name views of one
     * thing rather than several things. A keypad with an arithmetic pad and a circular one is the case: closing
     * one is not an operation the user can want, because there is nothing behind it and no way to ask for it
     * back. Offering an action whose only outcome is a worse window is worse than offering nothing.
     *
     * <p>It governs what the bar <em>offers</em>, not what the application may do: {@link #remove} is an owner's
     * operation and stays available either way. That is the same line {@link #onRemove} is drawn along — the
     * owner always knows, and here the owner is also the only one who can ask.
     */
    public Tabs closable(boolean closable) {
        this.closable = closable;
        return this;
    }

    /**
     * Put {@code action} on every tab's menu, after Close, in the order actions are declared: "Close others",
     * "Duplicate", "Pin", without restating the one the bar already knows how to do. With {@link #closable} off there
     * is no Close, and these are the whole menu. Choosing one publishes {@link Chosen} on {@link #CHOSEN} with the
     * tab's index; nothing of the application's runs at the right click (vexelray-framework's threading.md, T7.5).
     *
     * @throws IllegalArgumentException when the id is {@link #CLOSE}, or another action already has it
     */
    public Tabs action(MenuAction action) {
        actions.add(action);
        return this;
    }

    /**
     * The header node for tab {@code index} — <b>to point at, not to restructure</b>, on the same terms as
     * {@link #bar()}: read its layout, play a {@link Cue} on it, hang a tooltip off it. Do not add children to
     * it, remove it, or write the properties {@link HeaderSkin} owns; the skin repaints every header whenever
     * the selection or the pointer moves, so anything visual set here is overwritten at a moment the caller does
     * not choose.
     *
     * <p><b>Why {@link #bar()} will not do.</b> The bar can say that it changed; only a header can say
     * <em>which tab</em>. An application that opens several documents at once — three files off a shell
     * pipeline, a session restored — has to be able to mark the ones that just arrived, and a flash across the
     * whole strip at that moment says the one thing that was already obvious and none of what was wanted.
     *
     * @throws IndexOutOfBoundsException if there is no tab {@code index} — a stale index is a fault here rather
     *                                   than a null threaded onwards to fail somewhere further away
     */
    public Node header(int index) {
        return headers.get(index);
    }

    /** Move focus to the selected header — the entry point for driving the bar from the keyboard. */
    public Tabs focus() {
        if (selected >= 0) {
            gui.focus(headers.get(selected));
        }
        return this;
    }

    /**
     * How one header is painted. Everything visual about a tab goes through this — fill, ink, silhouette, depth —
     * so a bar can be made to speak the vocabulary of whatever it sits in rather than only the theme's.
     *
     * <p>Called for every header when it is added, whenever the selection moves, and whenever the pointer changes
     * its state, always with the header's current {@code selected} and {@code state} together. So an
     * implementation is a pure function of those two and never has to remember what it painted last — which is
     * the bug it exists to make unwritable: a bar whose hover shading and whose selection each set the background
     * from their own handler leaves a tab selected under the pointer showing the wrong colour until the pointer
     * moves away.
     *
     * <p>Only {@code height} is the panel's own: the bar is as tall as its headers. Everything else is yours.
     */
    @FunctionalInterface
    public interface HeaderSkin {
        /** Paint {@code header}. Runs on whatever thread moved the selection or the pointer. */
        void paint(Node header, boolean selected, InteractionState state);
    }

    /**
     * Paint the headers this way instead of the theme's way. {@code null} restores the default.
     *
     * <p>The default is a tab: a panel with rounded shoulders and a flat seat, going lit and accent-inked when
     * selected — right for a bar of documents over a content area. An application whose bar sits among its own
     * controls will want those controls' silhouette instead, and this is how it says so without reaching into
     * the panel or fighting it for the props.
     *
     * <p>Set it before adding tabs, or call it after and the headers already there are repainted.
     */
    public Tabs skin(HeaderSkin skin) {
        this.skin = skin == null ? this::themeSkin : skin;
        for (int i = 0; i < headers.size(); i++) {
            paint(i);
        }
        return this;
    }

    /**
     * The row the headers sit in — to <b>style</b>, not to restructure: its gap, its padding. It is as tall as its
     * headers, and it scrolls sideways inside {@link #strip()}, which is where the surface is.
     *
     * <p>Do not add or remove children. The panel's bookkeeping is by index over exactly the headers it made,
     * and a stranger among them puts every index one out.
     */
    public Node bar() {
        return bar;
    }

    /**
     * Everything above the pages: the {@link #bar()} and the scrollbar that appears under it when the headers
     * overflow. Its surface is the bar's; a bar sitting among an application's own controls may want none. Hide
     * this, not the bar, to show the pages alone — hiding the row would leave its scrollbar behind.
     */
    public Node strip() {
        return strip;
    }

    /**
     * The area the pages sit in — same contract as {@link #bar}: style it, do not restructure it.
     *
     * <p><b>An opaque surface here is what makes a transition well defined</b>, so a panel with one installed
     * should keep one: blending two pages against no backdrop either bleeds through to whatever is behind the
     * whole widget or refuses to fade at all. With no transition — the default — there is nothing to blend and
     * nothing to lose by making it transparent.
     */
    public Node pages() {
        return pages;
    }

    /** Repaint header {@code index} from whatever the skin currently is, at its last known pointer state. */
    private void paint(int index) {
        skin.paint(headers.get(index), index == selected, states.get(index));
    }

    /**
     * The default skin: the tab this panel has always drawn. An idle header is a panel shaded by the theme for
     * the pointer's state; the selected one keeps its active fill whatever the pointer does, and is physically
     * forward — lit, and floating a little above the bar the idle ones sit flush in.
     */
    private void themeSkin(Node header, boolean selected, InteractionState state) {
        header.padding(Density.INSET, HEADER_PAD_X)
                .textSize(Type.BODY)
                .align(TextLayout.HAlign.CENTER, TextLayout.VAlign.MIDDLE)
                .corner(Shape.LARGE, Length.ZERO)   // tab silhouette: rounded shoulders, flat seat
                .background(selected ? Role.SELECTION : Role.PANEL.at(state))
                .textColor(selected ? Role.ACCENT : Role.DIM)
                .lit(selected ? Finish.LIT : Finish.OFF)
                .elevation(gui.theme().elevation(selected ? Relief.CONTROL : Relief.FLUSH));
    }
}
