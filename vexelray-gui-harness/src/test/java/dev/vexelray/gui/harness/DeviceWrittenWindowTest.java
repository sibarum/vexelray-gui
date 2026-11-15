package dev.vexelray.gui.harness;

import dev.supirvast.vastir.core.Buffer;
import dev.supirvast.vastir.core.CoreModule;
import dev.supirvast.vastir.core.EntryPoint;
import dev.supirvast.vastir.core.Expr;
import dev.supirvast.vastir.core.Function;
import dev.supirvast.vastir.core.InterfaceVar;
import dev.supirvast.vastir.core.Region;
import dev.supirvast.vastir.core.ShaderStage;
import dev.supirvast.vastir.core.Statement;
import dev.supirvast.vastir.type.Type;
import dev.supirvast.vulkan.Vk;
import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.canvas.PlaneShader;
import dev.vexelray.engine.FrameContext;
import dev.vexelray.engine.RenderTechnique;
import dev.vexelray.engine.TechniqueBinding;
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.engine.vulkan.VulkanTechniqueContext;
import dev.vexelray.gui.core.Feed;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.app.ComputeQueue;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.widget.TechniquePane;
import dev.vexelray.ir.Ir;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A device-written feed in a running window (docs/plans/device-feed.md A, 4d's witness): a producer on the compute
 * queue the application lends writes a step into a slot and hands it over at submission, never waiting; the loop lands
 * it once the GPU has reached its value, the window's frame binds it for a technique in a {@link TechniquePane} and
 * waits for that value inside its own submission, and the window shows what the producer wrote. Then a second step,
 * shown in its turn. A real window, cloaked under a background run; skipped where the device has no compute-only family.
 */
class DeviceWrittenWindowTest {

    private static final int W = 240;
    private static final int H = 160;

    /** Paints its target with the first three floats of the buffer bound to {@code "step"}. */
    private static final class Paint implements RenderTechnique {
        final AtomicInteger records = new AtomicInteger();
        GraphicsPipeline pipeline;
        DrawCommands commands;

        @Override
        public List<TechniqueBinding> bindings() {
            return List.of(TechniqueBinding.buffer("step"));
        }

        @Override
        public void realize(TechniqueContext ctx) {
            VulkanDevice device = ((VulkanTechniqueContext) ctx).device();
            pipeline = new GraphicsPipeline(device, ctx.renderPass(), ctx.width(), ctx.height(),
                    PlaneShader.vertexSpirv(), "main", fragment(), "main",
                    new GraphicsPipeline.Config(0, List.of(), new long[] {ctx.bindingLayout()}, false,
                            Vk.SHADER_STAGE_FRAGMENT_BIT, 0, true));
            commands = new DrawCommands(device);
        }

        @Override
        public void record(FrameContext frame) {
            records.incrementAndGet();
            commands.bindPipeline(frame.commandBuffer(), pipeline);
            commands.bindDescriptorSet(frame.commandBuffer(), pipeline, bindingSet(), frame.bindings());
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
            Buffer step = new Buffer("step", 0, 0, Ir.F32);
            Region body = Region.of(
                    new Statement.InterfaceWrite(color, new Expr.VectorConstruct(Ir.V4, List.of(
                            new Expr.BufferLoad(step, Ir.i(0)), new Expr.BufferLoad(step, Ir.i(1)),
                            new Expr.BufferLoad(step, Ir.i(2)), Ir.f(1.0)))),
                    new Statement.ReturnVoid());
            Function main = new Function("main", new Type.FunctionType(Type.VOID, List.of()), body);
            return ComposedShader.lower(ShaderStage.FRAGMENT,
                    new CoreModule().addEntryPoint(EntryPoint.of(main, ShaderStage.FRAGMENT)), "main").spirv();
        }
    }

    @Test
    void whatAProducerWritesOnItsOwnQueueIsWhatTheWindowShows(@TempDir Path dir) throws Exception {
        Gui gui = new Gui();
        try (HarnessApp harness = HarnessApp.start(gui, WindowConfig.of("device-written feed", W, H),
                GuiApp.Compute.OWN_QUEUE)) {
            ComputeQueue lent = harness.app().lendComputeQueue();
            assumeTrue(lent.available(), lent.why());
            Feed feed = harness.app().feeds().buffers(3, 16, lent);
            Paint paint = new Paint();
            AtomicReference<TechniqueView> shown = new AtomicReference<>();
            harness.app().post(() -> {
                TechniqueView view = TechniqueView.of(paint).bind(paint, "step", feed);
                gui.root().children(new TechniquePane(gui, view).node());
                shown.set(view);
            });
            try (QueueWriter writer = new QueueWriter(lent.device(), lent.family())) {
                // This thread is the producer: it takes, writes on its queue, hands over at submission, and goes on.
                write(feed, writer, new float[] {1f, 0f, 1f}, 1L);
                assertTrue(harness.await(() -> paint.records.get() > 0, 10_000),
                        "once its value is reached the window's frames record the technique over the step");
                harness.settle();
                assertTrue(near(captured(harness, dir.resolve("magenta.png")), 0xFF00FF),
                        "and the window shows what the producer wrote");

                int before = paint.records.get();
                write(feed, writer, new float[] {0f, 1f, 1f}, 2L);
                assertTrue(harness.await(() -> paint.records.get() > before, 10_000),
                        "the next step lands and is drawn in its turn");
                harness.settle();
                assertTrue(near(captured(harness, dir.resolve("cyan.png")), 0x00FFFF), "the window shows the next step");
                feed.close();
            } finally {
                harness.app().post(() -> {
                    TechniqueView v = shown.get();
                    if (v != null) {
                        v.close();
                    }
                });
                harness.settle();
            }
        }
    }

    /** Take a slot (waiting for one to come free), write {@code rgb} into it on the GPU, and hand it over at once. */
    private static void write(Feed feed, QueueWriter writer, float[] rgb, long stamp) throws InterruptedException {
        int slot;
        long end = System.nanoTime() + 5_000_000_000L;
        while ((slot = feed.take()) < 0) {
            assertTrue(System.nanoTime() < end, "a slot comes free");
            Thread.sleep(1);
        }
        writer.write(feed.buffer(slot), rgb, feed.timeline(), feed.signal(slot), 0L);
        feed.handOver(slot, stamp);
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
        return true;
    }
}
