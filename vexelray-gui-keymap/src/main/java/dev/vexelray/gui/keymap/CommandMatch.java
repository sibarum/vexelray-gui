package dev.vexelray.gui.keymap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * How well a query names a command, as one number: lower is better, {@link #NONE} is no match at all. What a
 * {@link CommandPalette} sorts by.
 *
 * <p><b>Deterministic, and explainable in one line per tier.</b> A person typing into a palette learns its order by
 * using it, so the order has to be one they can learn: the same query over the same commands is the same list every
 * time, and a command above another is above it for a reason they could say. Five tiers, best first, and within a
 * tier the earlier match; a tie is broken by the order the commands were declared in, which is the order the
 * application chose ({@link #ranked} sorts stably).
 *
 * <ol>
 *   <li>the label starts with the query — {@code sav} for Save;</li>
 *   <li>a word of the label starts with it — {@code as} for Save As;</li>
 *   <li>the label contains it anywhere;</li>
 *   <li>the label holds its letters in order, spaces in the query ignored — {@code zi} for Zoom in, ranked by how
 *       few letters lie between the first and the last it took;</li>
 *   <li>the id contains it — {@code view.} finds every action declared under {@code view}.</li>
 * </ol>
 *
 * Case never matters. An empty query matches everything at the best rank, so the declared order stands.
 */
final class CommandMatch {

    /** No match: the command is not offered. */
    static final long NONE = Long.MAX_VALUE;

    /** How far apart tiers are: further than any score within one can reach. */
    private static final long TIER = 1_000_000L;

    private CommandMatch() {
    }

    /** How well {@code query} names a command called {@code label} with the id {@code id}. */
    static long rank(String query, String label, String id) {
        String q = query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            return 0L;
        }
        String l = label.toLowerCase(Locale.ROOT);
        if (l.startsWith(q)) {
            return tier(0, 0);
        }
        int word = wordStart(l, q);
        if (word >= 0) {
            return tier(1, word);
        }
        int within = l.indexOf(q);
        if (within >= 0) {
            return tier(2, within);
        }
        long spread = inOrder(l, q.replace(" ", ""));
        if (spread >= 0) {
            return tier(3, spread);
        }
        int inId = id.toLowerCase(Locale.ROOT).indexOf(q);
        if (inId >= 0) {
            return tier(4, inId);
        }
        return NONE;
    }

    /**
     * The matches among {@code all}, best first, ties in the order given. Each is ranked by {@code label} and
     * {@code id} once.
     */
    static <T> List<T> ranked(String query, List<T> all, Function<T, String> label, Function<T, String> id) {
        record Scored<T>(T item, long rank) {
        }
        List<Scored<T>> scored = new ArrayList<>();
        for (T t : all) {
            long r = rank(query, label.apply(t), id.apply(t));
            if (r != NONE) {
                scored.add(new Scored<>(t, r));
            }
        }
        scored.sort(Comparator.comparingLong(Scored::rank));   // List.sort is stable: declared order breaks ties
        return scored.stream().map(Scored::item).toList();
    }

    private static long tier(int tier, long score) {
        return tier * TIER + Math.min(score, TIER - 1);
    }

    /** Where a word of {@code label} after the first starts with {@code q}, or -1. */
    private static int wordStart(String label, String q) {
        for (int i = 1; i <= label.length() - q.length(); i++) {
            if (!Character.isLetterOrDigit(label.charAt(i - 1)) && Character.isLetterOrDigit(label.charAt(i))
                    && label.startsWith(q, i)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Whether {@code label} holds the letters of {@code q} in order, taken leftmost: the letters skipped between the
     * first one taken and the last, weighted over where the first one is — or -1 when it does not hold them.
     */
    private static long inOrder(String label, String q) {
        if (q.isEmpty()) {
            return -1;
        }
        int first = -1;
        int at = 0;
        for (int i = 0; i < q.length(); i++) {
            int found = label.indexOf(q.charAt(i), at);
            if (found < 0) {
                return -1;
            }
            if (first < 0) {
                first = found;
            }
            at = found + 1;
        }
        long skipped = (at - first) - q.length();
        return skipped * 64L + Math.min(first, 63);
    }
}
