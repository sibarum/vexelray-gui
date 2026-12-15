package dev.vexelray.gui.recorder;

import java.util.List;

/**
 * The answer to {@code gpu}: where the GPU's time went, pass by pass. Added up from the late spans on the probe's GPU
 * lane as they arrive ({@link GpuTallies}), {@code pass <kernel>} for a compute dispatch (supirvast's {@code PassTimes}) and {@code draw <technique>} for
 * a technique drawn into a frame (vexelray's {@code DrawTimes}), each timed on the device itself.
 *
 * @param span    the stretch added up, from the mark (or the first row) to the newest row; it may reach back past
 *                the ring
 * @param since   the mark the answer starts after, or null for everything since the first row
 * @param queues  each queue's time, busiest first
 * @param passes  each pass's time, the most in all first
 */
public record GpuPasses(Span span, String since, List<Queue> queues, List<Pass> passes) {

    /** At most this many passes in one answer. */
    public static final int LIMIT = 40;

    public GpuPasses {
        queues = List.copyOf(queues);
        passes = List.copyOf(passes);
    }

    /**
     * One queue: what its passes took together, and over what stretch of the host's clock.
     *
     * @param queue   {@code compute} or {@code graphics}, as the rows' {@code queue=} says
     * @param totalNs all its passes' time
     * @param fromNs  when its first pass began, on {@code t_mono_ns}'s clock
     * @param toNs    when its last pass ended
     */
    public record Queue(String queue, long totalNs, long fromNs, long toNs) {

        /** The share of its stretch the queue was busy, from 0 to 1; 0 for an empty stretch. */
        public double busy() {
            return toNs > fromNs ? Math.min(1, (double) totalNs / (toNs - fromNs)) : 0;
        }
    }

    /**
     * One pass, its calls folded together.
     *
     * @param name    the row's kind: {@code pass triple}, {@code draw SprayTechnique}
     * @param queue   the queue it ran on
     * @param calls   how many times it ran
     * @param totalNs its time in all
     * @param p95Ns   the 95th percentile of one call's time, to within about 2%
     * @param maxNs   its longest call
     * @param share   its total as a share of its queue's, from 0 to 1
     */
    public record Pass(String name, String queue, long calls, long totalNs, long p95Ns, long maxNs, double share) {

        /** One call's mean time. */
        public long meanNs() {
            return calls == 0 ? 0 : totalNs / calls;
        }
    }
}
