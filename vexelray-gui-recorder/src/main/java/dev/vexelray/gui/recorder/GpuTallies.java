package dev.vexelray.gui.recorder;

import sibarum.probe.Lane;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * The GPU's timed passes, added up as their rows arrive, so {@code gpu} covers any stretch and not only what the ring
 * still holds: a simulation timing every pass fills the ring in under three seconds.
 *
 * <p>The sums are kept in stretches, one begun by each {@code agent.mark}. What happened since a mark is its stretch
 * and every later one together, so an earlier mark still answers after a later one. The last {@link #MARKS} marks are
 * kept; beyond them the two oldest stretches become one, and the mark between them is forgotten.
 *
 * <p>Written by the recorder's writer, inside the probe's lock: a parse of the row and a few stores, allocating only
 * the first time a pass is seen in a stretch. Read from any thread without blocking it. A read made while a row is
 * being added may have that one row in some of its sums and not in others.
 */
final class GpuTallies {

    /** How many marks can be asked about. */
    static final int MARKS = 32;

    /** Buckets to each doubling of a call's time: a percentile read from them is within about 2%. */
    private static final int PER_OCTAVE_BITS = 5;
    private static final int PER_OCTAVE = 1 << PER_OCTAVE_BITS;
    /** Times are exact below {@link #PER_OCTAVE} ns, and at or over 2^36 ns (a minute) share the last bucket. */
    private static final int BUCKETS = (36 - PER_OCTAVE_BITS + 1) * PER_OCTAVE;

    /** One pass in one stretch. One writer; the fields are volatile for the readers. */
    private static final class Sum {
        final String queue;
        final AtomicIntegerArray buckets = new AtomicIntegerArray(BUCKETS);
        volatile long total;
        volatile long max;
        /** When the first call began and the last ended, on the rows' clock; {@code to} is -1 until one says. */
        volatile long from = Long.MAX_VALUE;
        volatile long to = -1;

        Sum(String queue) {
            this.queue = queue;
        }

        void add(long nanos, long at) {
            int b = bucket(nanos);
            buckets.setRelease(b, buckets.getPlain(b) + 1);
            total = total + nanos;
            if (nanos > max) {
                max = nanos;
            }
            if (at >= 0) {
                if (at < from) {
                    from = at;
                }
                if (at + nanos > to) {
                    to = at + nanos;
                }
            }
        }

        void add(Sum s) {
            for (int b = 0; b < BUCKETS; b++) {
                int n = s.buckets.getAcquire(b);
                if (n != 0) {
                    buckets.setPlain(b, buckets.getPlain(b) + n);
                }
            }
            total = total + s.total;
            max = Math.max(max, s.max);
            from = Math.min(from, s.from);
            to = Math.max(to, s.to);
        }

        long calls() {
            long n = 0;
            for (int b = 0; b < BUCKETS; b++) {
                n += buckets.getPlain(b);
            }
            return n;
        }

        /** The 95th percentile: the middle of the bucket it falls in, and never over the longest call. */
        long p95(long calls) {
            long rank = (long) Math.ceil(calls * 0.95);
            long seen = 0;
            for (int b = 0; b < BUCKETS; b++) {
                seen += buckets.getPlain(b);
                if (seen >= rank) {
                    return Math.min(max, middle(b));
                }
            }
            return max;
        }
    }

    /** What followed one mark, up to the next: {@code mark} is null for what came before any that is kept. */
    private record Stretch(String mark, long seq, long monoNs, long lost, Map<String, Sum> sums) {
    }

    /** Oldest first, never empty once a row has come; replaced whole at a mark. */
    private volatile Stretch[] stretches = new Stretch[0];

    // --- writing: the recorder's writer --------------------------------------

    /** One row of any lane; {@code lost} is the recorder's count with this row taken. */
    void row(long seq, long monoNs, Lane lane, String kind, String detail, long lost) {
        Stretch[] now = stretches;
        if (now.length == 0) {
            now = new Stretch[]{new Stretch(null, seq, monoNs, lost, new ConcurrentHashMap<>())};
            stretches = now;
        }
        if (lane == Lane.GPU) {
            if (kind.startsWith("pass ") || kind.startsWith("draw ")) {
                add(now[now.length - 1], kind, detail);
            }
        } else if (kind.equals("agent.mark")) {
            mark(now, new Stretch(detail, seq, monoNs, lost, new ConcurrentHashMap<>()));
        }
    }

    private static void add(Stretch stretch, String kind, String detail) {
        int space = detail.indexOf(' ');
        long nanos = Scan.nanos(space < 0 ? detail : detail.substring(0, space));
        if (nanos < 0) {
            return;
        }
        Sum sum = stretch.sums.get(kind);
        if (sum == null) {
            String queue = Queries.word(detail, "queue=");
            sum = new Sum(queue == null ? "-" : queue);
            stretch.sums.put(kind, sum);
        }
        sum.add(nanos, Queries.number(Queries.word(detail, "at=")));
    }

    private void mark(Stretch[] now, Stretch next) {
        Stretch[] then;
        if (now.length <= MARKS) {
            then = Arrays.copyOf(now, now.length + 1);
        } else {
            // A new stretch for the two oldest: a reader may still be adding up the ones it found.
            then = new Stretch[now.length];
            Map<String, Sum> both = new ConcurrentHashMap<>();
            merge(now[0], both);
            merge(now[1], both);
            then[0] = new Stretch(null, now[0].seq, now[0].monoNs, now[0].lost, both);
            System.arraycopy(now, 2, then, 1, now.length - 2);
        }
        then[then.length - 1] = next;
        stretches = then;
    }

    private static void merge(Stretch from, Map<String, Sum> into) {
        from.sums.forEach((kind, s) -> into.computeIfAbsent(kind, k -> new Sum(s.queue)).add(s));
    }

    // --- reading: any thread -------------------------------------------------

    /** The passes since the last mark containing {@code since}, or since the first row when it is null. */
    GpuPasses passes(Recorder recorder, String since) {
        Stretch[] now = stretches;
        int first = 0;
        if (since != null) {
            first = now.length - 1;
            while (first >= 0 && (now[first].mark == null || !Scan.contains(now[first].mark, since))) {
                first--;
            }
            if (first < 0) {
                throw new IllegalArgumentException("no mark containing '" + since + "' among the last " + MARKS);
            }
        }
        Map<String, Sum> sums = new LinkedHashMap<>();
        for (int i = first; i < now.length; i++) {
            merge(now[i], sums);
        }
        Map<String, long[]> queues = new LinkedHashMap<>();     // total, from, to
        sums.values().forEach(s -> {
            long[] q = queues.computeIfAbsent(s.queue, k -> new long[]{0, Long.MAX_VALUE, -1});
            q[0] += s.total;
            q[1] = Math.min(q[1], s.from);
            q[2] = Math.max(q[2], s.to);
        });
        List<GpuPasses.Queue> qs = new ArrayList<>();
        queues.forEach((name, q) -> qs.add(new GpuPasses.Queue(name, q[0], q[2] < 0 ? -1 : q[1], q[2])));
        qs.sort(Comparator.comparingLong(GpuPasses.Queue::totalNs).reversed());
        List<GpuPasses.Pass> passes = new ArrayList<>();
        sums.forEach((kind, s) -> {
            long calls = s.calls();
            long queueTotal = queues.get(s.queue)[0];
            passes.add(new GpuPasses.Pass(kind, s.queue, calls, s.total, s.p95(calls), s.max,
                    queueTotal == 0 ? 0 : (double) s.total / queueTotal));
        });
        passes.sort(Comparator.comparingLong(GpuPasses.Pass::totalNs).reversed());
        return new GpuPasses(now.length == 0 ? Span.EMPTY : span(recorder, now[first]), since, qs,
                passes.subList(0, Math.min(passes.size(), GpuPasses.LIMIT)));
    }

    /** From the row that began {@code stretch} to the newest in the ring. */
    private static Span span(Recorder recorder, Stretch stretch) {
        long lost = recorder.lost() - stretch.lost;
        Rows last = new Rows();
        do {
            recorder.read(recorder.published() - 1, last);      // again if the writer lapped it, which takes a ring
        } while (last.size() == 0);
        int i = last.size() - 1;
        return new Span(stretch.monoNs, last.monoNanos(i), last.seq(i) - stretch.seq + 1 - lost, lost, stretch.seq,
                last.seq(i));
    }

    // --- buckets -------------------------------------------------------------

    static int bucket(long nanos) {
        if (nanos < PER_OCTAVE) {
            return (int) Math.max(0, nanos);
        }
        int shift = 63 - Long.numberOfLeadingZeros(nanos) - PER_OCTAVE_BITS;
        return (int) Math.min(BUCKETS - 1, (long) shift * PER_OCTAVE + (nanos >> shift));
    }

    static long middle(int bucket) {
        if (bucket < 2 * PER_OCTAVE) {
            return bucket;
        }
        int shift = bucket / PER_OCTAVE - 1;
        long low = (long) (bucket - shift * PER_OCTAVE) << shift;
        return low + (1L << shift) / 2;
    }
}
