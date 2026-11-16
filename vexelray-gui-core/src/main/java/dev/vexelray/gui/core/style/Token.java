package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.layout.Length;

import java.util.Objects;
import java.util.function.Function;

/**
 * A length the theme decides: one step of its {@link Shape}, {@link Density} or {@link Type}, written on a node like
 * any other length and read from the theme in force where the node is laid out. It is to a length what a role is to
 * a colour — the node holds the name, and the answer is the theme's — so a swap restyles a tree that was built
 * before it, and a subtree scoped to another theme ({@code Node.theme}) answers in that one.
 *
 * {@snippet :
 * gui.text("Save").corner(Shape.MEDIUM).border(Shape.HAIRLINE, Role.LINE).padding(Density.MEDIUM, Density.LARGE);
 * }
 *
 * <p>The tokens are the constants on those three records ({@code Shape.MEDIUM}, {@code Density.ROW},
 * {@code Type.BODY}); there is no reason to make another. A fraction of one is {@link Length#times}: a size that keeps
 * its proportion to the step whatever the theme makes it.
 *
 * <p>Resolving one allocates nothing: {@code read} hands back a length the theme already holds, and that length
 * resolves as it would have written out. It is read only where lengths are resolved, which is layout.
 *
 * @param name what it is called in the theme ({@code "shape.medium"}), for reading a tree back; two tokens are the
 *             same token when they read the same thing
 * @param read the step, out of a theme
 */
public record Token(String name, Function<Theme, Length> read) implements Length {

    public Token {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(read, "read");
    }

    /** What this token is in {@code theme}. */
    public Length in(Theme theme) {
        return read.apply(theme == null ? Theme.DARK : theme);
    }

    @Override
    public float resolve(LayoutContext ctx, float basisPx) {
        return read.apply(ctx.theme()).resolve(ctx, basisPx);
    }

    @Override
    public boolean basisFree(LayoutContext ctx) {
        return read.apply(ctx.theme()).basisFree(ctx);
    }

    @Override
    public String toString() {
        return name;
    }
}
