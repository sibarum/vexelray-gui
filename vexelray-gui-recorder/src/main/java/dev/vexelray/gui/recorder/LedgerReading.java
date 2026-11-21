package dev.vexelray.gui.recorder;

import sibarum.probe.LedgerSnapshot;

/**
 * The answer to {@code ledger}: the probe's open/close ledger as of now (flight-recorder.md §5, the domain verbs).
 * Counts are since the probe started, not over the ring's span: the ledger is kept beside the ring, not in it.
 *
 * @param ledger  what the probe's ledger holds
 * @param atNanos when it was read, on the probe's clock, so an open resource's age can be given
 * @param asked   how many of the longest-open resources were asked for
 */
public record LedgerReading(LedgerSnapshot ledger, long atNanos, int asked) {

    /** How many open resources {@code ledger} lists unless asked for another number. */
    public static final int DEFAULT_OLDEST = 10;
}
