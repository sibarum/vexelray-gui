package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;

/**
 * How large a look sets its text: the body size every other size in the widgets is a fraction of, and the small size
 * of what is read in passing. A theme's decision, read by every widget through the tokens below, so a look with larger
 * or smaller type is one {@code theme.type(...)} (VexelRay IDE's retheme, FN-14).
 *
 * {@snippet :
 * Theme large = Theme.DARK.type(Type.STANDARD.withBody(Length.rem(1.125f)));
 * }
 *
 * <p>Only the two sizes the widgets share. A widget whose text is neither is a fraction of {@link #BODY}
 * ({@code Type.BODY.times(0.875f)}, a breadcrumb's), so it keeps its proportion to the body whatever the theme makes
 * it, and draws exactly where the literal did, since a fraction of one rem is that many rem to the bit
 * ({@code Length.Scaled}). There is no heading or display size: no widget sets one, so neither has a size to
 * reproduce, and an application's own headings are its own.
 *
 * <p><b>A class, not a record</b>, with no public constructor, for the reason {@link Shape} gives — and it is what
 * makes leaving the heading out safe: if applications turn out to want one, adding it is additive.
 */
public final class Type {

    /** The framework's: the sizes every widget shipped with. */
    public static final Type STANDARD = new Type(Length.rem(0.75f), Length.rem(1f));

    /** {@link #small()}, in the theme where it is laid out. */
    public static final Token SMALL = new Token("type.small", t -> t.type().small());
    /** {@link #body()}, in the theme where it is laid out. */
    public static final Token BODY = new Token("type.body", t -> t.type().body());

    private final Length small;
    private final Length body;

    private Type(Length small, Length body) {
        this.small = Objects.requireNonNull(small, "small");
        this.body = Objects.requireNonNull(body, "body");
    }

    /** What is read in passing: a status bar, a menu's group headings, a hint. */
    public Length small() {
        return small;
    }

    /** Text that is read: a menu's items, a tab, a tree's rows, a drop-down, a dialog's message. */
    public Length body() {
        return body;
    }

    /** This scale with {@code small} as its small size. */
    public Type withSmall(Length small) {
        return new Type(small, body);
    }

    /** This scale with {@code body} as its body size. */
    public Type withBody(Length body) {
        return new Type(small, body);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Type t && small.equals(t.small) && body.equals(t.body);
    }

    @Override
    public int hashCode() {
        return Objects.hash(small, body);
    }

    @Override
    public String toString() {
        return "Type[small=" + small + ", body=" + body + "]";
    }
}
