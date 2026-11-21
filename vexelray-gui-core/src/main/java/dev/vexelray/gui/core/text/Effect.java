package dev.vexelray.gui.core.text;

import dev.vexelray.canvas.shadelet.Look;
import dev.vexelray.gui.core.style.Paint;

import java.util.Objects;

/**
 * What draws a span that names an effect (docs/plans/rich-text.md §1): a look, laid on one quad per span <b>per visual
 * line</b>, under the glyphs or over them. A node maps keys to these ({@code Node.effects}); a {@link Span} names one by
 * its key, so the document stays a plain value and restyling an effect is a write to the node, not an edit.
 *
 * <p><b>The span quad.</b> A box: the look's source is the box ({@code CoreShadelets.BOX} or one built on it), and the
 * quad is the span's extent on the line across, and its {@link Band} down: the whole line, the underline where today's
 * underline is drawn, or the strike through the middle. The quad grows by the look's reach, so a glow or a squiggle
 * past the band is not cut off. A wrapped span is two quads; {@link #spanOffset} lets the look carry where each piece
 * starts along the whole span, so a pattern does not restart at the wrap.
 *
 * <p><b>The colour is a paint.</b> The quad's vertex colour is {@link #ink}, resolved against the tree's theme every
 * frame (a slot in the paint table), so a theme swap recolours an effect with everything else; absent, it is the span's
 * text colour. A painter reads it as the core painters do, {@code fragment().color()}.
 *
 * <p><b>A draw, never measurement.</b> Changing, adding or removing an effect relays out nothing, and hit-testing does
 * not see it: the caret, the selection and a click read the laid-out text, which knows nothing of reach.
 *
 * <p>The per-glyph placement (each glyph drawn by a look, inflated or deformed) and a span quad whose source is the
 * span's own text (a bloom of the word's shape) are the engine's {@code docs/canvas-looks.md} §1–§3 and §5, which have
 * not landed; until they do an effect is a span quad of a box.
 *
 * @param look       what draws the span quad; its source reads the box
 * @param layer      under the glyphs or over them
 * @param band       where the quad sits down the line
 * @param ink        the quad's colour, or null for the span's text colour
 * @param spanOffset the shadelet of {@code look} whose first two per-instance floats are written with this piece's
 *                   offset along the span and the span's whole width, in px; or null for none
 */
public record Effect(Look look, Layer layer, Band band, Paint ink, String spanOffset) {

    public Effect {
        Objects.requireNonNull(look, "look");
        Objects.requireNonNull(layer, "layer");
        Objects.requireNonNull(band, "band");
    }

    /** Where a span quad is drawn, relative to the glyphs. */
    public enum Layer {
        /** Before the glyphs, after the span's background: a glow, a highlight, a shadow. */
        UNDER,
        /** After the glyphs and their underline: glitter, a strike, a decoration that crosses the ink. */
        OVER
    }

    /**
     * Where a span quad sits down its visual line. Each band says it, so a new band is a new constant here rather
     * than a case somewhere else.
     */
    public enum Band {
        /** The whole line box, top to bottom. */
        LINE {
            @Override
            public float top(float lineTop, float lineHeight, float baseline, float stroke) {
                return lineTop;
            }

            @Override
            public float height(float lineHeight, float stroke) {
                return lineHeight;
            }
        },
        /** One stroke below the baseline: where a span's plain underline is drawn. */
        UNDERLINE {
            @Override
            public float top(float lineTop, float lineHeight, float baseline, float stroke) {
                return baseline + stroke;
            }

            @Override
            public float height(float lineHeight, float stroke) {
                return stroke;
            }
        },
        /** One stroke through the middle of the lower-case letters. */
        STRIKE {
            @Override
            public float top(float lineTop, float lineHeight, float baseline, float stroke) {
                // The x-height's middle: a stroke is 6% of the em, the x-height about half of it.
                return baseline - stroke * (0.5f + 0.26f / 0.06f);
            }

            @Override
            public float height(float lineHeight, float stroke) {
                return stroke;
            }
        };

        /**
         * The quad's top, from its line's top, height and baseline and the stroke (an underline's thickness, which
         * scales with the type).
         */
        public abstract float top(float lineTop, float lineHeight, float baseline, float stroke);

        /** The quad's height. */
        public abstract float height(float lineHeight, float stroke);
    }

    /** A span quad drawn by {@code look} across the whole line, {@code layer} of the glyphs, in the span's colour. */
    public static Effect span(Look look, Layer layer) {
        return new Effect(look, layer, Band.LINE, null, null);
    }

    /** This effect with its quad in {@code band}. */
    public Effect band(Band band) {
        return new Effect(look, layer, band, ink, spanOffset);
    }

    /** This effect in {@code ink}: a {@code Role} to follow the theme. Null for the span's text colour. */
    public Effect ink(Paint ink) {
        return new Effect(look, layer, band, ink, spanOffset);
    }

    /**
     * This effect with each piece's place along its span written into {@code shadelet}'s first two per-instance
     * floats: the piece's offset from the span's start and the span's whole width, in px, summed over the visual lines
     * it is on. The shadelet declares them as its first per-instance field ({@code perInstance("span", 2)}).
     */
    public Effect spanOffset(String shadelet) {
        return new Effect(look, layer, band, ink, shadelet);
    }
}
