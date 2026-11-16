package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How rounded a look's surfaces are and how heavy their outlines: three corner radii and two border widths. A theme's
 * decision, read by every widget through the tokens below, so a look with square corners or no outlines is one
 * {@code theme.shape(...)} rather than a skin on every widget (VexelRay IDE's retheme, FN-14).
 *
 * {@snippet :
 * Theme square = Theme.DARK.shape(Shape.STANDARD.withSmall(Length.ZERO).withMedium(Length.ZERO)
 *         .withLarge(Length.ZERO));
 * }
 *
 * <p>The steps are the ones the widgets were drawn with, each exactly, so {@link #STANDARD} draws what the literals
 * drew. Where a widget's radius is no step, it stays the widget's own, named and said why: a pill's radius is half its
 * height, which is geometry and not a look; a corner concentric with another is the outer one less the inset between
 * them ({@link Length#less}), a relation and not a value; and a few one-off radii fit nothing here, and moving them
 * onto a step would have moved their pixels. {@code docs/reference/theming.md} lists them.
 *
 * <p><b>A class, not a record</b>, with no public constructor: a theme starts from {@link #STANDARD} and changes the
 * steps it means to. So a step added later (a fourth radius) is additive — every theme already written keeps
 * compiling and gets the new step's default — where a record's constructor and deconstruction pattern would break
 * every application that wrote one.
 */
public final class Shape {

    /** The framework's: the radii and outlines every widget shipped with. */
    public static final Shape STANDARD = new Shape(Length.rem(0.3f), Length.rem(0.4f), Length.rem(0.5f),
            Length.dp(1f), Length.rem(0.1f));

    /** {@link #small()}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("shape.small", t -> t.shape().small());
    /** {@link #medium()}, in the theme where it is laid out. */
    public static final Token MEDIUM = new Token("shape.medium", t -> t.shape().medium());
    /** {@link #large()}, in the theme where it is laid out. */
    public static final Token LARGE = new Token("shape.large", t -> t.shape().large());
    /** {@link #hairline()}, in the theme where it is laid out. */
    public static final Token HAIRLINE = new Token("shape.hairline", t -> t.shape().hairline());
    /** {@link #stroke()}, in the theme where it is laid out. */
    public static final Token STROKE = new Token("shape.stroke", t -> t.shape().stroke());

    private final Length small;
    private final Length medium;
    private final Length large;
    private final Length hairline;
    private final Length stroke;

    private Shape(Length small, Length medium, Length large, Length hairline, Length stroke) {
        this.small = Objects.requireNonNull(small, "small");
        this.medium = Objects.requireNonNull(medium, "medium");
        this.large = Objects.requireNonNull(large, "large");
        this.hairline = Objects.requireNonNull(hairline, "hairline");
        this.stroke = Objects.requireNonNull(stroke, "stroke");
    }

    /** The corner of a small control: a drop-down, a segmented control's frame, a key chip, a swatch. */
    public Length small() {
        return small;
    }

    /** The corner of a control or a row: a button, a list or tree row, a tooltip. */
    public Length medium() {
        return medium;
    }

    /** The corner of a surface that holds content: a text field, a tree's frame, a tab's shoulders, a card. */
    public Length large() {
        return large;
    }

    /** An outline that is one device-independent pixel at any zoom: a button's, a menu's, a toggle track's. */
    public Length hairline() {
        return hairline;
    }

    /** An outline that grows with the text it surrounds: a text field's, a tree's frame, a check box's. */
    public Length stroke() {
        return stroke;
    }

    /** This shape with {@code small} as its small corner. */
    public Shape withSmall(Length small) {
        return new Shape(small, medium, large, hairline, stroke);
    }

    /** This shape with {@code medium} as its medium corner. */
    public Shape withMedium(Length medium) {
        return new Shape(small, medium, large, hairline, stroke);
    }

    /** This shape with {@code large} as its large corner. */
    public Shape withLarge(Length large) {
        return new Shape(small, medium, large, hairline, stroke);
    }

    /** This shape with {@code hairline} as its hairline. */
    public Shape withHairline(Length hairline) {
        return new Shape(small, medium, large, hairline, stroke);
    }

    /** This shape with {@code stroke} as its stroke. */
    public Shape withStroke(Length stroke) {
        return new Shape(small, medium, large, hairline, stroke);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Shape s && small.equals(s.small) && medium.equals(s.medium) && large.equals(s.large)
                && hairline.equals(s.hairline) && stroke.equals(s.stroke);
    }

    @Override
    public int hashCode() {
        return Objects.hash(small, medium, large, hairline, stroke);
    }

    @Override
    public String toString() {
        return "Shape[small=" + small + ", medium=" + medium + ", large=" + large + ", hairline=" + hairline
                + ", stroke=" + stroke + "]";
    }
}
