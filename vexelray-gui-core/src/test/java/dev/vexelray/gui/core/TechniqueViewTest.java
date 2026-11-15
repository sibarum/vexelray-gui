package dev.vexelray.gui.core;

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
import dev.vexelray.engine.TechniqueBinding;
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.engine.vulkan.VulkanTechniqueContext;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.ir.Ir;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.vulkan.present.DrawCommands;
import dev.vexelray.vulkan.present.GraphicsPipeline;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.List;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A node showing a {@link TechniqueView} (docs/plans/device-feed.md C, step 4b): the host realises the view's technique
 * on the device that draws the tree, records it into the frame before the pass that samples it, and the node shows what
 * it drew, coloured by the numbers its {@link TechniqueView#params() params} hold. Captured headless, so on a real
 * device; skipped where there is none.
 */
class TechniqueViewTest {

    /** Fills its target with the colour in params 0 to 2, as a technique reads an asked half's numbers. */
    private static final class Fill implements RenderTechnique {
        private final TechniqueView.Params params;
        GraphicsPipeline pipeline;
        DrawCommands commands;
        MemorySegment push;
        int records;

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
            records++;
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
    void aNodeShowsWhatItsTechniqueDrewInTheColourItsParamsSay(@TempDir Path dir) throws Exception {
        Gui gui = new Gui();
        TechniqueView.Params params = new TechniqueView.Params();
        Fill fill = new Fill(params);
        TechniqueView view = TechniqueView.of(params, fill).size(40, 20);
        assertThrows(IllegalArgumentException.class, () -> TechniqueView.of(params, List.of()), "a technique at least");
        gui.root().children(gui.box().size(Length.dp(40), Length.dp(20)).image(view));
        // what an asked half does through Drawn.param, done here directly on the GUI thread's behalf
        view.param(0, 1f);
        view.param(1, 0.5f);
        view.param(2, 0f);
        Path out = dir.resolve("view.png");
        try {
            GuiApp.capture(gui, 80, 40, 0f, 0f, 1f, out.toString());
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no Vulkan to capture with: " + e.getMessage());
        }
        BufferedImage img = ImageIO.read(out.toFile());
        int inside = img.getRGB(10, 10);
        assertEquals(255, (inside >> 16) & 0xFF, "red, from param 0");
        assertEquals(128, (inside >> 8) & 0xFF, 2.0, "green, from param 1");
        assertEquals(0, inside & 0xFF, "blue, from param 2");
        int outside = img.getRGB(70, 30);
        assertEquals(255, outside & 0xFF, "outside the node, the capture's blue page");
        assertTrue(fill.records > 0, "the technique was recorded into the frame");
        view.close();
    }

    @Test
    void aBindingIsCheckedAgainstWhatTheTechniqueDeclares() {
        Fill plain = new Fill(new TechniqueView.Params());
        TechniqueView v = TechniqueView.of(plain);
        Feed heap = Feed.of(2, 2, 2, true);
        assertThrows(IllegalArgumentException.class, () -> v.bind(plain, "picture", heap),
                "it declares no picture");
        RenderTechnique sampling = new Fill(new TechniqueView.Params());
        assertThrows(IllegalArgumentException.class, () -> v.bind(sampling, "picture", heap),
                "not one of this view's techniques");
        RenderTechnique declares = new RenderTechnique() {
            @Override
            public List<TechniqueBinding> bindings() {
                return List.of(TechniqueBinding.picture("picture"));
            }

            @Override
            public void realize(TechniqueContext ctx) {
            }

            @Override
            public void record(FrameContext frame) {
            }

            @Override
            public void close() {
            }
        };
        TechniqueView w = TechniqueView.of(declares);
        assertThrows(IllegalArgumentException.class, () -> w.bind(declares, "picture", heap),
                "a technique samples a feed on the device, not one in the heap");
    }

}
