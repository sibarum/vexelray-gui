package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.layout.LayoutSnapshot;
import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.SemanticSnapshot;
import dev.vexelray.gui.core.model.NodeKind;
import dev.vexelray.gui.core.model.SemanticNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * A target, as Otter writes one (docs/plans/otter.md §3.2): a point, a ref, a landmark, or a <b>query</b> that names a
 * node by what it is, and its resolution against a frame's two read-models to <b>exactly one</b> node.
 *
 * <pre>
 * target    := point | ref | landmark | query
 * point     := INT "," INT                         120,340
 * ref       := "#" INT                             #41          (a bare 41 still works: legacy)
 * landmark  := "@" NAME                            @tree        (a bare tree still works: legacy)
 * query     := step ( "in" scope )*
 * step      := ROLE? match? filter* pick?
 * match     := STRING                              "C:"         exact, case-sensitive
 *            | "~" STRING                          ~"volume"    contains, case-insensitive
 * filter    := "[" STATE "]"                       [focused] [visible] [clipped] [editable]
 * pick      := ":" ( INT | "first" | "last" )      row:2        1-based, in paint order
 * scope     := landmark | ref | step | "(" query ")"
 * </pre>
 *
 * <p><b>One rule for an answer, and it is not first-match-wins.</b> A query that matches no node, or more than one
 * without a pick, is a {@link Refusal}, and an ambiguous one lists every candidate with the selector that would have
 * picked it ({@link #suggest}). That suggestion rule is shared on purpose: the ambiguity error, {@code find} and a future
 * recorder all name a node the same way, so a person who records a session and an agent who reads an error are taught
 * the same names.
 *
 * <p><b>Backwards compatible by construction.</b> A target that is one bare token keeps its meaning: digits are a ref,
 * a comma makes a point, anything else is a landmark (or a {@code window/landmark} address). Every new form is either
 * sigilled ({@code #}, {@code @}, {@code ~}, {@code :}, {@code [}, a quote) or more than one token, so a line that parsed
 * before parses the same way now. Inside a query a bare word is a role ({@code textfield in dialog "Rename"}), and a
 * bare word alone stays the landmark it always was ({@code click button} is the landmark {@code button}).
 *
 * <p><b>What counts as a candidate</b> is what {@code tree} lists: a node with a role, a name, a landmark, or focus, or
 * one that scrolls. That is the proposal of otter.md §7, still open there; a bare unnamed box is reachable by a landmark
 * and not by a query. A bare text node whose name is its matched ancestor's name is that ancestor's label, not a second
 * candidate, so {@code "Save"} names the button and not also the word on it.
 *
 * <p>Pure: it reads the two snapshots it is handed and nothing else, so it is tested against any tree a test builds.
 */
public final class Selector {

    /** A selector that cannot be resolved as asked, with the reply to give: what matched, and what to write instead. */
    public static final class Refusal extends IllegalArgumentException {

        Refusal(String message) {
            super(message);
        }
    }

    private final String text;
    private final int[] point;
    private final Chooser chooser;
    private final boolean legacy;

    private Selector(String text, int[] point, Chooser chooser, boolean legacy) {
        this.text = text;
        this.point = point;
        this.chooser = chooser;
        this.legacy = legacy;
    }

    // --- parsing -------------------------------------------------------------

    /** The whole of {@code text} as one target, or a {@link Refusal} saying why it is not one. */
    public static Selector parse(String text) {
        List<Token> tokens = tokens(text);
        if (tokens.isEmpty()) {
            throw new Refusal("needs a target: a ref, @landmark, x,y, or a selector like button \"Save\"");
        }
        Parsed p = prefix(tokens, 0);
        if (p.next() != tokens.size()) {
            throw new Refusal("'" + text.trim() + "' is not one target: '" + tokens.get(p.next()).source()
                    + "' is left over");
        }
        return p.selector();
    }

    /**
     * The longest target at the head of {@code tokens} from {@code from}, and where it ends: for a verb whose target is
     * followed by arguments of its own ({@code scroll <target> dx dy}, {@code drag <from> to <to>}).
     */
    static Parsed prefix(List<Token> tokens, int from) {
        if (from >= tokens.size()) {
            throw new Refusal("needs a target: a ref, @landmark, x,y, or a selector like button \"Save\"");
        }
        Token t = tokens.get(from);
        if (t.kind() == TokenKind.WORD && !continues(tokens, from + 1)) {
            String w = t.text();
            if (POINT.matcher(w).matches()) {
                String[] xy = w.split(",", 2);
                return new Parsed(new Selector(w, new int[]{Integer.parseInt(xy[0].trim()), Integer.parseInt(xy[1].trim())},
                        null, true), from + 1);
            }
            if (w.chars().allMatch(Character::isDigit)) {
                return new Parsed(new Selector(w, null, new Ref(Long.parseLong(w)), true), from + 1);
            }
            return new Parsed(new Selector(w, null, new Landmark(w), true), from + 1);
        }
        int[] at = {from};
        Chooser c = query(tokens, at);
        return new Parsed(new Selector(join(tokens, from, at[0]), null, c, false), at[0]);
    }

    /** The legacy landmark {@code spec}, taken whole, spaces and all: a line from before selectors, read as it was. */
    static Selector landmarkNamed(String spec) {
        return new Selector(spec, null, new Landmark(spec), true);
    }

    /** A target and the index of the first token after it. */
    record Parsed(Selector selector, int next) {
    }

    private static final java.util.regex.Pattern POINT = java.util.regex.Pattern.compile("-?\\d+\\s*,\\s*-?\\d+");

    /** Whether the token at {@code i} carries on a step begun by a bare word: a match, a filter, a pick, or {@code in}. */
    private static boolean continues(List<Token> tokens, int i) {
        if (i >= tokens.size()) {
            return false;
        }
        Token t = tokens.get(i);
        return t.kind() == TokenKind.STRING || t.kind() == TokenKind.CONTAINS || t.kind() == TokenKind.FILTER
                || t.kind() == TokenKind.PICK || t.isWord("in") && i + 1 < tokens.size();
    }

    private static Chooser query(List<Token> tokens, int[] at) {
        Chooser head = step(tokens, at, true);
        List<Chooser> scopes = new ArrayList<>();
        List<String> written = new ArrayList<>();
        while (at[0] < tokens.size() && tokens.get(at[0]).isWord("in")) {
            at[0]++;
            if (at[0] >= tokens.size()) {
                throw new Refusal("'in' needs a scope after it: @landmark, #ref, or a step");
            }
            int start = at[0];
            scopes.add(scope(tokens, at));
            written.add(join(tokens, start, at[0]));
        }
        return scopes.isEmpty() ? head : new Scoped(head, scopes, written);
    }

    private static Chooser scope(List<Token> tokens, int[] at) {
        Token t = tokens.get(at[0]);
        if (t.kind() == TokenKind.OPEN) {
            at[0]++;
            Chooser inner = query(tokens, at);
            if (at[0] >= tokens.size() || tokens.get(at[0]).kind() != TokenKind.CLOSE) {
                throw new Refusal("a '(' in a selector needs its ')'");
            }
            at[0]++;
            return inner;
        }
        return step(tokens, at, false);
    }

    /**
     * One step, or the single-node form standing in a step's place ({@code @x}, {@code #n}, bare digits). {@code head}
     * says whether it begins the query, where a bare word alone would already have been taken as a legacy landmark.
     */
    private static Chooser step(List<Token> tokens, int[] at, boolean head) {
        Token t = tokens.get(at[0]);
        if (t.kind() == TokenKind.LANDMARK) {
            at[0]++;
            return new Landmark(t.text());
        }
        if (t.kind() == TokenKind.REF) {
            at[0]++;
            return new Ref(Long.parseLong(t.text()));
        }
        if (t.kind() == TokenKind.WORD && t.text().chars().allMatch(Character::isDigit) && !t.text().isEmpty()) {
            at[0]++;
            return new Ref(Long.parseLong(t.text()));
        }
        String role = null;
        String exact = null;
        String contains = null;
        Set<State> filters = new LinkedHashSet<>();
        int pick = 0;          // 0 none, n > 0 the n-th, -1 the last
        int start = at[0];
        if (t.kind() == TokenKind.WORD && !t.isWord("in")) {
            role = t.text();
            at[0]++;
        }
        if (at[0] < tokens.size() && tokens.get(at[0]).kind() == TokenKind.STRING) {
            exact = tokens.get(at[0]++).text();
        } else if (at[0] < tokens.size() && tokens.get(at[0]).kind() == TokenKind.CONTAINS) {
            contains = tokens.get(at[0]++).text();
        }
        while (at[0] < tokens.size() && tokens.get(at[0]).kind() == TokenKind.FILTER) {
            String word = tokens.get(at[0]++).text().toLowerCase(Locale.ROOT);
            State state = State.named(word);
            if (state == null) {
                throw new Refusal("no state [" + word + "]; a filter is one of " + State.words());
            }
            filters.add(state);
        }
        if (at[0] < tokens.size() && tokens.get(at[0]).kind() == TokenKind.PICK) {
            String p = tokens.get(at[0]++).text();
            pick = p.equals("first") ? 1 : p.equals("last") ? -1 : Integer.parseInt(p);
            if (pick == 0) {
                throw new Refusal("a pick counts from 1 (row:1 is the first), or says first or last");
            }
        }
        if (at[0] == start) {
            throw new Refusal("'" + t.source() + "' cannot begin a selector step: write a role, a \"name\", "
                    + "~\"part of a name\", a [state], @landmark or #ref");
        }
        if (role != null && role.indexOf(',') >= 0) {
            throw new Refusal("'" + role + "' is a point, and a point is a target on its own, not part of a selector");
        }
        return new Step(role, exact, contains, List.copyOf(filters), pick);
    }

    // --- tokens --------------------------------------------------------------

    enum TokenKind { WORD, STRING, CONTAINS, FILTER, PICK, LANDMARK, REF, OPEN, CLOSE }

    /** One token: its kind, its value (unquoted, unsigilled), and how it was written, for messages. */
    record Token(TokenKind kind, String text, String source) {

        boolean isWord(String w) {
            return kind == TokenKind.WORD && text.equals(w);
        }
    }

    /**
     * {@code text} as tokens. A quoted string keeps its spaces and takes {@code \"} and {@code \\} as escapes; {@code ~}
     * before a string makes it a contains match; {@code [state]} is a filter; {@code :n} after anything is a pick, so
     * {@code row:2} is two tokens; {@code @name} a landmark; {@code #n} a ref.
     */
    static List<Token> tokens(String text) {
        List<Token> out = new ArrayList<>();
        String s = text == null ? "" : text;
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            int start = i;
            if (c == '"' || c == '~' && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                boolean contains = c == '~';
                i += contains ? 2 : 1;
                StringBuilder sb = new StringBuilder();
                boolean closed = false;
                while (i < s.length()) {
                    char d = s.charAt(i++);
                    if (d == '\\' && i < s.length()) {
                        sb.append(s.charAt(i++));
                    } else if (d == '"') {
                        closed = true;
                        break;
                    } else {
                        sb.append(d);
                    }
                }
                if (!closed) {
                    throw new Refusal("a quoted name needs its closing quote: " + s.substring(start));
                }
                out.add(new Token(contains ? TokenKind.CONTAINS : TokenKind.STRING, sb.toString(), s.substring(start, i)));
                i = pick(s, i, out);
                continue;
            }
            if (c == '[') {
                int end = s.indexOf(']', i);
                if (end < 0) {
                    throw new Refusal("a [state] needs its closing ]: " + s.substring(start));
                }
                out.add(new Token(TokenKind.FILTER, s.substring(i + 1, end).trim(), s.substring(i, end + 1)));
                i = pick(s, end + 1, out);
                continue;
            }
            if (c == '(' || c == ')') {
                out.add(new Token(c == '(' ? TokenKind.OPEN : TokenKind.CLOSE, String.valueOf(c), String.valueOf(c)));
                i++;
                if (c == ')') {
                    i = pick(s, i, out);
                }
                continue;
            }
            if (c == ':') {
                i = pick(s, i, out);
                if (i == start) {
                    throw new Refusal("a pick is :n, :first or :last, not " + word(s, start));
                }
                continue;
            }
            String w = word(s, i);
            i += w.length();
            if (w.startsWith("@") && w.length() > 1) {
                out.add(new Token(TokenKind.LANDMARK, w.substring(1), w));
                continue;
            }
            if (w.startsWith("#") && w.length() > 1 && w.substring(1).chars().allMatch(Character::isDigit)) {
                out.add(new Token(TokenKind.REF, w.substring(1), w));
                continue;
            }
            // row:2 -- a word with a pick on the end. Only a pick-shaped tail splits, so C: stays a word.
            int colon = w.lastIndexOf(':');
            if (colon > 0 && pickWord(w.substring(colon + 1))) {
                out.add(new Token(TokenKind.WORD, w.substring(0, colon), w.substring(0, colon)));
                out.add(new Token(TokenKind.PICK, w.substring(colon + 1), w.substring(colon)));
                continue;
            }
            out.add(new Token(TokenKind.WORD, w, w));
        }
        return out;
    }

    /** A pick written straight after the token ending at {@code i}, if there is one; where reading carries on. */
    private static int pick(String s, int i, List<Token> out) {
        if (i < s.length() && s.charAt(i) == ':') {
            String w = word(s, i + 1);
            if (pickWord(w)) {
                out.add(new Token(TokenKind.PICK, w, ":" + w));
                return i + 1 + w.length();
            }
        }
        return i;
    }

    private static boolean pickWord(String w) {
        return w.equals("first") || w.equals("last") || !w.isEmpty() && w.length() < 9
                && w.chars().allMatch(Character::isDigit);
    }

    /** The run of characters from {@code i} up to whitespace or a character that begins a token of its own. */
    private static String word(String s, int i) {
        int j = i;
        while (j < s.length() && !Character.isWhitespace(s.charAt(j)) && "\"[()".indexOf(s.charAt(j)) < 0) {
            j++;
        }
        return s.substring(i, j);
    }

    static String join(List<Token> tokens, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            Token t = tokens.get(i);
            boolean glued = t.kind() == TokenKind.PICK || t.kind() == TokenKind.CLOSE
                    || i > from && tokens.get(i - 1).kind() == TokenKind.OPEN;
            if (i > from && !glued) {
                sb.append(' ');
            }
            sb.append(t.source());
        }
        return sb.toString();
    }

    // --- what was parsed -----------------------------------------------------

    /** As written, normalised: what an error quotes back. */
    public String text() {
        return text;
    }

    /** Whether this is a point, which names a place and no node. */
    public boolean isPoint() {
        return point != null;
    }

    /** The point, {@code {x, y}}; only for {@link #isPoint}. */
    public int[] point() {
        return point.clone();
    }

    /** Whether this was one bare token, read as it always was: a ref, a point, or a landmark. */
    public boolean legacy() {
        return legacy;
    }

    /** The ref this names directly, or {@code -1} for any other form. */
    public long ref() {
        return chooser instanceof Ref r ? r.id : -1L;
    }

    /** The landmark (or {@code window/landmark} address) this names directly, or {@code null} for any other form. */
    public String landmark() {
        return chooser instanceof Landmark l ? l.name : null;
    }

    @Override
    public String toString() {
        return text;
    }

    // --- resolution ----------------------------------------------------------

    /**
     * The frame a selector is resolved against: the two read-models of one window, and how a landmark spec becomes a
     * landmark name here ({@code Automation.here}: an address naming another window is refused).
     */
    public record View(SemanticSnapshot sem, LayoutSnapshot layout, UnaryOperator<String> here) {

        public View(SemanticSnapshot sem, LayoutSnapshot layout) {
            this(sem, layout, UnaryOperator.identity());
        }
    }

    /** The one node this names, or a {@link Refusal}: nothing matched, or several did and nothing picked. */
    public long resolve(View v) {
        if (point != null) {
            throw new Refusal(text + " is a point, and names no node; name the node: a ref, @landmark or a selector");
        }
        List<Long> found = chooser.match(v, null);
        if (found.size() == 1) {
            return found.getFirst();
        }
        if (found.isEmpty()) {
            throw new Refusal(nothing(v));
        }
        throw new Refusal(ambiguous(v, found));
    }

    /** Every node this names, in paint order, without the exactly-one rule: what {@code find} and {@code absent} ask. */
    public List<Long> all(View v) {
        if (point != null) {
            return List.of();
        }
        return chooser.match(v, null);
    }

    private String nothing(View v) {
        if (chooser instanceof Landmark l) {
            return "no landmark '" + v.here().apply(l.name) + "'; try tree";
        }
        if (chooser instanceof Ref r) {
            return "no node " + r.id;
        }
        return "no node matches " + text + "; try find or tree";
    }

    /** The ambiguity reply: how many, then one line per candidate with the selector that picks it alone. */
    private String ambiguous(View v, List<Long> found) {
        StringBuilder sb = new StringBuilder().append(found.size()).append(" nodes match ").append(text).append(':');
        List<String> left = new ArrayList<>();
        List<String> right = new ArrayList<>();
        int width = 0;
        for (long id : found) {
            SemanticNode n = v.sem().node(id);
            String nearest = nearestLandmark(v.sem(), n);
            String l = "  #" + id + " " + roleOrKind(n) + (n.name().isEmpty() ? "" : " " + quote(n.name()))
                    + (nearest == null ? "" : " in @" + nearest);
            left.add(l);
            right.add(suggest(v, id));
            width = Math.max(width, l.length());
        }
        for (int i = 0; i < left.size(); i++) {
            sb.append('\n').append(left.get(i)).append(" ".repeat(width - left.get(i).length() + 4))
                    .append("try: ").append(right.get(i));
        }
        return sb.toString();
    }

    /**
     * The most durable selector that names {@code id} and nothing else (otter.md §3.2): its landmark if it has one;
     * else its role and name inside the nearest landmark; else that with a pick. One function, because the ambiguity
     * error, {@code find} and the recorder must teach the same names.
     */
    public static String suggest(View v, long id) {
        SemanticNode n = v.sem().node(id);
        if (!n.present()) {
            return "#" + id;
        }
        if (!n.landmark().isEmpty()) {
            return "@" + n.landmark();
        }
        StringBuilder step = new StringBuilder();
        if (!n.role().isEmpty()) {
            step.append(n.role());
        }
        if (!n.name().isEmpty()) {
            if (!step.isEmpty()) {
                step.append(' ');
            }
            int nl = n.name().indexOf('\n');
            step.append(nl < 0 ? quote(n.name()) : "~" + quote(n.name().substring(0, nl)));
        }
        if (step.isEmpty()) {
            return "#" + id;           // nothing durable to say: the ref is all there is
        }
        String nearest = nearestLandmark(v.sem(), n);
        String scope = nearest == null ? "" : " in @" + nearest;
        String base = step + scope;
        try {
            List<Long> same = parse(base).all(v);
            if (same.size() == 1 && same.getFirst() == id) {
                return base;
            }
            int at = same.indexOf(id);
            if (at >= 0) {
                return step + ":" + (at + 1) + scope;
            }
        } catch (Refusal e) {
            // A role that is not a word the grammar reads back (it has a space in it, say): the ref, then.
        }
        return "#" + id;
    }

    /** The landmark of the nearest ancestor that has one, or {@code null}. */
    static String nearestLandmark(SemanticSnapshot sem, SemanticNode n) {
        long p = n.parentId();
        while (p >= 0) {
            SemanticNode a = sem.node(p);
            if (!a.present()) {
                return null;
            }
            if (!a.landmark().isEmpty()) {
                return a.landmark();
            }
            p = a.parentId();
        }
        return null;
    }

    static String roleOrKind(SemanticNode n) {
        return n.role().isEmpty() ? n.kind().name().toLowerCase(Locale.ROOT) : n.role();
    }

    /** {@code s} in double quotes, with a quote or a backslash in it escaped: what the tokenizer reads back. */
    static String quote(String s) {
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    /**
     * Every node in paint order: tree order, with a floating node's subtree after everything in flow, as
     * {@code TreeRenderer} paints it. The order a pick counts in and {@code look} writes in.
     */
    static List<Long> paintOrder(SemanticSnapshot sem) {
        List<Long> out = new ArrayList<>();
        if (!sem.root().present()) {
            return out;
        }
        List<Long> floating = new ArrayList<>();
        walk(sem, sem.rootId(), out, floating);
        for (int i = 0; i < floating.size(); i++) {
            walk(sem, floating.get(i), out, floating);
        }
        return out;
    }

    private static void walk(SemanticSnapshot sem, long id, List<Long> out, List<Long> floating) {
        SemanticNode n = sem.node(id);
        if (!n.present()) {
            return;
        }
        out.add(id);
        for (long child : n.children()) {
            if (sem.node(child).floating()) {
                floating.add(child);
            } else {
                walk(sem, child, out, floating);
            }
        }
    }

    /** Whether {@code id} is {@code ancestor} or below it. */
    static boolean within(SemanticSnapshot sem, long id, long ancestor) {
        long p = id;
        while (p >= 0) {
            if (p == ancestor) {
                return true;
            }
            SemanticNode n = sem.node(p);
            if (!n.present()) {
                return false;
            }
            p = n.parentId();
        }
        return false;
    }

    /** What {@code tree} lists, and so what a query may match: otter.md §7's proposal. */
    static boolean candidate(SemanticNode n, NodeLayout box) {
        return !n.role().isEmpty() || !n.name().isEmpty() || n.focusable() || !n.landmark().isEmpty()
                || box.overflowX() || box.overflowY();
    }

    /**
     * The states a filter ({@code [focused]}) and a verdict ({@code expect <t> clipped}) may name, each answering from
     * the published read-models alone. A state the read-models do not carry (selected, expanded, checked) is not here
     * until a {@code SemanticNode} field carries it (otter.md §5).
     */
    enum State {
        FOCUSED {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.focused();
            }
        },
        VISIBLE {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.visible() && box.present() && !box.clippedAway();
            }
        },
        HIDDEN {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return !VISIBLE.holds(n, box);
            }
        },
        CLIPPED {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return box.present() && box.clipped();
            }
        },
        UNCLIPPED {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return box.present() && !box.clipped();
            }
        },
        EDITABLE {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.editable();
            }
        },
        HELD {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.held();
            }
        },
        DISABLED {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.disabled();
            }
        },
        FOCUSABLE {
            @Override
            boolean holds(SemanticNode n, NodeLayout box) {
                return n.focusable();
            }
        };

        abstract boolean holds(SemanticNode n, NodeLayout box);

        /** How it is written: {@code focused}. */
        String word() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The state written {@code word}, or {@code null}. */
        static State named(String word) {
            for (State s : values()) {
                if (s.word().equals(word)) {
                    return s;
                }
            }
            return null;
        }

        static List<String> words() {
            List<String> out = new ArrayList<>();
            for (State s : values()) {
                out.add(s.word());
            }
            return out;
        }
    }

    // --- the forms ----------------------------------------------------------

    /** Something that names nodes: every match in paint order, inside {@code within} when it is not {@code null}. */
    private interface Chooser {

        List<Long> match(View v, Long within);
    }

    private record Ref(long id) implements Chooser {

        @Override
        public List<Long> match(View v, Long within) {
            boolean here = v.sem().node(id).present() && (within == null || within(v.sem(), id, within));
            return here ? List.of(id) : List.of();
        }
    }

    private record Landmark(String name) implements Chooser {

        @Override
        public List<Long> match(View v, Long within) {
            String landmark = v.here().apply(name);
            List<Long> out = new ArrayList<>();
            for (SemanticNode n : v.sem().nodes().values()) {
                if (n.landmark().equals(landmark) && (within == null || within(v.sem(), n.id(), within))) {
                    out.add(n.id());
                }
            }
            return out;
        }
    }

    private record Step(String role, String exact, String contains, List<State> filters, int pick) implements Chooser {

        @Override
        public List<Long> match(View v, Long within) {
            String needle = contains == null ? null : contains.toLowerCase(Locale.ROOT);
            List<Long> found = new ArrayList<>();
            for (long id : paintOrder(v.sem())) {
                SemanticNode n = v.sem().node(id);
                NodeLayout box = v.layout().node(id);
                boolean outside = within != null && (id == within || !within(v.sem(), id, within));
                if (outside || !candidate(n, box)
                        || role != null && !role.equals(n.role())
                        || exact != null && !exact.equals(n.name())
                        || needle != null && !n.name().toLowerCase(Locale.ROOT).contains(needle)) {
                    continue;
                }
                boolean all = true;
                for (State f : filters) {
                    all &= f.holds(n, box);
                }
                if (all) {
                    found.add(id);
                }
            }
            if (exact != null || needle != null) {
                found = containersFolded(v.sem(), labelsFolded(v.sem(), found));
            }
            if (pick == 0 || found.isEmpty()) {
                return found;
            }
            int at = pick < 0 ? found.size() - 1 : pick - 1;
            return at < found.size() ? List.of(found.get(at)) : List.of();
        }

        /**
         * A node with no role that has a matched node below it matched only through what its descendants say: a box's
         * name is the text inside it, so {@code ~"drop"} would otherwise name every container of the word as well as the
         * word (found driving the gui demo, where the chapter rail's two wrapping boxes matched every chapter's name).
         */
        private static List<Long> containersFolded(SemanticSnapshot sem, List<Long> found) {
            if (found.size() < 2) {
                return found;
            }
            List<Long> kept = new ArrayList<>();
            for (long id : found) {
                boolean container = false;
                if (sem.node(id).role().isEmpty()) {
                    for (long other : found) {
                        if (other != id && within(sem, other, id)) {
                            container = true;
                            break;
                        }
                    }
                }
                if (!container) {
                    kept.add(id);
                }
            }
            return kept;
        }

        /**
         * A text node with no role whose name is the name of a matched ancestor is that ancestor's label: its name is
         * where the ancestor's came from. Kept, it makes every {@code "Save"} ambiguous between a button and its word.
         */
        private static List<Long> labelsFolded(SemanticSnapshot sem, List<Long> found) {
            if (found.size() < 2) {
                return found;
            }
            List<Long> kept = new ArrayList<>();
            for (long id : found) {
                SemanticNode n = sem.node(id);
                boolean label = false;
                if (n.role().isEmpty() && n.kind() == NodeKind.TEXT) {
                    for (long other : found) {
                        if (other != id && within(sem, id, other) && sem.node(other).name().equals(n.name())) {
                            label = true;
                            break;
                        }
                    }
                }
                if (!label) {
                    kept.add(id);
                }
            }
            return kept;
        }
    }

    /**
     * {@code head in s1 in s2 ...}: the last scope first, each of the others inside the one after it, and each scope
     * resolved to exactly one node, since "inside one of several" is a guess about which.
     */
    private record Scoped(Chooser head, List<Chooser> scopes, List<String> written) implements Chooser {

        @Override
        public List<Long> match(View v, Long within) {
            Long inside = within;
            for (int i = scopes.size() - 1; i >= 0; i--) {
                List<Long> s = scopes.get(i).match(v, inside);
                if (s.size() != 1) {
                    throw new Refusal(s.isEmpty() ? "no node is the scope " + written.get(i) + "; try find or tree"
                            : s.size() + " nodes are the scope " + written.get(i)
                                    + ", and a scope must be exactly one");
                }
                inside = s.getFirst();
            }
            return head.match(v, inside);
        }
    }
}
