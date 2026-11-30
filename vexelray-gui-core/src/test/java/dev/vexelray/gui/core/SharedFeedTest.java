package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.os.Section;
import dev.vexelray.vulkan.present.FeedSlots;
import dev.vexelray.vulkan.present.PlaneLayout;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A device feed on a device that imports host memory: every page its producer writes is a {@link Section}, so a
 * producer in another process (vexelray-codec's decoder worker) maps the same pages and writes frames that land as
 * one in this process would have. The other process is this one mapping each section a second time, through the handle
 * it would be given. And nothing that producer says about where a frame is is trusted: planes outside their chunk are
 * refused before anything is recorded from them. On a real device; skipped where the driver imports no host memory.
 */
class SharedFeedTest {

    private static final int W = 4;
    private static final int H = 2;
    private static final PlaneLayout NV12 = new PlaneLayout(PlaneLayout.Format.NV12, 709, false);

    private record Rig(VulkanInstance instance, VulkanDevice device, Retirement retirement, Feeds feeds)
            implements AutoCloseable {
        @Override
        public void close() {
            feeds.close();
            retirement.close();
            device.close();
            instance.close();
        }
    }

    private static Rig rigOrSkip() {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("shared feed test", List.of());
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no Vulkan loader: " + e.getMessage());
            throw e;
        }
        Optional<VulkanInstance.DeviceSelection> selection = instance.selectGraphicsDevice();
        if (selection.isEmpty() || !FeedSlots.importsHostMemory(instance, selection.get().physicalDevice())) {
            instance.close();
            assumeTrue(false, "no device that imports host memory");
        }
        VulkanDevice device = new VulkanDevice(instance.handle(), selection.orElseThrow(),
                new VulkanDevice.Request(false, null, 1).withExtensions(List.of(FeedSlots.EXTERNAL_MEMORY_HOST)));
        Retirement retirement = new Retirement(device);
        return new Rig(instance, device, retirement, new Feeds(device, retirement));
    }

    /** NV12 at a decoder's strides, luma rows 64 apart from {@code at}, chroma 256 bytes after it. */
    private static void writePlanes(MemorySegment into, long at, int seed) {
        for (int r = 0; r < H; r++) {
            for (int x = 0; x < W; x++) {
                into.set(java.lang.foreign.ValueLayout.JAVA_BYTE, at + r * 64L + x, (byte) (40 + seed + 50 * r + 30 * x));
            }
        }
        for (int x = 0; x < W; x++) {
            into.set(java.lang.foreign.ValueLayout.JAVA_BYTE, at + 256 + x, (byte) (90 + seed * 3 + 20 * x));
        }
    }

    @Test
    void framesWrittenThroughAnotherMappingLandAsTheProducersOwnDo() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(W, H, 3);
            assertFalse(feed.shared(), "not staged yet");
            assertTrue(feed.shareable(), "but it will be");
            feed.stageLent(NV12);
            assertTrue(feed.shared());
            assertEquals(0, feed.lend(100_000));
            Section mine = feed.section(0);
            assertEquals(feed.chunk(0).address(), mine.memory().address(), "the chunk is the section's own pages");
            try (Section theirs = Section.adopt(shareOrSkip(mine), mine.bytes())) {
                writePlanes(theirs.memory(), 0, 1);     // the other process's frame
                writePlanes(feed.chunk(0), 4096, 1);    // the same frame, written here
                FeedSlots d = feed.deviceSlots();
                FeedSlots.oneShot(rig.device, cmd -> {
                    d.land(cmd, 0, 0, new long[] {0, 256, 0, 0}, new int[] {64, 64, 0, 0});
                    d.land(cmd, 1, 0, new long[] {4096, 4352, 0, 0}, new int[] {64, 64, 0, 0});
                });
                assertArrayEquals(d.read(1, 0), d.read(0, 0));
            }
            feed.close();
            feed.letGo(t -> { });
        }
    }

    @Test
    void aStagedFeedsStagingIsShared() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(W, H, 2);
            int slot = feed.take();
            assertTrue(feed.shared());
            Section mine = feed.stagingSection();
            try (Section theirs = Section.adopt(shareOrSkip(mine), mine.bytes())) {
                byte[] px = new byte[W * H * 4];
                for (int i = 0; i < px.length; i++) {
                    px[i] = (byte) (i * 9 + 1);
                }
                MemorySegment.copy(MemorySegment.ofArray(px), 0, theirs.memory(), slot * feed.stagingBytes(), px.length);
                feed.handOver(slot, 0L);
                assertArrayEquals(px, feed.chain(slot)[0], "what the other mapping wrote is the slot's staging");
            }
            feed.close();
        }
    }

    /** Where a producer says a frame is, checked before anything is recorded: outside its chunk is refused. */
    @Test
    void planesOutsideTheirChunkAreRefused() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(W, H, 3);
            feed.stageLent(NV12);
            feed.lend(64 * 1024);
            long size = feed.chunk(0).byteSize();
            int slot = feed.take();
            int[] strides = {64, 64, 0, 0};
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 0, new long[] {size - 64, 0, 0, 0}, strides), "runs off the end");
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 0, new long[] {-64, 256, 0, 0}, strides), "starts before it");
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 0, new long[] {0, 256, 0, 0}, new int[] {2, 64, 0, 0}),
                    "rows shorter than a row");
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 0, new long[] {0, 257, 0, 0}, strides),
                    "chroma pairs off their sample");
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 0, new long[] {0}, strides), "a plane missing");
            assertThrows(IllegalArgumentException.class,
                    () -> feed.handOver(slot, 0L, 7L, 1, new long[] {0, 256, 0, 0}, strides), "no such chunk");
            feed.handOver(slot, 0L, 7L, 0, new long[] {size - 64 - W - 256 + 256, size - W, 0, 0}, strides);
            feed.close();
            feed.letGo(t -> { });
        }
    }

    /** {@code section} shared with this process, as a producer in another one would be; a skip where the OS cannot. */
    private static long shareOrSkip(Section section) {
        assumeTrue(Section.handedOn(), "sections are not handed to another process here");
        return section.shareWith(ProcessHandle.current());
    }
}
