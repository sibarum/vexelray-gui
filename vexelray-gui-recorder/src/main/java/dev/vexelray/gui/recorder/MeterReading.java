package dev.vexelray.gui.recorder;

import java.util.List;
import java.util.Map;

/**
 * The answer to {@code meter}: what the frame loop did over a window, as differences of its always-on counters, and
 * what the process's threads spent meanwhile (docs/plans/meter.md §2–§4). Read from the counters, not the ring, so it
 * needs no probe; whether the probe and the log were on is in it, because they change the CPU and the gaps.
 *
 * @param ms          the window's length so far
 * @param open        whether the window is still open ({@code meter read}) rather than closed by this reading
 * @param focus       what the loop believed for the whole window: {@code on}, {@code off} or {@code mixed}, with
 *                    {@code (simulated)} while {@code focus loop} held it
 * @param probe       whether the probe was on
 * @param log         the level the log file (or, with no file, the console) was held at
 * @param iterations  passes of the loop begun
 * @param drawn       passes in which a window asked its presenter for a frame
 * @param presented   passes whose frame was handed to a presenter
 * @param gaps        presented frame start to frame start; {@code null} with fewer than two
 * @param wakes       {@code postWake} calls
 * @param coalesced   of those, how many found a wake already pending
 * @param parks       parks by what bounded them, by lower-case kind, kinds with none left out
 * @param cpu         the process's CPU by native thread; {@code null} where the platform has no cycle counters
 * @param cpuMissing  why {@code cpu} is null, or {@code null}
 * @param layout      the layout work done, every tree's (docs/plans/incremental-layout.md §S6)
 */
public record MeterReading(long ms, boolean open, String focus, boolean probe, String log, long iterations,
                           long drawn, long presented, Gaps gaps, long wakes, long coalesced,
                           Map<String, Long> parks, Cpu cpu, String cpuMissing, Layout layout) {

    public MeterReading {
        parks = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(parks));
    }

    /**
     * Frame start to frame start over presented frames, in microseconds.
     *
     * @param count    gaps measured
     * @param partial  whether the window presented more frames than the counters keep starts for, so these are the
     *                 last ones only (meter.md Q2)
     */
    public record Gaps(int count, long medianUs, long p99Us, long maxUs, boolean partial) {
    }

    /**
     * Cycles over the window.
     *
     * @param processCycles every thread's, including any that ended inside the window
     * @param nominalHz     the counters' nominal rate, for the estimate; 0 when unknown
     * @param threads       the threads that spent anything, most first, at most {@link #THREADS}
     * @param more          threads that spent something and are not listed
     * @param unowned       process cycles no living thread accounts for: threads that ended, and the difference
     *                      between two readings taken a moment apart
     */
    public record Cpu(long processCycles, long nominalHz, List<ThreadSpend> threads, int more, long unowned) {

        /** How many threads a reading lists. */
        public static final int THREADS = 12;

        public Cpu {
            threads = List.copyOf(threads);
        }

        /** The share of one core the process used, estimated from the nominal rate; -1 when it is unknown. */
        public double corePercent(long ms) {
            return nominalHz <= 0 || ms <= 0 ? -1 : processCycles * 100.0 / (nominalHz * (ms / 1000.0));
        }
    }

    /** One native thread's cycles over the window. */
    public record ThreadSpend(long id, long cycles, String name) {
    }

    /**
     * Layout over the window, every tree's: passes run, nodes laid out, measurements asked and how many a cache on the
     * node answered, text breaks a cache answered, and nodes moved by a scroll with no layout.
     */
    public record Layout(long passes, long laidOut, long measured, long measureHits, long textHits, long shifted) {
    }
}
