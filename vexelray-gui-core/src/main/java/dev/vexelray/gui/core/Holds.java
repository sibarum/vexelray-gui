package dev.vexelray.gui.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The reasons an application or a framework component has said this tree is not done, counted by name: the
 * write side is {@link Gui#hold} and {@link Gui#letGo}, the read side
 * {@link dev.vexelray.gui.core.spi.Seams#holds()}, which the automation driver's {@code settle} waits on.
 *
 * <p><b>Why it exists.</b> {@code settle} is exact about the frame loop and the clock and blind to work the
 * application started for itself (docs/plans/todo.md §0.2). A component ticking to itself goes quiet between ticks,
 * and settle answered {@code ok} in the gap. Nothing the GUI can watch says that work is in flight, so the work says
 * it.
 *
 * <p><b>Named and counted</b>, so a refusal can say what it waited for, as the clock's {@code whyBusy} does, and two
 * deliveries in flight under one name need two let-gos. A let-go of a name not held does nothing: a component that
 * lets go twice is a bug in that component, and the price of it is one settle answering early, not an exception in
 * the application.
 *
 * <p>Safe from any thread. The count is held under this object's own lock, which nothing else takes and which no
 * one holds while calling out.
 */
final class Holds {

    /** Insertion-ordered, so a refusal names the reasons in the order they were taken. */
    private final Map<String, Integer> held = new LinkedHashMap<>();

    synchronized void hold(String reason) {
        held.merge(check(reason), 1, Integer::sum);
    }

    synchronized void letGo(String reason) {
        held.computeIfPresent(check(reason), (k, n) -> n > 1 ? n - 1 : null);
    }

    /** One line per reason held, with its count when it is held more than once; empty when none is. */
    synchronized List<String> describe() {
        List<String> out = new ArrayList<>(held.size());
        held.forEach((reason, n) -> out.add(n > 1 ? reason + " (x" + n + ")" : reason));
        return out;
    }

    private static String check(String reason) {
        Objects.requireNonNull(reason, "reason");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("a hold needs a reason a refusal can name");
        }
        return reason;
    }
}
