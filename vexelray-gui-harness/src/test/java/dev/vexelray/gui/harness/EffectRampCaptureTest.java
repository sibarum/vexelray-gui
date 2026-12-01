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
import dev.vexelray.gui.core.Timing;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Clock;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.style.ThemeCode;
import dev.vexelray.gui.core.text.Effect;
import dev.vexelray.gui.core.text.Span;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.ir.Ir;
import dev.vexelray.os.WindowConfig;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.DoubleConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An effect animated from a timing (docs/plans/rich-text.md §2): its values are a draw-only write per frame, not a
 * document version. Three points of a transition, stepped by hand on a clock the test holds, each draw what the same
 * values written by hand draw; and once the transition has arrived the field writes nothing more, so the window
 * sleeps.
 *
 * <p>Needs a Vulkan device; this is an integration test, not a unit test.
 */
class EffectRampCaptureTest {

    private static final int W = 420;
    private static final int H = 120;
    private static final int TOLERANCE = 2;

    /** A fill in the quad's colour at the strength the element carries: one per-instance float. */
    static final Shadelet.Painter PULSE = new Shadelet.Painter() {
        @Override
        public String name() {
            return "testPulse";
        }

        @Override
        public StyleLayout style() {
            return StyleLayout.of(StyleLayout.perInstance("level", 1));
        }

        @Override
        public Region paint(PaintContext c, StyleView style, LocalVar layer) {
            Expr cov = Ir.clamp(Ir.add(Ir.x(c.distance()), Ir.f(0.5)), Ir.f(0.0), Ir.f(1.0));
            Expr colour = c.fragment().color();
            return Region.of(new Statement.Assign(layer, Layers.premultiplied(Ir.xyz(colour),
                    Ir.mul(Ir.mul(Ir.w(colour), Ir.clamp(style.scalar("level"), Ir.f(0.0), Ir.f(1.0))), cov))));
        }
    };

    static final Look PULSED = Look.of(Look.Use.of(CoreShadelets.BOX.name()), Look.Use.of(PULSE.name()));

    /** A clock the test steps: it keeps the transition it was asked to run, and runs nothing by itself. */
    static final class HandClock implements Clock {
        volatile DoubleConsumer progress;
        volatile Runnable done;

        @Override
        public void run(Timing timing, DoubleConsumer progress, Runnable done) {
            this.progress = progress;
            this.done = done;
        }
    }

    @Test
    void aTransitionDrawsWhatItsValuesWrittenByHandDrawAndSleepsWhenItArrives() throws Exception {
        Path dir = Path.of(System.getProperty("build.dir", "target"), "rich-text");
        Files.createDirectories(dir);
        float[] points = {0.25f, 0.5f, 0.75f};

        Gui gui = new Gui().theme(Theme.DARK.code(ThemeCode.of(PULSE)));
        HandClock clock = new HandClock();
        Seams.of(gui).clock(clock);
        TextField field = new TextField(gui, "a word that pulses").readOnly(true);
        field.node().width(Length.dp(360));
        field.effect("pulse", Effect.span(PULSED, Effect.Layer.UNDER).ink(Role.ACCENT));
        field.setSpans(List.of(Span.effect(7, 11, "pulse")));
        gui.root().append(gui.box().direction(Direction.COLUMN).width(Length.FILL).height(Length.FILL)
                .padding(Length.dp(16)).background(Role.PAGE).append(field.node()));

        try (HarnessApp harness = HarnessApp.start(gui, WindowConfig.of("ramp", W, H))) {
            harness.settle();
            for (int i = 0; i < points.length; i++) {
                field.effectValues("pulse", points[i]);
                capture(harness, dir.resolve("static-" + i + ".png").toFile());
            }
            field.effectValues("pulse", Timing.millis(1000, Timing.Curve.LINEAR), new float[]{0f}, new float[]{1f});
            assertNotNull(clock.progress, "the transition ran on the tree's clock");
            for (int i = 0; i < points.length; i++) {
                clock.progress.accept(points[i]);
                capture(harness, dir.resolve("ramp-" + i + ".png").toFile());
            }
            clock.progress.accept(1.0);
            clock.done.run();
            harness.settle();

            long was = harness.app().presented();
            Thread.sleep(600L);
            assertEquals(was, harness.app().presented(), "a field whose transition has arrived draws no frames");
            assertEquals(1f, field.effectValues().get("pulse")[0], "the transition arrives at its end");
        }

        BufferedImage none = null;
        for (int i = 0; i < points.length; i++) {
            BufferedImage hand = ImageIO.read(dir.resolve("static-" + i + ".png").toFile());
            BufferedImage ramp = ImageIO.read(dir.resolve("ramp-" + i + ".png").toFile());
            CaptureDiff.Result r = CaptureDiff.compare(hand, ramp, TOLERANCE);
            assertTrue(r.same(), "the transition at " + points[i] + " draws what its values by hand draw: "
                    + r.describe());
            if (none != null) {
                assertTrue(CaptureDiff.compare(none, hand, TOLERANCE).differing() > 100,
                        "the values reach the pixels: " + points[i - 1] + " and " + points[i] + " look alike");
            }
            none = hand;
        }
    }

    private static void capture(HarnessApp harness, File out) throws Exception {
        harness.window().postWake();
        harness.settle();
        out.delete();
        harness.app().controls().capture(out.getAbsolutePath());
        assertTrue(harness.await(() -> out.isFile() && out.length() > 0L, 5_000), "the capture never reached disk");
        Thread.sleep(100L);
    }
}
