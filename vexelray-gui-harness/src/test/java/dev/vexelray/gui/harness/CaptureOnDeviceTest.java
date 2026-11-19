package dev.vexelray.gui.harness;

import dev.vexelray.canvas.Color;
import dev.vexelray.diag.Diagnostics;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.vulkan.present.SampledColorTarget;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A capture taken by a running application, of a tree holding one of its viewports (todo §6.8): drawn on the
 * application's own device, the viewport's content is in the picture. The static capture of the same tree, on a device
 * of its own, draws the placeholder there and says why, which is what makes the first half a finding rather than luck.
 * A real application under the harness, cloaked under a background run.
 */
class CaptureOnDeviceTest {

    private static final int W = 128;
    private static final int H = 96;
    private static final Color BLUE = Color.rgb(0f, 0f, 1f);

    @Test
    void aViewportAppearsInTheApplicationsOwnCapture(@TempDir Path dir) throws Exception {
        Diagnostics.reset();
        Gui window = new Gui();
        Gui shot = new Gui();
        Path own = dir.resolve("own.png");
        Path foreign = dir.resolve("foreign.png");
        SampledColorTarget[] target = new SampledColorTarget[1];
        try (HarnessApp harness = HarnessApp.start(window, WindowConfig.of("capture on device", 200, 150))) {
            GuiApp app = harness.app();
            CompletableFuture<Void> done = new CompletableFuture<>();
            app.post(() -> {
                try {
                    // The stand-in for a marched scene: a target on the application's device, cleared to magenta by
                    // a pass that records nothing else. What matters is whose device it is on.
                    target[0] = app.viewport(32, 32);
                    target[0].renderInto((cmd, w, h) -> { }, 1f, 0f, 1f, 1f);
                    shot.root().children(shot.box().size(Length.dp(64), Length.dp(48)).image(target[0]));
                    app.capture(shot, W, H, BLUE, own.toString());
                    done.complete(null);
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            });
            done.get(30, TimeUnit.SECONDS);
            assertFalse(Diagnostics.recorded().stream().anyMatch(m -> m.contains("another Vulkan device")),
                    "nothing in the application's own capture is from another device: " + Diagnostics.recorded());
            BufferedImage img = ImageIO.read(own.toFile());
            assertTrue(near(img.getRGB(20, 20), 0xFF00FF), "the viewport's magenta is in the picture, got "
                    + Integer.toHexString(img.getRGB(20, 20)));
            assertTrue(near(img.getRGB(110, 80), 0x0000FF), "and the background around it");

            // The same tree, captured as before: a device of its own, and the viewport not on it.
            GuiApp.capture(shot, W, H, 0f, 0f, 1f, foreign.toString());
            BufferedImage blank = ImageIO.read(foreign.toFile());
            assertFalse(near(blank.getRGB(20, 20), 0xFF00FF), "the static capture cannot draw it");
            assertTrue(Diagnostics.recorded().stream().anyMatch(m -> m.contains("another Vulkan device")),
                    "and says why: " + Diagnostics.recorded());

            CompletableFuture<Throwable> refused = new CompletableFuture<>();
            Thread off = new Thread(() -> {
                try {
                    app.capture(shot, W, H, BLUE, dir.resolve("off.png").toString());
                    refused.complete(null);
                } catch (Throwable t) {
                    refused.complete(t);
                }
            });
            off.start();
            assertTrue(refused.get(10, TimeUnit.SECONDS) instanceof IllegalStateException,
                    "off the main thread, the device is not this thread's to draw on");
        } finally {
            shot.close();
        }
    }

    private static boolean near(int argb, int want) {
        for (int shift = 0; shift <= 16; shift += 8) {
            if (Math.abs(((argb >> shift) & 0xFF) - ((want >> shift) & 0xFF)) > 12) {
                return false;
            }
        }
        return true;
    }
}
