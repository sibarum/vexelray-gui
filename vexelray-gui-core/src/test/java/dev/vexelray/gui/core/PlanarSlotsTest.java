package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.canvas.PlaneShader;
import dev.vexelray.vulkan.present.FeedSlots;
import dev.vexelray.vulkan.present.PlaneLayout;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A planar device feed's landing on a real device (docs/plans/device-feed.md B): a decoder's planes staged as they are,
 * converted to RGB on the GPU by vexelray-canvas's {@code PlaneShader}, give the texels a reference conversion in Java
 * gives, row for row and the right way up, for each format the GPU converts. Here because it is the first module that
 * sees both the shader and the slots. Skipped where there is no Vulkan.
 */
class PlanarSlotsTest {

    private static final int W = 4;
    private static final int H = 2;
    /** Luma per texel, row 0 then row 1: dark to light along the top, light to dark along the bottom. */
    private static final int[] LUMA = {16, 80, 140, 235, 235, 160, 90, 30};
    private static final int CB = 90;
    private static final int CR = 200;

    @Test
    void yuv420pConvertsAsTheReferenceDoes() {
        check(new PlaneLayout(PlaneLayout.Format.YUV420P, 709, false), false);
        check(new PlaneLayout(PlaneLayout.Format.YUV420P, 601, true), true);
    }

    @Test
    void nv12ConvertsAsTheReferenceDoes() {
        check(new PlaneLayout(PlaneLayout.Format.NV12, 709, false), true);
    }

    @Test
    void tenBitFormatsConvertAsTheReferenceDoes() {
        check(new PlaneLayout(PlaneLayout.Format.YUV420P10, 2020, false), false);
        check(new PlaneLayout(PlaneLayout.Format.P010, 709, false), true);
    }

    private static void check(PlaneLayout layout, boolean picture) {
        VulkanInstance instance;
        try {
            instance = new VulkanInstance("planar slots test", List.of());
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
        try (FeedSlots slots = new FeedSlots(device, W, H, 2, picture, layout, PlaneShader.vertexSpirv(),
                PlaneShader.fragmentSpirv())) {
            stage(slots.staging(1), layout);
            FeedSlots.oneShot(device, cmd -> slots.land(cmd, 1));
            byte[] got = slots.read(1, 0);
            for (int i = 0; i < W * H; i++) {
                int[] want = reference(layout, LUMA[i], CB, CR);
                String at = layout + " texel " + i;
                assertNear(want[0], got[i * 4], at + " red");
                assertNear(want[1], got[i * 4 + 1], at + " green");
                assertNear(want[2], got[i * 4 + 2], at + " blue");
                assertNear(255, got[i * 4 + 3], at + " alpha");
            }
        } finally {
            device.close();
            instance.close();
        }
    }

    /**
     * A slot landed from memory the ring lent, where a decoder put the planes at its own strides with padding between
     * rows and planes (filled with junk, which must not show), holds what the same planes landed packed hold.
     */
    @Test
    void planesLandedFromLentMemoryAtADecodersStridesConvertAsPackedOnesDo() {
        for (PlaneLayout layout : List.of(new PlaneLayout(PlaneLayout.Format.YUV420P, 709, false),
                new PlaneLayout(PlaneLayout.Format.NV12, 601, true),
                new PlaneLayout(PlaneLayout.Format.P010, 709, false))) {
            VulkanInstance instance;
            try {
                instance = new VulkanInstance("planar slots test", List.of());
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
            try (FeedSlots packed = new FeedSlots(device, W, H, 2, true, layout, PlaneShader.vertexSpirv(),
                    PlaneShader.fragmentSpirv());
                 FeedSlots lent = new FeedSlots(device, W, H, 2, true, layout, PlaneShader.vertexSpirv(),
                    PlaneShader.fragmentSpirv(), true)) {
                stage(packed.staging(0), layout);
                FeedSlots.oneShot(device, cmd -> packed.land(cmd, 0));
                byte[] want = packed.read(0, 0);

                assertEquals(0, lent.lend(4096));
                assertEquals(1, lent.lend(64 * 1024));
                MemorySegment chunk = lent.chunk(1);
                chunk.fill((byte) 0x5A);   // junk wherever a plane is not
                long[] offsets = new long[4];
                int[] strides = new int[4];
                long at = 640;
                MemorySegment src = packed.staging(0);
                for (int p = 0; p < layout.planes(); p++) {
                    int row = layout.rowBytes(p, W);
                    strides[p] = 64;
                    offsets[p] = at;
                    for (int r = 0; r < layout.planeHeight(p, H); r++) {
                        MemorySegment.copy(src, layout.planeOffset(p, W, H) + (long) r * row, chunk,
                                at + (long) r * strides[p], row);
                    }
                    at += 64L * layout.planeHeight(p, H) + 128;
                }
                FeedSlots.oneShot(device, cmd -> lent.land(cmd, 1, 1, offsets, strides));
                byte[] got = lent.read(1, 0);
                for (int i = 0; i < want.length; i++) {
                    assertEquals(want[i], got[i], layout + " byte " + i);
                }
            } finally {
                device.close();
                instance.close();
            }
        }
    }

    /** The planes as a decoder makes them, packed: 8-bit values scaled to the format's depth and placement. */
    private static void stage(MemorySegment staging, PlaneLayout layout) {
        ByteBuffer out = staging.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
        boolean wide = layout.format() == PlaneLayout.Format.YUV420P10 || layout.format() == PlaneLayout.Format.P010;
        boolean high = layout.format() == PlaneLayout.Format.P010;
        for (int i = 0; i < W * H; i++) {
            put(out, LUMA[i], wide, high);
        }
        int chroma = ((W + 1) / 2) * ((H + 1) / 2);
        boolean interleaved = layout.planes() == 2;
        if (interleaved) {
            for (int i = 0; i < chroma; i++) {
                put(out, CB, wide, high);
                put(out, CR, wide, high);
            }
        } else {
            for (int i = 0; i < chroma; i++) {
                put(out, CB, wide, high);
            }
            for (int i = 0; i < chroma; i++) {
                put(out, CR, wide, high);
            }
        }
        assertEquals(layout.frameBytes(W, H), out.position(), "the staging is the planes, packed");
    }

    private static void put(ByteBuffer out, int value8, boolean wide, boolean high) {
        if (!wide) {
            out.put((byte) value8);
            return;
        }
        int ten = value8 * 4;   // the same level at ten bits
        out.putShort((short) (high ? ten << 6 : ten));
    }

    /** BT.601, 709 and 2020 as the standards write them, from 8-bit levels, to 8-bit R'G'B'. */
    private static int[] reference(PlaneLayout layout, int y, int cb, int cr) {
        double kr;
        double kb;
        switch (layout.matrix()) {
            case 601 -> {
                kr = 0.299;
                kb = 0.114;
            }
            case 2020 -> {
                kr = 0.2627;
                kb = 0.0593;
            }
            default -> {
                kr = 0.2126;
                kb = 0.0722;
            }
        }
        double kg = 1 - kr - kb;
        double yy = layout.fullRange() ? y / 255.0 : (y - 16) / 219.0;
        double pb = layout.fullRange() ? (cb - 128) / 255.0 : (cb - 128) / 224.0;
        double pr = layout.fullRange() ? (cr - 128) / 255.0 : (cr - 128) / 224.0;
        double r = yy + 2 * (1 - kr) * pr;
        double b = yy + 2 * (1 - kb) * pb;
        double g = (yy - kr * r - kb * b) / kg;
        return new int[] {to8(r), to8(g), to8(b)};
    }

    private static int to8(double v) {
        return (int) Math.round(Math.max(0, Math.min(1, v)) * 255);
    }

    private static void assertNear(int want, byte got, String what) {
        int g = got & 0xFF;
        if (Math.abs(g - want) > 2) {
            throw new AssertionError(what + ": wanted about " + want + ", was " + g);
        }
    }
}
