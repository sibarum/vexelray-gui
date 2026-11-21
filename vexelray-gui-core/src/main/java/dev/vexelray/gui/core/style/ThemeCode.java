package dev.vexelray.gui.core.style;

import dev.vexelray.canvas.shadelet.Composition;
import dev.vexelray.canvas.shadelet.Shadelet;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What a theme contributes to the canvas shader: the shadelets it adds, or replaces by name — a lit painter of its own,
 * a page texture, an effect no other theme has ({@code docs/plans/runtime-themes.md} R4). The code layer of a theme,
 * where its {@link Palette} and the rest are the values layer.
 *
 * <p>A swap between two themes whose code is equal is a write to the paint table and lands in the next frame. A swap to
 * a theme whose code differs is a new composition: lowered on a worker, its pipeline built on the main thread, swapped
 * into every window between frames, and drawn with a cross-fade from the frame before. The caller never says which:
 * {@code Gui.theme(t)} works it out.
 *
 * <p><b>Replacing keeps the place.</b> A contributed shadelet named as one the application's composition has takes that
 * one's place, so every look that names it is drawn by the theme's code instead; one with a new name is added after
 * the rest, and only a look that names it draws it. A replacement must be of the same role (a painter for a painter),
 * since a look names a shadelet as a source, a modifier or a painter.
 *
 * <p>A final class with value equality, like {@link Shape}: two themes contribute the same code when their lists are
 * equal, and that is how a swap that changes no code is told from one that does. A shadelet is usually a constant, so
 * equal is the same constant.
 */
public final class ThemeCode {

    /** No contribution: the application's composition as it is. {@link Theme#DARK} and {@link Theme#LIGHT} have it. */
    public static final ThemeCode NONE = new ThemeCode(List.of());

    private final List<Shadelet> shadelets;

    private ThemeCode(List<Shadelet> shadelets) {
        this.shadelets = List.copyOf(shadelets);
    }

    /** These shadelets, each added or replacing the one of its name. */
    public static ThemeCode of(Shadelet... shadelets) {
        return of(List.of(shadelets));
    }

    /** As {@link #of(Shadelet...)}. */
    public static ThemeCode of(List<? extends Shadelet> shadelets) {
        return shadelets.isEmpty() ? NONE : new ThemeCode(new ArrayList<>(shadelets));
    }

    /** This contribution and then {@code more}: a later shadelet of a name replaces an earlier one of it. */
    public ThemeCode with(Shadelet... more) {
        List<Shadelet> all = new ArrayList<>(shadelets);
        for (Shadelet s : more) {
            all.removeIf(had -> had.name().equals(s.name()));
            all.add(s);
        }
        return of(all);
    }

    /** The shadelets, in the order given. */
    public List<Shadelet> shadelets() {
        return shadelets;
    }

    /** Whether this contributes nothing. */
    public boolean isEmpty() {
        return shadelets.isEmpty();
    }

    /**
     * {@code base} with this contribution: each shadelet named as one of {@code base}'s in that one's place, the rest
     * after. {@code base} itself when this is empty.
     *
     * @throws IllegalArgumentException if a replacement is of another role than the shadelet it replaces
     */
    public Composition over(Composition base) {
        if (shadelets.isEmpty()) {
            return base;
        }
        List<Shadelet> all = new ArrayList<>(base.shadelets());
        List<Shadelet> added = new ArrayList<>();
        for (Shadelet s : shadelets) {
            boolean replaced = false;
            for (int k = 0; k < all.size(); k++) {
                Shadelet had = all.get(k);
                if (had.name().equals(s.name())) {
                    if (role(had) != role(s)) {
                        throw new IllegalArgumentException("the theme's '" + s.name() + "' is a " + role(s)
                                + " and replaces a " + role(had) + ": a look names it as a " + role(had));
                    }
                    all.set(k, s);
                    replaced = true;
                }
            }
            if (!replaced) {
                added.add(s);
            }
        }
        all.addAll(added);
        return Composition.of(all);
    }

    private static String role(Shadelet s) {
        return s instanceof Shadelet.Source ? "source" : s instanceof Shadelet.Modifier ? "modifier" : "painter";
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ThemeCode other && shadelets.equals(other.shadelets);
    }

    @Override
    public int hashCode() {
        return Objects.hash(shadelets);
    }

    @Override
    public String toString() {
        return shadelets.isEmpty() ? "ThemeCode.NONE"
                : "ThemeCode" + shadelets.stream().map(Shadelet::name).toList();
    }
}
