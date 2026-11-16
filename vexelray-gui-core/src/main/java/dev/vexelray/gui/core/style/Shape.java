package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How rounded a look's surfaces are and how heavy their outlines: three corner radii and two border widths. A theme's
 * decision, read by every widget through the tokens below, so a look with square corners or no outlines is one
 * {@code theme.shape(...)} rather than a skin on every widget (VexelRay IDE's retheme, FN-14).
 *
 * <p>The steps are the ones the widgets were drawn with, each exactly, so {@link #STANDARD} draws what the literals
 * drew. Where a widget's radius is no step, it stays the widget's own, named and said why: a pill's radius is half its
 * height, which is geometry and not a look; and a few one-off radii (a menu's panel, a title bar's labels, the inner
 * radii of nested boxes) fit nothing here, and moving them onto a step would have moved their pixels.
 * {@code docs/reference/theming.md} lists them.
 *
 * @param small    the corner of a small control: a drop-down, a segmented control's frame, a key chip, a swatch
 * @param medium   the corner of a control or a row: a button, a list or tree row, a tooltip
 * @param large    the corner of a surface that holds content: a text field, a tree's frame, a tab's shoulders, a card
 * @param hairline an outline that is one device-independent pixel at any zoom: a button's, a menu's, a toggle track's
 * @param stroke   an outline that grows with the text it surrounds: a text field's, a tree's frame, a check box's
 */
public record Shape(Length small, Length medium, Length large, Length hairline, Length stroke) {

    /** The framework's: the radii and outlines every widget shipped with. */
    public static final Shape STANDARD = new Shape(Length.rem(0.3f), Length.rem(0.4f), Length.rem(0.5f),
            Length.dp(1f), Length.rem(0.1f));

    /** {@link #small}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("shape.small", t -> t.shape().small());
    /** {@link #medium}, in the theme where it is laid out. */
    public static final Token MEDIUM = new Token("shape.medium", t -> t.shape().medium());
    /** {@link #large}, in the theme where it is laid out. */
    public static final Token LARGE = new Token("shape.large", t -> t.shape().large());
    /** {@link #hairline}, in the theme where it is laid out. */
    public static final Token HAIRLINE = new Token("shape.hairline", t -> t.shape().hairline());
    /** {@link #stroke}, in the theme where it is laid out. */
    public static final Token STROKE = new Token("shape.stroke", t -> t.shape().stroke());

    public Shape {
        Objects.requireNonNull(small, "small");
        Objects.requireNonNull(medium, "medium");
        Objects.requireNonNull(large, "large");
        Objects.requireNonNull(hairline, "hairline");
        Objects.requireNonNull(stroke, "stroke");
    }
}
