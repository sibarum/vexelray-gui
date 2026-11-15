package dev.vexelray.gui.core.app;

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
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.canvas.PlaneShader;
import dev.vexelray.engine.FrameContext;
import dev.vexelray.engine.RenderTechnique;
import dev.vexelray.engine.TechniqueBinding;
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.engine.vulkan.VulkanTechniqueContext;
import dev.vexelray.gui.core.Feed;
import dev.vexelray.gui.core.Feeds;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Retirement;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.ir.Ir;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.FeedBuffers;
import dev.vexelray.vulkan.present.FrameWaits;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import dev.vexelray.vulkan.present.ImageReadback;
import dev.vexelray.vulkan.present.Recorder;
import dev.vexelray.vulkan.present.SampledColorTarget;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A device-written feed (docs/plans/device-feed.md A, 4d): a producer on a queue of its own writes a slot's buffer and
 * hands it over at submission; the slot is not shown until the host sees its value reached, a technique then reads the
 * buffer, and the frame that reads it waits for that value inside the GPU. On a real device with a compute-only queue
 * family; skipped elsewhere.
 */
class DeviceWrittenFeedTest {

    /** Paints its target with the first three words of the buffer bound to {@code "step"}, as floats. */
    private static class Paint implements RenderTechnique {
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
    void aSlotIsShownOnlyOnceItsValueIsReachedAndTheFrameThatReadsItWaitsForIt() {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("device-written feed test", List.of());
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no Vulkan loader: " + e.getMessage());
            throw e;
        }
        Optional<VulkanInstance.DeviceSelection> selection = instance.selectGraphicsDevice();
        if (selection.isEmpty()) {
            instance.close();
            assumeTrue(false, "no device with a graphics queue");
        }
        int compute = instance.computeOnlyQueueFamily(selection.orElseThrow().physicalDevice());
        if (compute < 0) {
            instance.close();
            assumeTrue(false, "no compute-only queue family to lend");
        }
        VulkanDevice device = new VulkanDevice(instance.handle(), selection.orElseThrow(),
                new VulkanDevice.Request(false, null, 1).withTimelineSemaphore().withQueues(compute, 1, 0.5f));
        Retirement retirement = new Retirement(device);
        Feeds feeds = new Feeds(device, retirement);
        DeviceImages images = new DeviceImages(device, GuiApp.canvasShader(TextFaces.standard(), null), null);
        QueueWriter writer = new QueueWriter(device, compute);
        try {
            Feed feed = feeds.buffers(3, 16, ComputeQueue.of(instance, device, compute));
            assertTrue(feed.deviceWritten());
            assertTrue(feed.deviceBuffers().shared(), "written by the compute family, read by the one that draws");
            Paint paint = new Paint();
            TechniqueView view = TechniqueView.of(paint).size(4, 4).bind(paint, "step", feed);
            assertFalse(images.resolve(view) instanceof SampledColorTarget, "nothing handed over: nothing to draw");

            // Held back behind a gate: handed over at submission, and not shown while the GPU has not got there.
            int a = feed.take();
            writer.write(feed.buffer(a), new float[] {1f, 1f, 1f, 1f}, feed.timeline(), feed.signal(a), 1L);
            feed.handOver(a, 1L);
            feeds.poll();
            assertEquals(-1, feed.newest(), "handed over, its value not reached: not landed, so not shown");
            assertTrue(feeds.pending(), "the loop has to come round again to see it land");
            assertFalse(images.resolve(view) instanceof SampledColorTarget, "the view waits for it, as for a late frame");

            writer.open(1L);
            assertTrue(until(() -> {
                feeds.poll();
                return feed.newest() == a;
            }), "once the GPU reaches its value, the next poll lands it");
            assertFalse(feeds.pending());

            SampledColorTarget first = assertInstanceOf(SampledColorTarget.class, images.resolve(view));
            Recorder pre = images.takeLandings();
            FrameWaits waits = new FrameWaits();
            pre.waits(waits);
            assertEquals(1, waits.count(), "the frame that reads the slot waits for its value");
            assertEquals(feed.timeline(), waits.semaphore(0));
            assertEquals(feed.signalled(a), waits.value(0));
            ImageReadback.oneShot(device, pre, 4, 4);
            byte[] white = first.read();
            assertEquals(255, white[0] & 0xFF, "the technique read what the producer wrote: 1.0");
            assertEquals(255, white[2] & 0xFF);

            // The next writing, not held back: shown in its turn, the first given up behind the frame that read it.
            int b = feed.take();
            assertNotEquals(a, b);
            writer.write(feed.buffer(b), new float[] {0f, 0f, 0f, 0f}, feed.timeline(), feed.signal(b), 0L);
            assertTrue(feed.signal(b) > feed.signalled(a), "values rise in the order they are asked");
            feed.handOver(b, 2L);
            assertTrue(until(() -> {
                feeds.poll();
                return feed.newest() == b;
            }));
            SampledColorTarget second = assertInstanceOf(SampledColorTarget.class, images.resolve(view));
            Recorder next = images.takeLandings();
            ImageReadback.oneShot(device, next, 4, 4);
            assertEquals(0, second.read()[0] & 0xFF, "and the frame after reads the newer step: 0.0");

            // The rules, at the call.
            int c = feed.take();
            assertThrows(IllegalStateException.class, () -> feed.handOver(c, 3L),
                    "handed over with no value asked: nothing would say when its writes are done");
            feed.drop(c);
            assertThrows(IllegalArgumentException.class, () -> new Gui().box().image(feed),
                    "buffers are bound by a technique, not shown by a node");
            assertThrows(IllegalArgumentException.class,
                    () -> TechniqueView.of(new Paint()).bind(paint, "step", feed), "not this view's technique");
            Paint other = new Paint() {
                @Override
                public List<TechniqueBinding> bindings() {
                    return List.of(TechniqueBinding.picture("step"));
                }
            };
            assertThrows(IllegalArgumentException.class, () -> TechniqueView.of(other).bind(other, "step", feed),
                    "a picture binding takes a feed of pictures");
            assertThrows(IllegalStateException.class, () -> feed.staging(0));

            // Given back: its buffers are freed once the producer's last value is reached, behind the frames.
            FeedBuffers buffers = feed.deviceBuffers();
            feed.close();
            List<AutoCloseable> freed = new ArrayList<>();
            feeds.sweep(freed);
            assertEquals(List.of(buffers), freed, "the last value asked is reached: its buffers go");
            view.close();
            for (AutoCloseable f : freed) {
                f.close();
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            writer.close();
            device.waitIdle();
            images.close();
            feeds.close();
            retirement.close();
            device.close();
            instance.close();
        }
    }

    @Test
    void aClosedFeedKeepsItsBuffersWhileItsProducersLastSubmissionIsOnTheGpu() {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("device-written feed test", List.of());
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no Vulkan loader: " + e.getMessage());
            throw e;
        }
        Optional<VulkanInstance.DeviceSelection> selection = instance.selectGraphicsDevice();
        int compute = selection.map(s -> instance.computeOnlyQueueFamily(s.physicalDevice())).orElse(-1);
        if (compute < 0) {
            instance.close();
            assumeTrue(false, "no compute-only queue family to lend");
        }
        VulkanDevice device = new VulkanDevice(instance.handle(), selection.orElseThrow(),
                new VulkanDevice.Request(false, null, 1).withTimelineSemaphore().withQueues(compute, 1, 0.5f));
        Retirement retirement = new Retirement(device);
        Feeds feeds = new Feeds(device, retirement);
        QueueWriter writer = new QueueWriter(device, compute);
        try {
            Feed feed = feeds.buffers(2, 16, ComputeQueue.of(instance, device, compute));
            int a = feed.take();
            writer.write(feed.buffer(a), new float[] {7f}, feed.timeline(), feed.signal(a), 1L);
            feed.handOver(a, 1L);
            feed.close();
            List<AutoCloseable> freed = new ArrayList<>();
            feeds.sweep(freed);
            assertTrue(freed.isEmpty(), "its last submission has not run: the buffers it writes stay");
            writer.open(1L);
            assertTrue(until(() -> {
                feeds.sweep(freed);
                return !freed.isEmpty();
            }), "once it has, they go");
            for (AutoCloseable f : freed) {
                f.close();
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            writer.close();
            device.waitIdle();
            feeds.close();
            retirement.close();
            device.close();
            instance.close();
        }
    }

    private static boolean until(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < end) {
            if (done.getAsBoolean()) {
                return true;
            }
            Thread.sleep(1);
        }
        return done.getAsBoolean();
    }
}
