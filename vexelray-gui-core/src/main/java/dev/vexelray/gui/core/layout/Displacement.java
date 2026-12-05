package dev.vexelray.gui.core.layout;

import dev.vexelray.gui.core.model.RetainedNode;

/**
 * The two tree walks that turn a {@link LayoutMotion}'s per-node displacements into drawn positions.
 *
 * <p>Kept apart from {@link dev.vexelray.gui.core.Gui} because the ordering they encode is the whole of the
 * feature and is worth testing without a frame around it: {@link #settle} must run while the rects are the ones
 * layout just wrote, and {@link #displace} must be able to run on a frame where layout did not run at all and
 * still produce the same answer. The second property is the one that keeps a transition from drifting, and it
 * is not observable from a single frame.
 *
 * <p>{@link #present} is the third walk, the same stage's answer for nodes arriving and leaving rather than moving
 * ({@link EnterMotion}, {@link ExitMotion}): how much of each node is drawn, rebuilt from the sources every frame.
 */
public final class Displacement {

    private Displacement() {
    }

    /**
     * Record where layout has put every node, reporting each one that moved to {@code motion}.
     *
     * <p>Call once per layout pass, after the compute phase, while {@link RetainedNode#x} still holds the
     * settled position. A node seen for the first time is recorded silently: it did not move, it arrived, and
     * telling a motion source it travelled from wherever the fields happened to be zeroed would have every new
     * row fly in from the top-left corner.
     *
     * <p><b>A node moves when it moves within its parent, and not otherwise.</b> Positions here are absolute, so
     * a great many things change one without being a move of it: the parent moved and took it along, an
     * ancestor scrolled, the window was resized. Reporting those is wrong twice over.
     *
     * <ul>
     *   <li><b>It double-counts.</b> {@link #displace} inherits a displacement down the subtree, so a child whose
     *       parent is lagging is <em>already</em> being carried. Give the child its own lag for the same
     *       distance and it travels twice as far as it should, arriving from somewhere it never was. That is
     *       visible the moment a whole page is enrolled rather than one list: the deeper a control sits, the
     *       further it overshoots, so a button inside a row inside a card swings while the paragraph beside it
     *       looks right.</li>
     *   <li><b>It tears.</b> A scroll of ten pixels arrives as every descendant having moved ten pixels, so an
     *       enrolled subtree lags behind the scroll it is inside of — and since only enrolled nodes lag, the
     *       view splits into a moving half and a still one.</li>
     * </ul>
     *
     * <p>So the walk carries how far each node's <em>content origin</em> has shifted since it was last recorded
     * — its own absolute shift, less any scrolling it did — and a node is reported as having moved only by the
     * part that is not accounted for by that. A row dragged to a new slot in a list the user is also scrolling
     * reports the drag and not the scroll; a row sitting still in a card that slid reports nothing at all, and
     * is carried by the card exactly once.
     *
     * <p>A node seen for the first time is recorded silently: it did not move, it arrived, and telling a motion
     * source it travelled from wherever the fields happened to be zeroed would have every new row fly in from
     * the top-left corner.
     */
    public static void settle(RetainedNode node, LayoutMotion motion) {
        settle(node, motion, NO_FRAME, 0f, 0f);
    }

    /** No frame number: every pass is judged on its own, and nothing is taken for continuous. */
    private static final long NO_FRAME = Long.MIN_VALUE;

    /**
     * How many frames running a node may be moved and still be reported. The first two moves of a run are chased, so a
     * drag or a growing sibling starts as smoothly as anything else; from the third the node is being moved
     * continuously and is followed instead.
     */
    static final int CHASED_FRAMES = 2;

    /**
     * Whether {@code node} is being moved or resized on every frame, up to frame {@code frame} (the last one
     * {@link #settle(RetainedNode, LayoutMotion, long)} was given): followed, by the rule there. Something an
     * application drives frame by frame is timed by its own clock, its ending included, so the framework adds no
     * motion of its own to it, and that includes a fade as it is hidden or removed (Reconciler.goesAtOnce). A frame
     * with no layout between the last move and now is allowed for.
     */
    public static boolean followed(RetainedNode node, long frame) {
        return node.moveStreak > CHASED_FRAMES && node.movedFrame >= frame - 1;
    }

    /**
     * {@link #settle(RetainedNode, LayoutMotion)} on frame {@code frame} of a loop that numbers its frames one apart.
     *
     * <p><b>A node moved on every frame is followed, not chased.</b> A pointer dragging a split, a ramp growing a tree's
     * subtree, a column being resized: each moves something by a little on every frame, and the motion is already
     * smooth because its own clock makes it so. A transition chasing each step would put a second clock on the same
     * position and leave the node trailing behind the hand that moves it, which is the one thing a drag must never
     * do. So a node moved on more than {@link #CHASED_FRAMES} frames running is recorded and not reported: it is drawn
     * where layout puts it, less whatever lag it was already carrying, which keeps decaying. A move on a frame after a
     * frame with none starts a new run, so two clicks a moment apart each animate.
     */
    public static void settle(RetainedNode node, LayoutMotion motion, long frame) {
        settle(node, motion, frame, 0f, 0f);
    }

    /**
     * @param carriedX how far this node has been carried by its ancestors since it was last recorded — their
     *                 movement and their scrolling together, which is exactly the part of any change in its
     *                 absolute position that is not a move of its own
     */
    private static void settle(RetainedNode node, LayoutMotion motion, long frame, float carriedX, float carriedY) {
        // A hidden node is not laid out, so what it last recorded goes stale while it is away. Shown again, it has
        // not moved from there; it has appeared (MainFrame's settings: a page's controls, hidden at a tab switch,
        // slid in from where they stood two pages ago). So it forgets, and is recorded afresh when next seen.
        if (!node.visible()) {
            node.layoutRectKnown = false;
            return;
        }
        // Where the node would be now if it had merely been carried. Comparing against this rather than against
        // the recorded position is the whole of it, and reporting `from` in the same frame is what keeps a
        // genuine move that happens *while* the node is being carried reporting its true distance.
        float fromX = node.layoutX + carriedX;
        float fromY = node.layoutY + carriedY;
        boolean moved = node.layoutRectKnown && (node.x != fromX || node.y != fromY);
        // A size is its own: nothing carries it, so it is compared with the recorded one directly.
        boolean resized = node.layoutRectKnown && (node.w != node.layoutW || node.h != node.layoutH);
        if (moved || resized) {
            boolean continuous = false;
            if (frame != NO_FRAME) {
                node.moveStreak = node.movedFrame == frame - 1 ? node.moveStreak + 1 : 1;
                node.movedFrame = frame;
                continuous = node.moveStreak > CHASED_FRAMES;
            }
            // A child of a container that owns its children's motion (PropKey.OWN_CHILD_MOTION) is recorded,
            // not reported. Its subtree is still carried by the shift exactly once, below, as for any other node.
            if (!continuous && (node.parent == null || !node.parent.ownsChildMotion())) {
                if (moved) {
                    motion.moved(node, fromX, fromY, node.x, node.y);
                }
                if (resized) {
                    motion.resized(node, node.layoutW, node.layoutH, node.w, node.h);
                }
            }
        }

        // What this node's children have been carried by: everything that moved this node's box, less any
        // scrolling it did itself — a child is placed at baseX - scrollX, so an offset that grew by ten carried
        // every descendant ten pixels the other way. Read before the record is overwritten, and accumulated
        // down the tree because both effects nest.
        float childCarriedX = node.layoutRectKnown
                ? (node.x - node.layoutX) - (node.scrollX - node.layoutScrollX) : 0f;
        float childCarriedY = node.layoutRectKnown
                ? (node.y - node.layoutY) - (node.scrollY - node.layoutScrollY) : 0f;

        node.layoutX = node.x;
        node.layoutY = node.y;
        node.layoutViewX = node.viewX;
        node.layoutViewY = node.viewY;
        node.layoutScrollX = node.scrollX;
        node.layoutScrollY = node.scrollY;
        node.layoutW = node.w;
        node.layoutH = node.h;
        node.layoutViewW = node.viewW;
        node.layoutViewH = node.viewH;
        boolean appeared = !node.layoutRectKnown;
        node.layoutRectKnown = true;

        for (RetainedNode child : node.children) {
            // Everything under a node that has just appeared appears with it: its records are as stale as the
            // node's own was (it was hidden, or it is new), and none of it travelled from there.
            if (appeared) {
                child.layoutRectKnown = false;
            }
            settle(child, motion, frame, childCarriedX, childCarriedY);
        }
    }

    /**
     * Put every shown node back where layout last put it, as {@link #settle} recorded it: undo {@link #displace}. What an
     * incremental layout needs first on a tree whose rects are drawn ones (docs/plans/incremental-layout.md §S4): a
     * subtree it skips keeps the rects it has, and settle would record a drawn position as a laid-out one. A node with
     * no record was never displaced, so it is where layout put it already.
     */
    public static void undisplace(RetainedNode node) {
        if (!node.visible()) {
            return;   // not laid out, not displaced: what it holds is stale either way, and no pass reads it
        }
        if (node.layoutRectKnown) {
            node.x = node.layoutX;
            node.y = node.layoutY;
            node.w = node.layoutW;
            node.h = node.layoutH;
            node.viewX = node.layoutViewX;
            node.viewY = node.layoutViewY;
            node.viewW = node.layoutViewW;
            node.viewH = node.layoutViewH;
        }
        for (RetainedNode child : node.children) {
            undisplace(child);
        }
    }

    /**
     * Draw every node at its settled position plus the displacement it and its ancestors are carrying, and
     * report whether anything is still short of where it belongs.
     *
     * <p>Absolute rather than incremental: each node's position is rebuilt from the recorded one every frame, so
     * running this twice on one frame, or on a frame with no layout pass, yields the same tree. That is what
     * makes it safe to call unconditionally.
     *
     * @return whether any node was displaced, i.e. whether the tree is still in motion and a further frame is
     *         owed
     */
    public static boolean displace(RetainedNode node, LayoutMotion motion) {
        return displace(node, motion, 0f, 0f);
    }

    private static boolean displace(RetainedNode node, LayoutMotion motion, float ax, float ay) {
        if (!node.layoutRectKnown) {
            // Laid out but never settled: there is no recorded position to displace from, and inventing one
            // would move the node to wherever the uninitialised fields point. Leave it where layout put it.
            return displaceChildren(node, motion, ax, ay);
        }
        // The motion's displacement and an asked half's offset (Drawn) together, inherited together. Only the first is
        // motion: an offset is where its part wants the node for now, and owes no further frame on its own.
        float mx = motion.displacementX(node);
        float my = motion.displacementY(node);
        float dx = ax + mx + node.drawnX;
        float dy = ay + my + node.drawnY;
        node.x = node.layoutX + dx;
        node.y = node.layoutY + dy;
        node.viewX = node.layoutViewX + dx;
        node.viewY = node.layoutViewY + dy;
        // The size, from the recorded one, and the content viewport with it. Not inherited: a child's size is its own.
        float dw = motion.displacementW(node);
        float dh = motion.displacementH(node);
        node.w = node.layoutW + dw;
        node.h = node.layoutH + dh;
        node.viewW = Math.max(0f, node.layoutViewW + dw);
        node.viewH = Math.max(0f, node.layoutViewH + dh);
        // Its own motion only: an ancestor's has already said so for its subtree.
        boolean moving = mx != 0f || my != 0f || dw != 0f || dh != 0f;
        return displaceChildren(node, motion, dx, dy) || moving;
    }

    /**
     * Write how much of every node is drawn, from {@code enter} for a node in the tree and {@code exit} for one
     * leaving it, collecting into {@code gone} each leaving node whose presence has reached zero; and report whether
     * anything is still arriving or leaving.
     *
     * <p>Absolute, as {@link #displace} is: each node's values are read afresh from the sources every time, so the
     * walk that finds everything at rest is also the one that writes the resting values back, and a frame that runs
     * it twice draws the same tree. The caller detaches what is gone; a walk is no place to edit structure.
     *
     * <p>Two answers, as bits: {@link #PRESENCE_MOVING}, a further frame is owed because something is short of fully
     * present or still leaving; and {@link #PRESENCE_CHANGED}, this walk wrote a value other than the one the node held,
     * so what is drawn differs from the last frame. They are not the same: the walk that finds everything at rest writes
     * the resting values back, and when an arrival's clock carried it from nothing to fully present between two draws,
     * that walk is the only news the menu (or anything else that arrived) has to be drawn at all. A caller that asked
     * only "still moving?" skipped that draw and left the last frame, drawn at presence 0, on the screen.
     *
     * @return {@link #PRESENCE_MOVING} and {@link #PRESENCE_CHANGED}, or'd; 0 when nothing moves and nothing changed
     */
    public static int present(RetainedNode node, EnterMotion enter, ExitMotion exit,
                              java.util.List<RetainedNode> gone) {
        float presence = Math.max(0f, Math.min(1f, node.leaving ? exit.presence(node) : enter.presence(node)));
        float rise = node.leaving ? 0f : enter.rise(node);
        int result = presence != node.presence || rise != node.presenceRise ? PRESENCE_CHANGED : 0;
        node.presence = presence;
        node.presenceRise = rise;
        if (node.leaving && node.presence <= 0f) {
            gone.add(node);
        }
        if (node.leaving || node.presence != 1f || node.presenceRise != 0f) {
            result |= PRESENCE_MOVING;
        }
        for (RetainedNode child : node.children) {
            result |= present(child, enter, exit, gone);   // every child is written, whatever the others answered
        }
        return result;
    }

    /** {@link #present}: something is arriving or leaving, so a further frame is owed. */
    public static final int PRESENCE_MOVING = 1;

    /** {@link #present}: a node's presence or rise is not what the last walk left it, so a draw is owed. */
    public static final int PRESENCE_CHANGED = 2;

    /**
     * Record the offset an asked half set on {@code node} through {@code Drawn} (frame-contract.md), for the next
     * {@link #displace} to add to its displacement; and answer whether it changed. Written here, in the motion stage it
     * is asked in, so the model has no writer outside the frame's declared stages.
     */
    public static boolean offset(RetainedNode node, float dx, float dy) {
        if (node.drawnX == dx && node.drawnY == dy) {
            return false;
        }
        node.drawnX = dx;
        node.drawnY = dy;
        return true;
    }

    /**
     * Record the stretch an asked half set on {@code node}'s picture through {@code Drawn}, for the renderer to draw it
     * through; and answer whether it changed. Beside {@link #offset}, for the same reason.
     */
    public static boolean stretch(RetainedNode node, float factor, float originX) {
        if (node.drawnStretch == factor && node.drawnStretchX == originX) {
            return false;
        }
        node.drawnStretch = factor;
        node.drawnStretchX = originX;
        return true;
    }

    /**
     * Record the scale an asked half set on {@code node} through {@code Drawn}, for the renderer to draw it and its
     * subtree through; and answer whether it changed. Beside {@link #offset}, for the same reason.
     */
    public static boolean scale(RetainedNode node, float factor) {
        if (node.drawnScale == factor) {
            return false;
        }
        node.drawnScale = factor;
        return true;
    }

    /**
     * Record the opacity an asked half set on {@code node} through {@code Drawn}, for the renderer to draw it and its
     * subtree through and the hit test to pass over it at nothing; and answer whether it changed. Beside
     * {@link #offset}, for the same reason.
     */
    public static boolean opacity(RetainedNode node, float opacity) {
        float clamped = Math.max(0f, Math.min(1f, opacity));
        if (node.drawnOpacity == clamped) {
            return false;
        }
        node.drawnOpacity = clamped;
        return true;
    }

    private static boolean displaceChildren(RetainedNode node, LayoutMotion motion, float ax, float ay) {
        boolean moving = false;
        for (RetainedNode child : node.children) {
            // Not short-circuited: every child must be placed, and `||` would stop walking at the first one that
            // reported motion.
            moving |= displace(child, motion, ax, ay);
        }
        return moving;
    }
}
