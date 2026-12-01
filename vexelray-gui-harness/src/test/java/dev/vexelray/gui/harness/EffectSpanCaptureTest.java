package dev.vexelray.gui.harness;

import dev.supirvast.vastir.core.Expr;
import dev.supirvast.vastir.core.LocalVar;
import dev.supirvast.vastir.core.Region;
import dev.supirvast.vastir.core.Statement;
import dev.vexelray.canvas.shadelet.CoreShadelets;
import dev.vexelray.canvas.shadelet.Layers;
import dev.vexelray.canvas.shadelet.Look;
import dev.vexelray.canvas.shadelet.PaintContext;
import dev.vexelray.canvas.shadelet.Shadelet;
import dev.vexelray.canvas.shadelet.StyleLayout;
import dev.vexelray.canvas.shadelet.StyleView;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.style.ThemeCode;
import dev.vexelray.gui.core.text.Effect;
import dev.vexelray.gui.core.text.Span;
import dev.vexelray.gui.core.text.TextMetrics;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.ir.Ir;
import dev.vexelray.os.WindowConfig;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Effect spans drawn as span quads (docs/plans/rich-text.md §1): a glow under a phrase, and a slashed double underline
 * over a wrapped phrase and over a word, from a painter the theme's code brings, as an application's effect library
 * would.
 *
 * <p>Three claims. The field with its effects matches a reference capture. Without its effects it differs only inside
 * the effects' quads (each span's extent on each of its lines, grown by the look's reach): an effect draws nowhere
 * else, and moves nothing, since the text is laid out the same. And a click inside an effect's quad lands on the
 * character it would without the effect, because hit-testing never sees one.
 *
 * <p>The reference is this machine's GPU's, as the look gate's are: written under {@code src/test/resources/rich-text}
 * when it is missing, compared when it is there.
 *
 * <p>Needs a Vulkan device; this is an integration test, not a unit test.
 */
class EffectSpanCaptureTest {

    private static final int W = 520;
    private static final int H = 200;
    private static final int TOLERANCE = 2;
    private static final Path REFERENCE = Path.of("src", "test", "resources", "rich-text", "effects.png");

    /** How far past its band the slashes draw. */
    private static final float SLASH_REACH = 4f;

    /**
     * A slashed double underline in the quad's colour: two rails a band either side of the quad's middle, and slashes
     * between them every 6 px of <em>span</em> space, so a wrapped span carries its slashes on from where the line
     * before left off.
     */
    static final Shadelet.Painter SLASHES = new Shadelet.Painter() {
        @Override
        public String name() {
            return "testSlashes";
        }

        @Override
        public StyleLayout style() {
            return StyleLayout.of(StyleLayout.perInstance("span", 2));
        }

        @Override
        public float reach(float[] shared) {
            return SLASH_REACH;
        }

        @Override
        public Region paint(PaintContext c, StyleView style, LocalVar layer) {
            Expr local = c.fragment().local();
            Expr halfW = Ir.x(c.fragment().shape());
            Expr lx = Ir.x(local);
            Expr ly = Ir.y(local);
            Expr spanX = Ir.add(Ir.add(lx, halfW), Ir.x(style.vector("span")));
            Expr railA = Ir.clamp(Ir.sub(Ir.f(0.8), Ir.abs(Ir.sub(ly, Ir.f(-2.5)))), Ir.f(0.0), Ir.f(1.0));
            Expr railB = Ir.clamp(Ir.sub(Ir.f(0.8), Ir.abs(Ir.sub(ly, Ir.f(2.5)))), Ir.f(0.0), Ir.f(1.0));
            Expr phase = Expr.MathCall.fract(Ir.div(Ir.add(spanX, ly), Ir.f(6.0)));
            Expr slash = Ir.mul(Ir.clamp(Ir.mul(Ir.sub(Ir.f(0.3), Ir.abs(Ir.sub(phase, Ir.f(0.5)))), Ir.f(4.0)),
                            Ir.f(0.0), Ir.f(1.0)),
                    Ir.clamp(Ir.sub(Ir.f(2.5), Ir.abs(ly)), Ir.f(0.0), Ir.f(1.0)));
            Expr across = Ir.clamp(Ir.add(Ir.sub(halfW, Ir.abs(lx)), Ir.f(0.5)), Ir.f(0.0), Ir.f(1.0));
            Expr cover = Ir.mul(Ir.max(Ir.max(railA, railB), slash), across);
            Expr colour = c.fragment().color();
            return Region.of(new Statement.Assign(layer,
                    Layers.premultiplied(Ir.xyz(colour), Ir.mul(Ir.w(colour), cover))));
        }
    };

    static final Look GLOW = Look.of(Look.Use.of(CoreShadelets.BOX.name()), Look.Use.of(CoreShadelets.GLOW.name(), 3f));
    static final Look SLASHED = Look.of(Look.Use.of(CoreShadelets.BOX.name()), Look.Use.of(SLASHES.name()));

    static final String TEXT = "Effects on span quads: a glowing phrase, and a slashed phrase that wraps onto the "
            + "next line, then one typo.";

    @Test
    void effectsDrawOnlyInsideTheirQuadsAndMoveNothing() throws Exception {
        Path dir = Path.of(System.getProperty("build.dir", "target"), "rich-text");
        Files.createDirectories(dir);
        File with = dir.resolve("effects.png").toFile();
        File without = dir.resolve("plain.png").toFile();

        Gui gui = new Gui().theme(Theme.DARK.code(ThemeCode.of(SLASHES)));
        TextField field = build(gui);
        List<float[]> quads = new ArrayList<>();
        int[] hits = new int[2];
        try (HarnessApp harness = HarnessApp.start(gui, WindowConfig.of("effects", W, H))) {
            harness.settle();
            capture(harness, with);
            TextMetrics m = field.node().layout().text();
            for (Span sp : field.spans()) {
                if (sp.effect() != null) {
                    quads.addAll(pieces(m, sp, sp.effect().equals("glow") ? 15f : SLASH_REACH + 1f));
                }
            }

            field.effect("glow", null).effect("slashed", null);
            harness.window().postWake();
            harness.settle();
            capture(harness, without);
            assertEquals(placed(m), placed(field.node().layout().text()),
                    "an effect moved the text: it must be a draw, never layout");

            // Clicked without its effects, then with them: the same character. Apart by more than a double click.
            hits[1] = clickInGlow(harness, field, m);
            dress(field);
            harness.window().postWake();
            harness.settle();
            Thread.sleep(800L);
            hits[0] = clickInGlow(harness, field, m);
        }
        assertEquals(hits[1], hits[0], "a click inside an effect lands where it would without it");

        BufferedImage a = ImageIO.read(with);
        BufferedImage b = ImageIO.read(without);
        long inside = 0;
        long outside = 0;
        for (int y = 0; y < Math.min(a.getHeight(), b.getHeight()); y++) {
            for (int x = 0; x < Math.min(a.getWidth(), b.getWidth()); x++) {
                if (differs(a.getRGB(x, y), b.getRGB(x, y))) {
                    if (inAny(quads, x + 0.5f, y + 0.5f)) {
                        inside++;
                    } else {
                        outside++;
                    }
                }
            }
        }
        System.out.println("effect spans: " + inside + " px inside their quads, " + outside + " outside");
        assertTrue(inside > 500, "the effects drew: " + inside);
        assertEquals(0L, outside, "an effect drew outside its span quads");

        if (!Files.isRegularFile(REFERENCE)) {
            Files.createDirectories(REFERENCE.getParent());
            Files.copy(with.toPath(), REFERENCE);
            System.out.println("effect spans: wrote the reference " + REFERENCE.toAbsolutePath());
        } else {
            CaptureDiff.Result r = CaptureDiff.compare(ImageIO.read(REFERENCE.toFile()), a, TOLERANCE);
            ImageIO.write(CaptureDiff.diffImage(ImageIO.read(REFERENCE.toFile()), a, TOLERANCE), "png",
                    dir.resolve("effects-diff.png").toFile());
            assertTrue(r.same(), "the effects capture differs from the reference: " + r.describe());
        }
    }

    /** A wrapping, read-only field with a glow, a slashed wrapped phrase and a slashed word. */
    static TextField build(Gui gui) {
        TextField field = new TextField(gui, TEXT).readOnly(true).multiline(true).wordWrap(true);
        field.node().width(Length.dp(440)).height(Length.dp(110));
        dress(field);
        int glow = TEXT.indexOf("glowing phrase");
        int wraps = TEXT.indexOf("slashed phrase that wraps onto the next line");
        int typo = TEXT.indexOf("typo");
        field.setSpans(List.of(
                Span.effect(glow, glow + "glowing phrase".length(), "glow"),
                Span.effect(wraps, wraps + "slashed phrase that wraps onto the next line".length(), "slashed"),
                Span.effect(typo, typo + 4, "slashed")));
        gui.root().append(gui.box().direction(Direction.COLUMN).width(Length.FILL).height(Length.FILL)
                .padding(Length.dp(16)).background(Role.PAGE).append(field.node()));
        return field;
    }

    /** The two effects the spans name: a glow under, in the accent, and the slashes over, in the danger colour. */
    static void dress(TextField field) {
        field.effect("glow", Effect.span(GLOW, Effect.Layer.UNDER).ink(Role.ACCENT.alpha(0.5f)));
        field.effect("slashed", Effect.span(SLASHED, Effect.Layer.OVER).band(Effect.Band.UNDERLINE)
                .ink(Role.DANGER).spanOffset(SLASHES.name()));
    }

    /** Click the middle of the glowing phrase's first character and return where the caret went. */
    private static int clickInGlow(HarnessApp harness, TextField field, TextMetrics m) {
        int at = TEXT.indexOf("glowing phrase") + 3;
        TextMetrics.VisualLine line = m.lineOf(at);
        float x = (line.caretX(at) + line.caretX(at + 1)) * 0.5f;
        float y = line.top() + line.height() * 0.5f;
        long was = harness.frames();
        harness.click(Math.round(x), Math.round(y));
        harness.awaitFrame(was, 2_000);
        harness.settle();
        return field.caret();
    }

    /** The rects of {@code sp}'s quads, one per visual line it is on, as {@code {x0, y0, x1, y1}}, grown by {@code reach}. */
    private static List<float[]> pieces(TextMetrics m, Span sp, float reach) {
        List<float[]> out = new ArrayList<>();
        for (TextMetrics.VisualLine l : m.lines()) {
            int lo = Math.max(l.start(), sp.start());
            int hi = Math.min(l.end(), sp.end());
            if (hi > lo) {
                out.add(new float[]{l.caretX(lo) - reach, l.top() - reach, l.caretX(hi) + reach,
                        l.top() + l.height() + reach});
            }
        }
        return out;
    }

    /** Every line's range and top, and every caret x on it, as text: what the layout placed. */
    private static String placed(TextMetrics m) {
        StringBuilder s = new StringBuilder();
        for (TextMetrics.VisualLine l : m.lines()) {
            s.append(l.start()).append('-').append(l.end()).append('@').append(l.top()).append(':');
            for (int i = l.start(); i <= l.end(); i++) {
                s.append(l.caretX(i)).append(',');
            }
            s.append('\n');
        }
        return s.toString();
    }

    private static boolean inAny(List<float[]> rects, float x, float y) {
        for (float[] r : rects) {
            if (x >= r[0] && x <= r[2] && y >= r[1] && y <= r[3]) {
                return true;
            }
        }
        return false;
    }

    private static boolean differs(int p, int q) {
        for (int s = 0; s < 32; s += 8) {
            if (Math.abs(((p >>> s) & 0xFF) - ((q >>> s) & 0xFF)) > TOLERANCE) {
                return true;
            }
        }
        return false;
    }

    private static void capture(HarnessApp harness, File out) throws Exception {
        out.delete();
        harness.app().controls().capture(out.getAbsolutePath());
        assertTrue(harness.await(() -> out.isFile() && out.length() > 0L, 5_000), "the capture never reached disk");
        Thread.sleep(100L);   // the writer's close, after the length is first seen
    }
}
