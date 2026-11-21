package dev.vexelray.gui.recorder;

import java.util.List;

/**
 * The answer to {@code why <frame>}: one frame, explained from the rows the probe already emits.
 *
 * <p>Where a field cannot be derived from those rows it says so rather than guessing: a stage whose lane is off
 * has {@code us == -1}, and {@link #unrecorded} names what no row records that a fuller answer would need.
 *
 * @param frame      the frame number
 * @param atNs       when its {@code frame} span began, in {@code t_mono_ns}
 * @param tookUs     the {@code frame} span
 * @param drawn      {@code yes}, {@code no} or {@code -}
 * @param presented  {@code yes}, {@code no} or {@code -}
 * @param woke       what woke the loop for it
 * @param stages     the frame's top-level spans on the loop thread ({@code before}, {@code update},
 *                   {@code draw}) and {@code other}, the rest of {@code tookUs}: together they make it up
 * @param inside     the named pieces inside those ({@code input}, {@code clock}, {@code dispatch},
 *                   {@code drain}, {@code layout}, {@code resolve}, {@code emit}, {@code gpu_wait},
 *                   {@code submit}, {@code present}); these need not add up to anything
 * @param passes     the layout passes the frame ran, in order
 * @param drained    messages the loop thread's pumps delivered in the frame, or -1 when the bus lane is off
 * @param published  publishes since the previous frame's work ended, by topic; empty when the bus lane is off
 * @param park       the budget it parked on afterwards, or {@code -}
 * @param waitedUs   how long that park lasted, or -1 when it did not park or the frame lane is off
 * @param slowSpans  spans in the frame the probe flagged over its {@code probe.slow} threshold
 * @param unrecorded what a fuller answer would need that no row records
 * @param see        the verb that shows the evidence
 * @param span       the rows this was computed from: the frame before (for what woke it) and the frame itself
 * @param layoutCause the first edit in the frame that made the tree need layout, with its cause and the traced
 *                    sites that cause passed through (export.md M3); {@code null} when no such edit is in the ring
 */
public record FrameExplanation(long frame, long atNs, long tookUs, String drawn, String presented, Wake woke,
                               List<Stage> stages, List<Stage> inside, List<LayoutPass> passes, long drained,
                               List<Published> published, String park, long waitedUs, long slowSpans,
                               List<String> unrecorded, String see, Span span, LayoutCause layoutCause) {

    /** Without a layout cause: a frame that did not lay out, or whose mutation rows are not in the ring. */
    public FrameExplanation(long frame, long atNs, long tookUs, String drawn, String presented, Wake woke,
                            List<Stage> stages, List<Stage> inside, List<LayoutPass> passes, long drained,
                            List<Published> published, String park, long waitedUs, long slowSpans,
                            List<String> unrecorded, String see, Span span) {
        this(frame, atNs, tookUs, drawn, presented, woke, stages, inside, passes, drained, published, park, waitedUs,
                slowSpans, unrecorded, see, span, null);
    }

    public FrameExplanation {
        stages = List.copyOf(stages);
        inside = List.copyOf(inside);
        passes = List.copyOf(passes);
        published = List.copyOf(published);
        unrecorded = List.copyOf(unrecorded);
    }

    /**
     * What woke the loop for a frame.
     *
     * @param kind   {@code wake} (a {@code wake} mark: a tree was owed a frame), {@code input} (OS key edges in the
     *               frame), {@code timeout} (the previous park ran its whole budget), {@code unparked} (the previous
     *               frame parked on nothing), or {@code -}
     * @param detail the first wake's own words, or what the kind was decided from
     * @param count  how many wake marks there were
     * @param thread the thread that posted the first wake, or {@code -}
     */
    public record Wake(String kind, String detail, int count, String thread) {
    }

    /**
     * Time in one stage.
     *
     * @param name the stage
     * @param lane the lane its rows are on
     * @param us   microseconds, or -1 when that lane is off and the time cannot be known
     */
    public record Stage(String name, String lane, long us) {
    }

    /**
     * One layout pass.
     *
     * @param kind   {@code flex layout}; {@code flex layout (scroll)} or {@code flex layout (reveal)} for a pass a
     *               scroll could not be shifted without; or {@code scroll shift}, offsets moved with no layout
     * @param us     its time
     * @param counts what it did, as its {@code layout count} row says: nodes laid out, measurements and cache hits,
     *               nodes shifted (docs/plans/incremental-layout.md §S6); empty when the row is not in the ring
     */
    public record LayoutPass(String kind, long us, String counts) {

        /** A pass whose counts are not known. */
        public LayoutPass(String kind, long us) {
            this(kind, us, "");
        }
    }

    /**
     * Publishes to one topic.
     *
     * @param topic   the topic
     * @param count   publishes
     * @param threads the threads that published, comma-separated
     */
    public record Published(String topic, int count, String threads) {
    }

    /**
     * What first made a frame lay out: the first {@code mutation layout} row in it (docs/plans/export.md M3).
     *
     * @param edit      the edit, as the mutation row names it ({@code SetText node=4502 chars=5})
     * @param thread    the thread that applied it
     * @param cause     its cause, as the probe formats it ({@code 3f2a1.t07.4f2}), or {@code -} for none
     * @param causeKind the kind of source that began that cause ({@code timer}, {@code input}, ...), or {@code -}
     * @param source    the source's name when the ring holds its {@code cause.source} row, or {@code -}
     * @param via       the {@code @Trace} sites that cause passed through, in order, as fully qualified lines where the
     *                  ring holds their {@code trace.site} rows and as labels where it does not
     */
    public record LayoutCause(String edit, String thread, String cause, String causeKind, String source,
                              List<String> via) {

        public LayoutCause {
            via = List.copyOf(via);
        }
    }
}
