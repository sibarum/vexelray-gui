package dev.vexelray.gui.widget;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The order toasts are shown in: {@link ModalQueue}'s problem with room for more than one, and a hold. At most
 * {@code room} on show, first asked first shown, none forgotten — and while the pointer is over the stack, nothing new
 * goes on show, because a toast arriving is the stack changing shape under a pointer that is resting on it. All of
 * {@link Toasts}' sequencing and none of its nodes, so the rule is testable on its own.
 *
 * <p>One monitor for every decision, for {@code ModalQueue}'s reason: "is there room?" and "show it" are one decision,
 * and a timeout on the timeline, a hover in the frame and a {@code show} from a worker all make it.
 */
final class ToastQueue<T> {

    private final List<T> showing = new ArrayList<>();
    private final Deque<T> waiting = new ArrayDeque<>();
    private int room;
    private boolean held;

    ToastQueue(int room) {
        this.room = Math.max(1, room);
    }

    /** Add {@code toast}. True if it goes on show now; false if it waits (no room, or the stack is held). */
    synchronized boolean offer(T toast) {
        if (!held && showing.size() < room) {
            showing.add(toast);
            return true;
        }
        waiting.add(toast);
        return false;
    }

    /**
     * {@code toast} is gone — timed out, dismissed or acted on — from the stack or from the queue. Answers the ones
     * that go on show in its place, in order: none while held, since a hold is exactly when nothing may arrive.
     */
    synchronized List<T> gone(T toast) {
        if (!showing.remove(toast)) {
            waiting.remove(toast);
            return List.of();
        }
        return fill();
    }

    /** The pointer is over the stack: nothing goes on show until {@link #release()}. */
    synchronized void hold() {
        held = true;
    }

    /** The pointer has left: answers what now goes on show, in order. */
    synchronized List<T> release() {
        held = false;
        return fill();
    }

    /** How many may be on show at once, at least one; answers what goes on show if there is now more room. */
    synchronized List<T> room(int room) {
        this.room = Math.max(1, room);
        return fill();
    }

    private List<T> fill() {
        if (held || waiting.isEmpty() || showing.size() >= room) {
            return List.of();
        }
        List<T> now = new ArrayList<>();
        while (showing.size() < room && !waiting.isEmpty()) {
            T next = waiting.poll();
            showing.add(next);
            now.add(next);
        }
        return now;
    }

    /** What is on show, oldest first. */
    synchronized List<T> showing() {
        return List.copyOf(showing);
    }

    /** How many wait for room. */
    synchronized int waiting() {
        return waiting.size();
    }

    /** Whether the stack is held by the pointer. */
    synchronized boolean held() {
        return held;
    }
}
