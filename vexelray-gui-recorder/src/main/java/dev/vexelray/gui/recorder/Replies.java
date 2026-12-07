package dev.vexelray.gui.recorder;

import dev.vexelray.gui.recorder.FrameExplanation.LayoutPass;
import dev.vexelray.gui.recorder.FrameExplanation.Published;
import dev.vexelray.gui.recorder.FrameExplanation.Stage;
import dev.vexelray.gui.recorder.FrameExplanation.Wake;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The text replies: each answer record rendered for the automation socket, and nothing computed here that the
 * record does not already hold. A reply is a pure function of its record, so the same record sent by another
 * transport says exactly what the text said.
 *
 * <p>The shape is the socket's (flight-recorder.md §2): a first line of {@code ok} and {@code key=value} pairs,
 * units in the keys, the span read ({@code over=}) and the rows missing from it ({@code lost=}) on every reply,
 * {@code more=} on every list, and any table after it with a header row. Times are on the probe's clock, as
 * {@code +seconds} since it started — the same clock as the correlation log's {@code t_mono_ns}.
 */
public final class Replies {

    /** The longest detail a one-line table cell shows before it is cut. */
    static final int CELL = 72;

    /** The header row of every list of rows: the correlation log's columns, and the frame stamp last. */
    public static final String ROW_HEADER = "seq,t_mono_ns,t_wall,thread,lane,kind,detail,frame";

    private Replies() {
    }

    /**
     * A stream's first line. The rows follow under {@link #ROW_HEADER}; gaps and pauses are {@code #} lines,
     * which a reader of the correlation log skips as not-a-row; {@link #text(StreamEnded)} is the last line.
     */
    public static String text(StreamOpened o) {
        return "ok stream lanes=" + (o.lanes().isEmpty() ? "all" : String.join(",", o.lanes()))
                + " from_seq=" + num(o.fromSeq())
                + " start_seq=" + num(o.startSeq())
                + " oldest_seq=" + num(o.oldestSeq())
                + " head_seq=" + num(o.headSeq());
    }

    /** A stream's last line before the terminator: what it delivered, its span and loss, and why it stopped. */
    public static String text(StreamEnded e) {
        Span s = e.span();
        return "# end rows=" + s.rows() + " " + over(s)
                + " seq=" + (s.isEmpty() ? "-" : s.firstSeq() + ".." + s.lastSeq())
                + " why=" + e.why();
    }

    /** A gap in a stream, in order with the rows around it: rows {@code fromSeq..toSeq} never reached it. */
    public static String lost(long fromSeq, long toSeq) {
        return "# lost " + fromSeq + ".." + toSeq + " rows=" + (toSeq - fromSeq + 1);
    }

    /** A stream with nothing to send for a while says so, which is also how it notices a reader that has gone. */
    public static String idle(long quietMs) {
        return "# idle quiet_ms=" + quietMs;
    }

    /** Row {@code i} of {@code rows} as a correlation-log line, appended to {@code sb}; see {@link #csv}. */
    public static StringBuilder appendCsv(StringBuilder sb, Rows rows, int i) {
        return csvLine(sb, rows.seq(i), rows.monoNanos(i), rows.wallNanos(i), rows.thread(i), rows.lane(i),
                rows.kind(i), rows.detail(i), rows.frame(i));
    }

    public static String text(RecorderStatus s) {
        return "ok rows=" + s.rows()
                + " capacity_rows=" + s.capacityRows()
                + " " + over(s.span())
                + " lost_total=" + s.lostTotal()
                + " rate_rows_per_s=" + s.rateRowsPerS()
                + " frames=" + (s.firstFrame() < 0 ? "-" : s.firstFrame() + ".." + s.lastFrame())
                + " frame_stamp=" + (s.stamped() ? "yes" : "no")
                + String.format(Locale.ROOT, " ring_mb=%.1f", s.ringBytes() / (1024.0 * 1024.0))
                + " sink_failures=" + s.sinkFailures()
                + " lanes=" + (s.lanes().isEmpty() ? "-" : String.join(",", s.lanes()));
    }

    /** The rows as the correlation log has them, with the frame stamp as one more column. */
    public static String text(RowList r) {
        StringBuilder sb = new StringBuilder("ok rows=").append(r.rows().size())
                .append(' ').append(over(r.span())).append(" more=").append(r.more());
        if (!r.rows().isEmpty()) {
            sb.append('\n').append(ROW_HEADER);
            for (RecordedRow row : r.rows()) {
                sb.append('\n').append(csv(row));
            }
        }
        return sb.toString();
    }

    public static String text(GapList g) {
        StringBuilder sb = new StringBuilder("ok gaps=").append(g.gaps().size())
                .append(" stalls=").append(g.stalls())
                .append(" threshold_ms=").append(g.thresholdMs())
                .append(' ').append(over(g.span())).append(" more=").append(g.more());
        if (!g.gaps().isEmpty()) {
            Table t = new Table("frame", "at", "gap_ms", "verdict", "park", "last");
            for (Gap gap : g.gaps()) {
                t.row(Long.toString(gap.from().frame()), at(gap.from().monoNs()),
                        String.format(Locale.ROOT, "%.1f", gap.gapNs() / 1e6), gap.verdict(),
                        gap.park() == null ? "-" : gap.park().detail(),
                        gap.last() == null ? "-" : cut(gap.last().thread() + " " + gap.last().lane() + " "
                                + gap.last().kind() + " " + gap.last().detail()));
            }
            sb.append('\n').append(t);
        }
        return sb.toString();
    }

    public static String text(GpuPasses g) {
        StringBuilder sb = new StringBuilder("ok passes=").append(g.passes().size());
        if (g.since() != null) {
            sb.append(" since=").append(word(g.since()));
        }
        sb.append(' ').append(over(g.span()));
        for (GpuPasses.Queue q : g.queues()) {
            sb.append(' ').append(q.queue()).append("_ms=").append(ms(q.totalNs()))
                    .append(' ').append(q.queue()).append("_busy=")
                    .append(String.format(Locale.ROOT, "%.0f%%", q.busy() * 100));
        }
        if (g.passes().isEmpty()) {
            sb.append("\nno GPU passes in the ring: gpu on times them (or start with -Dprobe.passes=true), with the"
                    + " probe's gpu lane on (and a timed compute context on the device, for draws)");
            return sb.toString();
        }
        Table t = new Table("pass", "queue", "calls", "total_ms", "mean_us", "p95_us", "max_us", "share");
        for (GpuPasses.Pass p : g.passes()) {
            t.row(cut(p.name()), p.queue(), Long.toString(p.calls()), ms(p.totalNs()), us(p.meanNs()),
                    us(p.p95Ns()), us(p.maxNs()), String.format(Locale.ROOT, "%.1f%%", p.share() * 100));
        }
        return sb.append('\n').append(t).toString();
    }

    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.2f", nanos / 1e6);
    }

    private static String us(long nanos) {
        return String.format(Locale.ROOT, "%.1f", nanos / 1e3);
    }

    public static String text(FrameList f) {
        StringBuilder sb = new StringBuilder("ok frames=").append(f.frames().size())
                .append(" order=").append(f.order())
                .append(" held=").append(f.firstFrame() < 0 ? "-" : f.firstFrame() + ".." + f.lastFrame())
                .append(' ').append(over(f.span())).append(" more=").append(f.more());
        if (!f.frames().isEmpty()) {
            Table t = new Table("frame", "at", "took_us", "stage", "stage_us", "woke", "drawn", "presented",
                    "park");
            for (FrameSummary s : f.frames()) {
                t.row(Long.toString(s.frame()), at(s.atNs()), Long.toString(s.tookUs()), s.stage(), num(s.stageUs()),
                        s.woke(), s.drawn(), s.presented(), s.park());
            }
            sb.append('\n').append(t);
        }
        return sb.toString();
    }

    public static String text(FrameExplanation e) {
        StringBuilder sb = new StringBuilder("ok frame=").append(e.frame())
                .append(" at=").append(at(e.atNs()))
                .append(" took_us=").append(e.tookUs())
                .append(" drawn=").append(e.drawn())
                .append(" presented=").append(e.presented())
                .append(' ').append(over(e.span()));
        line(sb, "woke", woke(e.woke()));
        line(sb, "stage", stages(e.stages()) + "   (us; together they make up took_us)");
        line(sb, "inside", stages(e.inside()) + "   (us)");
        FrameExplanation.LayoutCause lc = e.layoutCause();
        line(sb, "layout", passes(e.passes()) + (lc == null ? "" : ", first dirtied by " + lc.edit() + " ("
                + lc.thread() + "), cause " + lc.cause() + " (" + lc.causeKind()
                + (lc.source().equals("-") ? "" : ", " + lc.source()) + ")"));
        if (lc != null) {
            for (String site : lc.via()) {
                line(sb, "", "via " + site);
            }
        }
        line(sb, "bus", bus(e.drained(), e.published()));
        line(sb, "park", e.park() + " waited_us=" + num(e.waitedUs()));
        line(sb, "also", "slow_spans=" + e.slowSpans());
        line(sb, "unknown", String.join("; ", e.unrecorded()));
        line(sb, "see", e.see());
        return sb.toString();
    }

    // --- pieces ---------------------------------------------------------------

    /** {@code over=+a..+b lost=n}: what every reply says it read. */
    static String over(Span s) {
        return "over=" + (s.isEmpty() ? "-" : at(s.fromNs()) + ".." + at(s.toNs())) + " lost=" + s.lost();
    }

    /** A time on the probe's clock, as {@code +seconds}. */
    static String at(long monoNs) {
        return monoNs < 0 ? "-" : String.format(Locale.ROOT, "+%.3fs", monoNs / 1e9);
    }

    private static String num(long v) {
        return v < 0 ? "-" : Long.toString(v);
    }

    private static void line(StringBuilder sb, String label, String text) {
        sb.append('\n').append(label);
        for (int i = label.length(); i < 8; i++) {
            sb.append(' ');
        }
        sb.append(text);
    }

    private static String woke(Wake w) {
        if (w.count() > 0) {
            return w.kind() + ": " + w.detail() + " (" + w.thread() + "; " + w.count() + " wake mark"
                    + (w.count() == 1 ? "" : "s") + ")";
        }
        return w.kind() + ": " + w.detail();
    }

    private static String stages(List<Stage> stages) {
        List<String> parts = new ArrayList<>(stages.size());
        for (Stage s : stages) {
            parts.add(s.name() + "=" + num(s.us()));
        }
        return String.join(" ", parts);
    }

    private static String passes(List<LayoutPass> passes) {
        if (passes.isEmpty()) {
            return "0 passes";
        }
        List<String> parts = new ArrayList<>(passes.size());
        for (LayoutPass p : passes) {
            parts.add(p.kind() + " " + p.us() + "us" + (p.counts().isEmpty() ? "" : " (" + p.counts() + ")"));
        }
        return passes.size() + " pass" + (passes.size() == 1 ? "" : "es") + ": " + String.join(", ", parts);
    }

    private static String bus(long drained, List<Published> published) {
        if (drained < 0) {
            return "drained=- published=-   (the bus lane is off)";
        }
        StringBuilder sb = new StringBuilder("drained=").append(drained).append(" published=");
        if (published.isEmpty()) {
            return sb.append("none").toString();
        }
        List<String> parts = new ArrayList<>(published.size());
        for (Published p : published) {
            parts.add(p.topic() + " x" + p.count() + " (" + p.threads() + ")");
        }
        return sb.append(String.join(", ", parts)).toString();
    }

    /** One row as a correlation-log line: the probe's quoting, one physical line, and the frame last. */
    static String csv(RecordedRow r) {
        return csvLine(new StringBuilder(96), r.seq(), r.monoNs(), r.wallNs(), r.thread(), r.lane(), r.kind(),
                r.detail(), r.frame()).toString();
    }

    private static StringBuilder csvLine(StringBuilder sb, long seq, long monoNs, long wallNs, String thread,
                                         String lane, String kind, String detail, long frame) {
        sb.append(seq).append(',').append(monoNs).append(',')
                .append(Instant.ofEpochSecond(0, wallNs)).append(',');
        field(sb, thread).append(',');
        field(sb, lane).append(',');
        field(sb, kind).append(',');
        field(sb, detail).append(',');
        return sb.append(frame);
    }

    private static StringBuilder field(StringBuilder sb, String v) {
        String s = v.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0) {
            return sb.append(s);
        }
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                sb.append('"');
            }
            sb.append(c);
        }
        return sb.append('"');
    }

    private static String cut(String s) {
        String flat = s.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= CELL ? flat : flat.substring(0, CELL - 1) + "~";
    }

    /**
     * {@code meter}: one line of {@code key=value} pairs a script can assert on, then the threads that spent cycles,
     * most first. A share of a core is an estimate from the counters' nominal rate, and its key says so.
     */
    public static String text(MeterReading m) {
        StringBuilder sb = new StringBuilder("ok ms=").append(m.ms())
                .append(m.open() ? " meter=open" : " meter=closed")
                .append(" focus=").append(m.focus())
                .append(" probe=").append(m.probe() ? "on" : "off")
                .append(" log=").append(m.log())
                .append(" iterations=").append(m.iterations())
                .append(" drawn=").append(m.drawn())
                .append(" presented=").append(m.presented());
        MeterReading.Gaps g = m.gaps();
        if (g == null) {
            sb.append(" gaps=0 gap_median_us=- gap_p99_us=- gap_max_us=-");
        } else {
            sb.append(" gaps=").append(g.count()).append(g.partial() ? "(last)" : "")
                    .append(" gap_median_us=").append(g.medianUs())
                    .append(" gap_p99_us=").append(g.p99Us())
                    .append(" gap_max_us=").append(g.maxUs());
        }
        sb.append(" wakes=").append(m.wakes()).append(" coalesced=").append(m.coalesced()).append(" parks=");
        if (m.parks().isEmpty()) {
            sb.append('-');
        } else {
            List<String> parks = new ArrayList<>();
            m.parks().forEach((kind, n) -> parks.add(kind + ":" + n));
            sb.append(String.join(",", parks));
        }
        MeterReading.Layout l = m.layout();
        if (l == null) {
            sb.append(" layout_passes=- laid_out=- measured=- measure_hits=- text_hits=- shifted=-");
        } else {
            sb.append(" layout_passes=").append(l.passes()).append(" laid_out=").append(l.laidOut())
                    .append(" measured=").append(l.measured()).append(" measure_hits=").append(l.measureHits())
                    .append(" text_hits=").append(l.textHits()).append(" shifted=").append(l.shifted());
        }
        MeterReading.Cpu cpu = m.cpu();
        if (cpu == null) {
            sb.append(" cpu=- cpu_missing=").append(word(m.cpuMissing()));
            return sb.toString();
        }
        double pct = cpu.corePercent(m.ms());
        sb.append(" cycles=").append(sci(cpu.processCycles()))
                .append(" cpu_core_pct_est=").append(pct < 0 ? "-" : String.format(Locale.ROOT, "%.2f", pct))
                .append(" nominal_mhz=").append(cpu.nominalHz() <= 0 ? "-" : cpu.nominalHz() / 1_000_000)
                .append(" threads=").append(cpu.threads().size()).append(" more=").append(cpu.more());
        Table t = new Table("thread", "cycles", "share", "name");
        for (MeterReading.ThreadSpend s : cpu.threads()) {
            t.row(Long.toString(s.id()), sci(s.cycles()), share(s.cycles(), cpu.processCycles()),
                    s.name().isEmpty() ? "(unnamed)" : s.name());
        }
        if (cpu.unowned() > 0) {
            t.row("-", sci(cpu.unowned()), share(cpu.unowned(), cpu.processCycles()),
                    "(no living thread: ended threads, and the readings' skew)");
        }
        return sb.append('\n').append(t).toString();
    }

    /** {@code wake}: what each wake earned, what it drew, and how long until the pass it earned began. */
    public static String text(WakeTrials w) {
        List<String> earned = new ArrayList<>();
        List<String> drawn = new ArrayList<>();
        List<Long> latencies = new ArrayList<>();
        for (WakeTrials.Trial t : w.trials()) {
            earned.add(Long.toString(t.earned()));
            drawn.add(Long.toString(t.drawn()));
            if (t.latencyUs() >= 0) {
                latencies.add(t.latencyUs());
            }
        }
        latencies.sort(null);
        StringBuilder sb = new StringBuilder("ok n=").append(w.trials().size())
                .append(" watch_ms=").append(WakeTrials.WATCH_MS)
                .append(" earned=").append(String.join(",", earned))
                .append(" drawn=").append(String.join(",", drawn));
        if (latencies.isEmpty()) {
            return sb.append(" latency_median_us=- latency_p95_us=- latency_max_us=-").toString();
        }
        return sb.append(" latency_median_us=").append(quantile(latencies, 0.5))
                .append(" latency_p95_us=").append(quantile(latencies, 0.95))
                .append(" latency_max_us=").append(latencies.get(latencies.size() - 1)).toString();
    }

    /**
     * {@code ledger}: each kind's opened, closed and live counts since the probe started, then the longest-open
     * resources with their age. The ledger keeps no sizes, and the reply says so rather than printing a zero.
     */
    public static String text(LedgerReading r) {
        sibarum.probe.LedgerSnapshot s = r.ledger();
        long kindsLive = s.kinds().stream().filter(k -> k.live() != 0).count();
        StringBuilder sb = new StringBuilder("ok kinds=").append(s.kinds().size())
                .append(" kinds_live=").append(kindsLive)
                .append(" live=").append(s.live())
                .append(" oldest=").append(s.oldest().size())
                .append(" more=").append(Math.max(0, s.live() - s.oldest().size()))
                .append(" over=since_probe_start bytes=- (the ledger records no sizes)");
        Table kinds = new Table("kind", "opened", "closed", "live");
        for (sibarum.probe.LedgerSnapshot.Kind k : s.kinds()) {
            kinds.row(k.kind(), Long.toString(k.opened()), Long.toString(k.closed()), Long.toString(k.live()));
        }
        sb.append('\n').append(kinds);
        if (!s.oldest().isEmpty()) {
            Table open = new Table("seq", "opened", "age_s", "lane", "thread", "kind");
            for (sibarum.probe.LedgerSnapshot.Open o : s.oldest()) {
                open.row(Long.toString(o.seq()), at(o.openedNanos()),
                        String.format(Locale.ROOT, "%.1f", (r.atNanos() - o.openedNanos()) / 1e9), o.lane(),
                        o.thread(), o.kind());
            }
            sb.append('\n').append(open);
        }
        return sb.toString();
    }

    /** {@code threads}: every native thread, most cycles first, with the JVM's state for a Java thread. */
    public static String text(ThreadsReading t) {
        long busy = t.threads().stream().filter(r -> r.cycles() > 0).count();
        double pct = t.nominalHz() <= 0 || t.ms() <= 0 ? -1
                : t.processCycles() * 100.0 / (t.nominalHz() * (t.ms() / 1000.0));
        StringBuilder sb = new StringBuilder("ok ms=").append(t.ms())
                .append(" threads=").append(t.threads().size())
                .append(" spent=").append(busy)
                .append(" cycles=").append(sci(t.processCycles()))
                .append(" cpu_core_pct_est=").append(pct < 0 ? "-" : String.format(Locale.ROOT, "%.2f", pct))
                .append(" more=").append(Math.max(0, t.threads().size() - ThreadsReading.LISTED));
        Table table = new Table("thread", "cycles", "core_pct_est", "state", "name");
        for (ThreadsReading.Row r : t.threads().subList(0, Math.min(t.threads().size(), ThreadsReading.LISTED))) {
            double p = t.nominalHz() <= 0 || t.ms() <= 0 ? -1 : r.cycles() * 100.0 / (t.nominalHz() * (t.ms() / 1000.0));
            table.row(Long.toString(r.id()), sci(r.cycles()),
                    p < 0 ? "-" : String.format(Locale.ROOT, "%.2f", p), r.state(),
                    r.name().isEmpty() ? "(unnamed)" : r.name());
        }
        if (t.unowned() > 0) {
            table.row("-", sci(t.unowned()), "-", "-", "(no thread alive at the end: ended threads, and the skew)");
        }
        return sb.append('\n').append(table)
                .append("\nunknown lane (vexelray-framework's lane gauges are not on this socket)").toString();
    }

    /**
     * {@code diagnose}: how many rules ran and what they found, a table of findings (each naming the verb with the
     * evidence), then every rule with the threshold it applied or why it could not run.
     */
    public static String text(Diagnosis d) {
        long ran = d.rules().stream().filter(r -> r.unavailable() == null).count();
        StringBuilder sb = new StringBuilder("ok ").append(over(d.span()))
                .append(" since=").append(d.since() == null ? "-" : word(d.since()))
                .append(" rules=").append(d.rules().size())
                .append(" ran=").append(ran)
                .append(" findings=").append(d.findings().size())
                .append(" more=0");
        if (!d.findings().isEmpty()) {
            Table t = new Table("rule", "where", "what", "see");
            for (Diagnosis.Finding f : d.findings()) {
                t.row(f.rule(), f.where(), f.what(), f.see());
            }
            sb.append('\n').append(t);
        }
        for (Diagnosis.Rule r : d.rules()) {
            sb.append("\nrule    ").append(r.name()).append(' ')
                    .append(r.unavailable() == null ? "threshold=" + r.threshold() : "unavailable: " + r.unavailable());
        }
        return sb.toString();
    }

    /** {@code capture} and {@code captured}: which capture, its span and loss, how much of the reach was gone. */
    public static String text(Capture c) {
        Span s = Queries.status(c.rows()).span();
        long frames = Queries.allFrames(c.rows()).size();
        return "ok capture=" + c.number() + " rows=" + c.rows().held() + " " + over(s)
                + " mark=" + at(c.markNs())
                + " reach_ms=" + c.reachNs() / 1_000_000L
                + " cut_ms=" + c.cutNs() / 1_000_000L
                + " frames=" + frames
                + " window=" + word(c.window())
                + " tree_lines=" + (c.tree().isEmpty() ? 0 : c.tree().split("\n").length)
                + " note=" + word(c.note());
    }

    /** The {@code q} quantile of sorted {@code values}, nearest rank. */
    public static long quantile(List<Long> sorted, double q) {
        int rank = (int) Math.ceil(q * sorted.size());
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, rank - 1)));
    }

    private static String sci(long v) {
        return v < 100_000 ? Long.toString(v) : String.format(Locale.ROOT, "%.2e", (double) v).replace("e+0", "e")
                .replace("e+", "e");
    }

    private static String share(long part, long whole) {
        return whole <= 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", part * 100.0 / whole);
    }

    private static String word(String s) {
        return s == null || s.isBlank() ? "-" : s.trim().replace(' ', '_');
    }

    /** Columns padded to their widest cell; the last column is left ragged. */
    private static final class Table {
        private final List<String[]> rows = new ArrayList<>();

        Table(String... header) {
            rows.add(header);
        }

        void row(String... cells) {
            rows.add(cells);
        }

        @Override
        public String toString() {
            int columns = rows.get(0).length;
            int[] width = new int[columns];
            for (String[] r : rows) {
                for (int c = 0; c < columns - 1; c++) {
                    width[c] = Math.max(width[c], r[c].length());
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String[] r : rows) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                for (int c = 0; c < columns; c++) {
                    sb.append(r[c]);
                    if (c < columns - 1) {
                        for (int k = r[c].length(); k < width[c] + 2; k++) {
                            sb.append(' ');
                        }
                    }
                }
            }
            return sb.toString();
        }
    }
}
