package dev.vexelray.gui.core.input;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Who holds each hold, and the {@link Hold} that follows: the dispatcher's half of docs/plans/hold.md, kept apart from
 * it so the accumulator can be held to its rules alone.
 *
 * <p><b>Any holder holds it.</b> The button under the pointer, Space on that button, and each chord bound to the action
 * are holders of one hold, which is {@link Hold#down} while any of them holds it and ends when the last lets go. Two
 * hands on one control are one hold, never two that fight: a second holder joining starts nothing, and the first
 * leaving ends nothing.
 *
 * <p><b>A holder is released only by itself.</b> A release from something that is not holding is not one: it starts,
 * ends and changes nothing. A holder already holding that presses again changes nothing either.
 *
 * <p>Each operation answers the hold's new state when it changed, to be published on {@link Hold#HELD}, and nothing when
 * it did not. GUI thread only, like the rest of the dispatcher's state.
 */
final class Holds {

    private final Map<String, Hold> state = new HashMap<>();
    private final Map<String, Set<Hold.Holder>> holders = new HashMap<>();

    /** The hold at {@code address} as it is: {@link Hold#idle} if nothing has held it. */
    Hold current(String address) {
        return state.getOrDefault(address, Hold.idle(address));
    }

    /** {@code holder} pressed at {@code nanos}: the first holder begins a hold, a later one joins it. */
    Optional<Hold> press(String address, Hold.Holder holder, long nanos) {
        Set<Hold.Holder> held = holders.computeIfAbsent(address, a -> new HashSet<>());
        if (!held.add(holder) || held.size() > 1) {
            return Optional.empty();
        }
        Hold was = current(address);
        return put(new Hold(address, was.starts() + 1, was.heldNanos(), true, nanos, was.end()));
    }

    /**
     * {@code holder} let go at {@code nanos}, or was let go of for the person ({@code how}). The hold ends only when it
     * was the last holder, and then {@code how} is how it ended.
     */
    Optional<Hold> release(String address, Hold.Holder holder, Hold.End how, long nanos) {
        Set<Hold.Holder> held = holders.get(address);
        if (held == null || !held.remove(holder) || !held.isEmpty()) {
            return Optional.empty();
        }
        return end(address, how, nanos);
    }

    /** Every holder let go of at once, for the person: Escape, the node gone. Nothing if nothing held it. */
    Optional<Hold> cancel(String address, long nanos) {
        Set<Hold.Holder> held = holders.get(address);
        if (held == null || held.isEmpty()) {
            return Optional.empty();
        }
        held.clear();
        return end(address, Hold.End.CANCELLED, nanos);
    }

    /** The addresses held now, by any holder: what Escape or a closing window cancels. A copy, safe to cancel over. */
    List<String> open() {
        List<String> open = new ArrayList<>();
        holders.forEach((address, held) -> {
            if (!held.isEmpty()) {
                open.add(address);
            }
        });
        return open;
    }

    private Optional<Hold> end(String address, Hold.End how, long nanos) {
        Hold was = current(address);
        // A synthetic release stamped before its press (an automation key stamped zero after a real press) adds
        // nothing rather than taking time away: the total never goes back.
        long held = was.heldNanos() + Math.max(0, nanos - was.downSince());
        return put(new Hold(address, was.starts(), held, false, 0, how));
    }

    private Optional<Hold> put(Hold now) {
        state.put(now.address(), now);
        return Optional.of(now);
    }
}
