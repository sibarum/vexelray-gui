package dev.vexelray.gui.core.app;

import dev.supirvast.vastir.core.CoreModule;
import dev.supirvast.vastir.core.EntryPoint;
import dev.supirvast.vastir.core.Expr;
import dev.supirvast.vastir.core.Function;
import dev.supirvast.vastir.core.InterfaceVar;
import dev.supirvast.vastir.core.Region;
import dev.supirvast.vastir.core.ShaderStage;
import dev.supirvast.vastir.core.Statement;
import dev.supirvast.vastir.core.Texture;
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
import dev.vexelray.gui.core.Retirement;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.ir.Ir;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import dev.vexelray.vulkan.present.ImageReadback;
import dev.vexelray.vulkan.present.Recorder;
import dev.vexelray.vulkan.present.SampledColorTarget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A technique view whose technique samples a device feed (docs/plans/device-feed.md, 4b): the host lands the slot the
 * feed shows, binds it by the name the technique declared, and records the technique into the frame's pre-pass after
 * the landing, so the view's target holds the feed's picture; the next frame draws into the next target of the ring.
 * On a real device, driving {@link DeviceImages} as a window's frame does; skipped where there is no Vulkan.
 */
class TechniqueViewBindingTest {

    /** Draws the picture bound to {@code "picture"} over its whole target. */
    private static final class Show implements RenderTechnique {
        GraphicsPipeline pipeline;
        DrawCommands commands;

        @Override
        public List<TechniqueBinding> bindings() {
            return List.of(TechniqueBinding.picture("picture"));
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
            InterfaceVar vUv = InterfaceVar.input("vUv", 0, Ir.V2);
            InterfaceVar color = InterfaceVar.output("fragColor", 0, Ir.V4);
            Region body = Region.of(new Statement.InterfaceWrite(color,
                    new Expr.SampleTexture(new Texture("picture", 0, 0), new Expr.InterfaceRead(vUv))),
                    new Statement.ReturnVoid());
            Function main = new Function("main", new Type.FunctionType(Type.VOID, List.of()), body);
            return ComposedShader.lower(ShaderStage.FRAGMENT,
                    new CoreModule().addEntryPoint(EntryPoint.of(main, ShaderStage.FRAGMENT)), "main").spirv();
        }
    }

    @Test
    void theViewDrawsTheSlotItsFeedShowsAndTheNextFrameTheNextTarget() {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("technique view binding test", List.of());
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no Vulkan loader: " + e.getMessage());
            throw e;
        }
        Optional<VulkanInstance.DeviceSelection> selection = instance.selectGraphicsDevice();
        if (selection.isEmpty()) {
            instance.close();
            assumeTrue(false, "no device with a graphics queue");
        }
        VulkanDevice device = new VulkanDevice(instance.handle(), selection.orElseThrow(),
                new VulkanDevice.Request(false, null, 1));
        Retirement retirement = new Retirement(device);
        Feeds feeds = new Feeds(device, retirement);
        DeviceImages images = new DeviceImages(device, GuiApp.canvasShader(TextFaces.standard(), null), null);
        try {
            Feed feed = feeds.of(4, 4, 3, false);
            byte[] gradient = new byte[4 * 4 * 4];
            for (int i = 0; i < gradient.length; i += 4) {
                gradient[i] = (byte) (i * 3);
                gradient[i + 1] = (byte) (255 - i * 2);
                gradient[i + 2] = 77;
                gradient[i + 3] = (byte) 255;
            }
            feed.write(new byte[][] {gradient}, 0L);

            Show show = new Show();
            TechniqueView view = TechniqueView.of(show).size(4, 4).bind(show, "picture", feed);

            SampledColorTarget first = assertInstanceOf(SampledColorTarget.class, images.resolve(view));
            assertSame(first, images.resolve(view), "drawn twice in one frame, it is one picture");
            Recorder pre = images.takeLandings();
            assertNotNull(pre, "the feed's landing and the technique, both in the frame's pre-pass");
            ImageReadback.oneShot(device, cmd -> pre.record(cmd, 4, 4));
            assertArrayEquals(gradient, first.read(), "the technique drew the slot its feed shows");

            SampledColorTarget second = assertInstanceOf(SampledColorTarget.class, images.resolve(view));
            assertNotSame(first, second, "the next frame draws into the next target, while the last may be sampled");
            Recorder again = images.takeLandings();
            ImageReadback.oneShot(device, cmd -> again.record(cmd, 4, 4));
            assertArrayEquals(gradient, second.read(), "and draws the same picture there, landed once already");
            view.close();
            feed.close();
        } finally {
            images.close();
            feeds.close();
            retirement.close();
            device.close();
            instance.close();
        }
    }
}
