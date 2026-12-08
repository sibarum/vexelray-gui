package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.Schema;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every command the documentation shows still means what it meant before Otter (docs/plans/otter.md §3.2: "no line
 * that parses today parses differently tomorrow").
 *
 * <p>The examples are read out of the documents themselves, every code block of {@code docs/guides/ottermate.md} and
 * of {@code docs/reference/automation.md} §5: transcript lines ({@code > click save}, {@code ottermate> settle}),
 * command lines ({@code ottermate --app demo hello}, {@code printf 'find Save\nclick save\n' | ...}) and script files.
 * Each is replayed through the reading the server does now ({@link Automation#targetsOf}, {@link Automation#sigilled})
 * and compared with the reading it had before selectors existed: a target of one bare token is a point when it has a
 * comma, a ref when it is digits, and otherwise a landmark; {@code find} takes text; {@code go} an address.
 */
class DocumentedExamplesTest {

    /** Client options that take a value, so the value is not mistaken for the command. */
    private static final Set<String> VALUED = Set.of("--app", "--pid", "--port", "--script", "--launch-timeout",
            "--timeout", "--window", "--dpi", "--zoom", "--size");

    @Test
    void everyDocumentedCommandReadsAsItDidBeforeSelectors() throws IOException {
        List<String> commands = new ArrayList<>();
        commands.addAll(commands(read("guides/ottermate.md")));
        String reference = read("reference/automation.md");
        int from = reference.indexOf("\n## 5. ");
        int to = reference.indexOf("\n## 6. ");
        assertTrue(from > 0 && to > from, "automation.md has a §5 and a §6");
        commands.addAll(commands(reference.substring(from, to)));
        assertTrue(commands.size() > 80, "the documents have their examples: " + commands.size());

        Set<String> verbs = new java.util.HashSet<>(Schema.verbs(new Windows(List::of)).keySet());
        verbs.add("quit");
        List<String> wrong = new ArrayList<>();
        int targets = 0;
        int otter = 0;
        for (String line : commands) {
            String[] parts = line.split("\\s+", 2);
            String verb = parts[0].toLowerCase(Locale.ROOT);
            String rest = parts.length > 1 ? parts[1] : "";
            if (!verbs.contains(verb)) {
                wrong.add(line + "    (no verb '" + verb + "')");
                continue;
            }
            List<String> before = before(verb, rest);
            List<String> now = new ArrayList<>();
            for (Selector s : Automation.targetsOf(verb, rest)) {
                now.add(reading(s));
            }
            targets += before.size();
            if (rest.indexOf('"') >= 0 || rest.contains("[") || rest.contains(" in ")) {
                // An example written in Otter itself (a quoted name, a filter, a scope): there was no reading of it
                // before to keep. It is checked to parse, which targetsOf above has just done.
                otter++;
                continue;
            }
            if (!before.equals(now)) {
                wrong.add(line + "    (was " + before + ", now " + now + ")");
            }
            if ((verb.equals("find") || verb.equals("go")) && Automation.sigilled(rest) != null) {
                wrong.add(line + "    (" + verb + " now reads it as a selector)");
            }
        }
        assertTrue(targets > 10, "the examples aim at things: " + targets);
        assertTrue(wrong.isEmpty(), "documented commands that changed meaning:\n" + String.join("\n", wrong));
    }

    /** How the server read a target before selectors (Automation.target, as of protocol 1.8). */
    private static List<String> before(String verb, String rest) {
        String r = rest.trim();
        String[] args = r.isEmpty() ? new String[0] : r.split("\\s+");
        return switch (verb) {
            case "move", "click", "rightclick", "down" -> List.of(old(r));
            case "up" -> r.isEmpty() ? List.of() : List.of(old(r));
            case "drag" -> args.length == 2 ? List.of(old(args[0]), old(args[1])) : List.of();
            case "scroll" -> args.length == 3 ? List.of(old(args[0])) : List.of();
            case "touch" -> args.length >= 4 && args.length <= 7 ? List.of(old(args[0])) : List.of();
            case "tap" -> args.length >= 2 && args.length <= 3 ? List.of(old(args[0])) : List.of();
            default -> List.of();
        };
    }

    private static String old(String s) {
        if (s.indexOf(',') >= 0) {
            String[] xy = s.split(",", 2);
            return "point " + Integer.parseInt(xy[0].trim()) + "," + Integer.parseInt(xy[1].trim());
        }
        return s.chars().allMatch(Character::isDigit) ? "ref " + s : "landmark " + s;
    }

    private static String reading(Selector s) {
        if (!s.legacy() && s.landmark() != null) {
            // @save. Before, a landmark registered as "@save", which nothing registers, so the line failed; the guide
            // wrote it meaning the landmark save, and that is what it now names. Its only change is from err to working.
            return "landmark @" + s.landmark();
        }
        if (!s.legacy()) {
            return "selector " + s;
        }
        if (s.isPoint()) {
            return "point " + s.point()[0] + "," + s.point()[1];
        }
        return s.ref() >= 0 ? "ref " + s.ref() : "landmark " + s.landmark();
    }

    private static String read(String doc) throws IOException {
        return Files.readString(Path.of("..", "docs", doc), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** The commands in every fenced block of {@code text}. */
    static List<String> commands(String text) {
        List<String> out = new ArrayList<>();
        boolean in = false;
        for (String raw : text.split("\n")) {
            String line = raw.strip();
            if (line.startsWith("```")) {
                in = !in;
                continue;
            }
            if (!in) {
                continue;
            }
            out.addAll(fromLine(line));
        }
        return out;
    }

    private static List<String> fromLine(String line) {
        String l = uncommented(line);
        if (l.startsWith("ottermate> ")) {
            return one(l.substring("ottermate> ".length()));
        }
        if (l.startsWith("> ")) {
            return one(l.substring(2));
        }
        if (l.startsWith("$ ")) {
            l = l.substring(2);
        }
        if (l.startsWith("printf '")) {
            int end = l.indexOf('\'', 8);
            List<String> out = new ArrayList<>();
            for (String c : l.substring(8, end < 0 ? l.length() : end).split("\\\\n")) {
                out.addAll(one(c));
            }
            return out;
        }
        if (l.contains("(pid ")) {
            return List.of();     // ottermate's own listing of what is running, not a command
        }
        if (l.startsWith("ottermate ") || l.startsWith("if ottermate ")) {
            String[] w = l.substring(l.indexOf("ottermate ") + "ottermate ".length()).split("\\s+");
            List<String> cmd = new ArrayList<>();
            for (int i = 0; i < w.length; i++) {
                if (w[i].equals("--launch")) {
                    break;
                }
                if (VALUED.contains(w[i])) {
                    i++;
                } else if (!w[i].startsWith("-")) {
                    cmd.add(w[i]);
                }
            }
            String c = String.join(" ", cmd);
            return c.equals("list") || c.isEmpty() ? List.of() : one(c);
        }
        // A script file's line: the verb first. Anything else in a block (output, shell, Java) has no command in it;
        // an output line that happens to begin with a verb is read as one, which can only add checks.
        String first = l.split("\\s+", 2)[0];
        return Schema.verbs(new Windows(List::of)).containsKey(first) && !l.contains("=") || Set.of("tree", "settle").contains(l)
                ? one(l) : List.of();
    }

    private static List<String> one(String c) {
        String s = uncommented(c).replace(";", " ").strip();
        if (s.endsWith(" then")) {
            s = s.substring(0, s.length() - 5).strip();
        }
        return s.isEmpty() || s.contains("...") || s.startsWith("ok") || s.startsWith("err") ? List.of() : List.of(s);
    }

    /** {@code line} without a trailing {@code # note} or {@code <- note}, the documents' annotations. */
    private static String uncommented(String line) {
        String s = line;
        int hash = s.indexOf("  #");
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        int arrow = s.indexOf(" <-");
        if (arrow >= 0) {
            s = s.substring(0, arrow);
        }
        return s.strip();
    }
}
