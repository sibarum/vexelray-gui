package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import dev.vexelray.vulkan.present.PlaneLayout;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A {@link Feed} made on the device ({@link Feeds}): written through staging, landed once per writing, and a slot that
 * was shown comes free only once the frames that showed it have finished on the GPU ({@link Retirement}), while one never
 * shown comes free at once. On a real device; skipped where there is no Vulkan. {@code FeedTest} holds the contract
 * both kinds share.
 */
class DeviceFeedTest {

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
            instance = new VulkanInstance("device feed test", List.of());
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
        return new Rig(instance, device, retirement, new Feeds(device, retirement));
    }

    @Test
    void itIsWrittenThroughStagingLevelZeroOnly() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(4, 2, 3);
            assertTrue(feed.onDevice());
            int slot = feed.take();
            assertThrows(IllegalStateException.class, () -> feed.level(slot, 0), "a device feed has no heap levels");
            MemorySegment staging = feed.staging(slot);
            assertEquals(4 * 2 * 4L, staging.byteSize(), "level 0 alone: the GPU makes the rest");
            byte[] px = pattern(4, 2, 7);
            MemorySegment.copy(MemorySegment.ofArray(px), 0, staging, 0, px.length);
            feed.handOver(slot, 0L);
            assertThrows(IllegalStateException.class, () -> feed.staging(slot), "handed over: not the producer's now");
            assertArrayEquals(px, feed.chain(slot)[0], "a device not its own uploads it from staging");
            assertEquals(feed.levels(), feed.chain(slot).length, "with its mips made where it is uploaded");

            Feed heap = Feed.of(4, 2, 3, true);
            int h = heap.take();
            assertThrows(IllegalStateException.class, () -> heap.staging(h), "a feed in the heap has no staging");
        }
    }

    @Test
    void writeTakesLevelZeroAloneOrFromAChain() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(4, 4, 2);
            byte[] px = pattern(4, 4, 3);
            assertTrue(feed.write(new byte[][] {px}, 0L));
            assertTrue(feed.write(dev.vexelray.vulkan.present.MipChain.of(px, 4, 4), 1L));
            assertFalse(feed.write(new byte[][] {px}, 2L), "two slots, both handed over: none free");
            assertArrayEquals(px, feed.deviceSlots().staging(feed.newest()).toArray(ValueLayout.JAVA_BYTE));
            assertThrows(IllegalArgumentException.class, () -> feed.write(new byte[][] {new byte[3]}, 3L));
        }
    }

    @Test
    void eachWritingLandsOnceHoweverManyAskWhetherToLand() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(2, 2, 3);
            assertTrue(feed.write(new byte[][] {pattern(2, 2, 1)}, 0L));
            int shown = feed.select();
            assertTrue(feed.landNow(shown), "first shown since it was written: land it");
            assertFalse(feed.landNow(shown), "a second window drawing it this frame does not land it again");
            assertEquals(shown, feed.select(), "and is shown the same slot");
        }
    }

    @Test
    void aSlotThatWasShownWaitsForTheFramesThatShowedItAndOneNeverShownDoesNot() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(2, 2, 3);
            assertTrue(feed.write(new byte[][] {pattern(2, 2, 1)}, 10L));
            int a = feed.select();
            feed.landNow(a);

            // b handed over and never shown, then c newer: showing c gives up both
            assertTrue(feed.write(new byte[][] {pattern(2, 2, 2)}, 20L));
            int b = feed.newest();
            assertTrue(feed.write(new byte[][] {pattern(2, 2, 3)}, 30L));
            int c = feed.select();
            feed.landNow(c);
            assertNotEquals(a, c);

            assertEquals(b, feed.take(), "b was never shown, so no frame sampled it: free at once");
            feed.drop(b);
            assertTrue(rig.retirement.pending(), "a was shown: it asked for a mark");
            assertEquals(b, feed.take());
            assertEquals(-1, feed.take(), "a waits for the frames that showed it, c is shown, b is taken");

            // The host's loop: take the mark, then come round until it has passed. Nothing is in flight, so it soon does.
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (rig.retirement.pending() && System.nanoTime() < deadline) {
                rig.retirement.top();
                Thread.onSpinWait();
            }
            assertFalse(rig.retirement.pending(), "the mark passed");
            assertEquals(a, feed.take(), "once the GPU is past the frames that showed it, a is free again");
        }
    }

    @Test
    void aClosedFeedsSlotsAreSweptOutForTheHostToFree() {
        try (Rig rig = rigOrSkip()) {
            Feed kept = rig.feeds.picture(2, 2, 2);
            Feed closed = rig.feeds.of(2, 2, 2, false);
            Feed neverStaged = rig.feeds.of(2, 2, 2, false);
            closed.stage(null);
            closed.close();
            neverStaged.close();
            List<AutoCloseable> out = new ArrayList<>();
            rig.feeds.sweep(out);
            assertEquals(1, out.size(), "a feed closed before it was staged has no slots to give back");
            assertSame(closed.deviceSlots(), out.get(0));
            out.clear();
            rig.feeds.sweep(out);
            assertTrue(out.isEmpty(), "swept once");
            closed.deviceSlots().close();
            assertFalse(kept.closed());
            assertThrows(IllegalStateException.class, () -> neverStaged.stage(null), "closed: never staged now");
        }
    }

    @Test
    void itIsStagedOnceBeforeItsFirstSlotAndAsPlanesItsStagingIsThePlanesPacked() {
        try (Rig rig = rigOrSkip()) {
            Feed feed = rig.feeds.picture(4, 2, 3);
            assertNull(feed.deviceSlots(), "nothing made until it is staged");
            PlaneLayout layout = new PlaneLayout(PlaneLayout.Format.NV12, 709, false);
            feed.stage(layout);
            assertSame(layout, feed.planes());
            assertEquals(4 * 2 + 2 * 1 * 2, feed.stagingBytes(), "luma, then Cb and Cr interleaved at half size");
            assertThrows(IllegalStateException.class, () -> feed.stage(null), "staged once");
            int slot = feed.take();
            MemorySegment staging = feed.staging(slot);
            assertEquals(feed.stagingBytes(), staging.byteSize());
            // Mid grey: luma 126 and both chroma at their centre, which every matrix leaves grey.
            for (int i = 0; i < 8; i++) {
                staging.set(ValueLayout.JAVA_BYTE, i, (byte) 126);
            }
            for (int i = 8; i < 12; i++) {
                staging.set(ValueLayout.JAVA_BYTE, i, (byte) 128);
            }
            feed.handOver(slot, 0L);
            byte[] rgba = feed.chain(slot)[0];
            assertEquals(4 * 2 * 4, rgba.length, "another device's copy is RGBA, converted on the CPU");
            for (int i = 0; i < rgba.length; i += 4) {
                assertEquals(127, rgba[i] & 0xFF, 1.0, "grey");
                assertEquals(127, rgba[i + 1] & 0xFF, 1.0, "grey");
                assertEquals(127, rgba[i + 2] & 0xFF, 1.0, "grey");
            }
            assertThrows(IllegalStateException.class, () -> feed.write(new byte[][] {new byte[32]}, 1L),
                    "planes are written through staging");

            Feed rgbaFeed = rig.feeds.picture(2, 2, 2);
            rgbaFeed.take();
            assertNull(rgbaFeed.planes(), "never told: staged as RGBA8 at its first take");
            assertEquals(2 * 2 * 4L, rgbaFeed.stagingBytes());
        }
    }

    private static byte[] pattern(int w, int h, int seed) {
        byte[] px = new byte[w * h * 4];
        for (int i = 0; i < px.length; i++) {
            px[i] = (byte) (i * 13 + seed);
        }
        return px;
    }
}
