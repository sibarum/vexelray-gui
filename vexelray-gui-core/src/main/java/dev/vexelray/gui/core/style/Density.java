package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How much room a look gives what it holds: the padding steps around text, the inset of chrome, and the height of a
 * row and of a one-line control. A theme's decision, read by every widget through the tokens below, so a compact look
 * is one {@code theme.density(...)} (VexelRay IDE's retheme, FN-14).
 *
 * {@snippet :
 * Theme compact = Theme.DARK.density(Density.STANDARD.withRow(Length.rem(1.5f)).withControl(Length.rem(1.75f)));
 * }
 *
 * <p>The steps are the ones the widgets were laid out with, each exactly, so {@link #STANDARD} lays out what the
 * literals did. Two units on purpose: padding around text is in rem and grows with zoom, as the text does; chrome's
 * inset is in dp and does not ({@code Length.Dp} says why). A padding that is no step stays the widget's own, named and
 * said why; {@code docs/reference/theming.md} lists them.
 *
 * <p><b>A class, not a record</b>, with no public constructor, for the reason {@link Shape} gives: a step added later is
 * additive, where a record's constructor would break every application that wrote one.
 */
public final class Density {

    /** The framework's: the padding and heights every widget shipped with. */
    public static final Density STANDARD = new Density(Length.rem(0.2f), Length.rem(0.35f), Length.rem(0.5f),
            Length.dp(6f), Length.rem(0.625f), Length.rem(1.75f), Length.rem(2f));

    /** {@link #small()}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("density.small", t -> t.density().small());
    /** {@link #medium()}, in the theme where it is laid out. */
    public static final Token MEDIUM = new Token("density.medium", t -> t.density().medium());
    /** {@link #large()}, in the theme where it is laid out. */
    public static final Token LARGE = new Token("density.large", t -> t.density().large());
    /** {@link #inset()}, in the theme where it is laid out. */
    public static final Token INSET = new Token("density.inset", t -> t.density().inset());
    /** {@link #rowInset()}, in the theme where it is laid out. */
    public static final Token ROW_INSET = new Token("density.rowInset", t -> t.density().rowInset());
    /** {@link #row()}, in the theme where it is laid out. */
    public static final Token ROW = new Token("density.row", t -> t.density().row());
    /** {@link #control()}, in the theme where it is laid out. */
    public static final Token CONTROL = new Token("density.control", t -> t.density().control());

    private final Length small;
    private final Length medium;
    private final Length large;
    private final Length inset;
    private final Length rowInset;
    private final Length row;
    private final Length control;

    private Density(Length small, Length medium, Length large, Length inset, Length rowInset, Length row,
                    Length control) {
        this.small = Objects.requireNonNull(small, "small");
        this.medium = Objects.requireNonNull(medium, "medium");
        this.large = Objects.requireNonNull(large, "large");
        this.inset = Objects.requireNonNull(inset, "inset");
        this.rowInset = Objects.requireNonNull(rowInset, "rowInset");
        this.row = Objects.requireNonNull(row, "row");
        this.control = Objects.requireNonNull(control, "control");
    }

    /** The least padding round text: a drop-down's and a badge's top and bottom, a card's edge. */
    public Length small() {
        return small;
    }

    /** A control's top and bottom: a button's, a breadcrumb's crumb; and a rail's edge. */
    public Length medium() {
        return medium;
    }

    /** A label's sides: a drop-down's, a crumb's, a key chip's, a title bar label's; and a panel's edge. */
    public Length large() {
        return large;
    }

    /** Chrome's padding that holds its size under zoom: a menu's edge and its rows', a tab's top and bottom. */
    public Length inset() {
        return inset;
    }

    /** How far a row's content stands in from its sides: a list's and a tree's rows. */
    public Length rowInset() {
        return rowInset;
    }

    /** The height of a row: a tree's. */
    public Length row() {
        return row;
    }

    /** The height of a one-line control: a dialog's button, a find field; the least a title bar is tall. */
    public Length control() {
        return control;
    }

    /** This density with {@code small} as its small padding. */
    public Density withSmall(Length small) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code medium} as its medium padding. */
    public Density withMedium(Length medium) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code large} as its large padding. */
    public Density withLarge(Length large) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code inset} as chrome's inset. */
    public Density withInset(Length inset) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code rowInset} as a row's sides. */
    public Density withRowInset(Length rowInset) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code row} as a row's height. */
    public Density withRow(Length row) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    /** This density with {@code control} as a one-line control's height. */
    public Density withControl(Length control) {
        return new Density(small, medium, large, inset, rowInset, row, control);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Density d && small.equals(d.small) && medium.equals(d.medium) && large.equals(d.large)
                && inset.equals(d.inset) && rowInset.equals(d.rowInset) && row.equals(d.row)
                && control.equals(d.control);
    }

    @Override
    public int hashCode() {
        return Objects.hash(small, medium, large, inset, rowInset, row, control);
    }

    @Override
    public String toString() {
        return "Density[small=" + small + ", medium=" + medium + ", large=" + large + ", inset=" + inset
                + ", rowInset=" + rowInset + ", row=" + row + ", control=" + control + "]";
    }
}
