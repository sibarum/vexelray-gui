package dev.vexelray.gui.harness;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.text.TextFaces;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The standard font set draws the math operators and arrows an application writes in ordinary text — {@code ≤} in a
 * mode's name, {@code →} in a hint — rather than the missing-glyph box: {@code calculator-vexel-demo}'s FN-3, which
 * spelled {@code ≤} as {@code <=}.
 *
 * <p>Noto Sans has almost none of either block; Noto Sans Mono has the common ones, and the standard set falls back
 * from sans to mono per code point ({@code TextFaces.standard}). So the proof is a picture: the same characters set in
 * sans and in mono draw the same pixels, because the same face draws them, and a code point no face has (a private-use
 * one) draws something else — the box.
 *
 * <p>Needs a Vulkan device; this is an integration test, not a unit test.
 */
class MathGlyphsDrawTest {

    private static final int W = 360;
    private static final int H = 200;
    /** What the calculator and the hints write: comparisons, inequality, infinity, the common arrows. */
    private static final String SYMBOLS = "≤≥≠∞→←⇒";

    @Test
    void mathAndArrowsInSansAreDrawnByTheMonoFaceNotTheBox() throws Exception {
        Gui gui = new Gui();
        Node sans = label(gui, SYMBOLS).font("sans");
        Node mono = label(gui, SYMBOLS).font("mono");
        Node missing = label(gui, "").font("sans");
        gui.root().children(gui.box().direction(Direction.COLUMN).children(sans, mono, missing));

        Path dir = Path.of(System.getProperty("build.dir", "target"), "math-glyphs");
        Files.createDirectories(dir);
        Path png = dir.resolve("symbols.png");
        GuiApp.capture(gui, W, H, 0f, 0f, 0f, png.toString());
        Seams.of(gui).frame(W, H, TextFaces.standard());
        BufferedImage img = ImageIO.read(png.toFile());

        Rect a = sans.layout().rect();
        Rect b = mono.layout().rect();
        Rect c = missing.layout().rect();
        assertTrue(inked(img, a) > 50, "the sans line drew something");
        assertEquals(0L, differing(img, a, b), "sans and mono drew the same pixels: the mono face drew both");
        assertTrue(differing(img, a, c) > 50, "and not the missing-glyph box a code point no face has gets");
    }

    private static Node label(Gui gui, String text) {
        return gui.text(text).width(Length.dp(W)).height(Length.dp(60)).textSize(Length.rem(1.5f)).wordWrap(false);
    }

    /** Pixels inside {@code r} that are not the black clear colour. */
    private static long inked(BufferedImage img, Rect r) {
        long n = 0;
        for (int y = 0; y < (int) r.h(); y++) {
            for (int x = 0; x < (int) r.w(); x++) {
                if ((img.getRGB((int) r.x() + x, (int) r.y() + y) & 0xFFFFFF) != 0) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Pixels that differ between the same offset in {@code r} and in {@code s}, which are the same size. */
    private static long differing(BufferedImage img, Rect r, Rect s) {
        long n = 0;
        for (int y = 0; y < (int) Math.min(r.h(), s.h()); y++) {
            for (int x = 0; x < (int) Math.min(r.w(), s.w()); x++) {
                if (img.getRGB((int) r.x() + x, (int) r.y() + y) != img.getRGB((int) s.x() + x, (int) s.y() + y)) {
                    n++;
                }
            }
        }
        return n;
    }
}
