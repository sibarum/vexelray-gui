package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.Hearing;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the window's verbs say of themselves, for {@code help <verb>} and {@code help --schema}: vexelray-runtime-automation's
 * {@code Schema} reads them from the commands served ({@code Commands.help}, {@code changes}, {@code fields}), so
 * {@link Automation} and {@link Windows} hand these. They were this module's {@code Schema}'s own tables until the
 * socket's windowless half moved to the runtime (vexelray-framework's runtime-migration.md, MQ5); the server adds the
 * hand's help and {@code hello}'s fields itself.
 */
final class Verbs {

    private Verbs() {
    }

    /** The help texts, in the order {@code help} prints them. */
    static final List<String> HELP = List.of(Automation.HELP, Windows.HELP, Hearing.HELP, RecorderVerbs.HELP,
            LoopVerbs.HELP, DomainVerbs.HELP, Captures.HELP, Exports.HELP);

    /** Verbs that change the application other than by input (input verbs are {@link Automation#driving}'s). */
    static final Set<String> ACTS = Set.of("focus", "export", "hide", "show", "close", "record", "replay", "log", "window");

    /** The first-line keys of the verbs whose reply is {@code ok key=value ...}, with units in the keys. */
    static final Map<String, List<String>> FIELDS = Map.ofEntries(
            Map.entry("size", List.of("<w>x<h>", "zoom", "dpi", "em", "focus")),
            Map.entry("recorder", List.of("rows", "capacity_rows", "over", "lost", "lost_total", "rate_rows_per_s",
                    "frames", "frame_stamp", "ring_mb", "sink_failures", "lanes")),
            Map.entry("rows", List.of("rows", "over", "lost", "more")),
            Map.entry("gaps", List.of("gaps", "stalls", "threshold_ms", "over", "lost", "more")),
            Map.entry("frames", List.of("frames", "order", "held", "over", "lost", "more")),
            Map.entry("why", List.of("frame", "at", "took_us", "drawn", "presented", "over", "lost")),
            Map.entry("diagnose", List.of("over", "lost", "since", "rules", "ran", "findings", "more")),
            Map.entry("meter", List.of("ms", "meter", "focus", "probe", "log", "iterations", "drawn", "presented",
                    "gaps", "gap_median_us", "gap_p99_us", "gap_max_us", "wakes", "coalesced", "parks",
                    "layout_passes", "laid_out", "measured", "measure_hits", "text_hits", "shifted", "cycles",
                    "cpu_core_pct_est", "nominal_mhz", "threads", "more", "cpu", "cpu_missing")),
            Map.entry("wake", List.of("n", "watch_ms", "earned", "drawn", "latency_median_us", "latency_p95_us",
                    "latency_max_us")),
            Map.entry("focus", List.of("focus", "override")),
            Map.entry("ledger", List.of("kinds", "kinds_live", "live", "oldest", "more", "over", "bytes")),
            Map.entry("threads", List.of("ms", "threads", "spent", "cycles", "cpu_core_pct_est", "more")));
}
