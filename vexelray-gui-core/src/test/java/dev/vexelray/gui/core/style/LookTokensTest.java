package dev.vexelray.gui.core.style;

import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.layout.Length;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The theme's shape, density and type: what each step is in the framework's look, that a token reads the theme it is
 * resolved in, and that a fraction of a step is the literal it replaced to the bit. The pixel half of the promise —
 * that no widget moved — is {@code LookGateTest} in the harness; this is the arithmetic under it.
 */
class LookTokensTest {

    /** A context in {@code theme} at a density and zoom that make no number round: the arithmetic, not 16 × 1. */
    private static LayoutContext at(Theme theme, float zoom, float dpi) {
        return new LayoutContext(16f, zoom, dpi, 800f, 600f, 16f * zoom * dpi, theme);
    }

    /**
     * The defaults are the literals the widgets were drawn with, each by value: a step that moved would move every
     * widget that names it. Frozen here as well as in the gate, because these numbers are API now.
     */
    @Test
    void theFrameworksStepsAreTheLiteralsTheWidgetsHad() {
        Shape shape = Shape.STANDARD;
        assertEquals(List.of(Length.rem(0.3f), Length.rem(0.4f), Length.rem(0.5f), Length.dp(1f), Length.rem(0.1f)),
                List.of(shape.small(), shape.medium(), shape.large(), shape.hairline(), shape.stroke()));
        Density density = Density.STANDARD;
        assertEquals(List.of(Length.rem(0.2f), Length.rem(0.35f), Length.rem(0.5f), Length.dp(6f), Length.rem(0.625f),
                        Length.rem(1.75f), Length.rem(2f)),
                List.of(density.small(), density.medium(), density.large(), density.inset(), density.rowInset(),
                        density.row(), density.control()));
        assertEquals(List.of(Length.rem(0.75f), Length.rem(1f)), List.of(Type.STANDARD.small(), Type.STANDARD.body()));
        for (Theme t : new Theme[] {Theme.DARK, Theme.LIGHT}) {
            assertSame(Shape.STANDARD, t.shape());
            assertSame(Density.STANDARD, t.density());
            assertSame(Type.STANDARD, t.type());
        }
    }

    /** A token is the theme's step, read where it is resolved: the same token, two themes, two sizes. */
    @Test
    void aTokenIsWhateverTheThemeItIsResolvedInSays() {
        Theme round = Theme.DARK.shape(Shape.STANDARD.withMedium(Length.rem(1f)).withHairline(Length.dp(2f)));
        assertEquals(6.4f, Shape.MEDIUM.resolve(at(Theme.DARK, 1f, 1f), 0f));
        assertEquals(16f, Shape.MEDIUM.resolve(at(round, 1f, 1f), 0f));
        assertEquals(1f, Shape.HAIRLINE.scalarPx(at(Theme.DARK, 1f, 1f), 0f));
        assertEquals(2f, Shape.HAIRLINE.scalarPx(at(round, 1f, 1f), 0f));
        assertEquals("shape.medium", Shape.MEDIUM.toString(), "a tree read back names the step, not a number");
    }

    /**
     * Every step resolves, in every context, to exactly what the literal it replaced resolved to: the same float, bit
     * for bit. That is the whole of "no pixel moves" for a length, at every zoom and density, not only the one the
     * gate captures at.
     */
    @Test
    void everyStepResolvesToItsLiteralBitForBit() {
        Object[][] steps = {
                {Shape.SMALL, Length.rem(0.3f)}, {Shape.MEDIUM, Length.rem(0.4f)}, {Shape.LARGE, Length.rem(0.5f)},
                {Shape.HAIRLINE, Length.dp(1)}, {Shape.STROKE, Length.rem(0.1f)},
                {Density.SMALL, Length.rem(0.2f)}, {Density.MEDIUM, Length.rem(0.35f)},
                {Density.LARGE, Length.rem(0.5f)}, {Density.INSET, Length.dp(6)},
                {Density.ROW_INSET, Length.rem(0.625f)}, {Density.ROW, Length.rem(1.75f)},
                {Density.CONTROL, Length.rem(2f)},
                {Type.SMALL, Length.rem(0.75f)}, {Type.BODY, Length.rem(1f)},
        };
        for (float zoom : new float[] {0.5f, 1f, 1.1f, 1.25f, 1.7f, 3f}) {
            for (float dpi : new float[] {1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f}) {
                LayoutContext ctx = at(Theme.DARK, zoom, dpi);
                for (Object[] s : steps) {
                    assertEquals(Float.floatToRawIntBits(((Length) s[1]).resolve(ctx, 0f)),
                            Float.floatToRawIntBits(((Length) s[0]).resolve(ctx, 0f)),
                            s[0] + " at zoom " + zoom + ", density " + dpi);
                }
            }
        }
    }

    /**
     * A text size that is no step is a fraction of the body, and in the framework's look that fraction is the literal
     * to the bit: {@code k · (1 · remPx)} is {@code k · remPx}. Every fraction a widget writes, at every scale.
     */
    @Test
    void aFractionOfTheBodyIsTheLiteralItReplaced() {
        float[] fractions = {0.58f, 0.6f, 0.62f, 0.66f, 0.6875f, 0.72f, 0.78f, 0.8f, 0.8125f, 0.85f, 0.875f, 0.9375f,
                0.95f};
        for (float zoom : new float[] {0.5f, 1f, 1.1f, 1.25f, 1.7f, 3f}) {
            for (float dpi : new float[] {1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f}) {
                LayoutContext ctx = at(Theme.DARK, zoom, dpi);
                for (float k : fractions) {
                    assertEquals(Float.floatToRawIntBits(Length.rem(k).resolve(ctx, 0f)),
                            Float.floatToRawIntBits(Type.BODY.times(k).resolve(ctx, 0f)),
                            "body × " + k + " at zoom " + zoom + ", density " + dpi);
                }
            }
        }
        Theme large = Theme.DARK.type(Type.STANDARD.withBody(Length.rem(1.25f)));
        assertEquals(17.5f, Type.BODY.times(0.875f).resolve(at(large, 1f, 1f), 0f), 1e-5f,
                "and it keeps its proportion when the theme sets the body larger");
    }

    /**
     * A wither changes the one step it names and keeps the rest, and two of the same steps are equal: a theme starts
     * from {@code STANDARD} and says what it changes, which is what lets a step be added later without breaking it.
     */
    @Test
    void aWitherChangesOneStep() {
        Shape s = Shape.STANDARD.withLarge(Length.ZERO);
        assertEquals(Length.ZERO, s.large());
        assertEquals(Shape.STANDARD.medium(), s.medium());
        assertEquals(Shape.STANDARD.stroke(), s.stroke());
        assertEquals(s, Shape.STANDARD.withLarge(Length.ZERO));
        assertEquals(s.hashCode(), Shape.STANDARD.withLarge(Length.ZERO).hashCode());
        assertFalse(s.equals(Shape.STANDARD));
        assertEquals(Density.STANDARD, Density.STANDARD.withRow(Length.rem(1.75f)));
        assertEquals(Type.STANDARD, Type.STANDARD.withBody(Length.rem(1f)));
    }

    /**
     * A corner concentric with another is the outer one less the inset between them, and in the framework's look the
     * one the widgets derive that way (the find bar inside a text field: 0.5rem less 0.25rem) is the literal it
     * replaced, to the bit, at every scale: halves and quarters of a float are exact, and so is their difference. A
     * square theme squares it, floored at zero.
     */
    @Test
    void anInnerCornerIsTheOuterLessTheInset() {
        Length inner = Shape.LARGE.less(Length.rem(0.25f));
        for (float zoom : new float[] {0.5f, 1f, 1.1f, 1.25f, 1.7f, 3f}) {
            for (float dpi : new float[] {1f, 1.25f, 1.5f, 1.75f, 2f, 2.25f}) {
                LayoutContext ctx = at(Theme.DARK, zoom, dpi);
                assertEquals(Float.floatToRawIntBits(Length.rem(0.25f).resolve(ctx, 0f)),
                        Float.floatToRawIntBits(inner.resolve(ctx, 0f)), "at zoom " + zoom + ", density " + dpi);
            }
        }
        Theme square = Theme.DARK.shape(Shape.STANDARD.withLarge(Length.ZERO));
        assertEquals(0f, inner.resolve(at(square, 1f, 1f), 0f), "floored at zero, not negative");
    }

    /** A step stands for a fixed size wherever its value does, which is what lets a row be declared in one. */
    @Test
    void aStepIsBasisFreeWhenItsValueIs() {
        assertTrue(Density.ROW.basisFree(at(Theme.DARK, 1f, 1f)));
        assertTrue(Density.ROW.times(3f).basisFree(at(Theme.DARK, 1f, 1f)));
        Theme fluid = Theme.DARK.density(Density.STANDARD.withRow(Length.percent(10f)));
        assertFalse(Density.ROW.basisFree(at(fluid, 1f, 1f)), "a percent needs a basis, from a theme as anywhere");
    }

    /**
     * A derived theme carries its shape, density and type through every other derivation, in either order: a focus
     * ring or a role mapped after a shape keeps the shape, as a shape after a mapping keeps the mapping.
     */
    @Test
    void aDerivationKeepsTheOthers() {
        Shape square = Shape.STANDARD.withSmall(Length.ZERO).withMedium(Length.ZERO).withLarge(Length.ZERO);
        Density tight = Density.STANDARD.withInset(Length.dp(4f)).withRow(Length.rem(1.5f));
        Type small = Type.STANDARD.withSmall(Length.rem(0.7f)).withBody(Length.rem(0.9f));
        Theme t = Theme.LIGHT.shape(square).map(Role.LINE, Role.EDGE).density(tight).focusRing(FocusRing.STANDARD)
                .type(small).icons(IconEffects.STILL);
        assertSame(square, t.shape());
        assertSame(tight, t.density());
        assertSame(small, t.type());
        assertEquals(Theme.LIGHT.color(Role.EDGE), t.color(Role.LINE), "the mapping too");
        assertSame(IconEffects.STILL, t.icons());
    }

    /**
     * Resolving a token allocates nothing: it is read in every layout, for every corner, border, padding and text size
     * in the tree. Measured over 700,000 reads.
     */
    @Test
    void resolvingATokenAllocatesNothing() {
        LayoutContext ctx = at(Theme.LIGHT.shape(Shape.STANDARD), 1.25f, 1.5f);
        Length[] tokens = {Shape.MEDIUM, Shape.HAIRLINE, Density.ROW, Density.INSET, Type.BODY, Type.SMALL};
        Length fraction = Type.BODY.times(0.875f);
        float sink = 0f;
        for (int i = 0; i < 20_000; i++) {   // warm: the first calls load and link
            for (Length t : tokens) {
                sink += t.resolve(ctx, 0f);
            }
            sink += fraction.resolve(ctx, 0f);
        }
        com.sun.management.ThreadMXBean threads = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().threadId();
        long before = threads.getThreadAllocatedBytes(id);
        for (int i = 0; i < 100_000; i++) {
            for (Length t : tokens) {
                sink += t.resolve(ctx, 0f);
            }
            sink += fraction.resolve(ctx, 0f);
        }
        long allocated = threads.getThreadAllocatedBytes(id) - before;
        assertTrue(sink > 0f);
        // Not zero to the byte: the bean and the JIT finishing a compile can allocate a few hundred bytes once. A read that
        // allocated at all would allocate per read, 700,000 times over, so a kilobyte is a bound with no room in it.
        assertTrue(allocated < 1024L, "700,000 token reads allocated " + allocated + " bytes");
    }
}
