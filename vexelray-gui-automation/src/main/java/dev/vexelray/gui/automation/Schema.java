package dev.vexelray.gui.automation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The socket describing itself (flight-recorder.md §5, *Describing itself*): {@code help <verb>} for one verb's forms,
 * reply fields and units, and {@code help --schema} for every verb as one line of JSON, from which an adapter can
 * generate tool definitions (§7's MCP route).
 *
 * <p><b>The help text is the source.</b> Each verb's forms and description are read from the {@code HELP} lines the
 * verbs' own classes already print, so the schema cannot list a verb {@code help} does not, or the reverse. What
 * the help lines do not say is added here: whether the verb reads or acts, which capability it needs (the same
 * answer the server enforces), and, for the instrument verbs whose first reply line is {@code key=value} pairs, the
 * keys a script can assert on. A verb whose reply is not such a line says {@code "reply":"text"}.
 */
final class Schema {

    /** The help texts, in the order {@code help} prints them. */
    private static final List<String> SOURCES = List.of(Automation.HELP, Windows.HELP, Hearing.HELP,
            RecorderVerbs.HELP, LoopVerbs.HELP, DomainVerbs.HELP, Captures.HELP, Exports.HELP, AutomationServer.HAND_HELP);

    /** Verbs that change the application other than by input (input verbs are {@link Automation#driving}'s). */
    private static final Set<String> ACTS = Set.of("focus", "hand", "export", "hide", "show", "record", "replay", "log",
            "window");

    /** The first-line keys of the verbs whose reply is {@code ok key=value ...}, with units in the keys. */
    private static final Map<String, List<String>> FIELDS = Map.ofEntries(
            Map.entry("hello", List.of("protocol", "app", "pid", "port", "serves", "connections", "hand", "this",
                    "file")),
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

    private Schema() {
    }

    /** One verb as the help lines describe it, plus what they do not say. */
    record Verb(String name, List<String> forms, String description, boolean acts, Capability needs,
                List<String> fields) {
    }

    /** {@code help --schema}, or {@code help <verb>}. */
    static String answer(String rest) {
        String arg = rest.trim();
        Map<String, Verb> verbs = verbs();
        if (arg.equalsIgnoreCase("--schema")) {
            StringBuilder sb = new StringBuilder("ok verbs=").append(verbs.size()).append(" format=jsonl");
            verbs.values().forEach(v -> sb.append('\n').append(json(v)));
            return sb.toString();
        }
        Verb v = verbs.get(arg.toLowerCase(Locale.ROOT).split("\\s+")[0]);
        if (v == null) {
            return "err no verb '" + arg + "'; help lists them, help --schema describes them";
        }
        StringBuilder sb = new StringBuilder("ok verb=").append(v.name())
                .append(" does=").append(v.acts() ? "acts" : "reads")
                .append(" needs=").append(v.needs().name().toLowerCase(Locale.ROOT))
                .append(" reply=").append(v.fields().isEmpty() ? "text" : String.join(",", v.fields()));
        for (String form : v.forms()) {
            sb.append("\nform    ").append(form);
        }
        return sb.append("\nmeans   ").append(v.description()).toString();
    }

    /** Every verb, in help's order, with its forms gathered from every help line that begins with it. */
    static Map<String, Verb> verbs() {
        Map<String, List<String>> forms = new LinkedHashMap<>();
        Map<String, StringBuilder> descriptions = new LinkedHashMap<>();
        String current = null;
        for (String source : SOURCES) {
            for (String line : source.split("\n")) {
                if (line.isBlank() || line.equals("ok")) {
                    continue;
                }
                if (Character.isWhitespace(line.charAt(0))) {
                    if (current != null) {
                        descriptions.get(current).append(' ').append(line.trim());
                    }
                    continue;
                }
                String head = line.split("\\s+", 2)[0];
                if (head.startsWith("<")) {
                    current = null;     // a note on targets, not a verb
                    continue;
                }
                int gap = line.indexOf("  ");
                String form = (gap < 0 ? line : line.substring(0, gap)).trim();
                String said = gap < 0 ? "" : line.substring(gap).trim();
                current = head.toLowerCase(Locale.ROOT);
                forms.computeIfAbsent(current, k -> new ArrayList<>()).add(form);
                StringBuilder d = descriptions.computeIfAbsent(current, k -> new StringBuilder());
                if (!said.isEmpty()) {
                    d.append(d.isEmpty() ? "" : "; ").append(said);
                }
            }
        }
        Map<String, Verb> out = new LinkedHashMap<>();
        forms.forEach((name, f) -> {
            String example = f.get(0).contains(" ") ? f.get(0) : name + " x";
            String rest = example.substring(example.indexOf(' ') + 1);
            boolean acts = Automation.driving(name, "x") || ACTS.contains(name);
            Capability needs = name.equals("hello") || name.equals("help") ? Capability.DIAGNOSTICS
                    : name.equals("hand") ? Capability.CONTROL : Windows.lineNeeds(name + " " + rest);
            out.put(name, new Verb(name, List.copyOf(f), descriptions.get(name).toString(), acts, needs,
                    FIELDS.getOrDefault(name, List.of())));
        });
        return out;
    }

    private static String json(Verb v) {
        StringBuilder sb = new StringBuilder("{\"verb\":").append(str(v.name())).append(",\"forms\":[");
        for (int i = 0; i < v.forms().size(); i++) {
            sb.append(i == 0 ? "" : ",").append(str(v.forms().get(i)));
        }
        sb.append("],\"does\":").append(str(v.acts() ? "acts" : "reads"))
                .append(",\"needs\":").append(str(v.needs().name().toLowerCase(Locale.ROOT)))
                .append(",\"reply\":");
        if (v.fields().isEmpty()) {
            sb.append("\"text\"");
        } else {
            sb.append('[');
            for (int i = 0; i < v.fields().size(); i++) {
                sb.append(i == 0 ? "" : ",").append(str(v.fields().get(i)));
            }
            sb.append(']');
        }
        return sb.append(",\"means\":").append(str(v.description())).append('}').toString();
    }

    private static String str(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
