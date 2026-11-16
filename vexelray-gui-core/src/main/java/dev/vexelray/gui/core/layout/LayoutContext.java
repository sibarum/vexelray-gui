package dev.vexelray.gui.core.layout;

import dev.vexelray.gui.core.style.Theme;

/**
 * The ambient scale factors a {@link Length} resolves against. {@code rootEmPx} is the flat root em size in
 * pixels; {@code zoom} is a user/app zoom; {@code dpi} a display scale; {@code viewportW/H} the drawable size in
 * pixels (for {@code vw/vh}); {@code emPx} is one {@link Length.Em} in pixels: the text size of the node being
 * resolved, or the root em ({@code rootEmPx · zoom · dpi}) where there is no node.
 *
 * <p>{@code theme} is the look in force where the length is resolved: the tree's, or the one a node scopes its subtree
 * to ({@code Node.theme}). A length the theme decides — a corner, a padding step, a text size read from
 * {@code Theme.shape()}, {@code density()} or {@code type()} — reads it here, so it is decided where the node is laid
 * out, as a colour is decided where the node is drawn, and a swap reaches it.
 */
public record LayoutContext(float rootEmPx, float zoom, float dpi, float viewportW, float viewportH, float emPx,
                            Theme theme) {

    public LayoutContext {
        theme = theme == null ? Theme.DARK : theme;
    }

    /** A context in the framework's default theme. */
    public LayoutContext(float rootEmPx, float zoom, float dpi, float viewportW, float viewportH, float emPx) {
        this(rootEmPx, zoom, dpi, viewportW, viewportH, emPx, Theme.DARK);
    }

    /** A context at the root, where there is no node and so one em is the root em, in the default theme. */
    public LayoutContext(float rootEmPx, float zoom, float dpi, float viewportW, float viewportH) {
        this(rootEmPx, zoom, dpi, viewportW, viewportH, rootEmPx * zoom * dpi, Theme.DARK);
    }

    /** A 1:1 context with the given viewport and a 16px root em. */
    public static LayoutContext of(float viewportW, float viewportH) {
        return new LayoutContext(16f, 1f, 1f, viewportW, viewportH);
    }

    /** One {@link Length.Rem} in pixels: {@code rootEmPx · zoom · dpi}. */
    public float remPx() {
        return rootEmPx * zoom * dpi;
    }

    /** This context with one em being {@code emPx}: the context a node whose text size is {@code emPx} resolves in. */
    public LayoutContext withEm(float emPx) {
        return new LayoutContext(rootEmPx, zoom, dpi, viewportW, viewportH, emPx, theme);
    }

    /** This context in {@code theme}: the context a subtree scoped to that theme resolves in. */
    public LayoutContext withTheme(Theme theme) {
        return new LayoutContext(rootEmPx, zoom, dpi, viewportW, viewportH, emPx, theme);
    }

    /**
     * Whether {@code other} has the same root and theme, ignoring which node's em each carries. Allocates nothing. The
     * theme is compared by identity: a swap replaces it, and a scoped subtree's is cached per enclosing one.
     */
    public boolean sameRoot(LayoutContext other) {
        return sameRootIn(other, other.theme);
    }

    /** Whether {@code other}'s root is this one's, and {@code theme} is this one's theme. Allocates nothing. */
    public boolean sameRootIn(LayoutContext other, Theme theme) {
        return other.rootEmPx == rootEmPx && other.zoom == zoom && other.dpi == dpi
                && other.viewportW == viewportW && other.viewportH == viewportH && this.theme == theme;
    }
}
