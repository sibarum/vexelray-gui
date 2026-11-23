package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.SemanticNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code get} and {@code expect} (docs/plans/otter.md §3.3, §3.4): a node's published facts as {@code key value} lines
 * in a fixed order, and a verdict on one of them.
 *
 * <p><b>Only what is published.</b> Every value comes from the two read-models a selector resolves against, and nothing
 * reaches into the retained tree (automation.md §10). A fact neither read-model carries is refused by name with the
 * read-model that would have to carry it, never printed empty: an empty value reads as a real one.
 *
 * <p><b>A verdict reads the frame current when it runs, and does not wait.</b> Waiting is {@code await}; an instrument
 * that blurs "is" with "eventually is" passes cases a person fails (automation-cli.md §5).
 */
final class Facts {

    /** The keys, in the order {@code get} prints them. A key that does not apply to a node is left out of its listing. */
    static final List<String> KEYS = List.of("role", "name", "landmark", "text", "caret", "selection", "box",
            "visible", "clipped", "content", "scroll", "focused", "editable", "disabled", "held", "focusable", "count",
            "index", "level", "in");

    /** Facts a script will ask for that no read-model publishes yet, and what would have to publish them. */
    private static final Map<String, String> UNPUBLISHED = Map.ofEntries(
            Map.entry("unclip", "the paint read-model (otter.md §5)"),
            Map.entry("opacity", "the paint read-model (otter.md §5)"),
            Map.entry("translate", "the paint read-model (otter.md §5)"),
            Map.entry("background", "the paint read-model (otter.md §5)"),
            Map.entry("selected", "a SemanticNode field the widget declares (otter.md §5)"),
            Map.entry("expanded", "a SemanticNode field the widget declares (otter.md §5)"),
            Map.entry("checked", "a SemanticNode field the widget declares (otter.md §5)"),
            Map.entry("enabled", "nothing: it is published as disabled (get <target> disabled)"));

    /** The verdicts that are a state of one node: {@code expect <target> clipped}. */
    private static final String STATES = "exists, absent, " + String.join(", ", Selector.State.words());

    private Facts() {
    }

    /** Every published fact of {@code id} that applies to it, in {@link #KEYS} order. */
    static Map<String, String> of(Selector.View v, long id) {
        SemanticNode n = v.sem().node(id);
        NodeLayout box = v.layout().node(id);
        Map<String, String> f = new LinkedHashMap<>();
        f.put("role", n.role());
        f.put("name", n.name());
        f.put("landmark", n.landmark().isEmpty() ? "" : "@" + n.landmark());
        if (n.text() != null) {
            f.put("text", n.text());
        }
        if (n.editable()) {
            f.put("caret", String.valueOf(n.caret()));
            f.put("selection", n.selectStart() < 0 || n.selectStart() == n.selectEnd() ? "none"
                    : n.selectStart() + ".." + n.selectEnd());
        }
        if (box.present()) {
            f.put("box", rect(box.rect()));
            f.put("visible", !n.visible() ? "no (hidden)" : box.clippedAway() ? "no (clipped away)"
                    : rect(box.visibleRect()));
            f.put("clipped", yes(box.clipped()));
            f.put("content", rect(box.content()));
            if (box.overflowX() || box.overflowY()) {
                f.put("scroll", Math.round(box.scrollX()) + "," + Math.round(box.scrollY()) + " of "
                        + Math.round(box.contentW()) + "x" + Math.round(box.contentH()));
            }
        } else {
            f.put("visible", "no (not laid out)");
        }
        f.put("focused", yes(n.focused()));
        f.put("editable", yes(n.editable()));
        f.put("disabled", yes(n.disabled()));
        f.put("held", yes(n.held()));
        f.put("focusable", yes(n.focusable()));
        if (n.itemCount() >= 0) {
            f.put("count", String.valueOf(n.itemCount()));
        }
        if (n.itemIndex() >= 0) {
            f.put("index", String.valueOf(n.itemIndex()));
        }
        if (n.itemLevel() >= 0) {
            f.put("level", String.valueOf(n.itemLevel()));
        }
        String in = Selector.nearestLandmark(v.sem(), n);
        f.put("in", in == null ? "" : "@" + in);
        return f;
    }

    /** {@code get <target> [key]}. */
    static String get(Selector.View v, String rest) {
        List<Selector.Token> t = Selector.tokens(rest);
        if (t.isEmpty()) {
            return "err get needs a target, and optionally a key: get button \"Save\" box";
        }
        Selector.Parsed p = Selector.prefix(t, 0);
        if (t.size() - p.next() > 1) {
            return "err get takes one key after its target, and '" + t.get(p.next() + 1).source() + "' is extra";
        }
        long id = p.selector().resolve(v);
        Map<String, String> facts = of(v, id);
        if (p.next() < t.size()) {
            String key = t.get(p.next()).text().toLowerCase(Locale.ROOT);
            String value = value(facts, key, id);
            return "ok " + value.replace("\n", "\\n");
        }
        StringBuilder sb = new StringBuilder("ok #").append(id);
        facts.forEach((k, val) -> sb.append('\n')
                .append((String.format(Locale.ROOT, "%-10s", k) + val.replace("\n", "\\n")).stripTrailing()));
        return sb.toString();
    }

    /** One fact, or a refusal saying why it is not there: not a key, not published, or not one this node has. */
    private static String value(Map<String, String> facts, String key, long id) {
        String v = facts.get(key);
        if (v != null) {
            return v;
        }
        if (UNPUBLISHED.containsKey(key)) {
            throw new Selector.Refusal(key + " is not published: it needs " + UNPUBLISHED.get(key));
        }
        if (KEYS.contains(key)) {
            throw new Selector.Refusal("node " + id + " has no " + key + ": " + why(key));
        }
        throw new Selector.Refusal("no key '" + key + "'; get knows " + String.join(", ", KEYS));
    }

    private static String why(String key) {
        return switch (key) {
            case "text" -> "it is not a text node";
            case "caret", "selection" -> "it is not editable";
            case "scroll" -> "it does not scroll";
            case "box", "clipped", "content" -> "it has no laid-out box";
            default -> "it does not declare one";
        };
    }

    /**
     * {@code expect <target> <state>}, {@code expect <target> <key> = <value>}, {@code ... != <value>} or
     * {@code ... ~ <text>} (contains, case-insensitive). {@code ok} when it holds; otherwise {@code err expected ...,
     * was ...} with the node's box and what of it is visible, which is the first thing a reader of the failure needs.
     */
    static String expect(Selector.View v, String rest) {
        List<Selector.Token> t = Selector.tokens(rest);
        if (t.isEmpty()) {
            return "err expect needs a target and what to expect: " + STATES + ", or <key> = <value>";
        }
        Selector.Parsed p = Selector.prefix(t, 0);
        Selector sel = p.selector();
        int i = p.next();
        if (i >= t.size()) {
            return "err expect " + sel + " needs what to expect: " + STATES + ", or <key> = <value>";
        }
        Selector.Token what = t.get(i);
        if (i + 1 == t.size() && what.kind() == Selector.TokenKind.WORD) {
            return state(v, sel, what.text().toLowerCase(Locale.ROOT));
        }
        String key = what.text().toLowerCase(Locale.ROOT);
        String op;
        int valueAt;
        if (i + 1 < t.size() && t.get(i + 1).kind() == Selector.TokenKind.CONTAINS) {
            op = "~";
            valueAt = i + 1;
        } else if (i + 2 <= t.size() && t.get(i + 1).kind() == Selector.TokenKind.WORD
                && List.of("=", "!=", "~").contains(t.get(i + 1).text())) {
            op = t.get(i + 1).text();
            valueAt = i + 2;
        } else {
            return "err expect " + sel + " " + what.source() + " is not a verdict: " + STATES
                    + ", or <key> = <value>, <key> != <value>, <key> ~ <text>";
        }
        StringBuilder want = new StringBuilder();
        for (int k = valueAt; k < t.size(); k++) {
            Selector.Token w = t.get(k);
            boolean quoted = w.kind() == Selector.TokenKind.STRING || w.kind() == Selector.TokenKind.CONTAINS;
            want.append(want.isEmpty() ? "" : " ").append(quoted ? w.text() : w.source());
        }
        long id = sel.resolve(v);
        Map<String, String> facts = of(v, id);
        String was = value(facts, key, id);
        String wanted = want.toString();
        boolean holds = switch (op) {
            case "=" -> was.equals(wanted);
            case "!=" -> !was.equals(wanted);
            default -> was.toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT));
        };
        return holds ? "ok" : "err expected " + key + " " + op + " " + wanted + ", was " + (was.isEmpty() ? "\"\"" : was)
                + where(facts);
    }

    private static String state(Selector.View v, Selector sel, String word) {
        if (word.equals("exists")) {
            sel.resolve(v);         // exactly one, or the refusal that says nothing or which
            return "ok";
        }
        if (word.equals("absent")) {
            List<Long> found = sel.all(v);
            if (found.isEmpty()) {
                return "ok";
            }
            List<String> refs = new ArrayList<>();
            for (long id : found) {
                refs.add("#" + id);
            }
            return "err expected " + sel + " absent, and " + found.size() + (found.size() == 1 ? " node matches: "
                    : " nodes match: ") + String.join(" ", refs);
        }
        Selector.State state = Selector.State.named(word);
        if (state == null) {
            return "err expect " + sel + " " + word + " is not a verdict: " + STATES
                    + ", or <key> = <value>, <key> != <value>, <key> ~ <text>";
        }
        long id = sel.resolve(v);
        if (state.holds(v.sem().node(id), v.layout().node(id))) {
            return "ok";
        }
        return "err expected " + sel + " " + word + ", and it is not" + where(of(v, id));
    }

    /** {@code (box ..., visible ...)}: where the node was put, and what of it can be seen. */
    private static String where(Map<String, String> facts) {
        return facts.containsKey("box") ? " (box " + facts.get("box") + ", visible " + facts.get("visible") + ")"
                : " (" + facts.get("visible") + ")";
    }

    static String rect(Rect r) {
        return Math.round(r.x()) + "," + Math.round(r.y()) + " " + Math.round(r.w()) + "x" + Math.round(r.h());
    }

    private static String yes(boolean b) {
        return b ? "yes" : "no";
    }
}
