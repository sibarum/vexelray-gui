package dev.vexelray.gui.recorder;

import java.util.List;

/**
 * The answer to {@code wake}: bare wakes posted while the loop was parked, and what each bought in the
 * {@link #WATCH_MS} after it (docs/plans/meter.md §2). Render on demand claims exactly one pass per wake and no draw,
 * since a bare wake changes nothing; more passes mean something the pass started keeps the loop awake.
 *
 * @param trials each wake, in order
 */
public record WakeTrials(List<Trial> trials) {

    /** How long each wake is watched. */
    public static final long WATCH_MS = 100;

    public WakeTrials {
        trials = List.copyOf(trials);
    }

    /**
     * One wake.
     *
     * @param earned    passes of the loop begun in the watch after it
     * @param drawn     of those, passes that asked a presenter for a frame
     * @param latencyUs from the wake to the start of the first pass it earned; -1 when it earned none
     */
    public record Trial(long earned, long drawn, long latencyUs) {
    }
}
