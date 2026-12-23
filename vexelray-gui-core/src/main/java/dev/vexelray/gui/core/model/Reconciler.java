package dev.vexelray.gui.core.model;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.layout.Displacement;
import dev.vexelray.gui.core.layout.EnterMotion;
import dev.vexelray.gui.core.layout.ExitMotion;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.PaintMotion;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import sibarum.probe.Cause;
import sibarum.probe.Lane;
import sibarum.probe.Probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Applies mutations to the retained tree — the single writer (GUI thread only). Holds the id→node index and the
 * root, and tracks whether a layout is needed. Structural edits and layout-affecting props set {@code layoutDirty};
 * purely visual props (colour) don't, so a recolour re-renders without re-laying-out.
 *
 * <p><b>The one implementation of {@link Mutation.Sink}</b>, which is how it stays the single writer while
 * {@link Mutation} itself is open. A mutation says what it means by calling a sink method; the write lives here,
 * in a class the model-writer guard already names. Letting mutations apply themselves would have been the shorter
 * change and would have widened that guard to eight more classes, which is the guarantee it exists to hold.
 */
public final class Reconciler implements Mutation.Sink {

    private final long rootId;
    private final Map<Long, RetainedNode> index = new HashMap<>();
    /**
     * Notified with each node id as it leaves the tree, so state hung off a node elsewhere can be dropped with it.
     *
     * <p>Removal was previously a private index deletion that nothing could observe, and everything keyed by node
     * id therefore outlived the node: input handlers, claims, focusability, and focus itself. A removed node that
     * held focus kept holding it, so its claims kept applying — deleting a focused multiline editor left its
     * FOCUSED claim on Tab preempting traversal for the rest of the process. This is the seam the §7 lifecycle FSM
     * will publish from; for now it is a direct callback, because the fix should not wait on the FSM.
     */
    private final java.util.function.LongConsumer onRemoved;
    private RetainedNode root;
    private boolean layoutDirty = true;
    // Derived geometry (caret-follow scroll, text metrics) can go stale without the flex layout changing — moving
    // the caret is the standing example. layoutDirty implies geometryDirty; the converse doesn't hold, so a caret
    // move republishes the read-model without paying for a relayout (docs/reference/layout-read-model.md §2.3).
    private boolean geometryDirty = true;
    // What a node says it is changed and nothing about where it is: a role, or an item's count, index or level
    // (PropKey.describes). Nothing to recompute, only the read-models to republish, so a list whose count changed with
    // no box moving is not described with the old count until something else happens to move.
    private boolean semanticDirty;
    // Whether anything a frame would draw differently has changed since a frame was last drawn — the "something
    // changed" of render-on-change (docs/plans/frame-loop.md). Set only by an edit that actually changed the tree:
    // writing a prop the value it already has leaves it alone. Cleared by whoever draws, which is not the layout:
    // a frame can lay out and then not draw, and the change it laid out is still owed a draw.
    private boolean drawDirty = true;

    public Reconciler(long rootId) {
        this(rootId, id -> { });
    }

    /** As {@link #Reconciler(long)}, notifying {@code onRemoved} for every node that leaves the tree. */
    public Reconciler(long rootId, java.util.function.LongConsumer onRemoved) {
        this.rootId = rootId;
        this.onRemoved = onRemoved == null ? id -> { } : onRemoved;
    }

    private volatile PaintMotion repaints = PaintMotion.NONE;

    /**
     * What every paint in the tree resolves against — see {@link #retheme}. Volatile because the renderer reads it,
     * though only ever between applies: it is written on the GUI thread inside the frame, like everything here.
     */
    private volatile Theme theme = Theme.DARK;

    /** The theme before the last swap, which named colours fade from; null before any. Written beside {@link #theme}. */
    private volatile Theme before;

    /** Run in the frame each swap lands in, after every node has been reported: see {@link #onTheme}. */
    private final java.util.List<Runnable> themeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Report every colour change (background, border colour, text colour) to {@code sink}'s
     * {@link dev.vexelray.gui.core.style.PaintMotion#repainted repainted}, on the thread applying the change. Only a
     * change from one colour to another: a first appearance has nowhere to come from, and a colour cleared has
     * nothing to go to.
     */
    public void repaints(dev.vexelray.gui.core.style.PaintMotion sink) {
        this.repaints = sink == null ? dev.vexelray.gui.core.style.PaintMotion.NONE : sink;
    }

    private volatile EnterMotion enters = EnterMotion.NONE;
    private volatile ExitMotion exits = ExitMotion.NONE;

    /** Whether something arrived or began to leave since {@link #takePresenceDirty} last asked. */
    private boolean presenceDirty;

    /**
     * Nodes whose departure finished in the frame {@link #depart} last ran: detached, and kept in the index for one
     * more drain so an edit that was already on its way when they went can still put them back. See {@link #depart}.
     */
    private final List<RetainedNode> departed = new java.util.ArrayList<>();

    /** Nodes that began to leave since {@link #liftReplaced} last ran, and the parents that gained an arrival. */
    private final List<RetainedNode> beganLeaving = new java.util.ArrayList<>();
    private final java.util.Set<RetainedNode> gainedArrival =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Lift every node that began to leave a parent that also gained an arrival in the same drain: that is a
     * replacement, not a removal, so the leaving node lets go of its place and fades out where it stood, over what
     * replaces it, rather than holding its place and pushing the newcomer aside. GUI thread, once per frame, after the
     * drain and before the layout.
     *
     * <p><b>Why it is decided here and not left to the application.</b> Rebuilding a panel by removing everything and
     * appending new nodes is the most common shape in every application on the stack, and in vexelray-gui's own
     * {@code Breadcrumb}. Under an exit motion that keeps a leaving node's place, it doubles: the old rows hold their
     * space while the new ones arrive below or beside them (MainFrame's Open dialog, the Inspector's picker,
     * Vexplore's rail, dock and breadcrumb, 2026-10-24). {@code Node.keyed} is the better shape for a list, and this is
     * what makes the common one right anyway. Only a parent that kept nothing (every child leaving or new) counts as
     * replaced; a single removal, or a keyed list's edit, is untouched: what leaves keeps its place, and then the gap
     * closes.
     *
     * <p><b>A swap is a replacement too.</b> One view hidden as the sibling beside it is shown — the hint that gives
     * way to the tabs, the files that give way to Open, a source that gives way to its formatted view — is one thing
     * put in place of another, though its parent keeps everything else. Holding the hidden one's place would squeeze
     * the two into it together and then slide the new one into the gap, so it is lifted as a replaced node is. Beside
     * means next to it with nothing visible between; a hide and a show further apart are two edits, each kept in place.
     *
     * <p><b>It also decides which departures fade at all</b> ({@link #goesAtOnce}), and ends the drain: what is
     * written after it is the next one's.
     *
     * @param frame the last frame settled ({@code Displacement.settle}), against which "moved on every frame" is told
     */
    public void liftReplaced(long frame) {
        try {
            liftReplacedIn(frame);
        } finally {
            drain++;
        }
    }

    private void liftReplacedIn(long frame) {
        wentAtOnce.clear();
        if (!lifted.isEmpty()) {
            lifted.removeIf(n -> !n.leaving || n.parent == null);   // gone, or put back: nothing left to let go of
        }
        if (beganLeaving.isEmpty()) {
            gainedArrival.clear();
            arrivedNow.clear();
            return;
        }
        // Decided now, with the whole drain applied, so the order of the writes in it does not matter: a hide written
        // before the resize that goes with it is the same edit as one written after.
        for (RetainedNode n : beganLeaving) {
            if (n.leaving && !n.lifted) {
                boolean followed = Displacement.followed(n, frame);
                if (followed || reshapedIn(n)) {
                    wentAtOnce.put(n.id, followed);
                    goNow(n);
                }
            }
        }
        for (RetainedNode n : beganLeaving) {
            RetainedNode p = n.parent;
            if (!n.leaving || n.lifted || p == null || !gainedArrival.contains(p) || n.layoutCtx == null) {
                continue;
            }
            RetainedNode in = n.hiding ? arrivedBeside(n, p) : null;
            if (in != null || !n.hiding && keptNothing(p)) {
                n.lifted = true;
                n.liftedX = n.x - p.x;
                n.liftedY = n.y - p.y;
                n.liftedW = n.w;
                n.liftedH = n.h;
                lifted.add(n);
                relayout(n);   // placed as a float now, at the rect it had
                relayout(p);   // and its place in the flow given up
                exits.replaced(n);
                if (in != null) {
                    swappedIn.add(in);
                } else {
                    replacedParents.add(p);
                }
            }
        }
        // What arrived in a replaced parent waits on what it replaces, so the two are never seen through each other.
        for (RetainedNode a : arrivedNow) {
            if (a.parent != null && replacedParents.contains(a.parent) || swappedIn.contains(a)) {
                enters.replacing(a);
            }
        }
        replacedParents.clear();
        swappedIn.clear();
        beganLeaving.clear();
        gainedArrival.clear();
        arrivedNow.clear();
    }

    /** The drain being applied: counted by {@link #liftReplaced}, which ends each one. See {@link #reshaped}. */
    private long drain;

    /**
     * Whether {@code n}, which began to leave in this drain, goes at once rather than fading out where it stands.
     *
     * <p><b>A node fades out only as it was last drawn.</b> A fade shows the node leaving, so what fades has to be
     * what was on screen. Two things break that, and either makes the node go at once:
     * <ul>
     *   <li><b>It was reshaped in the same drain</b>: it, or anything in it, was resized, clipped, reworded, given
     *       children or had them taken away (see {@link PropKey#reshapes}). Faded, it would show a state nobody ever
     *       drew. The case that found it: a tree's subtree shrinks to nothing on its own ramp, and its last step gives
     *       the box back its natural height and hides it. The fade kept it, fully open, for the frames it took, so a
     *       closed folder showed its rows again before it shut. A dialog cleared as it closes is the same edit.</li>
     *   <li><b>It is being moved on every frame</b> ({@link Displacement#followed}): the application times it with
     *       a clock of its own, and the end of its motion is the application's too. A fade added after it is a second
     *       clock, and the lag shows (the About window's words, before they took {@code paintCuts}).</li>
     * </ul>
     * A hide or removal with nothing else changed fades exactly as before.
     */
    private boolean goesAtOnce(RetainedNode n, long frame) {
        return reshapedIn(n) || Displacement.followed(n, frame);
    }

    /** The nodes that went at once in this frame's {@link #liftReplaced}, each with whether it was followed. */
    private final Map<Long, Boolean> wentAtOnce = new HashMap<>();

    /**
     * The nodes {@link #goesAtOnce} sent at once in this frame, by id, each with whether it went because it was moved on
     * every frame ({@code true}, the end of the application's own motion) rather than reshaped as it left. Read by the
     * {@code Cuts} watch, which counts the first as followed, and the second as a cut it explains. GUI thread; replaced
     * at each frame.
     */
    public Map<Long, Boolean> wentAtOnce() {
        return wentAtOnce;
    }

    /**
     * Whether {@code n} or anything under it was reshaped in this drain. Not what is hidden under it, which no fade
     * shows: hiding it was its parent's reshape, if it was seen to go, and what else was written to it (a page put back
     * at rest as its transition ends) is for when it is next shown.
     */
    private boolean reshapedIn(RetainedNode n) {
        if (n.reshapedDrain == drain) {
            return true;
        }
        for (RetainedNode c : n.children) {
            if (c.visible() && reshapedIn(c)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether writing {@code key} over {@code before} gives an icon its first drawing: an SDG or a field where there was
     * none. That is the icon finishing its own build, not a change of shape. An {@code IconView} draws once layout has
     * given it a size, so its first drawing lands in the drain after the one that built it; counted as a reshape, a
     * panel holding an icon, hidden in the very next frame, would go at once instead of fading. Its box was laid out
     * and drawn already, and the icon only fills it. A drawing replaced by another is a reshape as before.
     */
    private static boolean firstIcon(PropKey key, Object before) {
        return before == null && (key == PropKey.SDG || key == PropKey.FIELD);
    }

    /**
     * Whether writing {@code key} is a step of the motion {@code n}'s container gives its own children
     * ({@link PropKey#OWN_CHILD_MOTION}): an opacity or a transform, or the hiding of a child already faded to nothing,
     * which nobody sees. A panel hidden while its pages are still trading places (a tab closed, and the last one a
     * moment later) is hidden alone: counted as a reshape, the slide's step in that frame would cost it its fade.
     */
    private boolean ownMotion(RetainedNode n, PropKey key, Object value) {
        return switch (key) {
            case OPACITY, TRANSLATE_X, TRANSLATE_Y, ROTATE, SCALE -> true;
            case VISIBLE -> Boolean.FALSE.equals(value)
                    && (n.opacityDrain == drain ? n.opacityBefore : n.opacity()) <= 0f;
            default -> false;
        };
    }

    /** Say that {@code n}'s shape changed in this drain (see {@link #goesAtOnce}). Null is nothing. */
    private void reshaped(RetainedNode n) {
        if (n != null) {
            n.reshapedDrain = drain;
        }
    }

    /** End {@code n}'s departure now: hidden for real, or out of the tree, as though it had faded already. */
    private void goNow(RetainedNode n) {
        if (n.hiding) {
            hideNow(n);
        } else if (n.parent != null) {
            relayout(n.parent);
            n.parent.children.remove(n);
            n.parent = null;
            departed.add(n);   // released by the next depart, as one that faded is
        }
        drawDirty = true;
    }

    /** Parents found replaced in this {@link #liftReplaced}; scratch, empty between calls. */
    private final java.util.Set<RetainedNode> replacedParents =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /** Nodes shown in place of a sibling hidden beside them, in this {@link #liftReplaced}; scratch. */
    private final java.util.Set<RetainedNode> swappedIn =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * The sibling shown in this drain that stands beside hiding {@code n} under {@code p}, with nothing visible between
     * them, or null: what {@code n} is swapped for. Before it or after it, the nearer side first.
     */
    private RetainedNode arrivedBeside(RetainedNode n, RetainedNode p) {
        int at = p.children.indexOf(n);
        RetainedNode in = arrivedFrom(p, at, -1);
        return in != null ? in : arrivedFrom(p, at, 1);
    }

    private RetainedNode arrivedFrom(RetainedNode p, int at, int step) {
        for (int i = at + step; i >= 0 && i < p.children.size(); i += step) {
            RetainedNode c = p.children.get(i);
            if (arrivedNow.contains(c)) {
                return c;
            }
            if (c.visible()) {
                return null;   // something kept stands between: two edits, not one view put in place of another
            }
        }
        return null;
    }

    /** Lifted nodes still fading, which a change of size or scale lets go of at once (see {@link #dropLifted}). */
    private final List<RetainedNode> lifted = new java.util.ArrayList<>();

    /**
     * Let go of every lifted node at once: the window's size or scale changed, and the rectangle each was lifted at,
     * in px, no longer describes anything (Vexplore's rail, rebuilt on a zoom step, faded out as a ghost at its
     * pre-zoom size over the zoomed one). A frame that re-lays the whole window is already a change everywhere, so
     * a fading leftover going with it is not seen as a jump of its own. GUI thread, before the layout.
     */
    public void dropLifted() {
        if (lifted.isEmpty()) {
            return;
        }
        for (RetainedNode n : lifted) {
            if (n.hiding) {
                hideNow(n);   // a view swapped out is the application's to keep: hidden, not detached
                drawDirty = true;
            } else if (n.leaving && n.parent != null) {
                relayout(n.parent);
                n.parent.children.remove(n);
                n.parent = null;
                departed.add(n);
                drawDirty = true;
            }
        }
        lifted.clear();
    }

    /** Hide {@code n}, which was fading out to be hidden, for real: back in the flow, not drawn, its place given up. */
    private void hideNow(RetainedNode n) {
        relayout(n);
        relayout(n.parent);   // its place in the flow given up
        n.hiding = false;
        n.leaving = false;
        n.lifted = false;
        n.set(PropKey.VISIBLE, Boolean.FALSE);
        exits.left(n);
    }

    /** Nodes that arrived since {@link #liftReplaced} last ran. */
    private final java.util.Set<RetainedNode> arrivedNow =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Whether everything {@code p} now holds either is leaving or has just arrived: it was rebuilt, not edited. A keyed
     * list that drops one row and adds another keeps the rest, and its dropped row keeps its place while the gap
     * closes, as any single removal does.
     */
    private boolean keptNothing(RetainedNode p) {
        for (RetainedNode c : p.children) {
            if (!c.leaving && !arrivedNow.contains(c)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Report arrivals to {@code enter} and offer removals to {@code exit} from the next edit on — see
     * {@link EnterMotion} and {@link ExitMotion}. Null is {@code NONE}.
     */
    public void presences(EnterMotion enter, ExitMotion exit) {
        this.enters = enter == null ? EnterMotion.NONE : enter;
        this.exits = exit == null ? ExitMotion.NONE : exit;
    }

    /**
     * Whether a node arrived, began to leave or came back since the last call, and clear it: the frame's cue to
     * walk the tree for presence even though nothing was in motion a frame ago.
     */
    public boolean takePresenceDirty() {
        boolean was = presenceDirty;
        presenceDirty = false;
        return was;
    }

    /**
     * Detach {@code gone} — leaving nodes whose presence has reached zero — and release whatever an earlier call
     * detached that nothing has put back since. Returns whether anything is still owed a frame: a node detached now
     * is released by the next call, and a node hidden now leaves a gap the next layout closes, so the caller must make
     * sure there is one. The dirty bits set here are the next frame's: this frame clears its own after this call.
     *
     * <p><b>Why released a frame late.</b> A reader decides to put a leaving node back from the published snapshot,
     * which is a frame old, and its edit lands at the next drain. A node detached and released in one go could be
     * released in the gap between the reader looking and the edit arriving, and the edit would then name a node that
     * no longer exists — the row the user asked for back simply missing. Held for one drain, every such edit finds
     * it. Detached is not drawn, not laid out and not hit, so the extra frame is invisible.
     *
     * <p>Unlike every other edit here this one is the frame's, not a mutation's: it is a consequence of the motion
     * stage having drawn the node at nothing, and the frame is what knows that.
     */
    public boolean depart(List<RetainedNode> gone) {
        if (!departed.isEmpty()) {
            for (RetainedNode d : departed) {
                if (d.parent == null && index.get(d.id) == d) {
                    removeSubtree(d);
                }
            }
            departed.clear();
        }
        boolean hidden = false;
        for (RetainedNode g : gone) {
            if (g.hiding) {
                // Hidden, not removed: it stays in the tree, hidden for real now that it has gone, and the rest close up.
                hideNow(g);
                hidden = true;
                continue;
            }
            if (g.parent != null) {
                relayout(g.parent);
                g.parent.children.remove(g);
                g.parent = null;
            }
            departed.add(g);
            drawDirty = true;
        }
        return hidden || !departed.isEmpty();
    }

    /** Nodes asked to be brought into view since the frame last took them (see {@link Mutation.Reveal}). */
    private final List<RetainedNode> reveals = new java.util.ArrayList<>();

    public RetainedNode root() {
        return root;
    }

    /**
     * The node with this id, or {@code null} if nothing in the tree has it — a read of the index that removal
     * and reparenting already maintain. GUI thread, like every other read of the model.
     */
    public RetainedNode node(long id) {
        return index.get(id);
    }

    /**
     * Take the reveal requests made since the last call, emptying them — one-shot, like the ask itself. A request
     * for a node that has since left the tree comes back too; the caller sees it is detached and skips it, which
     * is cheaper than pruning this list on every removal for a case that is one frame wide.
     */
    public List<RetainedNode> takeReveals() {
        if (reveals.isEmpty()) {
            return List.of();
        }
        List<RetainedNode> asked = List.copyOf(reveals);
        reveals.clear();
        return asked;
    }

    public boolean layoutDirty() {
        return layoutDirty;
    }

    /**
     * Whether the next layout must lay out every node afresh, rather than only what is marked (docs/plans/
     * incremental-layout.md §S2): asked for by a cause no node owns, a theme swap, or {@link #markLayoutDirty}.
     */
    private boolean fullLayout = true;

    /** Whether the next layout must be a whole one ({@link #fullLayout}), and clear it: read by the pass that does it. */
    public boolean takeFullLayout() {
        boolean was = fullLayout;
        fullLayout = false;
        return was;
    }

    /**
     * Mark {@code n} as needing layout, and every ancestor as having a descendant that does (§S2): the one place an
     * edit says what it changed, and so what the next layout must visit. Walks to the root every time, rather than
     * stopping at an ancestor already marked, because a layout leaves the bits of what it does not visit (a hidden
     * subtree) where they are. Null marks nothing.
     */
    private void relayout(RetainedNode n) {
        if (n == null) {
            return;
        }
        n.needsLayout = true;
        for (RetainedNode a = n.parent; a != null; a = a.parent) {
            a.childNeedsLayout = true;
        }
        layoutDirty = true;
    }

    /** Ask for a whole layout next frame: every node laid out afresh ({@link #fullLayout}). */
    private void relayoutAll() {
        fullLayout = true;
        layoutDirty = true;
    }

    /**
     * Owe the next frame a layout without marking anything more: what a departure detached is marked already, and the
     * frame clears its own dirty flags after it (Gui).
     */
    public void layoutOwed() {
        layoutDirty = true;
        drawDirty = true;
    }

    /** Containers whose scroll offset was written since the frame last took them (docs/plans/incremental-layout.md §S1). */
    private final java.util.Set<RetainedNode> scrolled =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * {@code n}'s scroll offset was written, by this reconciler or by the dispatcher: the frame shifts its content to
     * it, rather than laying the tree out (§S1), so this asks for a compute pass and a draw and not a layout. GUI thread.
     */
    public void scrolled(RetainedNode n) {
        scrolled.add(n);
        geometryDirty = true;
        drawDirty = true;
    }

    /** Take the containers {@link #scrolled} since the last call, emptying them. GUI thread. */
    public List<RetainedNode> takeScrolled() {
        if (scrolled.isEmpty()) {
            return List.of();
        }
        List<RetainedNode> taken = List.copyOf(scrolled);
        scrolled.clear();
        return taken;
    }

    /** Nodes given a corner or an elevation since the frame last took them ({@link PropKey#resolvedOnNode}). */
    private final java.util.Set<RetainedNode> rescaled =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Take the nodes whose corner or elevation changed since the last call, emptying them: the frame re-resolves their
     * px after its layout, whether or not it laid out. GUI thread.
     */
    public List<RetainedNode> takeRescaled() {
        if (rescaled.isEmpty()) {
            return List.of();
        }
        List<RetainedNode> taken = List.copyOf(rescaled);
        rescaled.clear();
        return taken;
    }

    /** Whether derived geometry must be recomputed and republished this frame (implied by {@link #layoutDirty}). */
    public boolean geometryDirty() {
        return geometryDirty || layoutDirty;
    }

    /**
     * Whether only what a node says it is changed since the last publish ({@link PropKey#describes}): the read-models
     * must be republished, with nothing to lay out or resolve first.
     */
    public boolean semanticDirty() {
        return semanticDirty;
    }

    public void clearDirty() {
        layoutDirty = false;
        geometryDirty = false;
        semanticDirty = false;
    }

    /**
     * Force a whole relayout next frame, every node laid out afresh: for a cause no node owns (an asked part registered,
     * whose offsets are drawn from where a layout last recorded each node).
     */
    public void markLayoutDirty() {
        relayoutAll();
        drawDirty = true;
    }

    /**
     * Whether the tree changed since the last {@link #takeDrawDirty}, and clear it. Read once per frame by the
     * host deciding whether to draw; GUI thread only, like everything here.
     */
    public boolean takeDrawDirty() {
        boolean was = drawDirty;
        drawDirty = false;
        return was;
    }

    /**
     * Whether writing {@code value} over {@code old} changes nothing. Equal values change nothing, with one
     * exception: a collection posted again <em>as the same object</em> may have been edited in place since it was
     * last posted, and the reference cannot say whether it was, so it counts as a change. Every other prop value is
     * an immutable record, a boxed primitive, an enum or a string, where equality is the whole story.
     */
    private static boolean unchanged(Object old, Object value) {
        if (old == value) {
            return !(value instanceof java.util.Collection<?> || value instanceof Map<?, ?>);
        }
        return old != null && old.equals(value);
    }

    public void applyAll(List<Mutation> mutations) {
        for (Mutation m : mutations) {
            apply(m);
        }
    }

    /**
     * Apply one mutation, by asking it what it is.
     *
     * <p>Was a switch naming every mutation kind, which put the meaning of an edit in the writer rather than in
     * the edit, and kept {@link Mutation} sealed because the switch would not have had a case for anything else.
     */
    public void apply(Mutation m) {
        m.emitTo(Probe.ON && Probe.tracing(Lane.LAYOUT) ? traced : this);
    }

    /** The sink {@link #apply} hands a mutation while the layout lane is traced: this one, saying what each did. */
    private final Traced traced = new Traced();

    /** The most causes {@link #takeDrawnCauses} names; the rest are counted. */
    public static final int DRAWN_CAUSES = 16;

    // The causes of the edits that changed what is drawn since the last take, each once, in the order first seen; and
    // how many more there were. Kept while the layout lane is traced, by the traced sink. GUI thread only.
    private final long[] drawnCauses = new long[DRAWN_CAUSES];
    private int drawn;
    private int drawnOver;

    private void drew(long cause) {
        if (cause == Cause.NONE) {
            return;
        }
        for (int i = 0; i < drawn; i++) {
            if (drawnCauses[i] == cause) {
                return;
            }
        }
        if (drawn < DRAWN_CAUSES) {
            drawnCauses[drawn++] = cause;
        } else {
            drawnOver++;
        }
    }

    /**
     * The causes of the edits that changed what is drawn since the last call, and clear them: each once, as the probe
     * writes a cause, after a space, at most {@link #DRAWN_CAUSES}, then {@code +<n>} for how many more there were;
     * empty when there were none. A cause is counted again once it has been taken, so an edit left owed by a held draw
     * is named by the draw that shows it. Read by the host as it draws; kept only while the layout lane is traced, so
     * empty otherwise. GUI thread only, like everything here.
     */
    public String takeDrawnCauses() {
        if (drawn == 0) {
            return "";
        }
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < drawn; i++) {
            s.append(' ').append(Cause.format(drawnCauses[i]));
        }
        if (drawnOver > 0) {
            s.append(" +").append(drawnOver);
        }
        drawn = 0;
        drawnOver = 0;
        return s.toString();
    }

    // --- Mutation.Sink: the only place a RetainedNode field is written ------------------------------------

    @Override
    public void create(long id, Map<PropKey, Object> initial) {
        RetainedNode n = new RetainedNode(id);
        initial.forEach(n::set);
        index.put(id, n);
        if (id == rootId) {
            root = n;
        }
        layoutDirty = true;
        drawDirty = true;
    }

    @Override
    public void insert(long parent, long child, int index) {
        RetainedNode p = this.index.get(parent);
        RetainedNode ch = this.index.get(child);
        if (p != null && ch != null) {
            // Detach first. An insert says where the child is *now*, and a node is in exactly one place,
            // so leaving it in its previous parent list would put it in two — laid out twice, drawn
            // twice, with `parent` naming only one of them. No caller can want that, which is why this
            // is a correction rather than a new behaviour to opt into.
            //
            // It is also the whole of what "move a node" needs. Before it, the only way to get a node
            // under a different parent was to remove it and build a new one — and Remove releases the
            // subtree, so that loses the handle, its registrations, and any widget state hanging off it.
            // A reorderable list, a reorderable tab bar and a tree that can be dragged into all needed
            // this one line.
            RetainedNode was = ch.parent;
            if (ch.parent != null) {
                ch.parent.children.remove(ch);
            }
            reshaped(was);
            reshaped(p);
            ch.parent = p;
            if (index < 0 || index >= p.children.size()) {
                p.children.add(ch);
            } else {
                p.children.add(index, ch);
            }
            attached(ch, was, p);
            relayout(was);
            relayout(p);
            relayout(ch);   // its own layout reads its parent (whether it is a Scroller)
        }
        drawDirty = true;
    }

    /**
     * Append {@code children} to {@code parent}, in order: exactly as an insert at the end of each. On a parent that
     * already had children it also says, once in the process, that this added rather than replaced, because
     * {@code Node.children(...)} reads like a setter. A row rebuilt by it shows everything twice, and looks right in any
     * test that builds it only once (Maistro's FN-6).
     */
    @Override
    public void children(long parent, long[] children) {
        RetainedNode p = index.get(parent);
        int had = 0;
        if (p != null) {
            for (RetainedNode c : p.children) {
                if (!c.leaving) {
                    had++;
                }
            }
        }
        for (long child : children) {
            insert(parent, child, Mutation.Insert.END);
        }
        if (had > 0 && p != null) {
            dev.vexelray.diag.Diagnostics.dropped("Node/children-appends",
                    "children(...) replacing what was there",
                    "it appends: " + p.kind().name().toLowerCase(java.util.Locale.ROOT) + " " + p.id + " had " + had + (had == 1 ? " child" : " children")
                            + " and was given " + children.length + " more, so it holds both. To replace its children,"
                            + " call arrange(...), or keyed(...) for a list drawn from data; to add to them, append(...)."
                            + " (ids are ottermate tree's)");
        }
    }

    /**
     * Make {@code children} {@code parent}'s children, in order. A child not named is removed — through the exit
     * motion, like any removal — and one already leaving that is not named keeps its place, after whatever preceded it
     * that is still there, rather than jumping about as its neighbours reorder while it fades. A named node is moved
     * here from wherever it was, which is what lets a {@code LayoutMotion} see a reordered row travel; a named node
     * that was leaving comes back. Changes nothing, and owes no frame, when the order is the one already there.
     */
    @Override
    public void arrange(long parent, long[] children) {
        RetainedNode p = index.get(parent);
        if (p == null) {
            return;
        }
        java.util.Set<RetainedNode> named = new java.util.LinkedHashSet<>();
        for (long id : children) {
            RetainedNode n = index.get(id);
            if (n != null && n != p) {
                named.add(n);   // a repeat names nothing new: a node is in one place
            }
        }
        if (named.stream().noneMatch(n -> n.leaving) && p.children.equals(new ArrayList<>(named))) {
            return;
        }
        for (RetainedNode c : List.copyOf(p.children)) {
            if (!named.contains(c) && !c.leaving) {
                remove(c.id);   // leaves, or goes at once, exactly as Node.remove() would have it
            }
        }
        List<RetainedNode> old = List.copyOf(p.children);   // the named still here, and the leaving
        List<RetainedNode> order = new ArrayList<>(named);
        for (int i = 0; i < old.size(); i++) {
            RetainedNode c = old.get(i);
            if (named.contains(c)) {
                continue;
            }
            int at = 0;
            for (int j = i - 1; j >= 0; j--) {
                int k = order.indexOf(old.get(j));
                if (k >= 0) {
                    at = k + 1;
                    break;
                }
            }
            order.add(at, c);
        }
        Map<RetainedNode, RetainedNode> was = new HashMap<>();
        reshaped(p);
        for (RetainedNode n : named) {
            was.put(n, n.parent);
            reshaped(n.parent);
            if (n.parent != null && n.parent != p) {
                n.parent.children.remove(n);
            }
            n.parent = p;
        }
        p.children.clear();
        p.children.addAll(order);
        for (RetainedNode n : named) {
            RetainedNode from = was.get(n);
            if (from != p || n.leaving) {
                attached(n, from == p ? p : from, p);
            }
            if (from != p) {
                relayout(from);
                relayout(n);
            }
        }
        relayout(p);
        drawDirty = true;
    }

    /**
     * {@code ch} has just been put under {@code p}, having been under {@code was}: report it to the enter motion if
     * that is an arrival. A leaving node put back is one, wherever it was put; a node that had no parent is one when
     * the parent it joins has been laid out, so a subtree built off-screen arrives once, at its top, and nothing in
     * the first frame's tree arrives at all. A move between two parents is not one.
     */
    private void attached(RetainedNode ch, RetainedNode was, RetainedNode p) {
        boolean returning = ch.leaving;
        if (returning) {
            ch.leaving = false;
            ch.hiding = false;
            ch.lifted = false;   // back in the flow, wherever it was put
        }
        if (was == null) {
            departed.remove(ch);
        }
        // Into a container that owns its children's motion nothing arrives (PropKey.OWN_CHILD_MOTION).
        if (returning || (was == null && p.layoutCtx != null && !p.ownsChildMotion())) {
            enters.entered(ch);
            if (!returning) {
                gainedArrival.add(p);
                arrivedNow.add(ch);
            }
            // A walk is owed only when presence will be anything but 1: an arrival under EnterMotion.NONE is already
            // fully present, and walking the whole tree to write that again costs O(n) per added node. A node coming
            // back from leaving is drawn below 1, so it is owed one whatever the enter motion.
            if (returning || enters != EnterMotion.NONE) {
                presenceDirty = true;
            }
        }
    }

    /** Whether {@code n} and everything above it are visible: whether it is on screen to be seen at all. */
    private static boolean shown(RetainedNode n) {
        for (RetainedNode a = n; a != null; a = a.parent) {
            if (!a.visible()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void remove(long id) {
        RetainedNode n = index.get(id);
        if (n != null) {
            reshaped(n.parent);   // whether it fades or goes, what its parent holds has changed
            // Offered to the exit motion first, if it is on screen to be seen going: one that takes it keeps it in
            // place, drawn leaving, until the frame detaches it (depart). A second remove of a leaving node is "now".
            // A child of a container that owns its children's motion is not offered (PropKey.OWN_CHILD_MOTION). Nor
            // is a node already faded to nothing by the application's own hand: it has gone, and holding its place for one more
            // fade is a dead pause before its neighbours close up (the Scheduler's Motion.leave, under Presence). Nor is
            // one inside something hidden: nobody sees it go, and a panel rebuilt while hidden (a context menu between
            // openings) would otherwise show its last contents fading out, lifted at a stale place, over the new.
            if (n.hiding) {
                n.hiding = false;   // removed while it was being hidden: the fade goes on, and ends in a removal
                return;
            }
            if (!n.leaving && n.parent != null && n.layoutCtx != null && shown(n) && !n.parent.ownsChildMotion()
                    && n.opacity() > 0f && exits.leave(n)) {
                n.leaving = true;
                beganLeaving.add(n);
                presenceDirty = true;
                drawDirty = true;
                return;
            }
            if (n.parent != null) {
                relayout(n.parent);
                n.parent.children.remove(n);
            } else {
                departed.remove(n);
            }
            removeSubtree(n);
        }
        drawDirty = true;
    }

    @Override
    public void setProp(long id, PropKey key, Object value) {
        RetainedNode n = index.get(id);
        if (n != null) {
            // The change itself is what says a frame is owed, so a write that changes nothing says nothing: no
            // relayout, no draw. Before this, setting a colour to the colour it already was cost a frame.
            Object before = n.raw(key);
            if (key == PropKey.VISIBLE && shownOrHidden(n, !Boolean.FALSE.equals(value))) {
                return;
            }
            if (unchanged(before, value)) {
                return;
            }
            if (key == PropKey.POINTER_STATE) {
                // The framework shading a clickable node: its role colours change, and fade as any colour does.
                Theme in = n.theme(theme);
                Color bg = n.background(in);
                Color border = n.borderColor(in);
                n.set(key, value);
                drawDirty = true;
                if (!n.paintCuts()) {
                    report(id, PaintMotion.Channel.BACKGROUND, bg, n.background(in));
                    report(id, PaintMotion.Channel.BORDER, border, n.borderColor(in));
                }
                return;
            }
            if (key == PropKey.TEXT) {
                retexted(n);
            } else if (key == PropKey.IMAGE_REGION) {
                // Written just before the image it goes with (Node.image), so remember which image it was for.
                n.regionOfImage = (dev.vexelray.gui.core.ImageRegion) before;
                n.regionOfImageFor = n.image();
            } else if (key == PropKey.IMAGE) {
                reimaged(n, (dev.vexelray.target.ImageHandle) before);
            }
            if (key == PropKey.THEME) {
                rescoped(n, value);
                return;
            }
            if (key == PropKey.OPACITY && n.opacityDrain != drain) {
                n.opacityDrain = drain;
                n.opacityBefore = n.opacity();   // as last drawn, whatever this drain writes over it
            }
            n.set(key, value);
            drawDirty = true;
            if (n.parent != null && n.parent.ownsChildMotion() && ownMotion(n, key, value)) {
                // The container's own motion going on, not an edit: what is around it still fades as it was drawn.
            } else if (key == PropKey.VISIBLE) {
                reshaped(n.parent);   // shown or hidden at once: the parent's content changed, not this node
            } else if (key.reshapes() && !firstIcon(key, before)) {
                reshaped(n);
            }
            // A paint is reported as the colours it is in the theme it is drawn in (the tree's, or the one a subtree it is
            // under was put in): a hover from ACTION to ACTION-at-HOVER is a change of colour, and a write of another role
            // that happens to resolve the same is not.
            if (before instanceof Paint from && value instanceof Paint to && !n.paintCuts()) {
                Theme in = n.theme(theme);
                if (key == PropKey.BACKGROUND) {
                    report(id, PaintMotion.Channel.BACKGROUND, from.in(in), to.in(in));
                } else if (key == PropKey.BORDER_COLOR) {
                    report(id, PaintMotion.Channel.BORDER, from.in(in), to.in(in));
                } else if (key == PropKey.TEXT_COLOR) {
                    report(id, PaintMotion.Channel.TEXT, from.in(in), to.in(in));
                }
            }
            // An opacity is a look like a colour, and fades like one: as white at that alpha (Channel.OPACITY). Only
            // on screen, so a node built at an opacity is drawn there from its first frame. Not under a container that
            // owns its children's motion: their opacity is its transition (Tabs dissolving its pages frame by frame),
            // and a fade started under its first writes drew the arriving page at the opacity it last ended on.
            if (key == PropKey.OPACITY && n.layoutCtx != null && !n.paintCuts()
                    && (n.parent == null || !n.parent.ownsChildMotion())) {
                report(id, PaintMotion.Channel.OPACITY, alpha(before), alpha(value));
            }
            // An icon recoloured is a new field with another tint: its tint is its ink, and fades as a text colour does.
            if (key == PropKey.FIELD && before instanceof dev.vexelray.gui.core.ImageField was
                    && value instanceof dev.vexelray.gui.core.ImageField now && !n.paintCuts()) {
                report(id, PaintMotion.Channel.TEXT, was.tint().in(n.theme(theme)), now.tint().in(n.theme(theme)));
            }
            // An icon drawn as SDG likewise: its tint, the colour of its paints in the tint role.
            if (key == PropKey.SDG && before instanceof dev.vexelray.gui.core.ImageSdg was
                    && value instanceof dev.vexelray.gui.core.ImageSdg now && was.tint() != null && now.tint() != null
                    && !n.paintCuts()) {
                report(id, PaintMotion.Channel.TEXT, was.tint().in(n.theme(theme)), now.tint().in(n.theme(theme)));
            }
            if (key.resolvedOnNode()) {
                rescaled.add(n);
            }
            if (key.affectsLayout(before, value)) {
                relayout(n);
                if (!key.layoutOwn()) {
                    relayout(n.parent);   // the parent reads it itself, not only through the node's measured size
                }
                if (key.layoutOfChildren()) {
                    for (RetainedNode c : n.children) {
                        relayout(c);   // each child's own layout reads it
                    }
                }
            } else if (key.geometryAffecting()) {
                geometryDirty = true;
            } else if (key.describes()) {
                semanticDirty = true;
            }
        }
    }

    @Override
    public void setText(long id, String text) {
        RetainedNode n = index.get(id);
        if (n != null) {
            if (unchanged(n.raw(PropKey.TEXT), text)) {
                return;
            }
            retexted(n);
            n.set(PropKey.TEXT, text);
            reshaped(n);
            relayout(n);   // its parent sees it only through its measured size (PropKey.layoutOwn)
            drawDirty = true;
        }
    }

    /**
     * {@code n}'s words are about to be replaced: keep the ones drawn now, where they were laid out, and tell the paint
     * motion that the new ones are coming up over them ({@code Channel.REPLACED}), so the renderer crossfades the two.
     * Only a label on screen: not a field (each keystroke is the user's own, and must show at once), not a node whose
     * look is data, not one never laid out. Words replaced again before the last ones were all the way up are a
     * readout being driven (a counter, a meter, a held arrow key), and are followed: drawn new at once ({@link #followed}).
     */
    private void retexted(RetainedNode n) {
        if (followed(n)) {
            return;
        }
        n.wordsBefore = null;
        n.metricsBefore = null;
        if (n.layoutCtx == null || n.editable() || n.paintCuts() || !shown(n)) {
            return;
        }
        n.wordsBefore = n.drawnText();
        n.metricsBefore = n.textMetrics;
        n.wordsBeforeX = n.layoutX;
        n.wordsBeforeY = n.layoutY;
        replacing(n);
    }

    /**
     * {@code n}'s image is about to be replaced, {@code before} being the one it had (null for none): keep it, with the
     * part of it that was sampled, so the renderer fades it out under the new one. The image stays named while it fades,
     * so a texture released at once is not closed under it ({@code GuiApp.release}). The same rules as for words: on
     * screen, not a node whose look is data, and an image replaced again while it crossfades is followed.
     */
    private void reimaged(RetainedNode n, dev.vexelray.target.ImageHandle before) {
        if (followed(n)) {
            return;
        }
        n.imageBefore = null;
        n.regionBefore = null;
        if (n.layoutCtx == null || n.paintCuts() || !shown(n) || n.w <= 0f || n.h <= 0f) {
            return;
        }
        n.imageBefore = before;
        n.regionBefore = before != null && n.regionOfImageFor == before ? n.regionOfImage : n.imageRegion();
        n.scalingBefore = n.imageScaling();
        n.imageReplaced = true;
        replacing(n);
    }

    /**
     * Whether {@code n} is replaced again while what it showed before is still fading: then what it shows is being
     * driven by a clock of its own, faster than a crossfade, and a crossfade begun at each step would never arrive and
     * would ghost. So it lets go of what it was fading and is drawn as it is, as the paint motion follows a colour
     * written on every frame. The next replacement after it has come to rest crossfades again.
     */
    private boolean followed(RetainedNode n) {
        if (!n.replacing) {
            return false;
        }
        repaints.repainted(n.id, PaintMotion.Channel.REPLACED, PaintMotion.ALL_OF_IT, PaintMotion.ALL_OF_IT);
        n.replacing = false;
        n.wordsBefore = null;
        n.metricsBefore = null;
        n.imageBefore = null;
        n.regionBefore = null;
        n.scalingBefore = null;
        n.imageReplaced = false;
        replaced.remove(n);
        drawDirty = true;
        return true;
    }

    /** Tell the paint motion that what {@code n} shows is coming up over what it showed, and hold it until it has. */
    private void replacing(RetainedNode n) {
        n.replacing = true;
        replaced.add(n);
        // From nothing every time, not from where a crossfade still under way got to: what is new has not been seen
        // at all. Told "at rest at nothing" first, which a fading source takes as letting go of what was running.
        repaints.repainted(n.id, PaintMotion.Channel.REPLACED, PaintMotion.NONE_OF_IT, PaintMotion.NONE_OF_IT);
        repaints.repainted(n.id, PaintMotion.Channel.REPLACED, PaintMotion.NONE_OF_IT, PaintMotion.ALL_OF_IT);
    }

    /** Nodes drawing what they showed before under what they show now ({@link #replacing}). GUI thread. */
    private final java.util.Set<RetainedNode> replaced =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Let go of what each node showed before, once what it shows now is all the way up, or the node has left the tree:
     * the old words and the old image are then drawn no more, and an image released while it faded can be closed. GUI
     * thread, once per frame, after the paint motion has been asked for the frame.
     */
    public void settleReplaced() {
        if (replaced.isEmpty()) {
            return;
        }
        for (java.util.Iterator<RetainedNode> it = replaced.iterator(); it.hasNext(); ) {
            RetainedNode n = it.next();
            boolean up = repaints.drawn(n.id, PaintMotion.Channel.REPLACED, PaintMotion.ALL_OF_IT).a() >= 1f;
            if (index.get(n.id) == n && !up) {
                continue;
            }
            n.replacing = false;
            n.wordsBefore = null;
            n.metricsBefore = null;
            n.imageBefore = null;
            n.regionBefore = null;
            n.scalingBefore = null;
            n.imageReplaced = false;
            it.remove();
            drawDirty = true;
        }
    }

    @Override
    public void scrollToEdge(long id) {
        RetainedNode n = index.get(id);
        // Attachment alone is the whole edit: the layout pins a locked container offset to its edge on
        // every pass while attached, so the next one puts it there. Writing the offset here as well would
        // be guessing at a content height that has not been measured yet.
        if (n != null && n.scrollLock() != dev.vexelray.gui.core.layout.LayoutEnums.ScrollLock.NONE) {
            n.scrollAttached = true;
            relayout(n);
            drawDirty = true;
        }
    }

    @Override
    public void scrollTo(long id, float x, float y) {
        RetainedNode n = index.get(id);
        if (n == null) {
            return;
        }
        // Written as asked; the frame clamps it to what the content allows, against the content measured by the
        // latest layout, this frame's if it lays out. A NaN axis was not asked about, and stays.
        if (!Float.isNaN(x)) {
            n.scrollX = Math.max(0f, x);
        }
        if (!Float.isNaN(y)) {
            n.scrollY = Math.max(0f, y);
        }
        // An offset chosen by the application is a position away from a locked edge, and the lock would otherwise
        // pin it straight back. Put at the edge, the next scroll re-attaches it as the user's own would. The lock is
        // vertical, so only a vertical offset detaches it.
        if (!Float.isNaN(y)) {
            n.scrollAttached = false;
        }
        scrolled(n);   // a shift, not a layout: the frame clamps it as a layout would (incremental-layout.md §S1)
    }

    @Override
    public void reveal(long id) {
        RetainedNode n = index.get(id);
        // Recorded, not answered: where the node is has not been decided yet this frame. The frame reads
        // these back after it lays out (Gui.frame), which is the first moment the question has an answer.
        if (n != null) {
            reveals.add(n);
        }
    }

    /**
     * Every node now resolves against {@code next}. Nothing is written to a node — a paint is the same paint in any
     * theme — but every colour that comes out differently is reported as if it had been, so a source that fades a
     * hover fades the whole tree from one look to the other. Text that never stated a colour is drawn in the
     * theme's ink, and is reported as that.
     */
    @Override
    public void retheme(Theme next) {
        Theme asked = next == null ? Theme.DARK : next;
        if (themeGate != null && !asked.equals(theme) && !themeGate.test(asked)) {
            // Its code is not built yet: held, and nothing else changes until the host admits it (Seams.themeGate).
            heldTheme = asked;
            return;
        }
        heldTheme = null;
        Theme was = theme;
        theme = asked;
        if (was.equals(theme)) {
            return;
        }
        before = was;
        drawDirty = true;
        // And laid out again: a theme decides lengths as well as colours (its shape, density and type), and every token
        // in the tree reads the new one. Once per swap; a swap that changes no length lays out to the same places.
        relayoutAll();
        // The named colours no node's channel holds (spans, picture marks, tints) fade on one amount for the whole
        // tree, from the look before to this one. Let go first, so a swap made while one was fading starts from none.
        repaints.repainted(PaintMotion.TREE, PaintMotion.Channel.THEME, PaintMotion.NONE_OF_IT, PaintMotion.NONE_OF_IT);
        repaints.repainted(PaintMotion.TREE, PaintMotion.Channel.THEME, PaintMotion.NONE_OF_IT,
                PaintMotion.ALL_OF_IT);
        // Each node in the theme it is in, before and after: the tree's, or what a subtree it is under derives from it.
        for (RetainedNode n : index.values()) {
            repainted(n, n.theme(was), n.theme(theme));
        }
        for (Runnable listener : themeListeners) {
            listener.run();
        }
    }

    /** What decides whether a swap lands now or is held for its code; null lands every swap ({@code Seams.themeGate}). */
    private java.util.function.Predicate<Theme> themeGate;
    /** The swap held for its code, or null. */
    private Theme heldTheme;

    /** See {@code Seams.themeGate}. */
    public void themeGate(java.util.function.Predicate<Theme> ready) {
        this.themeGate = ready;
    }

    /** The swap asked for and held for its code; null for none. */
    public Theme heldTheme() {
        return heldTheme;
    }

    /** The theme the tree is drawn in: the last one {@link #retheme} applied, {@link Theme#DARK} before any. */
    public Theme theme() {
        return theme;
    }

    /**
     * The theme the tree was in before the last swap, which named colours fade from ({@code Channel.THEME}); null
     * before any swap.
     */
    public Theme themeBefore() {
        return before;
    }

    /**
     * Run {@code listener} in the frame each swap lands in, on the GUI thread, after every node has been reported:
     * for a widget that keeps something it worked out from the theme. What {@code Seams.onTheme} reaches.
     */
    public void onTheme(Runnable listener) {
        themeListeners.add(java.util.Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Hiding and showing go as removing and adding do: a node on screen hidden is offered to the exit motion, keeps its
     * place while it fades, and is hidden for real when it has gone ({@link #depart}); one shown is an arrival. A node
     * hidden while it was still going comes back up from where it got to. Answers whether it handled the write, which
     * is then not applied as it stands. Not offered, as for a removal or an append: a node hidden that was never laid
     * out, one under something hidden, one hidden already at no opacity, or the child of a container that owns its
     * children's motion.
     */
    private boolean shownOrHidden(RetainedNode n, boolean show) {
        if (n.hiding) {
            if (show) {
                // Put back before it had gone: still visible underneath, so it only stops leaving, back in the flow if it
                // was swapped out.
                reshaped(n.parent);
                n.hiding = false;
                n.leaving = false;
                if (n.lifted) {
                    n.lifted = false;
                    relayout(n);
                    relayout(n.parent);   // back in the flow
                }
                enters.entered(n);
                presenceDirty = true;
                drawDirty = true;
            }
            return true;   // a second hide while hiding is the same hide
        }
        if (n.parent == null || n.parent.ownsChildMotion() || n.leaving || n.paintCuts()) {
            return false;   // its look is the application's to time, showing and hiding included
        }
        if (!show) {
            if (n.layoutCtx != null && n.visible() && shown(n.parent) && n.opacity() > 0f && exits.leave(n)) {
                n.hiding = true;
                n.leaving = true;
                beganLeaving.add(n);   // and lifted, if what is shown beside it is put in its place (liftReplaced)
                presenceDirty = true;
                drawDirty = true;
                return true;
            }
            return false;
        }
        // Shown is an arrival as an append is: into a parent on screen, though the node itself, built hidden, may never
        // have been laid out.
        if (!n.visible() && n.parent.layoutCtx != null && shown(n.parent)) {
            n.set(PropKey.VISIBLE, Boolean.TRUE);
            reshaped(n.parent);
            relayout(n);
            relayout(n.parent);
            drawDirty = true;
            if (enters != EnterMotion.NONE) {
                enters.entered(n);
                gainedArrival.add(n.parent);
                arrivedNow.add(n);
                presenceDirty = true;
            }
            return true;
        }
        return false;
    }

    /** An {@link PropKey#OPACITY} value as the paint motion is told it: white at that alpha, 1 when none was set. */
    private static Color alpha(Object opacity) {
        return PaintMotion.amount(opacity instanceof Float f ? f : 1f);
    }

    /** Tell the paint motion source, for a change from one colour to another that is a change. */
    private void report(long id, PaintMotion.Channel channel, Color from, Color to) {
        if (from != null && to != null && !PaintMotion.same(from, to)) {
            repaints.repainted(id, channel, from, to);
        }
    }

    /**
     * Report {@code n}'s colours as they change from theme {@code was} to theme {@code now}, without writing anything:
     * its fill, its border, and its text — the theme's ink for text that never stated a colour. What a swap is to
     * every node, and a subtree put in another theme to each node in it.
     */
    private void repainted(RetainedNode n, Theme was, Theme now) {
        if (was == now) {
            return;
        }
        Paint bg = n.background();
        if (bg != null) {
            report(n.id, PaintMotion.Channel.BACKGROUND, bg.in(was), bg.in(now));
        }
        Paint border = n.borderColor();
        if (border != null) {
            report(n.id, PaintMotion.Channel.BORDER, border.in(was), border.in(now));
        }
        Paint ink = n.textColor() != null ? n.textColor() : n.textString() != null ? Role.INK : null;
        if (ink != null) {
            report(n.id, PaintMotion.Channel.TEXT, ink.in(was), ink.in(now));
        }
    }

    /**
     * {@code n}'s subtree put in another theme ({@link PropKey#THEME}): laid out again, since a theme decides lengths,
     * and every colour in it that comes out differently reported, so a part of the window that changes look fades as a
     * whole window does on a swap. The themes before are worked out before the write and the ones after it, each node
     * in the one it is in.
     */
    private void rescoped(RetainedNode n, Object scope) {
        Theme above = n.parent == null ? theme : n.parent.theme(theme);
        java.util.Map<RetainedNode, Theme> was = new java.util.IdentityHashMap<>();
        themes(n, n.themeIn(above), was);
        n.set(PropKey.THEME, scope);
        java.util.Map<RetainedNode, Theme> now = new java.util.IdentityHashMap<>();
        themes(n, n.themeIn(above), now);
        for (java.util.Map.Entry<RetainedNode, Theme> e : now.entrySet()) {
            repainted(e.getKey(), was.get(e.getKey()), e.getValue());
        }
        relayout(n);
        relayout(n.parent);   // a theme decides the node's own lengths, which its parent places
        drawDirty = true;
    }

    /** The theme each node of {@code n}'s subtree is in, {@code n} being in {@code in}. */
    private static void themes(RetainedNode n, Theme in, java.util.Map<RetainedNode, Theme> into) {
        into.put(n, in);
        for (RetainedNode c : n.children) {
            themes(c, c.themeIn(in), into);
        }
    }

    /**
     * This reconciler, with a row for every edit: what it was, and what it did to the frame. One row per sink call,
     * so a {@link Mutation.Batch} is reported edit by edit.
     *
     * <p>What an edit did is read off the dirty flags. They are cleared before it, read after it and put back as they
     * were, so each edit is judged on its own even when an earlier one this frame already set them: a frame that
     * lays out once may have had one edit that asked for it and twenty that would not have. The outcome is the
     * strongest flag set ({@code layout}, {@code geometry}, {@code draw}); a reveal is {@code queued}, being answered
     * after the layout; an edit naming a node not in the tree is {@code missing}; anything else is {@code unchanged},
     * which is nearly always a write of the value already there. The outcome is in the row's kind, so the rollup
     * counts each, and the detail names the edit. Text is reported by its length, never its content.
     */
    private final class Traced implements Mutation.Sink {

        private static final long NONE = Long.MIN_VALUE;

        private boolean wasLayout;
        private boolean wasGeometry;
        private boolean wasDraw;
        private int wasReveals;
        private boolean present;

        private void begin(long target) {
            wasLayout = layoutDirty;
            wasGeometry = geometryDirty;
            wasDraw = drawDirty;
            wasReveals = reveals.size();
            present = target == NONE || index.containsKey(target);
            layoutDirty = false;
            geometryDirty = false;
            drawDirty = false;
        }

        private void end(String detail) {
            String outcome = layoutDirty ? "mutation layout"
                    : geometryDirty ? "mutation geometry"
                    : drawDirty ? "mutation draw"
                    : reveals.size() > wasReveals ? "mutation queued"
                    : !present ? "mutation missing"
                    : "mutation unchanged";
            if (layoutDirty || geometryDirty || drawDirty) {
                drew(Cause.current());
            }
            layoutDirty |= wasLayout;
            geometryDirty |= wasGeometry;
            drawDirty |= wasDraw;
            Probe.mark(Lane.LAYOUT, outcome, detail);
        }

        @Override
        public void create(long id, Map<PropKey, Object> initial) {
            begin(NONE);
            try {
                Reconciler.this.create(id, initial);
            } finally {
                end("Create node=" + id + " props=" + initial.size());
            }
        }

        @Override
        public void insert(long parent, long child, int at) {
            begin(parent);
            present &= index.containsKey(child);
            try {
                Reconciler.this.insert(parent, child, at);
            } finally {
                end("Insert node=" + parent + " child=" + child + " at=" + at);
            }
        }

        @Override
        public void remove(long id) {
            begin(id);
            try {
                Reconciler.this.remove(id);
            } finally {
                end("Remove node=" + id);
            }
        }

        @Override
        public void arrange(long parent, long[] children) {
            begin(parent);
            try {
                Reconciler.this.arrange(parent, children);
            } finally {
                end("Arrange node=" + parent + " children=" + children.length);
            }
        }

        @Override
        public void children(long parent, long[] children) {
            begin(parent);
            try {
                Reconciler.this.children(parent, children);
            } finally {
                end("Children node=" + parent + " children=" + children.length);
            }
        }

        @Override
        public void setProp(long id, PropKey key, Object value) {
            begin(id);
            try {
                Reconciler.this.setProp(id, key, value);
            } finally {
                // A flag, a number or a choice says itself in a word; anything bigger (a paint, a length, a
                // picture) is named by its key alone.
                boolean small = value instanceof Boolean || value instanceof Number || value instanceof Enum<?>;
                end("SetProp node=" + id + " " + key + (small ? "=" + value : value == null ? "=null" : ""));
            }
        }

        @Override
        public void setText(long id, String text) {
            begin(id);
            try {
                Reconciler.this.setText(id, text);
            } finally {
                end("SetText node=" + id + " chars=" + (text == null ? 0 : text.length()));
            }
        }

        @Override
        public void scrollToEdge(long id) {
            begin(id);
            try {
                Reconciler.this.scrollToEdge(id);
            } finally {
                end("ScrollToEdge node=" + id);
            }
        }

        @Override
        public void scrollTo(long id, float x, float y) {
            begin(id);
            try {
                Reconciler.this.scrollTo(id, x, y);
            } finally {
                end("ScrollTo node=" + id);
            }
        }

        @Override
        public void reveal(long id) {
            begin(id);
            try {
                Reconciler.this.reveal(id);
            } finally {
                end("Reveal node=" + id);
            }
        }

        @Override
        public void retheme(Theme next) {
            begin(NONE);
            try {
                Reconciler.this.retheme(next);
            } finally {
                end("Retheme");
            }
        }
    }

    /** Drop {@code n} and everything under it from the index, announcing each id as it goes. */
    private void removeSubtree(RetainedNode n) {
        index.remove(n.id);
        n.parent = null;
        for (RetainedNode c : n.children) {
            removeSubtree(c);
        }
        exits.left(n);
        onRemoved.accept(n.id);   // after the descendants, so a listener sees children released before parents
    }
}
