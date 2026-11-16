package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How large a look sets its text: the body size every other size in the widgets is a fraction of, and the small size
 * of what is read in passing. A theme's decision, read by every widget through the tokens below, so a look with larger
 * or smaller type is one {@code theme.type(...)} (VexelRay IDE's retheme, FN-14).
 *
 * <p>Only the two sizes the widgets share. A widget whose text is neither is a fraction of {@link #BODY}
 * ({@code Type.BODY.times(0.875f)}, a breadcrumb's), so it keeps its proportion to the body whatever the theme makes
 * it, and draws exactly where the literal did, since a fraction of one rem is that many rem to the bit
 * ({@code Length.Scaled}). There is no heading or display size: no widget sets one, so neither has a size to
 * reproduce, and an application's own headings are its own.
 *
 * @param small what is read in passing: a status bar, a menu's group headings, a hint
 * @param body  text that is read: a menu's items, a tab, a tree's rows, a drop-down, a dialog's message
 */
public record Type(Length small, Length body) {

    /** The framework's: the sizes every widget shipped with. */
    public static final Type STANDARD = new Type(Length.rem(0.75f), Length.rem(1f));

    /** {@link #small}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("type.small", t -> t.type().small());
    /** {@link #body}, in the theme where it is laid out. */
    public static final Token BODY = new Token("type.body", t -> t.type().body());

    public Type {
        Objects.requireNonNull(small, "small");
        Objects.requireNonNull(body, "body");
    }
}
