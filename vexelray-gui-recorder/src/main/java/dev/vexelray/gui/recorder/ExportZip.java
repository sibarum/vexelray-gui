package dev.vexelray.gui.recorder;

import sibarum.probe.Cause;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A capture written as one zip a person or an agent can read cold (docs/plans/export.md, *Export*): everything in it
 * is computed from the capture's rows and tree alone, nothing before the span and nothing after the mark.
 *
 * <ul>
 *   <li>{@code summary.md}, read first: what ran, the span and its loss, frame times, stalls, {@code diagnose}'s
 *       findings, then writes by cause, layout causes, topics by rate, what could not slow, and writes with no cause;</li>
 *   <li>{@code rows.csv}: the span as correlation-log lines with the frame and cause columns;</li>
 *   <li>{@code log.txt}: the span's log records, from their {@code app} rows, each with its cause;</li>
 *   <li>{@code sites.txt}: the {@code @Trace} sites the span names;</li>
 *   <li>{@code tree.txt}: the tree at the mark, its text replaced by its length unless asked to keep it;</li>
 *   <li>{@code frames.txt}: {@code frames worst 20}, then {@code why} for the worst five.</li>
 * </ul>
 */
public final class ExportZip {

    /** The files, in the order they are written. */
    public static final List<String> FILES = List.of("summary.md", "rows.csv", "log.txt", "sites.txt", "tree.txt",
            "frames.txt");


    private ExportZip() {
    }

    /**
     * What was written.
     *
     * @param path  the zip
     * @param bytes its size
     * @param rows  rows exported
     * @param span  the span they cover
     */
    public record Written(Path path, long bytes, long rows, Span span) {
    }

    /**
     * Write {@code capture}, or the part {@code rows} narrowed it to, to {@code path}.
     *
     * @param rows     the rows to export: the capture's, or a {@link Recorder#slice} of them
     * @param about    lines about the run for the summary's head (build, OS, presenter), each {@code key: value}
     * @param withText keep the tree's text, rather than its length
     */
    public static Written write(Path path, Capture capture, Recorder rows, List<String> about, boolean withText)
            throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path partial = path.resolveSibling(path.getFileName() + ".part");
        Span span;
        try (OutputStream file = Files.newOutputStream(partial); ZipOutputStream zip = new ZipOutputStream(file)) {
            StringBuilder csv = new StringBuilder(Replies.ROW_HEADER).append(",cause\n");
            StringBuilder log = new StringBuilder();
            Map<String, String> sites = new TreeMap<>();
            java.util.Set<String> named = new LinkedHashSet<>();
            span = Scan.all(rows, (r, i) -> {
                Replies.appendCsv(csv, r, i).append(',').append(cause(r.cause(i))).append('\n');
                String kind = r.kind(i);
                if (kind.startsWith("log.")) {
                    log.append(Replies.at(r.monoNanos(i))).append(' ')
                            .append(kind.substring(4).toUpperCase(Locale.ROOT)).append(" [").append(r.thread(i))
                            .append("] ").append(r.detail(i)).append("  cause=").append(cause(r.cause(i))).append('\n');
                } else if (kind.equals("trace.site")) {
                    String d = r.detail(i).trim();
                    int sp = d.indexOf(' ');
                    if (sp > 0) {
                        sites.put(d.substring(0, sp), d);
                    }
                } else if (kind.startsWith("trace.") && !kind.equals("trace.text") && !kind.equals("trace.exit")) {
                    String d = r.detail(i).trim();
                    named.add(d.isEmpty() ? kind : d.split(" ", 2)[0]);
                }
            });
            entry(zip, "summary.md", summary(capture, rows, span, about, withText));
            entry(zip, "rows.csv", csv.toString());
            entry(zip, "log.txt", log.isEmpty() ? "(no log rows in the span: the app lane was off, or nothing logged)\n"
                    : log.toString());
            StringBuilder s = new StringBuilder();
            for (String id : named) {
                s.append(sites.getOrDefault(id, id + " (no trace.site row for it in the span)")).append('\n');
            }
            entry(zip, "sites.txt", s.isEmpty() ? "(no @Trace site ran in the span)\n" : s.toString());
            entry(zip, "tree.txt", "# window " + capture.window() + ", at the mark; text "
                    + (withText ? "kept" : "replaced by its length") + "\n" + (withText ? capture.tree()
                    : redact(capture.tree())) + "\n");
            entry(zip, "frames.txt", frames(rows));
        }
        Files.move(partial, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return new Written(path, Files.size(path), rows.held(), span);
    }

    /** The tree with every quoted text replaced by its length: what the interface showed stays in the application. */
    static String redact(String tree) {
        // Scanned, not matched: a regex alternation over a page of text recurses once per character, and a node's
        // name can be a whole paragraph.
        StringBuilder sb = new StringBuilder(tree.length());
        int i = 0;
        while (i < tree.length()) {
            char ch = tree.charAt(i);
            if (ch != '"') {
                sb.append(ch);
                i++;
                continue;
            }
            int j = i + 1;
            int chars = 0;
            while (j < tree.length() && tree.charAt(j) != '"' && tree.charAt(j) != '\n') {
                j += tree.charAt(j) == '\\' && j + 1 < tree.length() ? 2 : 1;
                chars++;
            }
            if (j < tree.length() && tree.charAt(j) == '"') {
                sb.append('<').append(chars).append(" chars>");
                i = j + 1;
            } else {
                sb.append(tree, i, j);     // no closing quote on the line: not a text, kept as it is
                i = j;
            }
        }
        return sb.toString();
    }

    private static String frames(Recorder rows) {
        if (!rows.stamped()) {
            return "(the rows carry no frame stamp, so there are no frames to list)\n";
        }
        StringBuilder sb = new StringBuilder();
        FrameList worst = Queries.worstFrames(rows, 20);
        sb.append(Replies.text(worst)).append("\n\n");
        for (int i = 0; i < Math.min(5, worst.frames().size()); i++) {
            sb.append(Replies.text(Queries.why(rows, worst.frames().get(i).frame()))).append("\n\n");
        }
        return sb.toString();
    }

    private static String summary(Capture c, Recorder rows, Span span, List<String> about, boolean withText) {
        StringBuilder sb = new StringBuilder("# Capture ").append(c.number()).append(": ").append(c.note())
                .append("\n\nRead this first. Every figure below is computed from this capture's rows and tree alone.\n\n");
        sb.append("## The run\n\n");
        for (String a : about) {
            sb.append("- ").append(a).append('\n');
        }
        sb.append("- captured: ").append(java.time.Instant.ofEpochMilli(c.wallNanos() / 1_000_000L)).append('\n');
        sb.append("- window: ").append(c.window()).append("; tree text ").append(withText ? "kept" : "replaced by its length")
                .append(" (tree.txt)\n");
        sb.append("\n## The span\n\n");
        sb.append("- ").append(Replies.over(span)).append(", rows ").append(span.rows()).append('\n');
        sb.append("- reach ").append(c.reachNs() / 1_000_000L).append(" ms to the mark at ").append(Replies.at(c.markNs()))
                .append(c.cutNs() > 0 ? "; the ring had already lost the first " + c.cutNs() / 1_000_000L + " ms of it"
                        : "; the ring held all of it").append('\n');
        sb.append("- dilation: not recorded (export.md M4 has not landed), so frame times are as measured, recorder included\n");

        List<FrameSummary> frames = Queries.allFrames(rows);
        sb.append("\n## Frames\n\n");
        if (frames.isEmpty()) {
            sb.append("No complete frame in the span.\n");
        } else {
            List<Long> took = new ArrayList<>(frames.stream().map(FrameSummary::tookUs).toList());
            took.sort(null);
            sb.append("- ").append(frames.size()).append(" frames, took_us p50=").append(Replies.quantile(took, 0.5))
                    .append(" p95=").append(Replies.quantile(took, 0.95)).append(" p99=")
                    .append(Replies.quantile(took, 0.99)).append(" max=").append(took.get(took.size() - 1))
                    .append(" (frames.txt has the worst, explained)\n");
        }
        GapList gaps = Queries.gaps(rows, GapList.DEFAULT_THRESHOLD_MS);
        sb.append("- stalls: ").append(gaps.stalls()).append(" silences of 100 ms or more that no park covered\n");
        Diagnosis d = Queries.diagnose(rows, null, Map.of());
        sb.append("\n## Findings\n\n```\n").append(Replies.text(d)).append("\n```\n");

        // Writes by cause: the mutation rows, grouped by what began the cause they were made in.
        Map<String, long[]> byCause = new LinkedHashMap<>();
        Map<String, java.util.Set<String>> viaByCause = new LinkedHashMap<>();
        Map<Long, String> causeGroup = new java.util.HashMap<>();
        Map<String, long[]> uncaused = new TreeMap<>();
        Map<String, String> sources = new java.util.HashMap<>();
        Map<String, Integer> layoutCauses = new TreeMap<>();
        Map<String, Integer> topics = new TreeMap<>();
        Scan.all(rows, (r, i) -> {
            if (r.kind(i).equals("cause.source")) {
                String det = r.detail(i);
                int sp = det.indexOf(' ');
                if (sp > 0) {
                    sources.put(det.substring(0, sp), det.substring(sp + 1));
                }
            }
        });
        Scan.all(rows, (r, i) -> {
            String kind = r.kind(i);
            long cause = r.cause(i);
            if (kind.startsWith("mutation ")) {
                String outcome = kind.substring("mutation ".length());
                if (cause == Cause.NONE) {
                    long[] n = uncaused.computeIfAbsent(r.thread(i), k -> new long[3]);
                    count(n, outcome);
                    return;
                }
                String group = causeGroup.computeIfAbsent(cause, k -> group(k, sources));
                count(byCause.computeIfAbsent(group, k -> new long[3]), outcome);
                if (outcome.equals("layout")) {
                    layoutCauses.merge(group + " | " + r.detail(i).replaceAll("node=\\d+", "node=#"), 1, Integer::sum);
                }
            } else if (kind.startsWith("trace.") && !kind.equals("trace.site") && !kind.equals("trace.text")
                    && !kind.equals("trace.exit") && cause != Cause.NONE) {
                viaByCause.computeIfAbsent(causeGroup.computeIfAbsent(cause, k -> group(k, sources)),
                        k -> new LinkedHashSet<>()).add(kind.substring("trace.".length()));
            } else if (r.laneOf(i) == sibarum.probe.Lane.BUS && !kind.startsWith("pump ") && !kind.endsWith(" depth")
                    && !kind.endsWith(" batch") && !kind.endsWith(" dropped")) {
                topics.merge(kind, 1, Integer::sum);
            }
        });
        double seconds = span.isEmpty() ? 0 : Math.max(1e-3, (span.toNs() - span.fromNs()) / 1e9);
        sb.append("\n## Writes by cause\n\n");
        if (byCause.isEmpty()) {
            sb.append("No caused writes in the span (the layout lane traces them: `-Dprobe=layout` or `all`).\n");
        } else {
            sb.append("| cause | via | writes/s | unchanged | laid out |\n|---|---|---|---|---|\n");
            byCause.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                    .forEach(e -> sb.append("| ").append(e.getKey()).append(" | ")
                            .append(String.join(", ", viaByCause.getOrDefault(e.getKey(), java.util.Set.of("-"))))
                            .append(" | ").append(rate(e.getValue()[0], seconds)).append(" | ")
                            .append(pct(e.getValue()[1], e.getValue()[0])).append(" | ")
                            .append(pct(e.getValue()[2], e.getValue()[0])).append(" |\n"));
        }
        sb.append("\n## Layout causes\n\n");
        if (layoutCauses.isEmpty()) {
            sb.append("No edit in the span made the tree lay out.\n");
        } else {
            sb.append("| cause | edit | times |\n|---|---|---|\n");
            layoutCauses.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(20)
                    .forEach(e -> {
                        String[] p = e.getKey().split(" \\| ", 2);
                        sb.append("| ").append(p[0]).append(" | ").append(p[1]).append(" | ").append(e.getValue())
                                .append(" |\n");
                    });
        }
        sb.append("\n## Topics by rate\n\n");
        if (topics.isEmpty()) {
            sb.append("No publish rows in the span (the bus lane was off, or nothing was published).\n");
        } else {
            sb.append("| topic | publishes/s |\n|---|---|\n");
            topics.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(20)
                    .forEach(e -> sb.append("| ").append(e.getKey()).append(" | ").append(rate(e.getValue(), seconds))
                            .append(" |\n"));
        }
        sb.append("\n## What could not slow\n\nNot recorded: export.md M4 (dilation, and the counters for what keeps the "
                + "outside world's time) has not landed.\n");
        sb.append("\n## Writes with no cause, by thread\n\n");
        if (uncaused.isEmpty()) {
            sb.append("None: every write in the span carried a cause.\n");
        } else {
            sb.append("The boundaries nobody wrapped.\n\n| thread | writes/s | unchanged | laid out |\n|---|---|---|---|\n");
            uncaused.entrySet().stream().sorted(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[0])
                    .reversed()).forEach(e -> sb.append("| ").append(e.getKey()).append(" | ")
                    .append(rate(e.getValue()[0], seconds)).append(" | ").append(pct(e.getValue()[1], e.getValue()[0]))
                    .append(" | ").append(pct(e.getValue()[2], e.getValue()[0])).append(" |\n"));
        }
        return sb.toString();
    }

    /** writes, unchanged, laid out. */
    private static void count(long[] n, String outcome) {
        n[0]++;
        if (outcome.equals("unchanged")) {
            n[1]++;
        } else if (outcome.equals("layout")) {
            n[2]++;
        }
    }

    private static String group(long cause, Map<String, String> sources) {
        String[] parts = Cause.format(cause).split("[.]");
        String kind = Cause.kindOf(cause).name().toLowerCase(Locale.ROOT);
        String name = parts.length == 3 ? sources.get(parts[1]) : null;
        return kind + (name == null ? "" : " " + name);
    }

    private static String cause(long cause) {
        return cause == Cause.NONE ? "0" : Cause.format(cause);
    }

    private static String rate(long n, double seconds) {
        return seconds <= 0 ? "-" : String.format(Locale.ROOT, "%.1f", n / seconds);
    }

    private static String pct(long part, long whole) {
        return whole <= 0 ? "-" : String.format(Locale.ROOT, "%.0f%%", part * 100.0 / whole);
    }

    private static void entry(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
