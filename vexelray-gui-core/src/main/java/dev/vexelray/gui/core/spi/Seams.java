package dev.vexelray.gui.core.spi;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.Viewport;
import dev.vexelray.gui.core.drop.DragSource;
import dev.vexelray.gui.core.drop.DragState;
import dev.vexelray.gui.core.drop.DropTarget;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.ClickEvent;
import dev.vexelray.gui.core.input.CursorShape;
import dev.vexelray.gui.core.input.DragEvent;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.input.KeyEvent;
import dev.vexelray.gui.core.input.MenuPresenter;
import dev.vexelray.gui.core.input.MenuSink;
import dev.vexelray.gui.core.input.PointerEvent;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.input.Trigger;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.LayoutSnapshot;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.nav.Reveal;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;

import java.util.Objects;
import java.util.function.Function;

/**
 * The seams the GUI runs code through on its own thread, in the frame: the <b>widget library's</b> and the
 * <b>host's</b>, and nobody else's (vexelray-framework's {@code docs/threading.md}, T7.2).
 *
 * <p>A widget is the GUI answering its own input, so it registers code the dispatcher calls in order with the input
 * around it: a button's press, a field's keys and caret, a tree's drop resolution, and, for one whose picture moves,
 * its asked half ({@link #ask}). A widget library is any library of widgets, in this repo or another: vexelray-codec's
 * {@code ImageView} and {@code VideoView} and vex-suite-common's {@code TerminalScreen} register here as
 * {@code vexelray-gui-widget}'s do. A host (the application shell, the automation driver) installs the sinks the GUI
 * reports to: undo feedback, the cursor, the pointer lock, the wake, the clock. An application does none of this. Its
 * logic hears a widget by message on its own thread, and its view hears a node by {@link Gui#hear}, declares what the
 * dispatcher must know ahead of time ({@link Gui#menu}, a shortcut that sends a message), and draws what moves in its
 * {@code @Draw}, so no application code is ever handed to the GUI to run in the frame.
 *
 * <p><b>The map</b> (which seam is whose, how the boundary is held, a widget's asked half, and what to do before asking
 * for a new door) is {@code docs/reference/seams.md}. Each method's own contract is its Javadoc here.
 *
 * <p><b>Why a type of its own rather than methods on {@link Gui}:</b> a view is handed the {@code Gui}, and a seam on it
 * is a side channel a view could do logic through. Here, nothing an application is handed reaches it: vexelray-gui's
 * {@code GuiSurfaceTest} holds that nothing on {@code Gui} leads here, and the framework's API walk that no framework
 * type an application is handed does. {@link #of} is public, so the framework's processor refuses a {@code @View} that
 * names this package, imported or spelt out (vexelray-framework's {@code SpiBoundary}). Every public method here has a
 * row in {@code docs/reference/seams.md}, held by {@code SeamsMapTest}.
 *
 * <p>{@code Seams.of(gui)} is the tree's own; it is cheap to ask for, so a widget asks where it registers.
 */
public abstract class Seams {

    private static volatile Function<Gui, Seams> lookup;

    /** For {@link Gui}'s own implementation; there is no other. */
    protected Seams() {
    }

    /**
     * Installed once, by {@link Gui} as the class initialises: how a tree's seams are found. A second install is
     * refused, so nothing can put itself between a widget and the tree it registers on.
     */
    public static void install(Function<Gui, Seams> seams) {
        Objects.requireNonNull(seams, "seams");
        synchronized (Seams.class) {
            if (lookup != null) {
                throw new IllegalStateException("the seams are installed once, by Gui");
            }
            lookup = seams;
        }
    }

    /** {@code gui}'s seams. */
    public static Seams of(Gui gui) {
        Objects.requireNonNull(gui, "gui");
        return lookup.apply(gui);
    }

    /**
     * Register a click handler for {@code node} — fired when a left press and release land on it (bubbling to the
     * nearest ancestor with a handler). Runs on the GUI thread, in the dispatch, so it must be short.
     */
    public abstract Seams onClick(Node node, Runnable handler);

    /**
     * Register a click handler that is told <b>what the click meant</b>: the {@link ClickEvent} carries the
     * modifiers held when the button was released, so Ctrl-click and Shift-click can be told apart from a click.
     *
     * <p>Without this a widget driving a selection would have to read keyboard state from somewhere else at the
     * moment a pointer handler runs — a second channel alongside the event, and one that is already wrong if the
     * key came up while the handler was queued. The modifiers were always part of the click (see
     * {@link ClickEvent}); this hands them to the left-button handler as {@link #onContextClick} already does to
     * the right-button one. Runs in the dispatch, like the plain form.
     */
    public abstract Seams onClick(Node node, java.util.function.Consumer<ClickEvent> handler);

    /**
     * Register a double-click handler for {@code node} — fired when the second of two quick left clicks in one
     * place lands on it (bubbling to the nearest ancestor with a double-click handler).
     *
     * {@snippet :
     * Seams.of(gui).onClick(row, () -> select(path))
     *    .onDoubleClick(row, () -> open(path));
     * }
     *
     * <p>The clicks still arrive as clicks: the second one reaches {@link #onClick} and then this. That is what
     * keeps single clicks immediate — telling a lone click from the first half of a double would mean holding
     * every click for the whole double-click window. For triple clicks and beyond, read
     * {@link ClickEvent#clicks()} in an {@link #onClick} handler. Runs in the dispatch, like a click.
     */
    public abstract Seams onDoubleClick(Node node, Runnable handler);

    /** {@link #onDoubleClick(Node, Runnable)}, handed the {@link ClickEvent}: where it landed, what was held. */
    public abstract Seams onDoubleClick(Node node, java.util.function.Consumer<ClickEvent> handler);

    /**
     * Register a context-click handler for {@code node} — fired when a <em>right</em> press and release land on it
     * (bubbling to the nearest ancestor with a handler). The handler receives the {@link ClickEvent} because a
     * context action almost always needs the pointer position, to anchor a menu at it. A right click changes
     * nothing else — no focus move, no PRESSED state, no drag capture; what it means is the widget's decision.
     * Runs on the GUI thread, in the dispatch, so it must be short.
     */
    public abstract Seams onContextClick(Node node, java.util.function.Consumer<ClickEvent> handler);

    /**
     * Give {@code node} a context menu: {@code source} is asked what should be on it at the moment of each right
     * click, and the answer is shown by the installed {@link MenuPresenter}.
     *
     * {@snippet :
     * Seams.of(gui).onContextMenu(row, menu -> menu
     *         .item("Open", () -> open(path))
     *         .item("Paste", clipboard.hasText(), () -> paste(path)));   // shown, greyed when it cannot apply
     * }
     *
     * <p><b>The nearest node with a menu owns the click</b> — leaf→root, the same rule a click handler follows. So
     * a row inside a panel inside a page may each declare one and the innermost thing the user pointed at answers,
     * with none of them knowing the others exist.
     *
     * <p><b>Sources accumulate</b>, like {@link #onState} observers: a widget declares its own defaults (a text
     * field's Copy/Cut/Paste) and the application adds what only it knows, in registration order, into one menu.
     * That is why the menu is built per click rather than held: its contents are a fact about the current state,
     * and only the source knows what that is. A source that adds nothing means no menu opens, so "sometimes there
     * is nothing to offer here" needs no special case.
     *
     * <p>Sources run on the GUI thread, in the dispatch, so they must be short. An application declares its menu
     * instead ({@link Gui#menu}, T7.5).
     *
     * <p><b>The first menu brings its presenter.</b> A tree with no {@link #menus() presenter} gets the
     * {@link MenuPresenter.Default} on the class path here ({@code vexelray-gui-widget}'s {@code ContextMenu}), so
     * a tree whose only menus are the application's own draws them as a text field's would be.
     */
    public abstract Seams onContextMenu(Node node, java.util.function.Consumer<MenuSink> source);

    /**
     * Show the menu {@code source} builds at {@code at}, now: for a control whose plain click opens a menu, as a
     * title-bar instrument's does. Built and shown as a right click's would be, by the installed presenter (the
     * default one, if this tree has none yet).
     */
    public abstract Seams openMenu(ClickEvent at, java.util.function.Consumer<MenuSink> source);

    /**
     * Install what draws context menus. {@code vexelray-gui-widget}'s {@code ContextMenu} is installed the first
     * time a node is given a menu, so this is only for replacing it with something else — before the UI is built,
     * since a presenter already there is kept rather than replaced.
     */
    public abstract Seams menus(MenuPresenter presenter);

    /** The installed context-menu presenter, or {@code null} if nothing shows menus on this tree yet. */
    public abstract MenuPresenter menus();

    /**
     * The host's: where device feeds are made on the device this tree is drawn on ({@code GuiApp.feeds()}), installed
     * when the tree is first shown in a window (docs/plans/device-feed.md).
     */
    public abstract Seams feeds(dev.vexelray.gui.core.Feeds feeds);

    /**
     * Where a widget that plays pictures makes its feed on this tree's device, or {@code null} for a tree no window has
     * shown (a headless capture, a test), which then makes a device-free {@code Feed.of}. Any thread.
     */
    public abstract dev.vexelray.gui.core.Feeds feeds();

    /**
     * The tree's own queue: the inbox the widgets and the views' mailboxes are drained from, on the GUI thread, in each
     * frame's widget tick, in rounds until nothing is left. A framework that runs a flow whose every place is a view
     * (vexelray-framework's {@code docs/plans/flows-first.md}, P3) puts the flow's coordinator here, so a step it tells
     * the view runs in the pass that dispatched what it heard, with no lane between: a drag's moves are drawn in their
     * own frame. Nothing but framework code is subscribed here through it; an application's views have
     * {@code Gui.mailbox}.
     */
    public abstract sibarum.atchung.Inbox queue();

    /**
     * Keep the bounds of the chains on {@link #queue()} with {@code alarm}, and say a default bound running out with
     * {@code overdue}: a flow coordinated there waits for a drag's end within a bound, and a tick with no alarm refuses
     * such a chain by name. The framework's timer publishes each due message on the queue like any message from
     * outside, so the loop wakes for it as for any other. Said once, before anything waits; the tree keeps no alarm of
     * its own, since time is the framework's.
     */
    public abstract Seams keepBoundsWith(sibarum.atchung.Alarm alarm, sibarum.atchung.Tick.Overdue overdue);

    /**
     * Install what says a named command's chords to a menu line that names one ({@link
     * dev.vexelray.gui.core.input.MenuItem#command}): {@code vexelray-gui-keymap}'s {@code Keymap} installs itself on
     * each tree it is attached to. {@code null} puts back {@link dev.vexelray.gui.core.input.Commands#NONE}.
     */
    public abstract Seams commands(dev.vexelray.gui.core.input.Commands commands);

    /** What says a named command's chords on this tree; {@link dev.vexelray.gui.core.input.Commands#NONE} until set. */
    public abstract dev.vexelray.gui.core.input.Commands commands();

    /**
     * React to {@code node}'s pointer-interaction state (NORMAL/HOVER/PRESSED) — e.g. to restyle a button on hover
     * and press. The handler is invoked in the dispatch on each state change, so it must be short. Hovering a descendant (a button's label) counts as hovering {@code node}.
     */
    public abstract Seams onState(Node node, java.util.function.Consumer<InteractionState> handler);

    /**
     * React to {@code node} taking the keyboard or giving it up. Observers accumulate, as {@link #onState}'s do, and
     * run in the dispatch, in order with the input around them: focus a press brought is told before the press is.
     * Released with the node. A view hears {@code NodeEvent.FOCUS} instead.
     */
    public abstract Seams onFocus(Node node, java.util.function.Consumer<dev.vexelray.gui.core.input.FocusEvent> handler);

    /**
     * React to the keyboard coming onto {@code node} or anything under it, or going out of all of them; moving inside
     * says nothing. As {@link #onFocus} otherwise. A view hears {@code NodeEvent.FOCUS_WITHIN} instead.
     */
    public abstract Seams onFocusWithin(Node node,
                                        java.util.function.Consumer<dev.vexelray.gui.core.input.FocusEvent> handler);

    /**
     * Follow where the pointer is over {@code node}: told on every move while it or a descendant is under the
     * pointer, and once, not over, when it leaves. Observers accumulate, as {@link #onState}'s do, and run in the
     * dispatch, so they must be short. See {@link PointerEvent}.
     */
    public abstract Seams onPointer(Node node, java.util.function.Consumer<PointerEvent> handler);

    /**
     * Drag {@code node}: a left press on it (or a descendant) captures the pointer and delivers START/MOVE/END
     * {@link DragEvent}s — MOVE continues while held even when the pointer leaves the node. The handler runs in the
     * dispatch; use {@link DragEvent#fractionX()}/{@code fractionY()} to map the pointer onto the node.
     */
    public abstract Seams onDrag(Node node, java.util.function.Consumer<DragEvent> handler);

    /**
     * Take the wheel over {@code node} (or a descendant): it arrives as a {@link dev.vexelray.gui.core.input.WheelEvent}
     * in the dispatch, instead of scrolling whatever {@code node} is inside. For something that is not inside what
     * it moves — a scrollbar beside its {@link Scroller}, a 3D view panning its camera. {@code null} gives the wheel
     * back.
     */
    public abstract Seams onWheel(Node node, java.util.function.Consumer<dev.vexelray.gui.core.input.WheelEvent> handler);

    /**
     * Say what would happen if a drag were released on {@code node} — see {@link DropTarget}.
     *
     * <p>Not the same thing as {@link #onDrag}, and a node may have both without them interacting. That one is a
     * manipulation the pointer steers: captured on press, no threshold, ends on release, and always about a
     * gesture that started on the node itself. This one answers about a drag the node did not start and may know
     * nothing about — one begun elsewhere in this window, in another window of this process, or in another
     * process entirely, since a file dragged from the desktop arrives with no press for anything to have
     * captured.
     *
     * <p>The target is asked once per frame while a drag is over it, on the GUI thread, and returns a
     * description. Nothing it describes happens until the user releases, and what happens then is exactly the
     * {@link dev.vexelray.gui.core.drop.Drop} that was last shown.
     */
    public abstract Seams onDrop(Node node, DropTarget target);

    /**
     * The drop targets under a point, innermost first: the {@code DragSession.Lookup} for this tree, for a drag source
     * driving a session against it.
     */
    public abstract java.util.List<DropTarget> dropTargetsAt(float x, float y);

    /**
     * Make {@code node} something a drag can begin on — see {@link DragSource}.
     *
     * <p>The gesture is recognised for you: a press here becomes a drag only once the pointer has travelled far
     * enough and held long enough, so an ordinary click on the node stays an ordinary click. The source is asked
     * for a payload at that moment, not at the press, and answering null leaves the gesture as a click.
     */
    public abstract Seams onDragSource(Node node, DragSource source);

    /**
     * Hear about every drag in this tree on the GUI thread, in the frame it moves, and hear how it ended — see
     * {@link dev.vexelray.gui.core.drop.DragWatch}.
     *
     * <p>For whatever draws the thing being carried. {@link Gui#drag()} is the published view and is right for
     * drawing <em>about</em> a drag, but a handle written from it lands a frame late, and its ending does not say
     * whether the drag dropped or was cancelled. {@code node} only bounds the registration: the watch is dropped
     * with it, and is told about drags anywhere in the tree, not only over it.
     */
    public abstract Seams watchDrag(Node node, dev.vexelray.gui.core.drop.DragWatch watch);

    /**
     * Observe {@code node}'s computed geometry: the handler is called with its {@link NodeLayout} whenever the
     * node's box changes, <b>including the first time it has one</b>. Runs on the GUI thread, in the publish after the
     * layout that changed it, so it must be short: measure, mutate a handle, return.
     *
     * <p><b>This is the seam for "my geometry is real now".</b> Everything else a node can be told about is
     * input; geometry was observable only by polling {@link Node#layout} or by subscribing to {@link Gui#layout()}
     * and diffing, and an application that did neither had no way to know when its box arrived. The failure that
     * produces is silent — code that runs too early reads {@link NodeLayout#ABSENT}, does nothing, reports
     * nothing, and is never asked again — which is why it belongs in the framework rather than in each
     * application's notes.
     *
     * <p><b>Lifecycle callbacks are not a substitute, and neither is the window.</b> {@code WindowSpec.onCreated}
     * means the OS window exists; nothing has been measured yet, so a node's box is still absent there. The first
     * call to this handler is the moment after that — and because it is an observer rather than a one-shot, the
     * same registration also covers every later window resize, zoom change and DPI change, which a
     * "first frame" callback would not.
     *
     * <p>Only a change of <em>box</em> fires it: the border rect and the content rect are compared, so scrolling
     * a container does not (its viewport did not move, its contents did). A node laid out to zero — inside a
     * hidden parent, say — is reported honestly as zero rather than withheld; a consumer that cannot draw at
     * that size checks and waits for the next call.
     */
    public abstract Seams onResize(Node node, java.util.function.Consumer<NodeLayout> handler);

    /**
     * Register a key handler for {@code node} (which becomes focusable). Fires with each key press while the node
     * holds focus, after shortcuts and Tab traversal have had first refusal. Runs on the GUI thread, in the dispatch.
     */
    public abstract Seams onKey(Node node, java.util.function.Consumer<KeyEvent> handler);

    /**
     * Register a typed-text handler for {@code node} (which becomes focusable and, by convention, editable).
     * Fires once per Unicode code point typed while the node holds focus — the text channel, delivered from
     * {@code CharTyped}, kept separate from {@link #onKey} (caret motion, backspace, shortcuts). Runs in the
     * dispatch.
     */
    public abstract Seams onChar(Node node, java.util.function.IntConsumer handler);

    /**
     * Declare how {@code node} makes a descendant of it reachable — the seam that lets navigation cross a tab
     * panel, a collapsed branch or a drawer without knowing what any of those are. See {@link Reveal}, which is
     * where the reasoning lives; the widgets that conceal things register their own, so an application composing
     * them needs this only for a container it wrote itself.
     */
    public abstract Seams reveals(Node node, Reveal reveal);

    /** Register a global keyboard shortcut. The command runs on the GUI thread, in the dispatch. */
    public abstract Seams shortcut(Shortcut shortcut, Runnable command);

    /** Convenience: {@code seams.shortcut(Key.S, save, Modifier.CONTROL)}. */
    public abstract Seams shortcut(Key key, Runnable command, Modifier... mods);

    /**
     * Claim {@code chord} for {@code node} at {@code scope} — preemption declared in advance. While the claim
     * applies, that chord runs {@code command} and reaches nothing else: not the focused node's key handler, not
     * another element's claim at a broader scope, not the framework's own defaults (which are themselves
     * {@link ClaimScope#GLOBAL} claims, so a focused element outranks them).
     *
     * <p>This is what the framework offers in place of {@code preventDefault}, which it cannot: cancelling
     * requires a handler to answer before the dispatch moves on, and a handler that may refuse is a callback with
     * a veto. Declaring the preemption up front lets the dispatcher decide without asking anyone.
     *
     * <p>The chord may as well be a touchpad {@link Gesture} — a three-finger swipe, a two-finger double tap —
     * which is claimed, outranked and released exactly as a key is.
     */
    public abstract Seams claim(Node node, Trigger chord, ClaimScope scope, Runnable command);

    /** {@link #claim(Node, Trigger, ClaimScope, Runnable)} for a chord. */
    public abstract Seams claim(Node node, Shortcut chord, ClaimScope scope, Runnable command);

    /**
     * Claim <em>every</em> chord for {@code node} at {@code scope}, the command hearing which one was pressed —
     * for a control whose subject is the chord itself, a key-binding recorder above all. While it is armed at
     * {@link ClaimScope#FOCUSED}, Ctrl+S records Ctrl+S rather than saving, and Tab records Tab rather than
     * moving focus: the framework's defaults are claims, and this one outranks them while it applies.
     *
     * <p>A claim naming its chord at the same scope still wins, so the wildcard is the floor of its scope and
     * never shadows a key somebody asked for by name. A modifier pressed alone is not a chord and reaches nobody,
     * here as everywhere; read {@link Gui#modifiers()} to show the ones being held. A touchpad {@link Gesture} that
     * is a command (a swipe, a tap) is heard too, so a recorder records the gesture made on the pad. The command
     * runs in the dispatch.
     */
    public abstract Seams claimAny(Node node, ClaimScope scope, java.util.function.Consumer<Trigger> command);

    /**
     * Claim {@code chord} for {@code node} at {@code scope} as a holder of the hold at {@code address}: while the key is
     * down the hold is held, and its state is published on {@link dev.vexelray.gui.core.input.Hold#HELD}
     * (docs/plans/hold.md). Resolved and ranked as {@link #claim} is, but only at the press: from then the key is
     * latched to the hold, and only its own release lets go, whatever focus, claims or modifiers did meanwhile. A
     * release unwound by focus leaving cancels instead.
     *
     * <p>{@code address} names the hold as {@link Gui#address(String)} writes it, tree and all, so that a button and a
     * chord holding one hold give one address. Release it with {@link Gui#releaseClaim}, which drops the claim and
     * leaves a key already latched to finish its hold. The hold is cancelled for the person by Escape, by the window
     * losing focus or closing, and by {@code node} becoming disabled, hidden or removed (hold.md §5).
     */
    public abstract Seams claimHold(Node node, Shortcut chord, ClaimScope scope, String address);

    /**
     * End the hold at {@code address} now, cancelled, every holder at once: for a widget that knows the hold must stop
     * although nobody let go, such as a key map paused so that its chords reach whatever has the keyboard. Unlike
     * {@link Gui#releaseClaim}, which lets a latched key finish its hold, the keys holding it are let go of here, and
     * their releases end nothing. Nothing if it is not held (hold.md §5). From any thread: it lands before the next
     * frame's input.
     */
    public abstract Seams cancelHold(String address);

    /**
     * Make {@code node} a holder of the hold at {@code address} by the pointer: it holds exactly while it looks
     * {@link dev.vexelray.gui.core.input.InteractionState#PRESSED} (hold.md §5). Pressed on it, it holds from the press;
     * slid off with the button down, its holder ends, cancelled if it was the last; slid back, it holds again, a new
     * start; let up over it, released. Losing window focus does not end it: the pointer goes by capture. Escape, and
     * {@code node} becoming disabled, hidden or removed, cancel it, and the rest of that press holds nothing. Replaces
     * what {@code node} held by the pointer before; {@link Gui#releaseNode} and removal let go of it.
     */
    public abstract Seams holdOnPress(Node node, String address);

    /**
     * Say that something in this tree is called {@code name}: what a widget says when whoever builds the view names it,
     * so that {@link #named()} can answer whether an address reaches anything. Said again, nothing. From any thread.
     */
    public abstract Seams named(String name);

    /**
     * Every name a widget, a tween, a hold or a history of this tree has been given ({@link #named(String)}), without
     * the tree's own: {@code "path"} of {@code "main.path"}. A name stays once its widget is gone, since an address that
     * once reached something is not a mistake; a widget nobody named is not here, its made-up name being nobody's to
     * hear. A copy, from any thread: for a host checking the addresses an application listens on.
     */
    public abstract java.util.Set<String> named();

    /**
     * Say which messages the widget called {@code name} never publishes, though another of its kind or setting does, and
     * why, as the end of a sentence about it: a chip never says {@code Button.Pressed}, since it {@code "is a chip, and
     * says Button.Toggled"}. So a host can tell an address nobody is at from one where somebody is and will never say
     * what is listened for. What is said last counts; a message not named here is not claimed either way. From any thread.
     */
    public abstract Seams neverSays(String name, java.util.Map<Class<?>, String> why);

    /** What {@link #neverSays(String, java.util.Map)} last said of {@code name}, or empty. From any thread. */
    public abstract java.util.Map<Class<?>, String> neverSays(String name);

    /**
     * Give the keyboard to the node {@code nodeId} names, or to nothing for {@code -1} — for a transient widget that
     * took it, handing it back to whatever had it when it came ({@code focusState().nodeId()}, read then). The
     * answer to a question {@link Gui#focus(Node)} cannot be asked: the focus state names a node by id, and a widget
     * that did not make the node has no handle on it. A program move, as {@link Gui#focus(Node)} is.
     */
    public abstract Seams focus(long nodeId);

    /**
     * Hold back the rest of this frame's input until the start of the next frame's dispatch, in order: what a claim's
     * command calls when it puts up something the keys after it are meant for (a palette, a find bar). What it shows
     * reaches the tree when this frame's edits are drained, and is drawn; the keys typed straight after the chord then
     * arrive at it, rather than at whatever the tree held before. A declared binding that sends a message does this
     * already ({@code Gui.claim} with a sender); this is the same hold for a widget's own command. Call it from the
     * dispatch only — a claim's command, a key handler — where it costs the keys after it one frame.
     */
    public abstract Seams holdRest();

    /**
     * Hear what every {@link #undo}/{@link Gui#redo} in this tree came to, on a handler thread — the seam a
     * presenter hangs on to turn a failure into a prompt or a cue. One sink; installing another replaces it.
     */
    public abstract Seams onUndo(java.util.function.Consumer<dev.vexelray.gui.core.edit.UndoEvent> sink);

    /**
     * Install the sink notified when the desired pointer cursor changes (§8.3) — e.g. the I-beam over editable
     * text. The application maps {@link CursorShape} onto its window's cursor. Called on the GUI thread.
     */
    public abstract Seams onCursorChange(java.util.function.Consumer<CursorShape> sink);

    /**
     * Install the sink notified when the pointer should be locked ({@code true}) or released ({@code false}).
     * The application maps it onto its input backend's pointer lock. Called on the GUI thread, and only on a
     * change, so an application need not de-duplicate.
     *
     * <p>The same seam as {@link #onCursorChange} and for the same reason: the framework can say what it wants
     * of a pointer and cannot reach an OS to get it.
     */
    public abstract Seams onPointerLock(java.util.function.Consumer<Boolean> sink);

    /**
     * How a host loop that parks between frames is told a mutation is waiting for it.
     *
     * <p><b>Required by any loop that sleeps</b>, and its absence is a window that stops updating rather
     * than a slow one. An application's logic publishes from its own thread, between frames, after the
     * frame that showed the click has already drained, reconciled and presented. A loop that then asks only its
     * animation clock is told there is nothing to do, parks, and leaves the mutation queued: the button was
     * clicked, the state changed, and the
     * screen keeps showing what it showed before. It comes right the instant any OS event arrives, so it
     * presents as "the UI only updates when I move the mouse" — which points at input handling rather
     * than at the loop, and it is worst on a touchpad where a click carries no movement with it.
     *
     * <pre>{@code
     * Seams.of(gui).onWork(app::postWake);          // alongside kron.onWork(app::postWake)
     * }</pre>
     *
     * <p>Both are needed and they are not redundant: this one covers changes the application makes, the
     * clock's covers time passing. Either alone leaves half the reasons a frame is due unaccounted for.
     *
     * <p>Fires on <em>every</em> publish, including from the GUI thread mid-frame, which costs at most
     * one extra pass that finds nothing to do. Filtering by thread would be an optimisation paid for in
     * exactly the currency this is trying to save.
     *
     * <p>One listener, last call wins — so one call site per {@code Gui}. A second, from a profiler or
     * an adapter installing its own, silently replaces the first and the loop stops waking.
     */
    public abstract void onWork(Runnable listener);

    /**
     * Run {@code listener} each time the tree's theme is swapped, on the GUI thread, in the frame the swap lands in,
     * after every node's colours have been reported to the paint motion. Any number of listeners.
     *
     * <p><b>Most widgets never need this.</b> A node, a span, a picture mark, a cue or a tint that holds a {@code Role}
     * is drawn in whichever theme the tree is in, and fades with it, with nothing run. This is for what a widget worked
     * out <em>from</em> the theme and keeps: which of a layered icon's two variants reads on this page, a colour baked
     * into a shader's style. Rebuild that here; what it writes lands as any write does, and fades.
     */
    public abstract Seams onTheme(Runnable listener);

    /**
     * Install where the pointer is put when this tree asks to carry it — the host's half of
     * {@link #ridePointer}. The same seam as {@link #onPointerLock}: core can say where it wants the pointer and
     * cannot reach an OS to put it there. Until one is installed, a ride moves nothing.
     */
    public abstract Seams onPointerWarp(dev.vexelray.gui.core.input.PointerWarp warp);

    /**
     * The warp installed now, {@link dev.vexelray.gui.core.input.PointerWarp#NONE} if none. For a second pointer that
     * borrows the seam — an automation driver while it holds the hand — and has to give it back.
     */
    public abstract dev.vexelray.gui.core.input.PointerWarp pointerWarp();

    /**
     * Install the tree's clock, which runs every widget's {@link dev.vexelray.gui.core.Timing}: the host's, once, as a
     * window's motion is set up. Replaces any before it. Until one is installed a timing lands at once.
     */
    public abstract Seams clock(Clock clock);

    /** The tree's clock, or null before the host installs one. */
    public abstract Clock clock();

    /**
     * Ask {@code part} what its nodes show on every frame from the next one on, and park the loop only until the
     * earliest time it says it is due ({@link Asked}). The host's and the widget library's: vexelray-framework registers
     * a view's declared draw here, and a widget whose picture moves registers its own. GUI thread.
     */
    public abstract Seams ask(Asked part);

    /** Stop asking {@code part}; what it last set on its nodes stays set. GUI thread. */
    public abstract Seams unask(Asked part);

    /** One axis of {@code scroller} as a scrollbar's source: vertical when {@code vertical}, else horizontal. */
    public abstract ScrollSource scrollSource(dev.vexelray.gui.core.Scroller scroller, boolean vertical);

    /**
     * {@code node}'s own scroll as a source per axis, for a node that scrolls itself rather than inside a Scroller (a
     * multi-line text field), so a scrollbar can show and move it. One per node: it is the node's scroll watch.
     */
    public abstract dev.vexelray.gui.core.ScrollAxes scrollAxes(dev.vexelray.gui.core.Node node);

    // --- the GUI's own read models, as bus States: what a widget restyles or re-solves from (T7.2) ---

    /**
     * The live drag as a bus {@code State} — subscribe with {@code Seams.of(gui).drag().onCommit(...)} to draw a ghost or a
     * drop indicator. {@link DragState#NONE} whenever nothing is being dragged.
     *
     * <p>Published once per frame, on change only, so a still pointer over a settled indicator costs nothing.
     */
    public abstract sibarum.atchung.State<DragState> drag();

    /**
     * The modifier keys held right now, as a bus {@code State} — subscribe with
     * {@code Seams.of(gui).modifiers().onCommit(...)} to restyle while one is held, or read {@code .value()} inside a
     * handler that needs to know what a click meant.
     *
     * <p><b>Why this exists at all.</b> A modifier press is not a command and is routed nowhere: it arms the
     * chord the next key makes, and until now that was the whole of its life. But a modifier is also a
     * <em>mode</em> the user can see — hold Ctrl and the links in a document underline themselves — and a mode
     * with no observable state is one every widget would have to reconstruct from key edges of its own, which
     * is precisely the side channel this framework does not permit. It comes from the same tactroller edges as
     * everything else; this is where the framework stops keeping it to itself.
     *
     * <p>Committed on change only, and cleared when the window loses focus — a key released over another window
     * is never seen here, and a modifier that stays held for ever is a UI stuck in a mode with no way out.
     */
    public abstract sibarum.atchung.State<java.util.Set<Modifier>> modifiers();

    /**
     * The edge the window manager is resizing this tree's window from, or empty when no resize is under way: what a
     * {@link dev.vexelray.gui.core.WindowRegion#RESIZE resize grip} reads to stay lit for the whole drag, during which
     * the pointer is the window manager's and the grip hears nothing else. Written by the host from the window each
     * frame ({@link #resizing(dev.vexelray.gui.core.WindowEdge)}), committed on change only.
     */
    public abstract sibarum.atchung.State<java.util.Optional<dev.vexelray.gui.core.WindowEdge>> resizing();

    /** For the host: the edge the window is being resized from, {@code null} for none. A no-op unless it changed. */
    public abstract Seams resizing(dev.vexelray.gui.core.WindowEdge edge);

    /**
     * The live window size as a bus {@code State} — subscribe with {@code Seams.of(gui).viewport().onCommit(...)}. The
     * drawable area in layout px, the space {@link #layout()} rects and input events are in: always the real
     * window, never the canvas {@link Gui#minSize} may clamp it to, and not the OS outer rect a window is created at.
     */
    public abstract sibarum.atchung.State<Viewport> viewport();

    /**
     * The user zoom factor as a bus {@code State} (1.0 = unscaled). Read it with {@code Seams.of(gui).zoom().value()} or
     * subscribe to observe changes.
     *
     * <p>Zoom is not a property of any node: it is one of the ambient factors every {@link Length} resolves
     * against ({@code em = v · rootEmPx · zoom · dpi}, §6), so changing it rescales the entire UI — box sizes,
     * padding, border, corner radius, text size, the scrollbar thickness, the text insets and the wheel step —
     * in one step and in proportion. That is the whole point of §6's "no pixel unit", and zooming is the cheapest
     * way to see whether it actually holds: anything that fails to move with the rest is still pinned to device
     * pixels. The one deliberate exception is {@link Length#dp}: chrome that honours density and opts out of zoom
     * (§6), so a gap or a hairline in dp is meant to stay put.
     *
     * <p><b>The window follows.</b> In a {@code GuiApp}, a window that is not maximized, minimized or fullscreen
     * scales its client area by the same ratio, so a zoom keeps the composition rather than crowding or emptying
     * the window; an axis already spanning the screen's work area keeps its span, and a window that would outgrow
     * the screen is fitted into it. A resize by hand is the new base. A zoom set before the first frame (a restored
     * one) is not a change: the window was already sized for it.
     */
    public abstract sibarum.atchung.State<Float> zoom();

    /** Whether the window follows {@link #zoom} as described there: {@code Gui.zoomSizesWindow}, on by default. */
    public abstract boolean zoomSizesWindow();

    /**
     * The display density as a bus {@code State} — the points-to-pixels ratio of the surface being drawn to
     * (1.0 on a conventional display, 2.0 on a Retina-class one).
     *
     * <p>Distinct from {@link #zoom} on purpose, even though both currently multiply into the same em. Density
     * keeps a UI the same <em>physical</em> size on a denser screen; zoom is the user asking for bigger. A length
     * can sensibly honour one and not the other, and that is only expressible while the two stay separate
     * factors.
     */
    public abstract sibarum.atchung.State<Float> dpi();

    /**
     * The computed-layout read-model as a coalesced {@code State} (docs/reference/layout-read-model.md): every node's
     * position/size/scroll after layout, republished per changed frame. Subscribe to react to layout changes, or
     * read a node's own via {@link Node#layout()}. The value is one frame stale (the framework's input latency).
     */
    public abstract sibarum.atchung.State<LayoutSnapshot> layout();

    /**
     * The semantic read-model as a coalesced {@code State} (docs/reference/automation.md §3): what every node <b>is</b> —
     * role, name, structure, focus — published on the same frames and at the same {@code version} as
     * {@link #layout()}, so the two join by node id and by frame.
     *
     * <p>Exists because {@link dev.vexelray.gui.core.model.NodeKind} is {@code BOX} or {@code TEXT}: enough for
     * the renderer, and an anonymous tree to everyone else. A consumer that must address a node by meaning — an
     * automation agent, a thin client — reads this.
     */
    public abstract sibarum.atchung.State<SemanticSnapshot> semantics();

    /**
     * Drain + reconcile + (re)layout for one frame; returns the retained root to render (may be null on the very
     * first call before the root's Create is drained — it won't be, since we drain first). {@code tm} supplies
     * text intrinsic sizes.
     */
    public abstract RetainedNode frame(float viewportW, float viewportH, TextMeasurer tm);

    /**
     * Whether this tree's window is open: true until the host says otherwise, so a tree nothing presents (a test's) is as
     * it always was. Closed, a plain mailbox on an edge topic hears nothing: what happens while a window is closed is not
     * kept for it. What is sent to one of the tree's own widgets by its address, and a state topic's latest, still
     * arrive, in {@link #stepClosed}, so the window opens as it should be. GUI thread.
     */
    public abstract void open(boolean open);

    /**
     * What a closed window does in place of a frame: take in what was sent to its widgets and apply the edits made to
     * its tree, with no input, layout or drawing. The host calls it when {@link #onWork} says there is something, so
     * nothing waits for a window that may never open. GUI thread.
     */
    public abstract void stepClosed();

    /**
     * The smallest client area the window showing this tree may be dragged to, as of the last {@link #frame}: what
     * its docked chrome needs, or {@link Gui#minSize}, whichever is larger on each axis. A host pushes it to the
     * window after each frame, as it does the hit regions.
     */
    public abstract dev.vexelray.gui.core.layout.WindowFloor windowFloor();

    // --- moved off Gui, 2026-11-16: public there only for this repo's host and widgets, and no application called them
    //     (docs/reference/stability.md). Each is the old method, with its old contract; only where it is reached moved.

    /**
     * Whether the frame just run has something new to show, and clear it: the host's question between {@link #frame}
     * and drawing. A host that does not ask simply draws every frame.
     *
     * <p>GUI thread, after {@link #frame}. Not cleared by {@code frame} itself: a frame that runs and is not drawn (a
     * minimized window still drains) leaves the change owed to the next one that is.
     */
    public abstract boolean takeDrawNeeded();

    /**
     * The causes of the tree's edits that changed what is drawn since the last call, and clear them, as the
     * reconciler's {@code takeDrawnCauses} says them: for the host's row of the draw that shows them. GUI thread, as it
     * draws.
     */
    public abstract String takeDrawnCauses();

    /**
     * The theme the tree is drawn in: the last one {@link Gui#theme(dev.vexelray.gui.core.style.Theme)} asked for whose
     * edit the tree has applied. The renderer's, so that a swap is drawn in the same frame its fades start; everything
     * else asks {@link Gui#theme()}.
     */
    public abstract dev.vexelray.gui.core.style.Theme drawnTheme();

    /**
     * The theme the tree was drawn in before its last swap, or null before any: what a named colour that no node's
     * channel holds (a span's, a picture mark's, a tint) fades from, as far as {@code PaintMotion.Channel.THEME} says.
     * The renderer's, beside {@link #drawnTheme()}.
     */
    public abstract dev.vexelray.gui.core.style.Theme drawnThemeBefore();

    /**
     * The host's half of a theme whose code differs ({@code ThemeCode}, runtime-themes.md R4): a swap lands in the tree
     * only once {@code ready} says the theme can be drawn, which for a new composition is once its pipeline is built.
     * Until then the asked-for theme is <em>held</em> ({@link #heldTheme}): nothing changes on screen, and a later ask
     * replaces it. Null lets every swap land at once, which is what a tree with no host does. Main thread.
     */
    public abstract Seams themeGate(java.util.function.Predicate<dev.vexelray.gui.core.style.Theme> ready);

    /** The theme asked for and held by the {@link #themeGate}, waiting for its code; null for none. */
    public abstract dev.vexelray.gui.core.style.Theme heldTheme();

    /**
     * The host's word that the {@link #heldTheme} can now be drawn: it lands with the next frame's edits, as a swap
     * does. Nothing when none is held. Main thread.
     */
    public abstract void admitTheme();

    /**
     * {@link Gui#resizeBorder} in pixels, as of the last {@link #frame}: resolved there so it answers for the same zoom
     * and density that frame was laid out at. {@code 0} means "the platform's own". The host's, for the window's hit
     * test.
     */
    public abstract int resizeBorderPx();

    /**
     * Set the display density (see {@link #dpi()}), clamped to the range {@code Metrics} declares. The host's.
     *
     * <p><b>Feed this from the real surface scale, and lay out in the same space input arrives in.</b> The framework
     * lays out in whatever viewport {@link #frame} is handed and hit-tests input against those rects, so the two must
     * be the same coordinate space. On a Retina-class display, points and pixels differ by this factor: lay out in
     * framebuffer pixels and deliver input in {@code CLIENT} (point) space and every hit test is out by it. On a 1:1
     * display the two spaces coincide, which is exactly why the mismatch survives development on such a machine and
     * surfaces on the first dense one.
     */
    public abstract Seams dpi(float scale);

    /**
     * The root em in pixels before zoom and DPI: the flat basis every {@link Length#em} resolves against
     * ({@code em = v · rootEmPx · zoom · dpi}, §6). A constant today, and exposed rather than the whole
     * {@code LayoutContext}, which is viewport-dependent and would couple a caller to a layout type. Not a
     * {@code State}, unlike {@link #zoom()} and {@link #dpi()}, because nothing can change it; if it ever becomes
     * settable it becomes one like the other two.
     *
     * <p><b>Who needs it:</b> a widget that must solve in pixels before handing coordinates back as {@code Length}s.
     * {@code vexelray-gui-typeset} is the case that asked for it: its tone map has a physical legibility floor, so it
     * cannot work in em and defer (docs/reference/typeset.md §4.3).
     */
    public abstract float rootEmPx();

    /**
     * Whether the loop still owes this tree anything: a wake no frame has taken, a frame that has taken one and not yet
     * published, a handler that frame dispatched and that has not returned, or the tree's first frame, which a new tree
     * is owed from the start.
     *
     * <p>The read side of the wake, for anything that needs to know whether the tree has settled: chiefly the automation
     * driver's {@code settle}, which waits for a mutation to be reflected before it reads or clicks again
     * (docs/reference/automation.md §5). It is one count rather than the wake flag because the flag is cleared at the
     * top of the frame, and a reader that asked it between there and the publish was told nothing was owed.
     *
     * <p><b>What it does not say.</b> Work the application starts for itself, on a thread or a clock of its own, is not
     * the loop's debt, and this reports false while it is in flight. So this answers "has the loop caught up with what
     * it has been told, and with the handlers that told it more", exactly, and never "is the application finished
     * thinking".
     */
    public abstract boolean frameOwed();

    /**
     * Block until {@link #frameOwed} is false, bounded: {@code true} once it is, {@code false} if it still is when
     * {@code timeout} runs out. Woken by the payment that clears the debt rather than by a publish, since a frame that
     * changed nothing publishes nothing and a wait on the next commit would run to its timeout.
     */
    public abstract boolean awaitNothingOwed(long timeout, java.util.concurrent.TimeUnit unit)
            throws InterruptedException;

    /** What {@link #frameOwed} is owed, as a phrase a refusal can quote: {@code "frame still owed"}, {@code "a handler still running"}. */
    public abstract String whatIsOwed();

    /**
     * How long the loop may park before this tree's asked halves are next due: zero when one wants the next frame,
     * {@link Long#MAX_VALUE} when every one is at rest. A host takes the least of this and its own deadlines, so a part
     * that changes every second costs one frame a second and a still one none (frame-contract.md B).
     */
    public abstract long nanosUntilDue();

    /**
     * Register the clock this tree's animations run on, for a run with no frame loop to tick it: see
     * {@link dev.vexelray.gui.core.AnimationClock}. The clock's own module calls this when it is attached; last call
     * wins.
     */
    public abstract Seams animationClock(dev.vexelray.gui.core.AnimationClock clock);

    /** The registered animation clock, or {@code null} when nothing animates on one. */
    public abstract dev.vexelray.gui.core.AnimationClock animationClock();

    /**
     * What the operating system says about reduced motion (Windows' "Animation effects" off, macOS's "Reduce motion", a
     * Linux desktop's animations disabled) as {@code NativePlatform#reducedMotion} reports it; {@code null} where it
     * cannot say. The default {@link Gui#reducedMotion()} has until the code or the user's settings ask, because a user
     * who needs motion reduced has already said so once, to the OS.
     *
     * <p>The host's: {@code GuiApp} tells every tree it presents; a tree with no window (a test, a headless capture) is
     * never told, and keeps motion. Safe from any thread; takes effect from the next frame.
     */
    public abstract Seams systemReducedMotion(Boolean reduced);

    /**
     * What the user chose for every VexelRay application ({@code null} for a choice they have not made), over the OS's
     * word and under anything this application's code or settings ask. The host's: {@code GuiApp} reads it from the
     * suite's store ({@code SuiteGraphics}) and tells every tree it presents; it is also how simplified graphics is
     * switched on when a struggling machine is offered it, without touching what the application itself asked.
     */
    public abstract Seams suiteGraphics(Boolean flat, Boolean reduced);

    /**
     * How many times the frame has walked the tree to displace it ({@link dev.vexelray.gui.core.layout.LayoutMotion}).
     * For tests: the motion sources it measures live in other modules, and their tests are the ones that can say
     * whether a still tree walks nothing.
     */
    public abstract long displaceWalks();

    /**
     * Where keyboard focus is right now, how it got there, and whether the window is in front: the value the renderer
     * draws the focus ring from (see {@link dev.vexelray.gui.core.style.FocusRing}), and what a widget that must know
     * whether it was reached by keyboard reads.
     */
    public abstract dev.vexelray.gui.core.input.FocusState focusState();

    /**
     * The history {@code node}'s edits belong in: the one bound ({@link Gui#history(Node, dev.vexelray.gui.core.edit.History,
     * ClaimScope)}) on the nearest ancestor-or-self, else the window's ({@link Gui#history(dev.vexelray.gui.core.edit.History)}),
     * else null. A widget records here rather than keeping a stack of its own, so that what the user typed in a field is
     * undone with everything else they did in the window, and by the same Ctrl+Z (docs/plans/undo.md §5).
     *
     * <p>Safe from any thread: the ancestry is read from the published semantic snapshot, never the live tree, so a node
     * built since the last frame resolves to the window's history until it has been laid out once.
     */
    public abstract dev.vexelray.gui.core.edit.History historyFor(Node node);

    /** Drop {@code node}'s {@link #claimAny wildcard claim}; its claims on named chords stay. */
    public abstract Seams releaseClaimAny(Node node);

    /**
     * Begin carrying the pointer along with an animation, until the hand takes it back: see
     * {@link dev.vexelray.gui.core.input.PointerRide}. A widget's (a board carrying a card), with the host's half in
     * {@link #onPointerWarp}. Safe from any thread.
     */
    public abstract dev.vexelray.gui.core.input.PointerRide ridePointer();

    /**
     * The drag in flight over this tree, or null: the session itself, where {@link #drag()} is its published state.
     * For a renderer drawing the ghost and the drop indicator, and a test that must know a press became a drag.
     */
    public abstract dev.vexelray.gui.core.drop.DragSession dragSession();
}
