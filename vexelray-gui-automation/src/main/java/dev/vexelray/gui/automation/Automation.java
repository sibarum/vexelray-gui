package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.layout.LayoutSnapshot;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.runtime.automation.AutomationServer;
import dev.vexelray.runtime.automation.Capability;
import dev.vexelray.runtime.automation.Commands;
import dev.vexelray.runtime.automation.Timeline;
import sibarum.probe.Lane;
import sibarum.probe.Level;
import sibarum.probe.LogConfig;
import sibarum.probe.Logging;
import sibarum.probe.Probe;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.MouseButton;
import sibarum.tactroller.api.TouchpadContact;

import java.util.List;
import java.util.Locale;

/**
 * The commands an agent drives the application with, and the only place a <b>ref</b> becomes a place on screen.
 *
 * <p>A ref is a node id. That is the point of addressing by ref rather than by coordinate: the agent says
 * <em>which</em> thing, and this resolves where it is at the moment of acting. A coordinate an agent read one
 * frame and clicked in another is the classic automation flake, and there is no way to write the retry that
 * fixes it — the click has already landed somewhere.
 *
 * <p>Every read joins the two published read-models by node id and by version
 * ({@link SemanticSnapshot} for what a thing is, {@link LayoutSnapshot} for where it is), so a lookup can never
 * pair meaning from one frame with geometry from another.
 *
 * <p>Everything that acts goes through {@link Cursor}, so it goes out on the ordinary input topic and the
 * pointer travels. Nothing here has a shortcut for "just click it".
 *
 * <p>Safe to call from several threads at once, as long as only one of them {@link #drives drives}: it reads
 * snapshots lock-free and publishes to the bus, and never touches GUI-thread state. {@link AutomationServer}
 * keeps that condition by giving the driving verbs only to the connection holding the hand.
 */
public final class Automation implements Commands {

    /** How long {@link #settle} waits before giving up and saying so. */
    private static final long SETTLE_TIMEOUT_MS = 2_000L;

    /**
     * How long {@link #shot} waits for the picture to land before calling it a failure.
     *
     * <p>Longer than {@link #SETTLE_TIMEOUT_MS} on purpose: a capture builds an offscreen pass and pipeline the
     * first time it is asked at a given size, and it queues behind whatever the frame loop is already doing.
     */
    private static final long SHOT_TIMEOUT_MS = 5_000L;

    /** How long {@code record stop} waits for the file to be finished: the frames still queued, encoded. */
    private static final long RECORD_STOP_TIMEOUT_MS = 30_000L;

    /** How often {@link #shot} looks. Off the frame loop, so this costs the application nothing. */
    private static final long SHOT_POLL_MS = 10L;

    /**
     * How long {@link #await} waits for an application to say it is ready.
     *
     * <p>The most generous of the three, because it is the one waiting on application work rather than on the
     * frame loop: compiling a shader for new geometry is the case it was added for, and that is seconds on a
     * cold pipeline cache.
     */
    static final long AWAIT_TIMEOUT_MS = 30_000L;

    /**
     * How long {@link #settle} waits for the {@link Timeline} to go quiet, on top of the frame loop.
     *
     * <p>Longer than {@link #SETTLE_TIMEOUT_MS}, because it waits on motion a designer chose the length of rather
     * than on the loop catching up: the transition that found this was three seconds long. Shorter than
     * {@link #AWAIT_TIMEOUT_MS}, because a timeline that is still busy after this long is running something that
     * never ends — a repeating cue — and the honest answer then is to say so.
     */
    private static final long TIMELINE_TIMEOUT_MS = 10_000L;

    /** How often {@link #settle} looks at the timeline. Off the frame loop, so this costs the application nothing. */
    private static final long TIMELINE_POLL_MS = 10L;

    /** A width and a height, each a number with an optional px or em, parted by x or by space. */
    private static final java.util.regex.Pattern SIZE = java.util.regex.Pattern.compile(
            "(\\d+(?:\\.\\d+)?(?:px|em)?)\\s*(?:x|\\s)\\s*(\\d+(?:\\.\\d+)?(?:px|em)?)");

    private final Gui gui;
    /**
     * Asked on every use, never held: a window's controls do not exist until its OS window does, and a named window
     * closed and reopened is handed a fresh set for the same tree (docs/plans/todo.md §6.9).
     */
    private final java.util.function.Supplier<WindowControls> controls;
    private final Timeline timeline;
    private final long timelineTimeoutMs;
    private final Cursor cursor;
    /** The host's pointer warp while this driver holds the pointer, {@code null} when it does not. See {@link #holdPointer}. */
    private dev.vexelray.gui.core.input.PointerWarp hostWarp;
    /**
     * The keys {@code keydown} pressed and nothing has released yet, in the order they went down. Its own lock: the
     * holder's thread presses, and {@link #letGo} releases from whichever thread ends the session.
     */
    private final List<Key> heldKeys = new java.util.ArrayList<>();

    static {
        BackgroundDesk.install();   // a window's server runs at the background run's desk
    }

    public Automation(Gui gui) {
        this(gui, WindowControls.NONE);
    }

    public Automation(Gui gui, WindowControls controls) {
        this(gui, controls, Timeline.NONE);
    }

    /**
     * A driver whose {@link #settle} also waits for {@code timeline} to go quiet — what a host with a clock hands
     * over, so a transition in flight is not photographed as finished. See {@link Timeline}.
     */
    public Automation(Gui gui, WindowControls controls, Timeline timeline) {
        this(gui, constant(controls), timeline, TIMELINE_TIMEOUT_MS);
    }

    /**
     * A driver that looks its window's controls up per command — what {@link Windows} hands every window, and what
     * a host whose window opens after the driver, or reopens under the same tree, needs. A supplier answering
     * {@code null} means the window is not open now, and {@code shot} and {@code resize} then say so.
     */
    public static Automation following(Gui gui, java.util.function.Supplier<WindowControls> controls,
                                       Timeline timeline) {
        return new Automation(gui, controls, timeline, TIMELINE_TIMEOUT_MS);
    }

    /** With a shorter timeline bound, so a test of the never-quiet case does not take ten seconds to fail. */
    Automation(Gui gui, WindowControls controls, Timeline timeline, long timelineTimeoutMs) {
        this(gui, constant(controls), timeline, timelineTimeoutMs);
    }

    private Automation(Gui gui, java.util.function.Supplier<WindowControls> controls, Timeline timeline,
                       long timelineTimeoutMs) {
        this.gui = java.util.Objects.requireNonNull(gui, "gui");
        java.util.Objects.requireNonNull(controls, "controls");
        this.controls = () -> {
            WindowControls now = controls.get();
            return now == null ? WindowControls.NONE : now;
        };
        this.timeline = timeline == null ? Timeline.NONE : timeline;
        this.timelineTimeoutMs = timelineTimeoutMs;
        // Waking, because this host loop is entitled to be parked: injected input is neither a mutation nor an
        // OS event, so it is the one reason a frame can be owed that nothing else reports. See
        // Gui.wakeForInput, and §6's promise that this module has no interesting failure modes of its own.
        this.cursor = new Cursor(gui, gui::wakeForInput);
    }

    private static java.util.function.Supplier<WindowControls> constant(WindowControls controls) {
        WindowControls fixed = controls == null ? WindowControls.NONE : controls;
        return () -> fixed;
    }

    /** The pointer this driver moves. One hand. */
    public Cursor cursor() {
        return cursor;
    }

    /**
     * Run one command line and return what to print. Never throws: a driver that dies on a bad command is a
     * driver that loses the session it was in the middle of investigating.
     */
    @Override
    public String command(String line) {
        String trimmed = line == null ? "" : line.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String[] parts = trimmed.split("\\s+", 2);
        String verb = parts[0].toLowerCase(Locale.ROOT);
        String rest = parts.length > 1 ? parts[1] : "";
        try {
            if (driving(verb, rest)) {
                holdPointer();
            }
            return run(verb, rest);
        } catch (Selector.Refusal e) {
            // Said as the selector says it: the reply is the disambiguation, not an exception's name.
            return "err " + e.getMessage();
        } catch (RuntimeException e) {
            return "err " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    @Override
    public boolean drives(String line) {
        String trimmed = line == null ? "" : line.trim();
        String[] parts = trimmed.split("\\s+", 2);
        return driving(parts[0].toLowerCase(Locale.ROOT), parts.length > 1 ? parts[1] : "");
    }

    @Override
    public long version() {
        return gui.semanticSnapshot().version();
    }

    /** The window verbs' help, for {@code help <verb>} and {@code help --schema} ({@link Verbs}). */
    @Override
    public List<String> help() {
        return Verbs.HELP;
    }

    @Override
    public boolean changes(String verb) {
        return Verbs.ACTS.contains(verb);
    }

    @Override
    public java.util.Map<String, List<String>> fields() {
        return Verbs.FIELDS;
    }

    @Override
    public boolean holding() {
        synchronized (heldKeys) {
            return !heldKeys.isEmpty() || cursor.holding();
        }
    }

    @Override
    public void letGo() {
        cursor.letGo();
        releaseHeldKeys();
        synchronized (this) {
            if (hostWarp != null) {
                Seams.of(gui).onPointerWarp(hostWarp);
                hostWarp = null;
            }
        }
    }

    /**
     * From the first line that drives until {@link #letGo}, a {@code PointerRide} carries this driver's pointer
     * and not the OS one (docs/plans/todo.md §9.5). The pointer the application sees is the one this cursor
     * publishes, so a cancelled drag flying home has to move <em>it</em>: moving the real cursor instead jumped the
     * mouse of whoever sits at the desk into the window for the length of the flight, and the next poll reported the
     * jump as motion. The host's warp is kept and put back when the hand is let go, so a person who takes over
     * afterwards gets their rides again.
     */
    private synchronized void holdPointer() {
        if (hostWarp == null) {
            hostWarp = Seams.of(gui).pointerWarp();
            Seams.of(gui).onPointerWarp(cursor::carry);
        }
    }

    /**
     * Whether {@code verb} acts on the application rather than reading it: the pointer and keyboard verbs, the view
     * verbs when given a value, and {@code go}. {@code go} is not input, but it moves focus and scrolls, which is
     * where the holder's next {@code type} lands and what its next {@code click} aims through — an observer that
     * could do it would interleave with the holder exactly as a second pointer would.
     *
     * <p>Everything else reads, waits ({@code settle}, {@code await}), photographs ({@code shot}), annotates the
     * log ({@code mark}), or turns logging up and down ({@code log}), none of which changes what the application
     * does next. Static so {@link Windows} can answer without choosing a window first.
     */
    static boolean driving(String verb, String rest) {
        return switch (verb) {
            case "move", "click", "rightclick", "drag", "down", "up", "scroll", "touch", "tap", "type", "key",
                 "keydown", "keyup", "go", "hide", "show", "close" -> true;
            case "zoom", "dpi", "resize" -> !rest.isBlank();
            default -> false;
        };
    }

    /**
     * {@code log} and {@code mark} are diagnostics: they read and annotate what the process records, and say
     * nothing about where the hand goes. Everything else here is control — the hand, and the reads it is aimed
     * through. Static for the reason {@link #driving} is.
     */
    static Capability verbNeeds(String verb) {
        return verb.equals("log") || verb.equals("mark") ? Capability.DIAGNOSTICS : Capability.CONTROL;
    }

    @Override
    public Capability needs(String line) {
        return verbNeeds((line == null ? "" : line.trim()).split("\\s+", 2)[0].toLowerCase(Locale.ROOT));
    }

    private String run(String verb, String rest) {
        return switch (verb) {
            case "tree" -> tree();
            case "find" -> find(rest);
            case "get" -> Facts.get(view(), rest);
            case "expect" -> Facts.expect(view(), rest);
            case "look" -> Look.answer(view(), rest);
            case "where" -> "ok " + cursor.x() + "," + cursor.y();
            case "move" -> act(rest, (x, y) -> cursor.moveTo(x, y));
            case "click" -> act(rest, (x, y) -> cursor.click(x, y));
            case "rightclick" -> act(rest, (x, y) -> cursor.click(x, y, MouseButton.RIGHT));
            case "drag" -> drag(rest);
            case "down" -> act(rest, (x, y) -> cursor.moveTo(x, y).press(MouseButton.LEFT));
            case "up" -> rest.isBlank()
                    ? release()
                    : act(rest, (x, y) -> cursor.moveTo(x, y).release(MouseButton.LEFT));
            case "scroll" -> scroll(rest);
            case "touch" -> touch(rest);
            case "tap" -> tap(rest);
            case "type" -> type(rest);
            case "key" -> key(rest);
            case "keydown" -> keyDown(rest);
            case "keyup" -> keyUp(rest);
            case "go" -> go(rest);
            case "settle" -> settle();
            case "await" -> await(rest);
            case "shot" -> shot(rest);
            case "record" -> record(rest);
            case "size" -> size();
            case "zoom" -> zoom(rest);
            case "dpi" -> dpi(rest);
            case "resize" -> resize(rest);
            case "hide" -> visibility(false);
            case "show" -> visibility(true);
            case "close" -> close();
            case "mark" -> mark(rest);
            case "log" -> log(rest);
            case "help" -> HELP;
            default -> "err no command '" + verb + "'; try help";
        };
    }

    // --- reading -----------------------------------------------------------

    /**
     * The tree an agent addresses, as an indented outline: ref, role, name, and box.
     *
     * <p>Only what has a role, a name, or children worth descending into. A dump of every box in the tree is
     * technically more information and practically less: the thing being looked for is buried in it.
     */
    public String tree() {
        SemanticSnapshot sem = gui.semanticSnapshot();
        LayoutSnapshot layout = gui.layoutSnapshot();
        if (!sem.root().present()) {
            return "ok (no tree yet)";
        }
        StringBuilder sb = new StringBuilder("ok v").append(sem.version()).append('\n');
        describe(sem, layout, sem.rootId(), 0, sb);
        return sb.toString().stripTrailing();
    }

    private void describe(SemanticSnapshot sem, LayoutSnapshot layout, long id, int depth, StringBuilder sb) {
        SemanticNode n = sem.node(id);
        if (!n.present()) {
            return;
        }
        // A landmark makes a node interesting on its own. Being named is the strongest possible statement that
        // someone meant this node to be addressed from outside, so a bare box that has been given a name --
        // a plot canvas, a drop zone -- was the one kind of node this outline would not list. A scroller is listed
        // too: the wheel goes to it, and an unnamed one inside another was a second scrollbar nobody could find
        // here (docs/reference/scrolling.md §3).
        NodeLayout scrolls = layout.node(id);
        boolean interesting = !n.role().isEmpty() || !n.name().isEmpty() || n.focusable()
                || !n.landmark().isEmpty() || scrolls.overflowX() || scrolls.overflowY();
        if (interesting) {
            sb.append("  ".repeat(Math.min(depth, 12)))
                    .append(id).append(' ')
                    .append(n.role().isEmpty() ? n.kind().name().toLowerCase(Locale.ROOT) : n.role());
            if (!n.name().isEmpty()) {
                sb.append(" \"").append(n.name()).append('"');
            }
            if (!n.landmark().isEmpty()) {
                // Shown so the agent reaches for the durable name first. An id is minted per run; a landmark
                // means the same thing tomorrow, and unlike an id it can be navigated to.
                sb.append(" @").append(n.landmark());
            }
            sb.append(place(sem, n));
            NodeLayout box = layout.node(id);
            if (box.present()) {
                Rect r = box.rect();
                sb.append(" [").append(round(r.x())).append(',').append(round(r.y()))
                        .append(' ').append(round(r.w())).append('x').append(round(r.h())).append(']');
                sb.append(clipping(box)).append(scrolling(box));
            }
            if (!n.visible()) {
                // Said explicitly, because a rect is published for a hidden node too and finding one proves
                // nothing about whether it can be seen or clicked (docs/reference/semantic-read-model.md §6).
                sb.append(" hidden");
            }
            if (n.disabled()) {
                // Said for the same reason: a disabled control draws, lays out and is hit by the pointer, and
                // nothing in its rect says that a click on it does nothing.
                sb.append(" disabled");
            }
            if (n.held()) {
                // A hold is down on it, from any holder: pressing a key bound to the same hold lights the button, and
                // this is how an agent sees that it did (docs/plans/hold.md §7).
                sb.append(" held");
            }
            if (n.focused()) {
                sb.append(" focused");
                if (n.ringShown()) {
                    // Said apart from focus, because the ring can be off for a node that holds it (a clicked
                    // button under a keyboard-only ring, a node that opted out), and that is what a reader of a
                    // screenshot would otherwise have to judge from pixels.
                    sb.append(" ring");
                }
            }
            sb.append('\n');
        }
        for (long child : n.children()) {
            describe(sem, layout, child, interesting ? depth + 1 : depth, sb);
        }
    }

    /**
     * Where a node stands in a collection, as the snapshot says it (docs/reference/semantic-read-model.md §8):
     * {@code count=N realized=a..b} on a collection, {@code index=i} and {@code level=l} on an item, or nothing.
     *
     * <p>The realized range is read off the items that exist below the collection — not descending into a collection
     * nested inside it, whose items are its own — because that is all the snapshot can honestly say about it, and is
     * exactly what an agent needs before it reaches for a row: whether the one it wants has a node yet. A set of
     * indices with a hole in it is said as one ({@code realized=3 in 0..9}) rather than as a range it is not.
     */
    private static String place(SemanticSnapshot sem, SemanticNode n) {
        StringBuilder sb = new StringBuilder();
        if (n.itemCount() >= 0) {
            sb.append(" count=").append(n.itemCount());
            int[] seen = {Integer.MAX_VALUE, Integer.MIN_VALUE, 0};   // lowest, highest, how many
            for (long child : n.children()) {
                realized(sem, child, seen);
            }
            if (seen[2] == 0) {
                sb.append(" realized=none");
            } else if (seen[1] - seen[0] + 1 == seen[2]) {
                sb.append(" realized=").append(seen[0]).append("..").append(seen[1]);
            } else {
                sb.append(" realized=").append(seen[2]).append(" in ").append(seen[0]).append("..").append(seen[1]);
            }
        }
        if (n.itemIndex() >= 0) {
            sb.append(" index=").append(n.itemIndex());
        }
        if (n.itemLevel() >= 0) {
            sb.append(" level=").append(n.itemLevel());
        }
        return sb.toString();
    }

    private static void realized(SemanticSnapshot sem, long id, int[] seen) {
        SemanticNode n = sem.node(id);
        if (!n.present() || n.itemCount() >= 0) {
            return;          // a collection inside this one: its items are its own
        }
        if (n.itemIndex() >= 0) {
            seen[0] = Math.min(seen[0], n.itemIndex());
            seen[1] = Math.max(seen[1], n.itemIndex());
            seen[2]++;
            return;          // an item's contents are not more items of this collection
        }
        for (long child : n.children()) {
            realized(sem, child, seen);
        }
    }

    /**
     * Refs whose role, name or <b>landmark</b> contains {@code query}, case-insensitively.
     *
     * <p>The landmark is matched and not merely displayed, and leaving it out was a hole rather than a
     * simplification: a landmark exists precisely to name a node that cannot otherwise be picked out, so the
     * nodes that most need finding are the ones with no role and no text. A ray-marched canvas is a bare box —
     * {@code find} could not see it — and a caption button labelled {@code ↗} has a name no one will type. So
     * the durable name this document tells agents to write down was the one thing {@code find} would not
     * accept, and an agent following the advice got "nothing matches" for a node that was right there.
     */
    public String find(String query) {
        if (query.isBlank()) {
            return "err find needs something to look for";
        }
        Selector selector = sigilled(query);
        if (selector != null) {
            return findAll(selector);
        }
        String needle = query.trim().toLowerCase(Locale.ROOT);
        SemanticSnapshot sem = gui.semanticSnapshot();
        LayoutSnapshot layout = gui.layoutSnapshot();
        StringBuilder sb = new StringBuilder();
        int found = 0;
        for (SemanticNode n : sem.nodes().values()) {
            if (!n.role().toLowerCase(Locale.ROOT).contains(needle)
                    && !n.name().toLowerCase(Locale.ROOT).contains(needle)
                    && !n.landmark().toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            found++;
            sb.append(findLine(sem, layout, n)).append('\n');
        }
        return found == 0 ? "ok (nothing matches '" + query.trim() + "')"
                : "ok " + found + "\n" + sb.toString().stripTrailing();
    }

    /** One {@code find} line: ref, role, name, landmark, place, box and the states a box hides. */
    private static String findLine(SemanticSnapshot sem, LayoutSnapshot layout, SemanticNode n) {
        StringBuilder sb = new StringBuilder();
        sb.append(n.id()).append(' ').append(n.role().isEmpty() ? "-" : n.role())
                .append(" \"").append(n.name()).append('"');
        if (!n.landmark().isEmpty()) {
            sb.append(" @").append(n.landmark());
        }
        sb.append(place(sem, n));
        NodeLayout box = layout.node(n.id());
        if (box.present()) {
            Rect r = box.rect();
            sb.append(" [").append(round(r.x())).append(',').append(round(r.y()))
                    .append(' ').append(round(r.w())).append('x').append(round(r.h())).append(']');
            sb.append(clipping(box)).append(scrolling(box));
        }
        if (!n.visible()) {
            sb.append(" hidden");
        }
        if (n.disabled()) {
            sb.append(" disabled");   // as tree says it: a find that hides it answers the wrong question
        }
        return sb.toString();
    }

    /**
     * {@code find} given a selector rather than a piece of text: every node it matches, in paint order, without the
     * exactly-one rule, each with the selector that names it alone ({@link Selector#suggest}), so the next command can
     * be copied from the line.
     */
    private String findAll(Selector selector) {
        Selector.View v = view();
        List<Long> found = selector.all(v);
        if (found.isEmpty()) {
            return "ok (nothing matches " + selector + ")";
        }
        StringBuilder sb = new StringBuilder("ok ").append(found.size());
        for (long id : found) {
            sb.append('\n').append(findLine(v.sem(), v.layout(), v.sem().node(id)))
                    .append("  try: ").append(Selector.suggest(v, id));
        }
        return sb.toString();
    }

    /**
     * {@code text} as a selector when it is written as one, with a sigil ({@code "}, {@code ~}, {@code [}, {@code @},
     * {@code #}, {@code :}, a parenthesis) — otherwise {@code null}, and {@code find} keeps its old meaning, a piece of
     * text: {@code find Sign in} still looks for "sign in".
     */
    static Selector sigilled(String text) {
        List<Selector.Token> tokens;
        try {
            tokens = Selector.tokens(text);
        } catch (Selector.Refusal e) {
            return null;
        }
        boolean sigil = false;
        for (Selector.Token t : tokens) {
            sigil |= t.kind() != Selector.TokenKind.WORD;
        }
        if (!sigil) {
            return null;
        }
        try {
            return Selector.parse(text);
        } catch (Selector.Refusal e) {
            return null;
        }
    }

    /** This window's frame, as a selector resolves against it. */
    private Selector.View view() {
        return new Selector.View(gui.semanticSnapshot(), gui.layoutSnapshot(), this::here);
    }

    // --- acting ------------------------------------------------------------

    /**
     * The whole of {@code spec} as one target ({@link #selector}), resolved at the moment of acting.
     */
    private int[] target(String spec) {
        String s = spec.trim();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("needs a ref or x,y");
        }
        return target(selector(s));
    }

    /**
     * {@code spec} as one target. A line written before selectors existed means what it meant: one that does not
     * parse as a selector and has no sigil in it is the landmark it always named, spaces and all
     * ({@code click my panel}), so a landmark whose name happens to read as two words is still reachable.
     */
    private static Selector selector(String spec) {
        try {
            return Selector.parse(spec);
        } catch (Selector.Refusal e) {
            if (spec.chars().anyMatch(c -> "\"~[]()@#".indexOf(c) >= 0)) {
                throw e;
            }
            return Selector.landmarkNamed(spec.trim());
        }
    }

    /**
     * A target: a point, or a node resolved against the frame current at the moment of acting, then reached: the
     * centre of what of it is on screen, revealed through its landmark first when it is concealed.
     */
    private int[] target(Selector sel) {
        if (sel.isPoint()) {
            return sel.point();
        }
        long id;
        try {
            id = sel.resolve(view());
        } catch (Selector.Refusal e) {
            if (sel.legacy()) {
                // A bare ref or landmark refuses in the words it always did (the guide quotes them).
                throw new IllegalArgumentException(e.getMessage());
            }
            throw e;
        }
        SemanticNode what = gui.semanticSnapshot().node(id);
        if (!what.present()) {
            throw new IllegalArgumentException("no node " + sel);
        }
        String why = unreachable(id);
        if (why != null) {
            // Not a refusal if the framework can do something about it. A landmark is *reachable*: navigating
            // to one asks every container concealing it to un-conceal it (Reveal — the selected tab, the
            // collapsed branch, the closed drawer) and scrolls it into view. That is the hardest problem in UI
            // automation, already solved here, and re-solving it from the outside would mean this class
            // enumerating the containers that can hide something — an enumeration that is never finished.
            if (what.landmark().isEmpty()) {
                throw new IllegalArgumentException("node " + id + " " + why + ", and has no landmark to "
                        + "navigate to; only a named node can ask to be revealed");
            }
            go(what.landmark());
            String still = awaitReachable(id);
            if (still != null) {
                throw new IllegalArgumentException("navigated to '" + what.landmark()
                        + "' and it " + still);
            }
        }
        // The centre of what is *on screen*, not of where the node was put. For an unclipped node the two are
        // the same point; for a row scrolled half out of its list they are not, and the difference is a click
        // that lands on the row against one that lands on whatever the clip put there instead.
        Rect r = atRest(id);
        return new int[]{Math.round(r.centreX()), Math.round(r.centreY())};
    }

    /** How long a target may take to come to rest before a hand aims at wherever it then is. */
    private static final long AT_REST_TIMEOUT_MS = 600;

    /** How often a target's drawn place is read while it moves: about a frame. */
    private static final long AT_REST_POLL_MS = 20;

    /**
     * {@code id}'s visible rectangle once it has stopped moving: read until two reads a frame apart agree, bounded.
     *
     * <p>Every window slides what layout moves and fades in what arrives, so a node named by a script straight after
     * the change that moved it is still on its way, and its drawn place is where it was a frame ago. A hand aimed
     * there lands beside it (Maistro's stock {@code branch.txt}: {@code click branch.abandon} straight after
     * {@code click strand.b1} missed the button it named). A person aims at a thing that has stopped, and so does
     * this. A target that never rests, a live readout say, is aimed at wherever it is when the bound runs out.
     */
    private Rect atRest(long id) {
        Rect last = gui.layoutSnapshot().node(id).visibleRect();
        long deadline = System.nanoTime() + AT_REST_TIMEOUT_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                Thread.sleep(AT_REST_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return last;
            }
            Rect now = gui.layoutSnapshot().node(id).visibleRect();
            if (now.equals(last)) {
                return now;
            }
            last = now;
        }
        return last;
    }

    /**
     * Why {@code id} cannot be acted on where it is, as a phrase that completes "node 42 …" — or {@code null}
     * when it can.
     *
     * <p>Three ways to be out of reach and one answer to all three, because the caller does the same thing
     * about each: ask the framework to reveal it, and refuse if it will not. They are asked in the order they
     * can be known — a node absent from the semantic snapshot has no geometry to ask about — and the phrase
     * says which one it was, since "not visible" and "scrolled out of view" are different bugs when the reason
     * an agent is here is that its click went somewhere else.
     */
    private String unreachable(long id) {
        SemanticNode what = gui.semanticSnapshot().node(id);
        if (!what.visible()) {
            return "is not visible";
        }
        NodeLayout box = gui.layoutSnapshot().node(id);
        if (!box.present()) {
            return "has no laid-out box";
        }
        if (box.clippedAway()) {
            // The state a virtualised list is full of: the row exists, it has a rect, and every pixel of that
            // rect belongs to something else. Clicking its centre is how an agent sorts a table it meant to
            // select a row of, and gets `ok` for it.
            return "is scrolled out of view (its box is clipped away by an ancestor)";
        }
        return null;
    }

    /**
     * Wait, bounded, for a navigation's effect to arrive — {@code null} once {@code id} can be acted on, and
     * the reason it still cannot if it never becomes so.
     *
     * <p>Arrival says the walk is over, not that the frame carrying its last act has been published: that act
     * is a scroll, and a scroll is not true until it has been laid out. Rechecking against whatever snapshot
     * happened to be current would refuse a node that had in fact just arrived — and only sometimes, which is
     * the worst way for an instrument to be wrong.
     *
     * <p>Waits on the condition rather than on {@code frameOwed}: by this point the mutation has drained and
     * nothing is owed, so {@link #settle} is exact and answers about the wrong question. It is the same shape
     * as {@link #await} for the same reason — the only honest signal is the thing being waited for.
     */
    private String awaitReachable(long id) {
        long deadline = System.nanoTime() + SETTLE_TIMEOUT_MS * 1_000_000L;
        java.util.concurrent.Semaphore published = new java.util.concurrent.Semaphore(0);
        String why;
        try (var sub = Seams.of(gui).layout().onCommit(v -> published.release())) {
            // Subscribed before the condition is read, never after: the frame carrying the scroll can land in
            // between, and layout does not republish when nothing has moved — so a wait armed afterwards is a
            // wait for a commit that is never coming again.
            why = unreachable(id);
            while (why != null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0
                        || !published.tryAcquire(remaining, java.util.concurrent.TimeUnit.NANOSECONDS)) {
                    break;
                }
                why = unreachable(id);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "was interrupted while being waited for";
        }
        return why;
    }

    /**
     * The landmark an address names, once it is known to be in this window: {@code view.canvas} and
     * {@code viewport/view.canvas} are the same node to the viewport's driver. An address naming another window is
     * refused rather than looked up here, where the same name may be a different landmark; {@link Windows} hands
     * such a command to that window's driver before it gets this far.
     */
    private String here(String spec) {
        if (spec.indexOf(dev.vexelray.gui.core.nav.Address.SEPARATOR) < 0) {
            return spec;
        }
        var address = dev.vexelray.gui.core.nav.Address.parse(spec);
        String mine = gui.windowKey();
        if (address.windowNamed() && !mine.isEmpty() && !address.window().equals(mine)) {
            throw new IllegalArgumentException("'" + spec + "' is in window '" + address.window()
                    + "', and this driver is window '" + mine + "'");
        }
        return address.landmark();
    }

    /** The node registered under {@code landmark}, or a complaint naming what is available. */
    private long landmarkId(String landmark) {
        for (SemanticNode n : gui.semanticSnapshot().nodes().values()) {
            if (n.landmark().equals(landmark)) {
                return n.id();
            }
        }
        throw new IllegalArgumentException("no landmark '" + landmark + "'; try tree");
    }

    /**
     * Navigate to a landmark, revealing and scrolling to it, and wait for it to arrive.
     *
     * <p>The framework's own navigation, unchanged — the same call a hyperlink makes. An {@code Address} is a
     * value precisely so that a link, a macro and a test all end in the same place, and a driver that walked
     * the tree itself would be a fourth route that agrees with the other three only by luck.
     */
    public String go(String address) {
        String spec = address.trim();
        if (spec.isEmpty()) {
            return "err go needs an address";
        }
        Selector named = sigilled(spec);
        if (named == null && spec.indexOf(' ') > 0) {
            try {
                named = Selector.parse(spec);     // a query of words alone, like textfield in dialog
            } catch (Selector.Refusal e) {
                named = null;                     // not one: the address as written, as it always was
            }
        }
        if (named != null) {
            // Navigation is to a landmark: a selector says which node, and the node's landmark is where to go.
            String landmark = named.landmark();
            if (landmark == null) {
                SemanticNode n = gui.semanticSnapshot().node(named.resolve(view()));
                if (n.landmark().isEmpty()) {
                    return "err go navigates to a landmark, and node " + n.id() + " (" + named
                            + ") has none; click or move reach it if it is on screen";
                }
                landmark = n.landmark();
            }
            spec = landmark;
        }
        var navigation = gui.navigate(dev.vexelray.gui.core.nav.Address.parse(spec));
        try {
            navigation.arrival().get(SETTLE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        } catch (java.util.concurrent.ExecutionException e) {
            return "err " + e.getCause().getMessage();
        } catch (java.util.concurrent.TimeoutException e) {
            return "err did not arrive at '" + spec + "' within " + SETTLE_TIMEOUT_MS + "ms";
        }
        settle();
        return "ok " + spec;
    }

    private String act(String spec, java.util.function.BiConsumer<Integer, Integer> what) {
        int[] xy = target(spec);
        what.accept(xy[0], xy[1]);
        return "ok " + cursor.x() + "," + cursor.y();
    }

    /**
     * {@code drag <from> <to>}, {@code drag <from> to <to>} (drop on a node's centre: drag and drop), or
     * {@code drag <from> by <dx>,<dy>} (a distance from where it started, with no node at the far end: a column or a
     * splitter resized). An offset is in em unless it says {@code px}, so a script resizes the same at any zoom.
     */
    private String drag(String rest) {
        Drag d = Drag.parse(rest);
        if (d.refusal() != null) {
            return d.refusal();
        }
        int[] from = target(d.from());
        int[] to;
        if (d.by() != null) {
            float em = Seams.of(gui).rootEmPx() * Seams.of(gui).zoom().value() * Seams.of(gui).dpi().value();
            to = new int[]{from[0] + offset(d.by()[0], em), from[1] + offset(d.by()[1], em)};
        } else {
            to = target(d.to());
        }
        cursor.moveTo(from[0], from[1]);
        cursor.drag(to[0], to[1], MouseButton.LEFT);
        String down = putDown();
        return down != null ? down : "ok " + cursor.x() + "," + cursor.y();
    }

    /**
     * Put down what the release just let go of, if it is still in hand: the end of a {@code drag}, which is a move
     * from one place to another and not a pick-up.
     *
     * <p>Under {@code DragRelease.KEEP}, the default, letting go of the button keeps the thing with the pointer and the
     * next left click puts it down (docs/reference/transfer.md §13), so a {@code drag} that only released left every
     * script's carry in the air. This is that click, where the release was, as a person's hand would make it. Under
     * {@code DROP} the release already put it down and nothing is in hand to click for. Waits for the frame that
     * dispatched the release first, since that frame decides which it was, and is the frame that shows the carry: a
     * drop with no frame between it and the pick-up is one the user never saw, and commits nothing.
     *
     * <p>{@code down} and {@code up} do not do this. They are for looking at a gesture part-way, and a latched carry is
     * one of the parts.
     *
     * @return {@code null} once nothing is in hand, or the refusal if the loop would not catch up
     */
    private String putDown() {
        String loop = settleLoop();
        if (loop != null) {
            return loop;
        }
        dev.vexelray.gui.core.drop.DragState held = Seams.of(gui).drag().value();
        if (!held.active() || !held.latched()) {
            return null;
        }
        cursor.click(cursor.x(), cursor.y());
        return settleLoop();
    }

    /**
     * Let go where the pointer is: the end of a {@code down}. Apart from {@code drag} because a gesture held open
     * is one that can be looked at — a card half-carried, a gap half-open — and {@code drag} is over by the time
     * anything could photograph it.
     */
    private String release() {
        cursor.release(MouseButton.LEFT);
        return "ok " + cursor.x() + "," + cursor.y();
    }

    /** A {@code drag} line read: where it starts, and either the node it ends on or the offset it ends at; or why not. */
    record Drag(Selector from, Selector to, String[] by, String refusal) {

        static Drag refused(String why) {
            return new Drag(null, null, null, why);
        }

        static Drag parse(String rest) {
            List<Selector.Token> t = Selector.tokens(rest);
            if (t.size() < 2) {
                return refused("err drag needs a source and a target");
            }
            Selector.Parsed source = Selector.prefix(t, 0);
            int i = source.next();
            if (i >= t.size()) {
                return refused("err drag needs a source and a target");
            }
            if (t.get(i).isWord("by") && i + 2 == t.size()) {
                String[] d = t.get(i + 1).text().split(",", -1);
                return d.length == 2 ? new Drag(source.selector(), null, d, null)
                        : refused("err drag by needs dx,dy: -12em,0 (em unless it says px)");
            }
            int at = t.get(i).isWord("to") && i + 1 < t.size() ? i + 1 : i;
            Selector.Parsed end = Selector.prefix(t, at);
            if (end.next() != t.size()) {
                return refused("err drag needs a source and a target, and '" + t.get(end.next()).source()
                        + "' is left over");
            }
            return new Drag(source.selector(), end.selector(), null, null);
        }
    }

    /**
     * The targets {@code verb} reads out of {@code rest}, as it reads them when it runs: what the replay of every
     * documented example checks a line written before selectors still means (docs/plans/otter.md §3.2).
     */
    static List<Selector> targetsOf(String verb, String rest) {
        return switch (verb) {
            case "move", "click", "rightclick", "down" -> List.of(selector(rest.trim()));
            case "up" -> rest.isBlank() ? List.of() : List.of(selector(rest.trim()));
            case "scroll" -> targetOrNone(targeted(rest, 2, 2));
            case "touch" -> targetOrNone(targeted(rest, 3, 6));
            case "tap" -> targetOrNone(targeted(rest, 1, 2));
            case "drag" -> {
                Drag d = Drag.parse(rest);
                yield d.refusal() != null ? List.of() : d.to() == null ? List.of(d.from()) : List.of(d.from(), d.to());
            }
            default -> List.of();
        };
    }

    private static List<Selector> targetOrNone(Targeted t) {
        return t == null ? List.of() : List.of(t.target());
    }

    /** {@code -12em}, {@code 30px} or {@code 3} (em) as whole pixels, an em being {@code emPx} of them. */
    private static int offset(String text, float emPx) {
        String s = text.trim().toLowerCase(Locale.ROOT);
        boolean px = s.endsWith("px");
        String digits = px || s.endsWith("em") ? s.substring(0, s.length() - 2) : s;
        try {
            float v = Float.parseFloat(digits);
            return Math.round(px ? v : v * emPx);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not an offset: '" + text + "' (write -12em, 30px, or 3 for 3em)");
        }
    }

    /**
     * A target followed by {@code min} to {@code max} arguments of the verb's own: the target as a selector, then the
     * arguments as written; {@code null} when the count is wrong. The target ends where the grammar says it does, so {@code scroll row:2 in @list 0 -3}
     * and {@code scroll @list 0 -3} split the same way.
     */
    private static Targeted targeted(String rest, int min, int max) {
        List<Selector.Token> t = Selector.tokens(rest);
        if (t.isEmpty()) {
            return null;
        }
        Selector.Parsed p = Selector.prefix(t, 0);
        int n = t.size() - p.next();
        if (n < min || n > max) {
            return null;
        }
        String[] args = new String[n];
        for (int i = 0; i < n; i++) {
            args[i] = t.get(p.next() + i).text();
        }
        return new Targeted(p.selector(), args);
    }

    /** A verb's target and the arguments after it. */
    private record Targeted(Selector target, String[] args) {
    }

    private String scroll(String rest) {
        Targeted a = targeted(rest, 2, 2);
        if (a == null) {
            return "err scroll needs a target and dx dy";
        }
        int[] at = target(a.target());
        cursor.moveTo(at[0], at[1]);
        cursor.scroll(Double.parseDouble(a.args()[0]), Double.parseDouble(a.args()[1]));
        return "ok";
    }

    /** Where synthesized fingers are put down on a pretend touchpad 100 x 70 mm, and how far apart, in mm. */
    private static final double PAD_W = 100;
    private static final double PAD_H = 70;
    private static final double FINGER_RADIUS = 12;
    /** How often a touchpad reports while fingers move: about what a precision touchpad does. */
    private static final long TOUCH_FRAME_MS = 8;

    /**
     * Fingers on the touchpad, with the pointer over a target: {@code touch <ref|x,y> <fingers> <dx> <dy> [scale]
     * [turn] [ms]}. They land in a ring about the pad's centre, then over {@code ms} (200 by default) their centre
     * moves {@code (dx, dy)} millimetres, their spread grows by {@code scale} and they turn {@code turn} degrees
     * clockwise, and they lift. A swipe is {@code touch @x 3 -30 0}; a pinch, {@code touch @x 2 0 0 2}.
     *
     * <p>Never a gesture event made up here: the contacts are published as the touchpad's driver path publishes
     * them, so what is exercised is the recognizer, the dispatcher's claims and the widget, end to end. In real
     * time, a report every few milliseconds, so the velocities they lift with are real ones.
     */
    private String touch(String rest) {
        Targeted parsed = targeted(rest, 3, 6);
        if (parsed == null) {
            return "err touch needs a target, fingers, and dx dy in mm";
        }
        String[] a = parsed.args();
        int[] at = target(parsed.target());
        int n = Integer.parseInt(a[0]);
        double dx = Double.parseDouble(a[1]);
        double dy = Double.parseDouble(a[2]);
        double scale = a.length > 3 ? Double.parseDouble(a[3]) : 1;
        double turn = a.length > 4 ? Math.toRadians(Double.parseDouble(a[4])) : 0;
        long ms = a.length > 5 ? Long.parseLong(a[5]) : 200;
        if (n < 1 || n > 10 || !(scale > 0) || ms < 0) {
            return "err touch needs 1 to 10 fingers, a positive scale and a time";
        }
        cursor.moveTo(at[0], at[1]);
        int steps = (int) Math.max(2, ms / TOUCH_FRAME_MS);
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            touchpad(fingers(n, dx * t, dy * t, Math.pow(scale, t), turn * t));
            pause(ms / steps);
        }
        touchpad(List.of());
        return "ok " + cursor.x() + "," + cursor.y();
    }

    /**
     * Fingers touch down together and lift without moving, {@code times} over (once by default), the pointer over
     * a target: {@code tap <ref|x,y> <fingers> [times]}. Two times is a double tap.
     */
    private String tap(String rest) {
        Targeted t = targeted(rest, 1, 2);
        if (t == null) {
            return "err tap needs a target and fingers";
        }
        String[] a = t.args();
        int[] at = target(t.target());
        int n = Integer.parseInt(a[0]);
        int times = a.length > 1 ? Integer.parseInt(a[1]) : 1;
        if (n < 1 || n > 10 || times < 1) {
            return "err tap needs 1 to 10 fingers, at least once";
        }
        cursor.moveTo(at[0], at[1]);
        for (int i = 0; i < times; i++) {
            touchpad(fingers(n, 0, 0, 1, 0));
            pause(60);
            touchpad(List.of());
            pause(120);
        }
        return "ok " + cursor.x() + "," + cursor.y();
    }

    /** {@code n} fingers in a ring about the pad's centre moved {@code (dx, dy)}, spread {@code s}, turned {@code r}. */
    private static List<TouchpadContact> fingers(int n, double dx, double dy, double s, double r) {
        List<TouchpadContact> out = new java.util.ArrayList<>(n);
        for (int k = 0; k < n; k++) {
            double angle = r + Math.PI + 2 * Math.PI * k / n;   // two fingers side by side, left one first
            double x = PAD_W / 2 + dx + (n == 1 ? 0 : FINGER_RADIUS * s * Math.cos(angle));
            double y = PAD_H / 2 + dy + (n == 1 ? 0 : FINGER_RADIUS * s * Math.sin(angle));
            out.add(new TouchpadContact(k + 1, x, y, x / PAD_W, y / PAD_H));
        }
        return out;
    }

    private void touchpad(List<TouchpadContact> contacts) {
        gui.bus().publish(gui.input(), new InputEvent.TouchpadChanged(contacts, System.nanoTime()));
        gui.wakeForInput();
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Type {@code text} one code point at a time, through the ordinary character channel.
     *
     * <p>Never a set-the-text shortcut: what is being exercised is the field, and a field that is written to
     * rather than typed into has skipped every claim, every caret move and every edit the typing would have
     * caused.
     */
    private String type(String text) {
        text.codePoints().forEach(cp -> {
            gui.bus().publish(gui.input(), new InputEvent.CharTyped(cp, 0));
            gui.wakeForInput();
            if (Probe.ON) {
                Probe.mark(Lane.INPUT, "type", new String(Character.toChars(cp)));
            }
        });
        return "ok " + text.codePointCount(0, text.length());
    }

    /**
     * Press and release a named key — {@code key ENTER}, {@code key TAB} — or a chord, {@code key CTRL+SHIFT+W}.
     *
     * <p>A chord is sent the way a keyboard sends it: each modifier's left-hand key goes down, then the key goes
     * down and up, then the modifiers come up in reverse. There is no modifier field on a key event to fill in
     * instead — the dispatcher derives what is held from the modifier keys it has seen pressed, so a chord sent
     * any other way would reach a claim as the bare key.
     */
    private String key(String rest) {
        Chord chord = chord(rest);
        if (chord.error() != null) {
            return chord.error();
        }
        if (isHeld(chord.key())) {
            return "err " + chord.key().name() + " is held by keydown, so it cannot be pressed again; keyup it first";
        }
        // A modifier already held by keydown stays held: pressing it again is not what a hand on a keyboard can do,
        // and releasing it at the end of the chord would let go of something this command did not take hold of.
        List<Key> mods = new java.util.ArrayList<>();
        for (Key mod : chord.modifiers()) {
            if (!isHeld(mod)) {
                mods.add(mod);
            }
        }
        for (Key mod : mods) {
            press(mod);
        }
        press(chord.key());
        release(chord.key());
        for (int i = mods.size() - 1; i >= 0; i--) {
            release(mods.get(i));
        }
        String named = chord.named();
        if (Probe.ON) {
            Probe.mark(Lane.INPUT, "key", named);
        }
        return "ok " + named;
    }

    /**
     * Press keys and keep them down until {@link #keyUp}, or until the hand is let go: {@code keydown SHIFT},
     * {@code keydown CTRL+ALT}. The same names and the same order as {@link #key}, and nothing is released.
     *
     * <p>For an application that reads a held modifier as intent — a shift-click that extends a selection, a
     * preview of what a held Control would do — where the thing worth photographing is the state <em>while</em> the
     * key is down. A non-modifier key held this way is held as a real one is, so the dispatcher's auto-repeat fires
     * it on its own clock until it comes back up.
     *
     * <p>Refuses a key already held, before pressing anything: a key cannot go down twice, and a chord that went
     * part-way down would leave the caller guessing which part.
     */
    private String keyDown(String rest) {
        Chord chord = chord(rest);
        if (chord.error() != null) {
            return chord.error();
        }
        List<Key> keys = chord.keys();
        synchronized (heldKeys) {
            for (Key k : keys) {
                if (heldKeys.contains(k)) {
                    return "err " + k.name() + " is already held; held: " + heldNames();
                }
            }
            for (Key k : keys) {
                heldKeys.add(k);
                press(k);
            }
        }
        if (Probe.ON) {
            Probe.mark(Lane.INPUT, "keydown", chord.named());
        }
        return "ok " + chord.named() + " held: " + heldNames();
    }

    /**
     * Release keys {@link #keyDown} is holding, in the reverse of the order written ({@code keyup CTRL+ALT} lets go of
     * ALT, then CONTROL); with nothing named, release everything held, last pressed first.
     *
     * <p>Refuses a key that is not held, before releasing anything: a release with no press is an event no keyboard
     * produces, and a dispatcher that saw one would be reasoning about a key it was never told went down.
     */
    private String keyUp(String rest) {
        if (rest.isBlank()) {
            List<Key> released = releaseHeldKeys();
            StringBuilder named = new StringBuilder();
            for (Key k : released) {
                named.append(named.isEmpty() ? "" : "+").append(k.name());
            }
            return released.isEmpty() ? "ok nothing was held" : "ok released " + named;
        }
        Chord chord = chord(rest);
        if (chord.error() != null) {
            return chord.error();
        }
        List<Key> keys = chord.keys();
        synchronized (heldKeys) {
            for (Key k : keys) {
                if (!heldKeys.contains(k)) {
                    return "err " + k.name() + " is not held; held: " + heldNames();
                }
            }
            for (int i = keys.size() - 1; i >= 0; i--) {
                heldKeys.remove(keys.get(i));
                release(keys.get(i));
            }
        }
        if (Probe.ON) {
            Probe.mark(Lane.INPUT, "keyup", chord.named());
        }
        return "ok " + chord.named() + " held: " + heldNames();
    }

    /**
     * Release everything {@link #keyDown} holds, last pressed first, and say what that was. What {@link #letGo} does,
     * so a session that ends — {@code quit}, a dropped connection, {@code hand release} — never leaves a key down in
     * the application for whoever sits at it next.
     */
    private List<Key> releaseHeldKeys() {
        synchronized (heldKeys) {
            List<Key> released = new java.util.ArrayList<>(heldKeys.size());
            for (int i = heldKeys.size() - 1; i >= 0; i--) {
                Key k = heldKeys.get(i);
                release(k);
                released.add(k);
            }
            heldKeys.clear();
            if (!released.isEmpty() && Probe.ON) {
                Probe.mark(Lane.INPUT, "keyup", "released on letting go");
            }
            return released;
        }
    }

    private boolean isHeld(Key k) {
        synchronized (heldKeys) {
            return heldKeys.contains(k);
        }
    }

    /** Called holding {@link #heldKeys}. */
    private String heldNames() {
        if (heldKeys.isEmpty()) {
            return "(none)";
        }
        StringBuilder sb = new StringBuilder();
        for (Key k : heldKeys) {
            sb.append(sb.isEmpty() ? "" : "+").append(k.name());
        }
        return sb.toString();
    }

    /**
     * A key with any modifiers before it, {@code MOD+...+KEY}, case-insensitive; or the refusal to reply with, in
     * {@code error}. A modifier named twice is held once.
     */
    private static Chord chord(String rest) {
        String spec = rest.trim();
        String[] parts = spec.split("\\+", -1);
        List<Key> held = new java.util.ArrayList<>();
        for (int i = 0; i < parts.length - 1; i++) {
            Key mod = modifierKey(parts[i]);
            if (mod == null) {
                return Chord.refused("err no modifier named '" + parts[i].trim() + "' in '" + spec
                        + "'; try CONTROL (CTRL), SHIFT, ALT or SUPER (META, WIN, CMD)");
            }
            if (!held.contains(mod)) {
                held.add(mod);
            }
        }
        String last = parts[parts.length - 1].trim();
        Key k;
        try {
            k = Key.valueOf(last.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            k = modifierKey(last);    // a modifier on its own, or last in its chord: key SHIFT, key CTRL+ALT
            if (k == null) {
                return Chord.refused("err no key named '" + last + "'");
            }
        }
        return new Chord(List.copyOf(held), k, null);
    }

    /** The modifiers in the order written, then the key; or, with neither, the refusal. */
    private record Chord(List<Key> modifiers, Key key, String error) {

        static Chord refused(String error) {
            return new Chord(List.of(), null, error);
        }

        /** Every key, in the order it goes down, each once: {@code CTRL+CONTROL} is one key, not one pressed twice. */
        List<Key> keys() {
            java.util.LinkedHashSet<Key> all = new java.util.LinkedHashSet<>(modifiers);
            all.add(key);
            return List.copyOf(all);
        }

        /** {@code LEFT_CONTROL+LEFT_SHIFT+W}: what the reply and the probe say went down. */
        String named() {
            StringBuilder sb = new StringBuilder();
            for (Key mod : modifiers) {
                sb.append(mod.name()).append('+');
            }
            return sb.append(key.name()).toString();
        }
    }

    // Stamped from the capture clock, as a person's keys are and as this driver's pointer is (Cursor): a hold measures
    // time held from its edges' stamps against that clock, and a press stamped zero read as the whole uptime held
    // (docs/plans/hold.md §7).
    private void press(Key k) {
        gui.bus().publish(gui.input(), new InputEvent.KeyPressed(k, System.nanoTime()));
        gui.wakeForInput();
    }

    private void release(Key k) {
        gui.bus().publish(gui.input(), new InputEvent.KeyReleased(k, System.nanoTime()));
        gui.wakeForInput();
    }

    /** The key that holds a modifier named as {@code Modifier} names it, or by a common alias; else null. */
    private static Key modifierKey(String name) {
        return switch (name.trim().toUpperCase(Locale.ROOT)) {
            case "CONTROL", "CTRL" -> Key.LEFT_CONTROL;
            case "SHIFT" -> Key.LEFT_SHIFT;
            case "ALT", "OPTION" -> Key.LEFT_ALT;
            case "SUPER", "META", "WIN", "CMD", "COMMAND" -> Key.LEFT_SUPER;
            default -> null;
        };
    }

    // --- synchronising -----------------------------------------------------

    /**
     * Wait until the loop has caught up with everything published so far.
     *
     * <p>Off what the loop owes, not off a sleep — automation flakiness is overwhelmingly "did I wait long
     * enough?", and that failure mode is absent when there is a count to wait for. {@link Seams#frameOwed} counts
     * the wake, the frame that took it until it has published, and every handler that frame dispatched until it
     * has returned — so the click's own handler, which posts its mutation after the frame that dispatched it,
     * is waited for too. It used to read the wake flag alone, which the frame clears at its top, and answered
     * {@code ok} whenever it asked between there and the publish.
     *
     * <p><b>Then it waits for the {@link Timeline}</b>, when the host handed one over: a fade in flight with no
     * frame owed is not settled, and answering at once is how a panel was photographed part-way through its
     * transition and reported {@code ok}. Then the loop once more, because the tick that finished the motion
     * posted its last frame's worth of mutations. A timeline that never goes quiet — a repeating cue — is
     * reported by name rather than waited out. A loop still owed at its bound while the timeline is busy goes on to
     * this wait rather than refusing: motion owes a frame at every step, so motion longer than the bound keeps it owed.
     *
     * <p><b>What it cannot see</b> is work the application started for itself — on {@code Gui.async}, on a
     * thread of its own — which is not the loop's debt ({@link Seams#frameOwed()} says so from the other side),
     * unless the host counts it into the {@code Timeline} (the framework's driver counts its jobs and undelivered
     * messages there). This is therefore exact about the frame loop, its handlers, the clock and what the host
     * declares, and blind to anything else. {@code ok} means nothing counted is owed <i>now</i>, not that the window
     * has stopped changing: an application whose work comes back on a timer of its own is quiet in the gap between
     * two beats. An agent that needs the window still, or the application finished, waits on a landmark it names.
     */
    public String settle() {
        String loop = settleLoop();
        // A loop still owed when the timeline is busy is owed by the motion: each step of a tween posts the next
        // frame's mutations, so the debt never reaches zero until the motion ends. That is the timeline's wait, under
        // the timeline's bound, not a loop that failed to catch up. About's 2.8-second intro used to fail here, and
        // only when an earlier settle had not already sat through most of it.
        if (timeline.quiet()) {
            return loop != null ? loop : "ok v" + gui.semanticSnapshot().version();
        }
        String clock = settleTimeline();
        if (clock != null) {
            return clock;
        }
        loop = settleLoop();
        return loop != null ? loop : "ok v" + gui.semanticSnapshot().version();
    }

    /**
     * Poll the timeline until it is quiet, bounded — {@code null} once it is, the refusal if it never is.
     *
     * <p>Polled rather than signalled, and not a sleep in disguise: the condition is read each time, and the
     * interval only bounds how late the answer is. A signal would need the clock to announce going quiet, and a
     * fade that changes only paint publishes no layout commit to wake on.
     */
    private String settleTimeline() {
        long deadline = System.nanoTime() + timelineTimeoutMs * 1_000_000L;
        // Asked on every poll and read at the deadline: a clock answers from a tick after the question, so asking
        // once at the start read back the moment the wait began — a page's crossfade, still in flight from the
        // click, named as the reason a page never went quiet ten seconds later.
        while (!timeline.quiet()) {
            List<String> sinceLastPoll = timeline.whyBusy();
            if (System.nanoTime() >= deadline) {
                return "err the timeline did not go quiet within " + timelineTimeoutMs + "ms — "
                        + (sinceLastPoll.isEmpty() ? "an animation or a repeating cue is still running"
                                                   : String.join("; ", sinceLastPoll))
                        + "; wait on a landmark with await instead";
            }
            try {
                Thread.sleep(TIMELINE_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "err interrupted";
            }
        }
        return null;
    }

    /** The frame loop half of {@link #settle}: {@code null} once nothing is owed, the refusal if it stays owed. */
    private String settleLoop() {
        // Waited on the debt being paid, not on the next layout commit. A frame that changed nothing publishes
        // nothing, so a wait for a commit ran to its timeout and then answered from whatever it found; and the
        // debt counts what a commit cannot — the frame still dispatching, the handler still on its worker.
        try {
            if (Seams.of(gui).awaitNothingOwed(SETTLE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
        // Said rather than swallowed. A settle that times out silently and returns is how an agent comes to
        // report a confident wrong answer about a UI that never actually updated.
        return "err did not settle within " + SETTLE_TIMEOUT_MS + "ms (" + Seams.of(gui).whatIsOwed() + ")";
    }

    /**
     * Wait until the node at {@code landmark} is named something containing {@code text}.
     *
     * <p><b>The half of synchronising that {@link #settle} is structurally unable to do.</b> Settle is exact
     * about the frame loop and blind to work in flight: a handler on a worker has published nothing, so nothing
     * reports it owed. That is not a defect to be fixed there — a frame loop genuinely does not know what the
     * application is still thinking about — and the note on {@code settle} has always ended by saying an agent
     * needing "the application has finished thinking" must wait on something the application names.
     *
     * <p>This is how it waits on it, and the point is that nothing here is application-specific. An accessible
     * name is already published for every node, and a landmark is already the durable way to say which node; so
     * an application declares readiness by <em>writing it down where it is legible</em> — a landmark whose name
     * says what state it is in — and needs no hook, no registry and no verb of its own. The alternative on the
     * table was a readiness predicate supplied by the host, which would have made every application's
     * synchronisation a private arrangement with this class rather than a fact in the read-model that
     * {@code tree} and {@code find} can already see.
     *
     * <p>Bounded, and it says so when it gives up — a wait that returns quietly is how an agent comes to report
     * confidently on a picture that was never drawn. Answers immediately when the condition already holds, so
     * it is not a sleep even in the case where nothing further will be published.
     *
     * @param rest {@code <landmark> <text>} — the text is the whole remainder, spaces and all; or {@code <landmark>}
     *             alone, to wait for it to exist ({@link #awaitExists})
     */
    public String await(String rest) {
        String[] parts = rest.trim().split("\\s+", 2);
        if (parts[0].isBlank()) {
            return "err await needs a landmark, and optionally the text to wait for";
        }
        AwaitSelector form = AwaitSelector.parse(rest);
        if (form != null) {
            return awaitSelector(form.target(), form.present());
        }
        String landmark = here(parts[0].startsWith("@") && parts[0].length() > 1 ? parts[0].substring(1) : parts[0]);
        if (parts.length < 2) {
            return awaitExists(landmark);
        }
        String needle = parts[1].toLowerCase(Locale.ROOT);
        long deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000L;
        java.util.concurrent.Semaphore published = new java.util.concurrent.Semaphore(0);
        // Subscribed before the first look, or the publish that satisfies the wait can land in the gap between
        // looking and subscribing -- and then nothing further is published, and the wait runs to its timeout
        // having been true the whole time.
        try (var sub = Seams.of(gui).layout().onCommit(v -> published.release())) {
            while (true) {
                String name = named(landmark);
                if (name != null && name.toLowerCase(Locale.ROOT).contains(needle)) {
                    return "ok " + name;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return name == null
                            ? "err no landmark '" + landmark + "' within " + AWAIT_TIMEOUT_MS + "ms; try tree"
                            : "err " + landmark + " is \"" + name + "\" after " + AWAIT_TIMEOUT_MS + "ms, "
                                    + "which does not contain '" + parts[1] + "'";
                }
                if (!published.tryAcquire(remaining, java.util.concurrent.TimeUnit.NANOSECONDS)) {
                    // Timed out on the wait rather than on the deadline: look once more before saying so, since
                    // the loop is entitled to have published nothing while still having settled.
                    String last = named(landmark);
                    if (last != null && last.toLowerCase(Locale.ROOT).contains(needle)) {
                        return "ok " + last;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
    }

    /**
     * {@code await <landmark>} with no text: wait until a node registered under {@code landmark} exists at all.
     *
     * <p>The first thing a scene waits for, before there is any state to read off a name: the tree is built on the
     * first frame, so a {@code settle} straight after launch can answer before the landmark is in it, and a {@code
     * find} or {@code click} then says it is not there. Witnesses used to poll {@code find} for this. Exists means
     * published in the semantic snapshot, as {@code tree} would list it — hidden included, since being hidden is
     * itself a state a scene may be waiting to see; a {@code click} on it reveals it or says why it cannot.
     *
     * <p>The same bound, the same wake (a layout commit, subscribed before the first look) and the same last look
     * on a quiet loop as the form with text. Answers {@code ok <ref> "<name>" @<landmark>}, so the ref is in hand.
     */
    private String awaitExists(String landmark) {
        long deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000L;
        java.util.concurrent.Semaphore published = new java.util.concurrent.Semaphore(0);
        try (var sub = Seams.of(gui).layout().onCommit(v -> published.release())) {
            while (true) {
                SemanticNode n = landmarked(landmark);
                if (n != null) {
                    return "ok " + n.id() + " \"" + n.name() + "\" @" + landmark;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return "err no landmark '" + landmark + "' within " + AWAIT_TIMEOUT_MS + "ms; try tree";
                }
                published.tryAcquire(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
    }

    /**
     * {@code await <target> exists} or {@code absent}, read off a line; {@code null} for the forms that were there
     * before. The new form is a selector (sigilled, or more than one token) and then {@code exists} or {@code absent},
     * so {@code await status exists} is still the landmark {@code status} named something containing "exists".
     */
    record AwaitSelector(Selector target, boolean present) {

        static AwaitSelector parse(String rest) {
            List<Selector.Token> t;
            try {
                t = Selector.tokens(rest);
            } catch (Selector.Refusal e) {
                return null;
            }
            if (t.size() < 2) {
                return null;
            }
            Selector.Token last = t.getLast();
            if (!last.isWord("exists") && !last.isWord("absent")) {
                return null;
            }
            Selector.Parsed p;
            try {
                p = Selector.prefix(t, 0);
            } catch (Selector.Refusal e) {
                return null;
            }
            if (p.next() != t.size() - 1 || p.selector().legacy()) {
                return null;
            }
            return new AwaitSelector(p.selector(), last.isWord("exists"));
        }
    }

    /**
     * Wait until exactly one node matches {@code target}, or none does: the least {@code await} that lets a script wait
     * for a dialog to open or close (otter.md §3.7 rule 4). Woken by layout commits, subscribed before the first look,
     * bounded like the other forms; a selector that still matches several at the bound says which, as it would anywhere.
     */
    private String awaitSelector(Selector target, boolean present) {
        long deadline = System.nanoTime() + AWAIT_TIMEOUT_MS * 1_000_000L;
        java.util.concurrent.Semaphore published = new java.util.concurrent.Semaphore(0);
        try (var sub = Seams.of(gui).layout().onCommit(v -> published.release())) {
            while (true) {
                Selector.View v = view();
                List<Long> found = target.all(v);
                if (present ? found.size() == 1 : found.isEmpty()) {
                    return present ? "ok #" + found.getFirst() + " " + Selector.suggest(v, found.getFirst()) : "ok absent";
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    if (present && found.size() > 1) {
                        target.resolve(v);      // throws the ambiguity, with its suggestions
                    }
                    return "err " + target + (present ? " did not appear" : " was still there (" + found.size()
                            + (found.size() == 1 ? " node)" : " nodes)")) + " within " + AWAIT_TIMEOUT_MS + "ms";
                }
                published.tryAcquire(Math.min(remaining, 50_000_000L), java.util.concurrent.TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
    }

    /** The accessible name of the node registered under {@code landmark}, or null if there is no such node. */
    private String named(String landmark) {
        SemanticNode n = landmarked(landmark);
        return n == null ? null : n.name();
    }

    /** The node registered under {@code landmark}, or null if there is no such node. */
    private SemanticNode landmarked(String landmark) {
        for (SemanticNode n : gui.semanticSnapshot().nodes().values()) {
            if (n.landmark().equals(landmark)) {
                return n;
            }
        }
        return null;
    }

    // --- the view ----------------------------------------------------------

    /**
     * The window as a camera would meet it: its size in pixels and the three factors an em resolves against.
     * Everything {@link #zoom}, {@link #dpi} and {@link #resize} can change, read back in one line.
     */
    public String size() {
        float zoom = Seams.of(gui).zoom().value();
        float dpi = Seams.of(gui).dpi().value();
        WindowControls controls = this.controls.get();
        return "ok " + controls.width() + "x" + controls.height() + " zoom=" + number(zoom) + " dpi=" + number(dpi)
                + " em=" + number(Seams.of(gui).rootEmPx() * zoom * dpi) + "px";
    }

    /**
     * Set the zoom factor, wait for the tree to be laid out at it, and say what it became.
     *
     * <p>Answers with the <b>actual</b> factor and says so when it is not the one asked for: the application
     * declares the range it allows ({@link Gui#zoomRange}), and a photograph at a zoom the application would
     * refuse is a picture of something no user can reach. So an out-of-range request is clamped exactly as the
     * application's own zoom control would clamp it, and reported rather than granted.
     */
    private String zoom(String rest) {
        if (rest.isBlank()) {
            return "ok zoom=" + number(Seams.of(gui).zoom().value());
        }
        float asked = factor(rest, "zoom");
        gui.zoom(asked);
        String failed = relayout();
        float got = Seams.of(gui).zoom().value();
        return failed != null ? failed : "ok zoom=" + number(got) + clampNote(asked, got, "zoom");
    }

    /**
     * Set the display density, wait for the tree to be laid out at it, and say what it became.
     *
     * <p>Density here is the framework's factor and not a real surface: the window's pixel size is whatever it
     * is, so {@code dpi 2} makes every em twice as many pixels in the <em>same</em> window. A picture at a
     * denser display's proportions wants {@link #resize} as well.
     */
    private String dpi(String rest) {
        if (rest.isBlank()) {
            return "ok dpi=" + number(Seams.of(gui).dpi().value());
        }
        float asked = factor(rest, "dpi");
        Seams.of(gui).dpi(asked);
        String failed = relayout();
        float got = Seams.of(gui).dpi().value();
        return failed != null ? failed : "ok dpi=" + number(got) + clampNote(asked, got, "dpi");
    }

    /**
     * {@code hide} and {@code show}: take this window off the screen and bring it back, as the application's own
     * {@code AppWindow.hide()} and {@code show()} do, so what an application does with a hidden window — the mark it
     * wears, the notification-area icon of a background run — can be driven and checked. The window stays open and
     * driven while hidden, like a minimized one: {@code tree}, {@code shot} and the rest still answer.
     */
    private String visibility(boolean show) {
        WindowControls controls = this.controls.get();
        if (controls.width() <= 0) {
            return "err there is no window to " + (show ? "show" : "hide");
        }
        if (show) {
            controls.show();
        } else {
            controls.hide();
        }
        return show ? "ok shown" : "ok hidden";
    }

    /**
     * {@code close}: ask this window to close by the route its close button takes ({@link WindowControls#close}), which
     * is the one thing about a window that a driver cannot reach by clicking: the button is the system's, outside the
     * tree. An application that guards its close is asked first and may keep the window, a question on screen and all,
     * so the reply says only that the close was asked. What follows is the application's: {@code await} its question,
     * or the window's absence in {@code windows}. Closing the main window quits, as the button does.
     */
    private String close() {
        WindowControls controls = this.controls.get();
        if (controls.width() <= 0) {
            return "err there is no window to close";
        }
        controls.post(controls::close);
        return "ok close asked";
    }

    /**
     * Size the window's drawable area: {@code resize 1024x768}, {@code resize 1024 768}, or with units --
     * {@code resize 46em 30em}, {@code resize 800px 40em}. No unit means pixels.
     *
     * <p><b>Pixels and em are both allowed from here, and only here.</b> An application's own layout is declared
     * in em so that it means the same thing at every zoom; a caller outside it is choosing a window, and a window
     * is pixels. An em is resolved against the current zoom and density, so {@code 46em} is the size a person at
     * this zoom would get by dragging to 46 ems, and "the tree at its declared minimum" can be asked for without
     * the caller redoing the em-to-pixel arithmetic.
     *
     * <p>Answers with the size the window <b>became</b>, and says so when it is not the one asked for: the
     * application's minimum and the desktop both have a say.
     */
    private String resize(String rest) {
        if (rest.isBlank()) {
            return "err resize needs a size, like 1024x768 or 46em 30em";
        }
        WindowControls controls = this.controls.get();
        if (controls.width() <= 0) {
            return "err there is no window to resize";
        }
        if (controls.minimized()) {
            // Said apart from "the window would not go there", which is what the wait below would have concluded:
            // a minimized window ignores the request, and that reads as a size the application refused. Everything
            // else — the tree, input, shot — goes on working at the size it will be restored to.
            return "err the window is minimized, so it has no size to set (it is still laid out and photographed at "
                    + controls.width() + "x" + controls.height() + ")";
        }
        java.util.regex.Matcher m = SIZE.matcher(rest.trim().toLowerCase(Locale.ROOT));
        if (!m.matches()) {
            return "err resize needs a width and a height, like 1024x768 or 46em 30em";
        }
        String[] parts = {m.group(1), m.group(2)};
        float em = Seams.of(gui).rootEmPx() * Seams.of(gui).zoom().value() * Seams.of(gui).dpi().value();
        int w = pixels(parts[0], em);
        int h = pixels(parts[1], em);
        controls.resize(w, h);
        long deadline = System.nanoTime() + SETTLE_TIMEOUT_MS * 1_000_000L;
        while ((controls.width() != w || controls.height() != h) && System.nanoTime() < deadline) {
            sleepQuietly(SHOT_POLL_MS);
        }
        String failed = relayout();
        if (failed != null) {
            return failed;
        }
        int gotW = controls.width();
        int gotH = controls.height();
        String note = gotW == w && gotH == h ? ""
                : " (asked for " + w + "x" + h + "; the window would not go there)";
        return "ok " + gotW + "x" + gotH + note;
    }

    /** Wake the loop so the change just made is drawn, then wait for it: {@code null} once settled. */
    private String relayout() {
        gui.wakeForInput();
        String settled = settle();
        return settled.startsWith("err") ? settled : null;
    }

    private static float factor(String text, String what) {
        float v;
        try {
            v = Float.parseFloat(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " wants a number, and got '" + text.trim() + "'");
        }
        if (!Float.isFinite(v) || v <= 0f) {
            throw new IllegalArgumentException(what + " wants a positive number, and got '" + text.trim() + "'");
        }
        return v;
    }

    /** {@code 800}, {@code 800px} or {@code 46em} as whole pixels, an em being {@code emPx} of them. */
    private static int pixels(String text, float emPx) {
        boolean inEm = text.endsWith("em");
        String digits = inEm || text.endsWith("px") ? text.substring(0, text.length() - 2) : text;
        float v;
        try {
            v = Float.parseFloat(digits);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a size: '" + text + "' (write 800, 800px or 46em)");
        }
        int px = Math.round(inEm ? v * emPx : v);
        if (px <= 0) {
            throw new IllegalArgumentException("a window cannot be " + px + "px across");
        }
        return px;
    }

    private static String clampNote(float asked, float got, String what) {
        return Math.abs(asked - got) < 1e-4f ? ""
                : " (asked for " + number(asked) + "; the application's " + what + " range allows " + number(got) + ")";
    }

    /** Short and stable: {@code 1.5}, {@code 2}, never {@code 1.5000001}. */
    private static String number(float v) {
        String s = String.format(Locale.ROOT, "%.3f", v);
        return s.replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --- the rest ----------------------------------------------------------

    /**
     * Photograph the window this driver is attached to, and <b>wait for the picture</b>.
     *
     * <p>The waiting is the whole command. {@link WindowControls#capture} is asynchronous and cannot report:
     * it posts to the frame loop and returns, so a {@code shot} that replied on return said {@code ok} for a
     * window that was minimized (no pixels, and {@code GuiWindow.capture} correctly declines), for a host whose
     * capture sink does nothing, and for a write that failed — both of which the application says through
     * {@code Diagnostics}, into its log, where no agent on a socket can see it. That is the failure mode §6 of automation.md exists to forbid, and it is
     * worse here than elsewhere: a photograph is the one command whose entire value is that its answer can be
     * looked at, so an {@code ok} naming a file that is not there is the instrument lying about the only thing
     * it was asked.
     *
     * <p>Waiting for the file is sound rather than a sleep in disguise, because the capture is written beside
     * the target and moved into place — so a file that exists is a complete PNG, which is a contract
     * {@code GuiWindow.capture} states and keeps for exactly this consumer.
     *
     * <p><b>The target is removed first</b>, and that is what makes the wait mean anything: a path photographed
     * earlier in the same session already holds a complete PNG, so "wait for it to appear" would be satisfied
     * instantly by the previous run's picture. An agent comparing two shots would be handed the same one twice,
     * which is a wrong answer that looks like a working instrument.
     */
    private String shot(String path) {
        String file = path.isBlank() ? "shot.png" : path.trim();
        java.io.File target = new java.io.File(file);
        String nowhere = noFolderFor(target);
        if (nowhere != null) {
            return nowhere;
        }
        if (target.exists() && !target.delete()) {
            // Said rather than photographed over. A stale picture returned as a fresh one is the failure this
            // whole method is about, so being unable to rule it out is a refusal.
            return "err could not clear the previous " + target.getAbsolutePath();
        }
        controls.get().capture(file);
        long deadline = System.nanoTime() + SHOT_TIMEOUT_MS * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (target.isFile() && target.length() > 0) {
                return "ok " + target.getAbsolutePath() + " " + target.length() + " bytes";
            }
            try {
                Thread.sleep(SHOT_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "err interrupted waiting for " + target.getAbsolutePath();
            }
        }
        return "err no picture appeared at " + target.getAbsolutePath()
                + " within " + SHOT_TIMEOUT_MS + "ms";
    }

    /**
     * Why a picture cannot be written to {@code target}, said at once, or {@code null} when its folder is there.
     *
     * <p>Before this, a missing folder cost {@link #SHOT_TIMEOUT_MS} of waiting and then "no picture appeared", while
     * the application's own log said exactly why. The commonest cause by far is a path written in Git Bash's
     * notation, {@code /tmp/...} or {@code /c/Users/...}: this process is a Windows one and reads it as {@code C:\tmp}
     * or {@code C:\c\Users}, which do not exist (every agent on 2026-10-24 lost time to it). So the reply names the
     * folder as resolved here, and says so when the path looks like that.
     */
    static String noFolderFor(java.io.File target) {
        java.io.File folder = target.getAbsoluteFile().getParentFile();
        if (folder == null || folder.isDirectory()) {
            return null;
        }
        String asked = target.getPath().replace('\\', '/');
        boolean posix = java.io.File.separatorChar == '\\' && asked.startsWith("/") && !asked.startsWith("//");
        return "err no folder " + folder.getAbsolutePath() + " to write the picture into"
                + (posix ? "; " + asked + " is read here as " + target.getAbsolutePath() + ", so a Git Bash path"
                        + " (/tmp/..., /c/...) needs writing as a Windows one (cygpath -m turns one into the other)"
                        : "; make the folder first, or name one that exists");
    }

    /**
     * Record this window to a video file, or stop: the camera's <i>Record video to file…</i> told where rather than
     * asking, so a script can film what it drives. The recording is {@link dev.vexelray.gui.core.WindowRecording}'s,
     * the same one the camera starts and stops, so a person can stop what a script started and the other way round.
     *
     * <p>{@code record <path>} answers once frames are flowing, with the canvas every frame is drawn on.
     * {@code record stop} answers once the file is whole, with its size, the way {@code shot} answers only once its
     * picture exists: an {@code ok} naming a file still being written would be a promise, not a fact.
     */
    private String record(String rest) {
        String arg = rest.trim();
        if (arg.isEmpty()) {
            return dev.vexelray.gui.core.WindowRecording.file().map(f -> "ok recording " + f)
                    .orElse(dev.vexelray.gui.core.WindowRecording.available() ? "ok not recording"
                            : "ok not recording (nothing here records video)");
        }
        if (arg.equalsIgnoreCase("stop")) {
            var stopping = dev.vexelray.gui.core.WindowRecording.stop();
            if (stopping.isEmpty()) {
                return "err not recording";
            }
            try {
                java.nio.file.Path file = stopping.get().get(RECORD_STOP_TIMEOUT_MS,
                        java.util.concurrent.TimeUnit.MILLISECONDS);
                return "ok " + file + " " + java.nio.file.Files.size(file) + " bytes";
            } catch (java.util.concurrent.ExecutionException e) {
                return "err " + e.getCause().getMessage();
            } catch (java.util.concurrent.TimeoutException e) {
                return "err the file was not finished within " + RECORD_STOP_TIMEOUT_MS + "ms";
            } catch (java.io.IOException e) {
                return "err " + e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "err interrupted waiting for the file";
            }
        }
        java.nio.file.Path file = java.nio.file.Path.of(arg).toAbsolutePath();
        try {
            int[] canvas = dev.vexelray.gui.core.WindowRecording.start(controls.get(), file);
            return "ok recording " + file + " on " + canvas[0] + "x" + canvas[1];
        } catch (java.io.IOException e) {
            return "err " + e.getMessage();
        }
    }

    /**
     * Write a row into the correlation log saying what the agent was doing and why.
     *
     * <p>The one command that changes nothing. A run is read back by someone who does not have the transcript
     * that produced it, and "clicked 41" is a fact where "checking whether the menu closes on a second click"
     * is an explanation.
     */
    private String mark(String note) {
        if (Probe.ON) {
            Probe.mark(Lane.APP, "agent.mark", note);
        }
        return "ok";
    }

    /**
     * Read or change how much the application logs, while it runs.
     *
     * <p>{@code log} says what is in force and where the file is — so an agent that wants to read what a run did
     * knows where to look. {@code log debug} holds both sinks to a level; {@code log gui.frame trace} holds one
     * logger and everything beneath it, which reaches every sink that is on (see {@code LogConfig}). The change
     * is to the running process only: nothing is written anywhere to be remembered by the next launch.
     *
     * <p>Here because automation is how a run is watched, and asking for more detail in the middle of one — after
     * a click did something unexpected, say — is the moment a launch flag is too late.
     */
    private String log(String rest) {
        String[] args = rest.trim().isEmpty() ? new String[0] : rest.trim().split("\\s+");
        if (args.length > 2) {
            return "err log takes a level, or a logger and a level";
        }
        if (args.length > 0) {
            Level level = Level.parse(args[args.length - 1]);
            if (level == null) {
                return "err '" + args[args.length - 1] + "' is not a level (trace, debug, info, warn, error, off)";
            }
            Logging.setLevel(args.length == 2 ? args[0] : null, level);
        }
        LogConfig c = Logging.config();
        return "ok mode=" + c.mode() + " console=" + c.console() + " file=" + c.file()
                + (c.fileEnabled() ? " -> " + c.logFile() : " (no file)")
                + (Probe.ON ? " probe=on" : " probe=off")
                + (c.overrides().isEmpty() ? "" : " loggers=" + c.overrides());
    }

    private static int round(float v) {
        return Math.round(v);
    }

    /**
     * What an ancestor's clip has done to this box, as a suffix for a listing — {@code ""} when it has done
     * nothing.
     *
     * <p>Printed next to the rect and not instead of it, because the two say different things: the rect is
     * where the node was put, and this is how much of that a person could point at. A listing that showed only
     * the rect is what let an agent read a position for a row behind a sticky header and aim there.
     */
    private static String clipping(NodeLayout box) {
        if (box.clippedAway()) {
            return " offscreen";
        }
        if (box.clipped()) {
            Rect v = box.visibleRect();
            return " clipped to [" + round(v.x()) + ',' + round(v.y())
                    + ' ' + round(v.w()) + 'x' + round(v.h()) + ']';
        }
        return "";
    }

    /**
     * Which axes this box scrolls along, as a suffix — {@code ""} for none. A scroller is where the wheel goes, and
     * one scrolling inside another along the same axis is two scrollbars side by side.
     */
    private static String scrolling(NodeLayout box) {
        if (box.overflowX() && box.overflowY()) {
            return " scrolls x y";
        }
        return box.overflowX() ? " scrolls x" : box.overflowY() ? " scrolls y" : "";
    }

    static final String HELP = String.join("\n", List.of(
            "ok",
            "tree                     the addressable tree: ref, role, name, box",
            "find <text>              refs whose role, name or landmark matches",
            "find <selector>          every node a selector matches, each with the selector that names it alone",
            "go <landmark>           navigate: reveal, scroll into view, focus (a selector: its node's landmark)",
            "<target>                 x,y  #ref  @landmark  or a selector: role \"name\" ~\"part\" [state] :n in <scope>",
            "                         (a bare 41 is a ref, a bare word a landmark; docs/plans/otter.md section 3.2)",
            "where                    where the pointer is",
            "look [target] [cols <n>] the visible text on a character grid (120 columns): what is cut off is cut off,",
            "                         landmarks boxed, focus >...<; text only, no paint",
            "get <target> [key]       a node's published facts, one key value line each; or one value",
            "expect <target> <state>  ok if it holds, err with what was there: exists absent visible hidden focused clipped ...",
            "expect <target> <key> = <value>  also != and ~ (contains, any case); reads now, never waits",
            "move <target>            travel there (hover happens on the way)",
            "click <target>           travel there, then press and release",
            "rightclick <target>      the same, with the right button",
            "drag <target> [to] <target>  press, travel, release, and put down",
            "drag <target> by <dx>,<dy>  the same, ending that far from the start: em unless it says px (by -12em,0)",
            "down <target>            travel there and press, and hold: move and shot keep it held",
            "up [target]              let go, where the pointer is or after travelling there",
            "scroll <target> dx dy    wheel notches there",
            "touch <target> <n> dx dy [scale] [turn] [ms]",
            "                         n fingers on the touchpad, the pointer there: their centre moves dx dy mm,",
            "                         their spread grows by scale and they turn degrees, over ms (200), and lift",
            "tap <target> <n> [times]  n fingers touch and lift, times over (2: a double tap)",
            "type <text>              one code point at a time, as typing",
            "key <NAME>               press and release a named key (key ENTER)",
            "key <MOD+...+NAME>       a chord: modifiers held around the key (key CTRL+SHIFT+W);",
            "                         modifiers CONTROL|CTRL, SHIFT, ALT, SUPER|META|WIN|CMD",
            "keydown <[MOD+...+]NAME> press and hold, until keyup or the hand is let go (quit, disconnect)",
            "keyup [MOD+...+NAME]     release held keys, in reverse; with nothing named, all of them",
            "settle                   wait for the loop to catch up, and any animation to finish",
            "await <landmark> <text>  wait until that landmark is named something containing text",
            "await <landmark>         wait until a node with that landmark exists",
            "await <target> exists|absent  wait until exactly one node matches, or none does (await dialog \"Save?\" exists)",
            "shot [path]              photograph this window, and wait for the file (err if none arrives)",
            "record <path.mkv>        record this window to a video, as the camera's Record does, until record stop",
            "record stop              stop, and wait for the file to be whole; record alone says what is recording",
            "size                     this window's pixels, zoom, dpi and em, in one line",
            "zoom [factor]            read or set the zoom; clamped to the application's own range, and says so",
            "dpi [factor]             read or set the display density factor",
            "resize <w>x<h>           size the window: pixels, or em with a unit (resize 46em 30em)",
            "hide                     take this window off the screen, as the application's hide() does",
            "show                     bring a hidden window back",
            "close                    ask this window to close, as its close button does; the application may keep it",
            "log [logger] [level]     read, or set, how much is logged; the reply says where the file is",
            "mark <note>              write why into the correlation log"));
}
