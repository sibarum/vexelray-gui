package dev.vexelray.gui.core.style;

import dev.vexelray.canvas.shadelet.Composition;
import dev.vexelray.canvas.shadelet.CoreShadelets;
import dev.vexelray.canvas.shadelet.PaintContext;
import dev.vexelray.canvas.shadelet.Shadelet;
import dev.vexelray.canvas.shadelet.StyleLayout;
import dev.vexelray.canvas.shadelet.StyleView;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.text.TextFaces;
import dev.supirvast.vastir.core.LocalVar;
import dev.supirvast.vastir.core.Region;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A theme's code (runtime-themes.md R4): what it makes of the application's composition, that every derivation keeps
 * it, and the gate a swap to it waits at until its shader is built.
 */
class ThemeCodeTest {

    private static Shadelet.Painter painter(String name) {
        return new Shadelet.Painter() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public StyleLayout style() {
                return CoreShadelets.NODE_FILL_STYLE;
            }

            @Override
            public Region paint(PaintContext c, StyleView style, LocalVar layer) {
                return Region.of();
            }
        };
    }

    @Test
    void aShadeletOfAKnownNameTakesItsPlaceAndANewOneIsAdded() {
        Composition base = CoreShadelets.composition();
        Shadelet.Painter fill = painter(CoreShadelets.NODE_FILL.name());
        Shadelet.Painter extra = painter("themePageTexture");
        Composition coded = ThemeCode.of(fill, extra).over(base);

        List<Shadelet> before = base.shadelets();
        List<Shadelet> after = coded.shadelets();
        assertEquals(before.size() + 1, after.size());
        int at = before.indexOf(CoreShadelets.NODE_FILL);
        assertSame(fill, after.get(at), "in the replaced one's place, so its id is the one every look names");
        assertSame(extra, after.get(after.size() - 1));
        assertEquals(base.manifest().find(CoreShadelets.NODE_FILL.name()).orElseThrow().id(),
                coded.manifest().find(CoreShadelets.NODE_FILL.name()).orElseThrow().id());
        assertSame(base, ThemeCode.NONE.over(base));
    }

    @Test
    void aReplacementOfAnotherRoleIsRefused() {
        Shadelet.Painter asSource = painter(CoreShadelets.composition().shadelets().get(0).name());
        assertThrows(IllegalArgumentException.class, () -> ThemeCode.of(asSource).over(CoreShadelets.composition()));
    }

    @Test
    void everyDerivationKeepsTheCode() {
        ThemeCode code = ThemeCode.of(painter("x"));
        Theme coded = Theme.LIGHT.code(code);
        assertEquals(code, coded.code());
        assertEquals(code, coded.map(Role.LINE, Role.EDGE).code());
        assertEquals(code, coded.shape(Shape.STANDARD).focusRing(FocusRing.STANDARD).code());
        assertEquals(ThemeCode.NONE, Theme.DARK.code());
        assertEquals(Theme.LIGHT.color(Role.ACCENT), coded.color(Role.ACCENT), "its values are the base's");
    }

    @Test
    void aSwapTheGateRefusesIsHeldUntilItIsAdmitted() {
        Gui gui = new Gui();
        TextFaces faces = TextFaces.standard();
        Seams.of(gui).frame(200, 100, faces);
        boolean[] built = {false};
        Seams.of(gui).themeGate(t -> t.code().isEmpty() || built[0]);

        Theme coded = Theme.LIGHT.code(ThemeCode.of(painter("x")));
        gui.theme(coded);
        Seams.of(gui).frame(200, 100, faces);
        assertSame(Theme.DARK, Seams.of(gui).drawnTheme(), "nothing changes while the code is built");
        assertSame(coded, Seams.of(gui).heldTheme());
        assertTrue(gui.themePending(), "and the gui says it is applying");

        Theme later = Theme.DARK.code(ThemeCode.of(painter("y")));
        gui.theme(later);
        Seams.of(gui).frame(200, 100, faces);
        assertSame(later, Seams.of(gui).heldTheme(), "a later ask replaces the one held");

        built[0] = true;
        Seams.of(gui).admitTheme();
        Seams.of(gui).frame(200, 100, faces);
        assertSame(later, Seams.of(gui).drawnTheme());
        assertNull(Seams.of(gui).heldTheme());
        assertFalse(gui.themePending());

        gui.theme(later.map(Role.LINE, Role.EDGE));
        assertFalse(gui.themePending(), "a swap of values alone is never pending");
    }
}
