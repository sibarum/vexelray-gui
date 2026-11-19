package dev.vexelray.gui.core.app;

import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.canvas.Canvas;
import dev.vexelray.target.ImageHandle;
import dev.vexelray.vulkan.present.SampledImage;
import dev.vexelray.vulkan.present.WindowedPresenter;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A window's bind (todo §6.6): the same answer, by identity and with nothing allocated, while the runs are the same;
 * a new one, with only the changed runs new, when they are not. Measured here, against the bind as it was, by the
 * thread's own allocation counter. No device: the images are stand-ins whose only property is their descriptor set.
 */
class BoundRunsTest {

    /** A sampled image with a descriptor set and nothing else, on no device (so every one binds against another). */
    private record Image(long descriptorSet) implements SampledImage {
        @Override
        public long descriptorSetLayout() {
            return 0L;
        }

        @Override
        public VulkanDevice device() {
            return null;
        }
    }

    private static final Image PLACEHOLDER = new Image(1L);
    private static final List<Image> ATLASES = List.of(new Image(100L), new Image(101L));
    private static final UnaryOperator<ImageHandle> AS_IS = h -> h;
    /** Where each bind's answer goes, so the JIT cannot prove it unused and take the allocation away. */
    private static volatile Object escaped;

    /** A frame's runs: a dozen, every third with an image and alternating faces, three hundred vertices each. */
    private static List<Canvas.Run> frame(int runs) {
        List<Canvas.Run> out = new ArrayList<>();
        for (int i = 0; i < runs; i++) {
            out.add(new Canvas.Run(i * 300, 300, i % 3 == 0 ? new Image(10L + i) : null, i % 2));
        }
        return out;
    }

    @Test
    void aStillWindowGetsTheSameAnswerBack() {
        BoundRuns bound = new BoundRuns(AS_IS, PLACEHOLDER, ATLASES);
        List<Canvas.Run> runs = frame(12);
        List<WindowedPresenter.Run> first = bound.bind(runs, 12 * 300);
        assertEquals(12, first.size());
        assertEquals(new WindowedPresenter.Run(100L, 10L, 0, 300), first.get(0), "an image run binds its own set");
        assertEquals(new WindowedPresenter.Run(101L, 1L, 300, 300), first.get(1), "a run with none, the placeholder");
        assertSame(first, bound.bind(frame(12), 12 * 300), "equal runs, a fresh canvas list: the same answer");
        assertSame(first, List.copyOf(first), "and immutable, so the presenter's copy of it is no copy");
    }

    @Test
    void aChangeMakesANewAnswerAndOnlyTheChangedRunsAreNew() {
        BoundRuns bound = new BoundRuns(AS_IS, PLACEHOLDER, ATLASES);
        List<WindowedPresenter.Run> first = bound.bind(frame(12), 12 * 300);
        List<Canvas.Run> moved = frame(12);
        moved.set(4, new Canvas.Run(4 * 300, 299, null, 0));
        List<WindowedPresenter.Run> second = bound.bind(moved, 12 * 300);
        assertNotSame(first, second, "a run changed");
        assertEquals(299, second.get(4).vertexCount());
        assertSame(first.get(3), second.get(3), "the unchanged runs are the ones it had");
        assertSame(first.get(5), second.get(5));

        List<WindowedPresenter.Run> clipped = bound.bind(moved, 5 * 300 + 10);
        assertEquals(6, clipped.size(), "a run past the vertices that reached the buffer ends the frame");
        assertEquals(10, clipped.get(5).vertexCount(), "and the one across the end is clipped to it");
        assertEquals(List.of(), bound.bind(List.of(), 0), "and an empty frame binds nothing");
    }

    /**
     * The measurement the entry asked for, and the guard on it: bytes allocated per bind of a twelve-run frame, the bind
     * as it was against a window's {@link BoundRuns}. The second must be nothing.
     */
    @Test
    void aStillWindowBindsWithoutAllocating() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertTrue(threads.isThreadAllocatedMemorySupported(), "this JVM counts allocation per thread");
        long me = Thread.currentThread().threadId();
        List<Canvas.Run> runs = frame(12);
        int vertices = 12 * 300;
        BoundRuns bound = new BoundRuns(AS_IS, PLACEHOLDER, ATLASES);
        int calls = 20_000;
        for (int i = 0; i < calls; i++) {   // warm both, so neither is measured in the interpreter alone
            escaped = asItWas(runs, vertices);
            escaped = bound.bind(runs, vertices);
        }

        long before = threads.getThreadAllocatedBytes(me);
        for (int i = 0; i < calls; i++) {
            escaped = asItWas(runs, vertices);   // escapes, so no allocation can be optimised away
        }
        long asItWas = threads.getThreadAllocatedBytes(me) - before;

        before = threads.getThreadAllocatedBytes(me);
        for (int i = 0; i < calls; i++) {
            escaped = bound.bind(runs, vertices);
        }
        long now = threads.getThreadAllocatedBytes(me) - before;

        System.out.printf("bind, 12 runs: %d bytes per frame as it was, %d bytes per frame now (%d calls)%n",
                asItWas / calls, now / calls, calls);
        assertTrue(asItWas / calls > 0, "the baseline allocates, or this measures nothing: " + asItWas);
        assertTrue(now < calls, "a still window's bind allocates nothing per frame; measured " + now + " bytes over "
                + calls + " binds");
    }

    /** {@code GuiApp.bind} before todo §6.6, verbatim but for the device-less stand-ins: the baseline. */
    private static List<WindowedPresenter.Run> asItWas(List<Canvas.Run> runs, int vertexCount) {
        SampledImage noImage = PLACEHOLDER;
        List<WindowedPresenter.Run> out = new ArrayList<>(runs.size());
        for (Canvas.Run r : runs) {
            if (r.firstVertex() >= vertexCount) {
                break;
            }
            int count = Math.min(r.vertexCount(), vertexCount - r.firstVertex());
            long set = AS_IS.apply(r.image()) instanceof SampledImage img
                    && GuiApp.bindable(img.device(), noImage.device())
                    ? img.descriptorSet()
                    : noImage.descriptorSet();
            out.add(new WindowedPresenter.Run(ATLASES.get(r.face()).descriptorSet(), set, r.firstVertex(), count));
        }
        return out;
    }
}
