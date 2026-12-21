package dev.vexelray.gui.core.input;

import dev.vexelray.runtime.api.TopicKind;
import dev.vexelray.gui.core.Addressed;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.Key;

import java.util.Objects;

/**
 * A command that lasts while something is held down, as one state: how many times it began, and how long it has been
 * held. docs/plans/hold.md.
 *
 * <p><b>A clock of time held, not a pair of messages.</b> "Started" and "stopped" can go unbalanced, and a press and a
 * release inside one frame fold to nothing on a state topic, so a tap would be lost. Here every field only grows or
 * says where the open hold began, so a reader that looks at any two versions knows what happened between them:
 * {@link #starts} counts holds begun (two taps in one frame are two), and {@link #heldUntil} is time held, from the
 * edges' own timestamps, which never decreases. A continuous consumer moves by the difference since it last looked; a
 * discrete one acts on {@link #down} changing, and on {@code starts} for the tap that never showed {@code down}.
 *
 * <p>Time is {@link System#nanoTime()}, from tactroller's capture stamps. It may be negative, so whether a hold is
 * open is {@link #down}, never a sentinel time.
 *
 * @param address   which hold, as {@code Gui.address} writes it, tree and all: a keymap action's, or a button's name
 * @param starts    how many holds have begun, ever
 * @param heldNanos how long every <em>finished</em> hold lasted, in total
 * @param down      whether a hold is open now
 * @param downSince when the open hold began; meaningless while not {@code down}
 * @param end       how the last hold finished, or {@link End#NONE} before any has
 */
public record Hold(String address, long starts, long heldNanos, boolean down, long downSince, End end) {

    /**
     * Every hold's state, folded by address and scoped by the address's tree: a reader hears the last version of a
     * frame, which loses nothing (above).
     *
     * <p><b>Heard by key, by as many as like.</b> A hold is heard by the button that holds it, the view that acts on it
     * and anything else that shows it, and none of them owns it, so a {@code Hold} is not {@link Addressed}: a widget's
     * address answers to one mailbox, and the second hearer would be refused. It is heard with a key filter, as
     * {@code History.STATUS} is:
     * {@snippet :
     * gui.mailbox(Hold.HELD, h -> talking = h.down(), 1, Set.of(gui.address("talk")));
     * }
     */
    @TopicKind(TopicKind.Kind.KEYED_STATE)
    public static final Topic<Hold> HELD =
            Topic.state(Hold.class, Hold::address).scoped(h -> Addressed.tree(h.address()));

    public Hold {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(end, "end");
    }

    /** A hold nothing has held yet. */
    public static Hold idle(String address) {
        return new Hold(address, 0, 0, false, 0, End.NONE);
    }

    /**
     * Time held up to {@code now}: every finished hold plus the open one. Never decreases as {@code now} does not, and
     * never goes back across versions, so the difference between two readings is exactly the time held between them.
     */
    public long heldUntil(long now) {
        return down ? heldNanos + Math.max(0, now - downSince) : heldNanos;
    }

    /** How a hold finished. */
    public enum End {
        /** No hold has finished yet. */
        NONE,
        /** The last holder let go: the person ended it. */
        RELEASED,
        /**
         * It was ended for the person: the window lost focus, Escape, the pointer slid off, the node went away. A
         * consumer for which the end does something (a confirmation, sending a recording) does not do it.
         */
        CANCELLED
    }

    /**
     * A hold by name, as a keymap declares one ({@code keys.hold("view.pan-left", ...)}): what a button that holds the
     * same hold is handed, so the chord and the button are holders of one hold. The name is a tree's widget name; in
     * each tree the hold is at that tree's {@code gui.address(name)}, as a keymap's actions apply in every window it is
     * attached to.
     */
    public record Ref(String name) {
        public Ref {
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * What is holding a hold: the pointer on a node, or a key. One hold may have several at once, and is {@link #down}
     * while any does. Compared by identity of what holds, never switched over.
     */
    public interface Holder {

        /** The left button, pressed on {@code nodeId}. */
        static Holder pointer(long nodeId) {
            return new OnNode(nodeId);
        }

        /** {@code key}, latched to the hold at its press. */
        static Holder key(Key key) {
            return new OnKey(key);
        }
    }

    private record OnNode(long nodeId) implements Holder {
    }

    private record OnKey(Key key) implements Holder {
        OnKey {
            Objects.requireNonNull(key, "key");
        }
    }
}
