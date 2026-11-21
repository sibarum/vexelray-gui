package dev.vexelray.gui.core.text;

import java.util.ArrayList;
import java.util.List;

/**
 * An editable text document: the content, the caret and selection anchor, and the formatting spans, as one
 * immutable value. Held by a widget in an Atchung {@code State<Document>} and changed by committing an
 * {@link Edit}, which {@link #apply} resolves against the current value.
 *
 * <p><b>Why these four fields travel together.</b> They are not independent: a caret offset is only meaningful
 * against a particular text, and a span's range is only meaningful against the same one. Published as separate
 * properties they can be observed mid-update — the previous design mirrored text, caret and selection onto the
 * retained node as three separate mutations, which a frame boundary is free to split, so a frame could render a
 * caret positioned against text that no longer existed. One value, one version, no such state.
 *
 * <p>{@link #lastEdit} is the diff this value's version applied, or {@code null} when the change moved the caret
 * or the spans without touching the text. A subscriber therefore receives what changed alongside the value that
 * changed, which is what lets undo history and span remapping be driven from the commit rather than reconstructed
 * by diffing snapshots.
 *
 * @param text     the content
 * @param caret    the moving end of the selection, and where insertion happens
 * @param anchor   the fixed end; {@code anchor == caret} means no selection
 * @param spans    formatting spans, already remapped through {@link #lastEdit}
 * @param lastEdit   the diff that produced this value, or {@code null} if the text is unchanged
 * @param lastFormat the formatting change the user made to produce this value ({@link SpanEdit}), or {@code null}
 */
public record Document(String text, int caret, int anchor, List<Span> spans, TextEdit lastEdit,
                       SpanEdit lastFormat) {

    /** An empty document with the caret at the start. */
    public static final Document EMPTY = new Document("", 0, 0, List.of(), null, null);

    public Document {
        text = text == null ? "" : text;
        spans = spans == null ? List.of() : List.copyOf(spans);
        caret = clamp(caret, 0, text.length());
        anchor = clamp(anchor, 0, text.length());
    }

    /** A document no formatting command produced: {@link #lastFormat} null. */
    public Document(String text, int caret, int anchor, List<Span> spans, TextEdit lastEdit) {
        this(text, caret, anchor, spans, lastEdit, null);
    }

    /** A document holding {@code text}, caret at the end, no selection, no spans. */
    public static Document of(String text) {
        String s = text == null ? "" : text;
        return new Document(s, s.length(), s.length(), List.of(), null);
    }

    public boolean hasSelection() {
        return anchor != caret;
    }

    /** Low end of the selection (== caret when there is none). */
    public int selectionStart() {
        return Math.min(anchor, caret);
    }

    /** High end of the selection (== caret when there is none). */
    public int selectionEnd() {
        return Math.max(anchor, caret);
    }

    /** The selected text, or {@code ""} when there is no selection. */
    public String selectedText() {
        return hasSelection() ? text.substring(selectionStart(), selectionEnd()) : "";
    }

    public int length() {
        return text.length();
    }

    /** Clamp {@code offset} into this document. */
    public int clampOffset(int offset) {
        return clamp(offset, 0, text.length());
    }

    // --- the reducer ---

    /**
     * Resolve {@code edit} against this document and return the result, or {@code this} when nothing changed
     * (so a no-op commit does not burn a version). This is the body of the {@code State} committer: it runs
     * against whatever the current value is at commit time, and may run more than once if a CAS retries, so it
     * is pure and must stay that way.
     *
     * <p>One delegation. It was a switch over every kind of edit, which put the meaning of an edit in the
     * document rather than in the edit, and kept {@link Edit} sealed because the switch was what closed it.
     */
    public Document apply(Edit edit) {
        return edit.apply(this);
    }

    /**
     * The one content-mutation path: replace {@code [at, at + removeLen)} with {@code insert}, move the caret to
     * the end of the insertion, and remap every span through the resulting diff so formatting stays attached to
     * its text (auto-diff, keyboard-focus-text.md §4.4).
     *
     * <p>Package-private rather than private, because the edits resolve themselves now and this is what they
     * resolve <em>to</em>. Still the one path: an {@link Edit} that changed content any other way would not
     * produce a {@link TextEdit}, so spans would not remap and history would have nothing to record. Callers are
     * expected to have clamped {@code at} and {@code removeLen} into the text first.</p>
     */
    Document replace(int at, int removeLen, String insert) {
        String in = insert == null ? "" : insert;
        String removed = text.substring(at, at + removeLen);
        if (removed.isEmpty() && in.isEmpty()) {
            return this;
        }
        TextEdit diff = new TextEdit(at, removed, in);
        String next = text.substring(0, at) + in + text.substring(at + removeLen);
        int newCaret = at + in.length();
        return new Document(next, newCaret, newCaret, remap(spans, diff), diff);
    }

    private static List<Span> remap(List<Span> spans, TextEdit diff) {
        if (spans.isEmpty()) {
            return spans;
        }
        List<Span> out = new ArrayList<>(spans.size());
        for (Span sp : spans) {
            Span r = sp.remap(diff);
            if (r != null) {
                out.add(r);
            }
        }
        return out;
    }

    // --- boundaries (offsets, not glyphs — the document knows nothing about layout) ---

    int previousBoundary(int from) {
        return from > 0 ? text.offsetByCodePoints(from, -1) : 0;
    }

    int nextBoundary(int from) {
        return from < text.length() ? text.offsetByCodePoints(from, 1) : from;
    }

    /**
     * A <em>word character</em>: letter, digit, {@code -} or {@code _}. Everything else (whitespace and other
     * punctuation) separates, so an identifier like {@code foo_bar-baz} counts as one word.
     */
    private static boolean isWordChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_';
    }

    /**
     * Nearest word boundary left of {@code from}: skip whitespace, then consume one run of <em>either</em> word
     * characters <em>or</em> non-space separators — so it stops at a punctuation cluster rather than leaping the
     * whole gap (keyboard-focus-text.md §8.2).
     */
    public int previousWord(int from) {
        int i = clampOffset(from);
        while (i > 0 && Character.isWhitespace(text.charAt(i - 1))) {
            i--;
        }
        if (i > 0 && isWordChar(text.charAt(i - 1))) {
            while (i > 0 && isWordChar(text.charAt(i - 1))) {
                i--;
            }
        } else {
            while (i > 0 && !isWordChar(text.charAt(i - 1)) && !Character.isWhitespace(text.charAt(i - 1))) {
                i--;
            }
        }
        return i;
    }

    /** Nearest word boundary right of {@code from}, by the same rule as {@link #previousWord}. */
    public int nextWord(int from) {
        int i = clampOffset(from);
        int n = text.length();
        while (i < n && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        if (i < n && isWordChar(text.charAt(i))) {
            while (i < n && isWordChar(text.charAt(i))) {
                i++;
            }
        } else {
            while (i < n && !isWordChar(text.charAt(i)) && !Character.isWhitespace(text.charAt(i))) {
                i++;
            }
        }
        return i;
    }

    /** A range of offsets, {@code [start, end)}. */
    public record Range(int start, int end) {
    }

    /** Whitespace other than a newline: what indentation and the gaps between words are made of. */
    private static boolean isBlank(char c) {
        return c != '\n' && Character.isWhitespace(c);
    }

    /** Which run {@code c} belongs to: 0 word characters, 1 blanks, 2 anything else. A newline belongs to none. */
    private static int runOf(char c) {
        return isWordChar(c) ? 0 : isBlank(c) ? 1 : 2;
    }

    /**
     * The word holding the character at {@code index}: what a double-click on that character selects. A run of
     * word characters, of blanks, or of other punctuation — the same three runs word motion stops at
     * ({@link #previousWord}), so a double-click selects exactly what Ctrl+Shift+Right from its start would.
     *
     * <p>A <em>character</em> index, not a caret offset, and the difference matters: a caret offset is a place
     * between two characters, and the nearest one to a click on the right half of the {@code .} in
     * {@code a.b} is the one before {@code b} — so a double-click resolved by offset selects a word the pointer
     * was not on. At a newline or the end of the text, where there is no character to hold, it is the run just
     * before; a run never crosses a newline, and on an empty line the range is empty.
     */
    public Range wordAt(int index) {
        int at = clampOffset(index);
        int n = text.length();
        int seed;
        if (at < n && text.charAt(at) != '\n') {
            seed = at;
        } else if (at > 0 && text.charAt(at - 1) != '\n') {
            seed = at - 1;
        } else {
            return new Range(at, at);
        }
        int run = runOf(text.charAt(seed));
        int start = seed;
        while (start > 0 && text.charAt(start - 1) != '\n' && runOf(text.charAt(start - 1)) == run) {
            start--;
        }
        int end = seed + 1;
        while (end < n && text.charAt(end) != '\n' && runOf(text.charAt(end)) == run) {
            end++;
        }
        return new Range(start, end);
    }

    /**
     * Where the line holding {@code offset} begins. A <em>hard</em> line, from newline to newline: the document
     * knows nothing about wrapping, so a visual row is a question for the layout's metrics, not for this.
     */
    public int lineStart(int offset) {
        int at = clampOffset(offset);
        return at == 0 ? 0 : text.lastIndexOf('\n', at - 1) + 1;
    }

    /** Where the hard line holding {@code offset} ends: at its newline, or at the end of the text. */
    public int lineEnd(int offset) {
        int nl = text.indexOf('\n', clampOffset(offset));
        return nl < 0 ? text.length() : nl;
    }

    /** Where the indentation of the hard line holding {@code offset} ends: its first character that is not blank. */
    public int indentEnd(int offset) {
        int i = lineStart(offset);
        int end = lineEnd(offset);
        while (i < end && isBlank(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /** One code point left of the caret (or the caret, at the start). */
    public int stepLeft(int from) {
        return previousBoundary(clampOffset(from));
    }

    /** One code point right of the caret (or the caret, at the end). */
    public int stepRight(int from) {
        return nextBoundary(clampOffset(from));
    }

    static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
