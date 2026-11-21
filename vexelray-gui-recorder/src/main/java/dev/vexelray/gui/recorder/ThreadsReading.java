package dev.vexelray.gui.recorder;

import java.util.List;

/**
 * The answer to {@code threads}: every native thread of the process, with the cycles it spent over a short sample
 * and, for a Java thread, the state the JVM gave it at the end (flight-recorder.md §5, the domain verbs).
 *
 * @param ms            how long the sample ran
 * @param processCycles the process's cycles over it, including threads that ended inside it
 * @param nominalHz     the cycle counters' nominal rate, for the estimate of a share of a core; 0 when unknown
 * @param threads       every thread that was alive at the end, most cycles first
 * @param unowned       process cycles no thread alive at the end accounts for
 */
public record ThreadsReading(long ms, long processCycles, long nominalHz, List<Row> threads, long unowned) {

    /** How many threads the text reply lists, most cycles first. */
    public static final int LISTED = 40;

    /** The longest sample {@code threads} takes. */
    public static final long MAX_MS = 60_000;

    /** {@code threads}' sample unless asked for another length. */
    public static final long DEFAULT_MS = 1_000;

    public ThreadsReading {
        threads = List.copyOf(threads);
    }

    /**
     * One native thread.
     *
     * @param id     the operating system's thread id
     * @param cycles cycles it spent over the sample
     * @param state  the JVM's state for the Java thread of that name ({@code RUNNABLE}, {@code WAITING}, ...), or
     *               {@code -} when it is not a Java thread or its name is not unique
     * @param name   its description, empty when it has none
     */
    public record Row(long id, long cycles, String state, String name) {
    }
}
