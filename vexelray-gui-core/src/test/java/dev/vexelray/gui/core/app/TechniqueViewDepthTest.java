package dev.vexelray.gui.core.app;

import dev.supirvast.vastir.core.Builtin;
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
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.engine.vulkan.VulkanTechniqueContext;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.ir.Ir;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import dev.vexelray.vulkan.present.ImageReadback;
import dev.vexelray.vulkan.present.Recorder;
import dev.vexelray.vulkan.present.SampledColorTarget;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A technique view with depth (docs/plans/device-feed.md, 4b; vexelray-framework's TODO, the viewport item): its targets
 * carry a depth buffer, cleared to the far plane each frame, and techniques that test and write depth occlude each other
 * per pixel whatever order they record in; without it they composite by order alone. On a real device; skipped where
 * there is no Vulkan.
 */
class TechniqueViewDepthTest {

    /** A plane over the whole target at depth {@code z}, in one colour; it tests and writes depth when there is any. */
    private static final class Plane implements RenderTechnique {
        private final double z;
        private final double r;
        private final double g;
        GraphicsPipeline pipeline;
        DrawCommands commands;

        Plane(double z, double r, double g) {
            this.z = z;
            this.r = r;
            this.g = g;
        }

        @Override
        public void realize(TechniqueContext ctx) {
            VulkanDevice device = ((VulkanTechniqueContext) ctx).device();
            pipeline = new GraphicsPipeline(device, ctx.renderPass(), ctx.width(), ctx.height(),
                    PlaneShader.vertexSpirv(), "main", fragment(), "main",
                    new GraphicsPipeline.Config(0, List.of(), new long[0], false, Vk.SHADER_STAGE_FRAGMENT_BIT, 0, true)
                            .withDepth(ctx.hasDepth() ? GraphicsPipeline.Config.Depth.TEST_AND_WRITE
                                    : GraphicsPipeline.Config.Depth.NONE));
            commands = new DrawCommands(device);
        }

        @Override
        public void record(FrameContext frame) {
            commands.bindPipeline(frame.commandBuffer(), pipeline);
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

        private byte[] fragment() {
            InterfaceVar color = InterfaceVar.output("fragColor", 0, Ir.V4);
            Region body = Region.of(
                    new Statement.BuiltinWrite(Builtin.FRAG_DEPTH, Ir.f(z)),
                    new Statement.InterfaceWrite(color, new Expr.VectorConstruct(Ir.V4,
                            List.of(Ir.f(r), Ir.f(g), Ir.f(0.0), Ir.f(1.0)))),
                    new Statement.ReturnVoid());
            Function main = new Function("main", new Type.FunctionType(Type.VOID, List.of()), body);
            return ComposedShader.lower(ShaderStage.FRAGMENT,
                    new CoreModule().addEntryPoint(EntryPoint.of(main, ShaderStage.FRAGMENT)), "main").spirv();
        }
    }

    @Test
    void withDepthTheNearerPlaneWinsWhateverTheOrderAndWithoutItTheLastDrawn() {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("technique view depth test", List.of());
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
        DeviceImages images = new DeviceImages(device, GuiApp.canvasShader(TextFaces.standard(), null), null);
        try {
            // Near red recorded first, far green after: only depth keeps the red in front.
            TechniqueView withDepth = TechniqueView.of(new Plane(0.3, 1.0, 0.0), new Plane(0.7, 0.0, 1.0))
                    .size(8, 8).depth(true);
            TechniqueView without = TechniqueView.of(new Plane(0.3, 1.0, 0.0), new Plane(0.7, 0.0, 1.0)).size(8, 8);

            SampledColorTarget deep = assertInstanceOf(SampledColorTarget.class, images.resolve(withDepth));
            SampledColorTarget flat = assertInstanceOf(SampledColorTarget.class, images.resolve(without));
            assertTrue(deep.hasDepth(), "a view with depth draws into targets that carry it");
            Recorder pre = images.takeLandings();
            ImageReadback.oneShot(device, cmd -> pre.record(cmd, 8, 8));

            byte[] d = deep.read();
            assertEquals(255, d[0] & 0xFF, "with depth, the nearer red is in front though it was drawn first");
            assertEquals(0, d[1] & 0xFF);
            byte[] f = flat.read();
            assertEquals(0, f[0] & 0xFF, "without depth, the green drawn last covers it");
            assertEquals(255, f[1] & 0xFF);

            // The next frame clears depth again, rather than testing against the last one's.
            assertInstanceOf(SampledColorTarget.class, images.resolve(withDepth));
            SampledColorTarget again = assertInstanceOf(SampledColorTarget.class, images.resolve(withDepth));
            Recorder next = images.takeLandings();
            ImageReadback.oneShot(device, cmd -> next.record(cmd, 8, 8));
            assertEquals(255, again.read()[0] & 0xFF, "the next frame, the same: depth cleared to the far plane");
            withDepth.close();
            without.close();
        } finally {
            images.close();
            device.close();
            instance.close();
        }
    }
}
