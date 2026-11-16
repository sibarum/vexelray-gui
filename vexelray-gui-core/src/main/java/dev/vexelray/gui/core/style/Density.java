package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How much room a look gives what it holds: the padding steps around text, the inset of chrome, and the height of a
 * row and of a one-line control. A theme's decision, read by every widget through the tokens below, so a compact look
 * is one {@code theme.density(...)} (VexelRay IDE's retheme, FN-14).
 *
 * <p>The steps are the ones the widgets were laid out with, each exactly, so {@link #STANDARD} lays out what the
 * literals did. Two units on purpose: padding around text is in rem and grows with zoom, as the text does; chrome's
 * inset is in dp and does not ({@code Length.Dp} says why). A padding that is no step stays the widget's own, named and
 * said why; {@code docs/reference/theming.md} lists them.
 *
 * @param small    the least padding round text: a drop-down's and a badge's top and bottom, a card's edge
 * @param medium   a control's top and bottom: a button's, a breadcrumb's crumb; and a rail's edge
 * @param large    a label's sides: a drop-down's, a crumb's, a key chip's, a title bar label's; and a panel's edge
 * @param inset    chrome's padding that holds its size under zoom: a menu's edge and its rows', a tab's top and bottom
 * @param rowInset how far a row's content stands in from its sides: a list's and a tree's rows
 * @param row      the height of a row: a tree's
 * @param control  the height of a one-line control: a dialog's button, a find field; the least a title bar is tall
 */
public record Density(Length small, Length medium, Length large, Length inset, Length rowInset, Length row,
                      Length control) {

    /** The framework's: the padding and heights every widget shipped with. */
    public static final Density STANDARD = new Density(Length.rem(0.2f), Length.rem(0.35f), Length.rem(0.5f),
            Length.dp(6f), Length.rem(0.625f), Length.rem(1.75f), Length.rem(2f));

    /** {@link #small}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("density.small", t -> t.density().small());
    /** {@link #medium}, in the theme where it is laid out. */
    public static final Token MEDIUM = new Token("density.medium", t -> t.density().medium());
    /** {@link #large}, in the theme where it is laid out. */
    public static final Token LARGE = new Token("density.large", t -> t.density().large());
    /** {@link #inset}, in the theme where it is laid out. */
    public static final Token INSET = new Token("density.inset", t -> t.density().inset());
    /** {@link #rowInset}, in the theme where it is laid out. */
    public static final Token ROW_INSET = new Token("density.rowInset", t -> t.density().rowInset());
    /** {@link #row}, in the theme where it is laid out. */
    public static final Token ROW = new Token("density.row", t -> t.density().row());
    /** {@link #control}, in the theme where it is laid out. */
    public static final Token CONTROL = new Token("density.control", t -> t.density().control());

    public Density {
        Objects.requireNonNull(small, "small");
        Objects.requireNonNull(medium, "medium");
        Objects.requireNonNull(large, "large");
        Objects.requireNonNull(inset, "inset");
        Objects.requireNonNull(rowInset, "rowInset");
        Objects.requireNonNull(row, "row");
        Objects.requireNonNull(control, "control");
    }
}
