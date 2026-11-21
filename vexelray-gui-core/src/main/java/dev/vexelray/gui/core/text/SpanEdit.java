package dev.vexelray.gui.core.text;

import java.util.List;

/**
 * A formatting change the user made (docs/plans/rich-text.md §4): the spans before it and after it, over a text it did
 * not change. A {@link Document} carries it beside {@code lastEdit}, and a field records it as its own undo entry.
 * {@link Edit.SetSpans} makes none: a highlighter rewriting its spans is not the user's act, and the distinction is the
 * edit's, not the field's.
 *
 * @param before the spans it replaced
 * @param after  the spans it left
 */
public record SpanEdit(List<Span> before, List<Span> after) {

    public SpanEdit {
        before = List.copyOf(before);
        after = List.copyOf(after);
    }

    /** The way back. */
    public SpanEdit inverse() {
        return new SpanEdit(after, before);
    }
}
