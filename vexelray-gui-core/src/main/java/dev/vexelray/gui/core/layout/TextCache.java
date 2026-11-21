package dev.vexelray.gui.core.layout;

import dev.vexelray.text.TextLayout.LineSpan;

import java.util.List;

/**
 * One node's text as the measurer last broke and measured it (docs/plans/incremental-layout.md §S3): its intrinsic
 * width and line height, its caret advances, and its line breaks at the few wrap widths a layout asks for, so that
 * {@code measureLines} and {@code textBlockHeight} share one result rather than each asking the measurer again.
 *
 * <p>Keyed by the measurer and the text size in px; everything else it depends on — the text, its family, weight,
 * slope and spans — is a prop of the node, and <b>any</b> prop written to the node drops the whole cache
 * ({@code RetainedNode.set}). So a cache that survives is right by construction, across passes as well as within one.
 */
public final class TextCache {

    private static final int WRAPS = 4;

    private final TextMeasurer tm;
    private final float px;
    private float width = Float.NaN;
    private float lineHeight = Float.NaN;
    private float[] advances;
    private boolean advancesKnown;
    private final float[] wraps = new float[WRAPS];
    @SuppressWarnings("unchecked")
    private final List<LineSpan>[] spans = new List[WRAPS];
    private int size;
    private int next;

    private TextCache(TextMeasurer tm, float px) {
        this.tm = tm;
        this.px = px;
    }

    /** {@code c} if it was made for {@code tm} at {@code px}, else a fresh one. */
    static TextCache at(TextCache c, TextMeasurer tm, float px) {
        return c != null && c.tm == tm && c.px == px ? c : new TextCache(tm, px);
    }

    float intrinsic(LayoutEnums.Axis axis) {
        return axis == LayoutEnums.Axis.HORIZONTAL ? width : lineHeight;
    }

    void intrinsic(LayoutEnums.Axis axis, float v) {
        if (axis == LayoutEnums.Axis.HORIZONTAL) {
            width = v;
        } else {
            lineHeight = v;
        }
    }

    boolean advancesKnown() {
        return advancesKnown;
    }

    float[] advances() {
        return advances;
    }

    void advances(float[] a) {
        advances = a;
        advancesKnown = true;
    }

    /** The lines at {@code wrap}, or null. */
    List<LineSpan> spans(float wrap) {
        for (int i = 0; i < size; i++) {
            if (wraps[i] == wrap) {
                return spans[i];
            }
        }
        return null;
    }

    void spans(float wrap, List<LineSpan> lines) {
        int at;
        if (size < WRAPS) {
            at = size++;
        } else {
            at = next;
            next = (next + 1) % WRAPS;
        }
        wraps[at] = wrap;
        spans[at] = lines;
    }
}
