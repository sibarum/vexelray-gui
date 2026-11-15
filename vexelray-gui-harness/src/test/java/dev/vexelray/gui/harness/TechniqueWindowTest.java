package dev.vexelray.gui.harness;

import dev.supirvast.vastir.core.CoreModule;
import dev.supirvast.vastir.core.EntryPoint;
import dev.supirvast.vastir.core.Expr;
import dev.supirvast.vastir.core.Function;
import dev.supirvast.vastir.core.InterfaceVar;
import dev.supirvast.vastir.core.PushConstants;
import dev.supirvast.vastir.core.Region;
import dev.supirvast.vastir.core.ShaderStage;
import dev.supirvast.vastir.core.Statement;
import dev.supirvast.vastir.type.Type;
import dev.supirvast.vulkan.Vk;
import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.canvas.PlaneShader;
import dev.vexelray.engine.FrameContext;
import dev.vexelray.engine.RenderTechnique;
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.engine.vulkan.VulkanTechniqueContext;
import dev.vexelray.gui.core.Frame;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.widget.TechniquePane;
import dev.vexelray.ir.Ir;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A technique view in a running window (docs/plans/device-feed.md, 4b's witness): a {@link TechniquePane} filling the
 * window sizes its view from its box, the host records the technique into every presented frame, and the colour an
 * asked half sets through {@code Drawn.param} is what the window shows. A real window, cloaked under a background run.
 */
class TechniqueWindowTest {

    private static final int W = 320;
    private static final int H = 200;

    /** Fills its target with the colour in params 0 to 2. */
    private static final class Fill implements RenderTechnique {
        private final TechniqueView.Params params;
        final AtomicInteger records = new AtomicInteger();
        volatile int width;
        GraphicsPipeline pipeline;
        DrawCommands commands;
        MemorySegment push;

        Fill(TechniqueView.Params params) {
            this.params = params;
        }

        @Override
        public void realize(TechniqueContext ctx) {
            VulkanDevice device = ((VulkanTechniqueContext) ctx).device();
            pipeline = new GraphicsPipeline(device, ctx.renderPass(), ctx.width(), ctx.height(),
                    PlaneShader.vertexSpirv(), "main", fragment(), "main",
                    new GraphicsPipeline.Config(0, List.of(), new long[0], false, Vk.SHADER_STAGE_FRAGMENT_BIT,
                            3 * Float.BYTES, true));
            commands = new DrawCommands(device);
            push = commands.allocatePushConstants(3 * Float.BYTES);
        }

        @Override
        public void record(FrameContext frame) {
            records.incrementAndGet();
            width = frame.width();
            for (int i = 0; i < 3; i++) {
                push.setAtIndex(JAVA_FLOAT, i, params.get(i));
            }
            commands.bindPipeline(frame.commandBuffer(), pipeline);
            commands.pushFragment(frame.commandBuffer(), pipeline, push, 3 * Float.BYTES);
            commands.draw(frame.commandBuffer(), 3);
        }

        @Override
        public void close() {
            if (pipeline != null) {
                pipeline.close();
                commands.close();
                pipeline = null;
            }
        }

        private static byte[] fragment() {
            InterfaceVar color = InterfaceVar.output("fragColor", 0, Ir.V4);
            PushConstants pc = new PushConstants(List.of(new PushConstants.Member("r", Ir.F32),
                    new PushConstants.Member("g", Ir.F32), new PushConstants.Member("b", Ir.F32)));
            Region body = Region.of(new Statement.InterfaceWrite(color, new Expr.VectorConstruct(Ir.V4,
                    List.of(pc.read(0), pc.read(1), pc.read(2), Ir.f(1.0)))), new Statement.ReturnVoid());
            Function main = new Function("main", new Type.FunctionType(Type.VOID, List.of()), body);
            return ComposedShader.lower(ShaderStage.FRAGMENT,
                    new CoreModule().addEntryPoint(EntryPoint.of(main, ShaderStage.FRAGMENT)), "main").spirv();
        }
    }

    @Test
    void aPaneShowsItsTechniqueAndTheNextFrameDrawsTheColourItsDrawSets(@TempDir Path dir) throws Exception {
        Gui gui = new Gui();
        TechniqueView.Params params = new TechniqueView.Params();
        Fill fill = new Fill(params);
        TechniqueView view = TechniqueView.of(params, fill);
        TechniquePane pane = new TechniquePane(gui, view);
        gui.root().children(pane.node());
        // The asked half: green until told, then magenta, as a @Draw would move a camera.
        AtomicBoolean late = new AtomicBoolean();
        Seams.of(gui).ask((Frame frame, dev.vexelray.gui.core.Drawn out) -> {
            boolean l = late.get();
            out.param(view, 0, l ? 1f : 0f);
            out.param(view, 1, l ? 0f : 1f);
            out.param(view, 2, l ? 1f : 0f);
            return frame.presentNanos() + 1_000_000L;
        });

        try (HarnessApp harness = HarnessApp.start(gui, WindowConfig.of("technique view", W, H))) {
            assertTrue(harness.await(() -> fill.records.get() > 0, 10_000), "the window's frames record the technique");
            harness.settle();
            assertTrue(view.width() > 0 && view.height() > 0, "the pane gave the view its box's size");
            assertEquals(view.width(), fill.width, "and the technique drew at exactly that size");
            assertTrue(near(captured(harness, dir.resolve("green.png")), 0x00FF00), "the window shows its green");

            // Render on change: the frame that shows the new colour records the technique again, and only then.
            int before = fill.records.get();
            late.set(true);
            assertTrue(harness.await(() -> fill.records.get() > before, 10_000),
                    "the window's next frame records the technique again for the colour its draw set");
            harness.settle();
            assertTrue(near(captured(harness, dir.resolve("magenta.png")), 0xFF00FF),
                    "and the window shows the magenta");
        } finally {
            view.close();
        }
    }

    /** The window's middle pixel, as RGB, from its own capture. */
    private static int captured(HarnessApp harness, Path png) throws Exception {
        File out = png.toFile();
        harness.app().controls().capture(out.getAbsolutePath());
        assertTrue(harness.await(() -> out.isFile() && out.length() > 0L, 5_000), "the capture reached disk");
        BufferedImage img = ImageIO.read(out);
        return img.getRGB(img.getWidth() / 2, img.getHeight() / 2) & 0xFFFFFF;
    }

    private static boolean near(int rgb, int want) {
        for (int shift = 0; shift <= 16; shift += 8) {
            if (Math.abs(((rgb >> shift) & 0xFF) - ((want >> shift) & 0xFF)) > 12) {
                return false;
            }
        }
        return rgb >= 0;
    }
}
