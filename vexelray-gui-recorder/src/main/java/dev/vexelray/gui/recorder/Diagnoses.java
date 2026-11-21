package dev.vexelray.gui.recorder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The rules {@code diagnose} runs (flight-recorder.md §5, *Diagnosis*), each over rows the ring already holds. Nine
 * are named in the plan; a rule whose evidence no row records yet is listed with why, rather than left out, so the
 * list of rules is the same on every run and a missing rule is visible as missing.
 *
 * <p>Thresholds are the rules' opinions, so each has a default, each is printed with the finding, and each can be set
 * per call as {@code name=value} with its unit ({@code frame-over-budget=8ms}).
 */
final class Diagnoses {

    /** Every rule, in the order they are listed, with its default threshold or why it cannot run yet. */
    private static final List<String[]> RULES = List.of(
            new String[]{"frame-over-budget", "16.6ms", null},
            new String[]{"wake-drew-nothing", "1", null},
            new String[]{"not-idling-unfocused", "-",
                    "the rows do not say which focus each park was decided with; meter's focus= and parks= do"},
            new String[]{"mailbox-growth", "-", "needs the atchung topic registry and tap (the bus domain)"},
            new String[]{"message-storm", "-", "needs the atchung topic registry and tap (the bus domain)"},
            new String[]{"main-thread-stall", "100ms", null},
            new String[]{"gc-during-animation", "-", "the probe has no gc rows (heap, flight-recorder.md Q5)"},
            new String[]{"missed-vblank", "-", "no row marks a vblank; the presenter keeps no statistics (gpu)"},
            new String[]{"resource-leak", "10", null});

    /** The most frames a finding names before it says how many more. */
    private static final int NAMED = 5;

    private Diagnoses() {
    }

    static Diagnosis run(Recorder recorder, String since, Map<String, String> asked) {
        Map<String, String> thresholds = new LinkedHashMap<>();
        for (String[] r : RULES) {
            thresholds.put(r[0], r[1]);
        }
        asked.forEach((rule, value) -> {
            String[] def = RULES.stream().filter(r -> r[0].equals(rule)).findFirst().orElseThrow(() ->
                    new IllegalArgumentException("diagnose has no rule '" + rule + "'; its rules are "
                            + String.join(", ", RULES.stream().map(r -> r[0]).toList())));
            if (def[2] != null) {
                throw new IllegalArgumentException(rule + " cannot run yet, so it takes no threshold: " + def[2]);
            }
            thresholds.put(rule, value.trim().toLowerCase(Locale.ROOT));
        });
        long overBudgetUs = micros(thresholds.get("frame-over-budget"), "frame-over-budget");
        long stallMs = micros(thresholds.get("main-thread-stall"), "main-thread-stall") / 1_000L;
        long wakes = count(thresholds.get("wake-drew-nothing"), "wake-drew-nothing");
        long leak = count(thresholds.get("resource-leak"), "resource-leak");

        // Where "since" starts: the latest agent.mark whose note contains it, by frame and by seq.
        long[] mark = {-1, -1};
        if (since != null) {
            Scan.all(recorder, (rows, i) -> {
                if (rows.kind(i).equals("agent.mark") && Scan.contains(rows.detail(i), since)) {
                    mark[0] = rows.frame(i);
                    mark[1] = rows.seq(i);
                }
            });
            if (mark[1] < 0) {
                throw new IllegalArgumentException("no mark containing '" + since + "' is in the ring");
            }
        }

        List<Diagnosis.Rule> rules = new ArrayList<>();
        List<Diagnosis.Finding> findings = new ArrayList<>();
        List<FrameSummary> frames = Queries.allFrames(recorder).stream().filter(f -> f.frame() > mark[0]).toList();
        String noFrames = recorder.stamped() ? null : "the rows carry no frame stamp (Windows built without LoopCounters)";
        // A tally of opens and closes by kind, and the span read, in one pass.
        Map<String, long[]> resources = new TreeMap<>();
        Span span = Scan.all(recorder, (rows, i) -> {
            if (rows.seq(i) <= mark[1]) {
                return;
            }
            String kind = rows.kind(i);
            boolean open = kind.equals("open");
            if (open || kind.equals("close")) {
                String d = rows.detail(i);
                int hash = d.lastIndexOf(" #");
                long[] n = resources.computeIfAbsent(hash > 0 ? d.substring(0, hash) : d, k -> new long[2]);
                n[open ? 0 : 1]++;
            }
        });

        for (String[] r : RULES) {
            String name = r[0];
            String unavailable = r[2];
            if (unavailable == null && noFrames != null
                    && (name.equals("frame-over-budget") || name.equals("wake-drew-nothing"))) {
                unavailable = noFrames;
            }
            rules.add(new Diagnosis.Rule(name, unavailable == null ? thresholds.get(name) : "-", unavailable));
            if (unavailable != null) {
                continue;
            }
            switch (name) {
                case "frame-over-budget" -> {
                    List<FrameSummary> over = frames.stream().filter(f -> f.tookUs() > overBudgetUs)
                            .sorted((a, b) -> Long.compare(b.tookUs(), a.tookUs())).toList();
                    if (!over.isEmpty()) {
                        FrameSummary worst = over.get(0);
                        findings.add(new Diagnosis.Finding(name, "frames " + named(over),
                                over.size() + " frame" + (over.size() == 1 ? "" : "s") + " over "
                                        + thresholds.get(name) + "; the worst took "
                                        + String.format(Locale.ROOT, "%.1fms", worst.tookUs() / 1000.0) + ", most in "
                                        + worst.stage(), "why " + worst.frame()));
                    }
                }
                case "wake-drew-nothing" -> {
                    List<FrameSummary> empty = frames.stream()
                            .filter(f -> f.woke().equals("wake") && f.drawn().equals("no")).toList();
                    if (empty.size() >= wakes) {
                        findings.add(new Diagnosis.Finding(name, "frames " + named(empty),
                                empty.size() + " frame" + (empty.size() == 1 ? "" : "s")
                                        + " woken by a wake drew nothing (at least " + wakes + ")",
                                "why " + empty.get(0).frame()));
                    }
                }
                case "main-thread-stall" -> {
                    GapList gaps = Queries.gaps(recorder, stallMs);
                    List<Gap> stalls = gaps.gaps().stream().filter(Gap::stall)
                            .filter(g -> g.to().frame() > mark[0]).toList();
                    if (!stalls.isEmpty()) {
                        Gap longest = stalls.stream().max((a, b) -> Long.compare(a.gapNs(), b.gapNs())).get();
                        findings.add(new Diagnosis.Finding(name, "before frame " + longest.to().frame()
                                        + (stalls.size() > 1 ? " and " + (stalls.size() - 1) + " more" : ""),
                                stalls.size() + " silence" + (stalls.size() == 1 ? "" : "s") + " of "
                                        + thresholds.get(name) + " or more that no park covered; the longest "
                                        + String.format(Locale.ROOT, "%.0fms", longest.gapNs() / 1e6) + " ("
                                        + longest.verdict() + ")", "gaps " + stallMs));
                    }
                }
                case "resource-leak" -> resources.forEach((kind, n) -> {
                    long net = n[0] - n[1];
                    if (net >= leak) {
                        findings.add(new Diagnosis.Finding(name, kind, "opened " + n[0] + ", closed " + n[1]
                                + " over the span: " + net + " more open (at least " + leak + ")", "ledger"));
                    }
                });
                default -> {
                    // Every rule that runs has a case above; one listed as unavailable never reaches here.
                }
            }
        }
        return new Diagnosis(span, since, rules, findings);
    }

    private static String named(List<FrameSummary> frames) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < Math.min(NAMED, frames.size()); i++) {
            names.add(Long.toString(frames.get(i).frame()));
        }
        return String.join(",", names) + (frames.size() > NAMED ? " +" + (frames.size() - NAMED) : "");
    }

    /** A duration with its unit, {@code ms} or {@code us}, in microseconds. */
    private static long micros(String value, String rule) {
        try {
            if (value.endsWith("ms")) {
                return Math.round(Double.parseDouble(value.substring(0, value.length() - 2)) * 1_000.0);
            }
            if (value.endsWith("us")) {
                return Long.parseLong(value.substring(0, value.length() - 2));
            }
        } catch (NumberFormatException e) {
            // said below
        }
        throw new IllegalArgumentException(rule + " takes a duration with its unit (16.6ms, 8000us), not '" + value
                + "'");
    }

    private static long count(String value, String rule) {
        try {
            long n = Long.parseLong(value);
            if (n >= 1) {
                return n;
            }
        } catch (NumberFormatException e) {
            // said below
        }
        throw new IllegalArgumentException(rule + " takes a count of at least 1, not '" + value + "'");
    }
}
