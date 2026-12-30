package dev.vexelray.gui.harness;

import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.canvas.Color;
import dev.vexelray.engine.FrameContext;
import dev.vexelray.engine.RenderTechnique;
import dev.vexelray.engine.TechniqueContext;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.widget.TechniquePane;
import dev.vexelray.os.WindowConfig;
import dev.vexelray.vulkan.present.GpuTimer;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static dev.supirvast.vulkan.Ffm.check;
import static dev.supirvast.vulkan.Ffm.invoke;
import static dev.supirvast.vulkan.Ffm.invokeVoid;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * What an upload costs a window that is drawing (docs/plans/asset-upload.md, step 0): a real {@link GuiApp}, drawing
 * something new in every frame, while each frame also submits a copy of so many bytes from staging to device-local memory on
 * the drawing queue, and waits for nothing.
 *
 * <p>Not a test: numbers, and ones that depend on the machine. It prints, for each size, the GPU's own time for the copy, the
 * CPU's to record and submit it, and the gaps between frames. Every size has two phases, in
 * a mixed order, so a machine that changed under it shows as two rounds that disagree.
 *
 * <p><b>Give it a load.</b> A window that draws next to nothing leaves the GPU to lower its clocks, and what is then measured is
 * its power saving: copies several times slower, and frames missed at one size and not at a larger. The plan's numbers are
 * with the arguments {@code 30 0 8 16 32}, which takes about 30 seconds at 144 Hz.
 */
public final class UploadCostSmoke {

    private static final int MB = 1 << 20;
    private static final int[] SIZES = {0, 4, 8, 16, 32, 64};
    /** What {@code vkCmdFillBuffer} writes over and over, to keep the GPU as busy as a game does. */
    private static final int FILL_MB = 64;
    /** Frames in a phase, of which the first {@link #WARM} are not counted. */
    private static final int FRAMES = 480;
    private static final int WARM = 60;
    /** Copies in flight at most. A frame that finds none free submits nothing, and is counted as skipped. */
    private static final int SLOTS = 6;

    /** @param args how many fills of {@value #FILL_MB} MB each frame also has (0), and the sizes to copy, in MB */
    public static void main(String[] args) {
        int fills = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        int[] sizes = args.length > 1 ? Arrays.stream(args).skip(1).mapToInt(Integer::parseInt).toArray() : SIZES;
        // Twice each, in an order that is mixed and the same every time.
        List<Integer> order = new ArrayList<>();
        for (int round = 0; round < 2; round++) {
            List<Integer> mixed = new ArrayList<>(Arrays.stream(sizes).boxed().toList());
            Collections.shuffle(mixed, new Random(round + 1));
            order.addAll(mixed);
        }
        int[] phases = order.stream().mapToInt(Integer::intValue).toArray();
        int largest = Math.max(FILL_MB, Arrays.stream(sizes).max().orElse(0));
        Phase[] measured = new Phase[phases.length];
        for (int i = 0; i < phases.length; i++) {
            measured[i] = new Phase(phases[i]);
        }
        Gui gui = new Gui();
        try (GuiApp app = new GuiApp(WindowConfig.of("upload cost", 1280, 720));
             Copies copies = new Copies(app.gpu(), (long) largest * MB, fills)) {
            System.out.printf("staging written by the CPU: %.1f GB/s%n", copies.fill());
            Frames frames = new Frames(measured, copies);
            TechniqueView view = TechniqueView.of(frames);
            gui.root().children(new TechniquePane(gui, view).node());
            int[] drawn = {-1};
            app.run(gui, -1, () -> {
                if (frames.count >= measured.length * FRAMES) {
                    app.controls().close();
                } else if (frames.count != drawn[0]) {       // once a frame: the loop comes round more often than it draws
                    drawn[0] = frames.count;
                    gui.root().background(Color.rgb((frames.count % 256) / 255f, 0.2f, 0.3f));
                }
            });
        }
        System.out.println("  MB | GPU copy ms p50 / p99 | GB/s | submit us p50 / p99 | frame gap ms p50 / p95 / p99 / max |"
                + " late | skipped");
        for (Phase p : measured) {
            System.out.println(p);
        }
    }

    /**
     * Told of every frame the window draws, once, as it is recorded, and draws nothing. The copy is submitted here, before
     * the frame it is recorded in, as one at the top of the loop would be.
     */
    private static final class Frames implements RenderTechnique {
        private final Phase[] phases;
        private final Copies copies;
        int count;
        private long last;

        Frames(Phase[] phases, Copies copies) {
            this.phases = phases;
            this.copies = copies;
        }

        @Override
        public void realize(TechniqueContext context) {
        }

        @Override
        public void record(FrameContext frame) {
            long now = System.nanoTime();
            int at = count++;
            if (at / FRAMES < phases.length) {
                Phase phase = phases[at / FRAMES];
                boolean counted = at % FRAMES >= WARM;
                if (counted) {
                    phase.gap(now - last);
                }
                copies.collect();
                if (phase.megabytes > 0 || copies.fills > 0) {
                    long before = System.nanoTime();
                    boolean sent = copies.submit((long) phase.megabytes * MB, counted ? phase : null);
                    if (counted) {
                        phase.sent(sent, System.nanoTime() - before);
                    }
                }
            }
            last = now;
        }

        @Override
        public void close() {
        }
    }

    /** One stretch of frames at one size. */
    private static final class Phase {
        final int megabytes;
        private final long[] gaps = new long[FRAMES];
        private final long[] submits = new long[FRAMES];
        private final double[] copies = new double[FRAMES];
        private int gapCount;
        private int submitCount;
        private int copyCount;
        private int skipped;

        Phase(int megabytes) {
            this.megabytes = megabytes;
        }

        void gap(long nanos) {
            gaps[gapCount++] = nanos;
        }

        void sent(boolean sent, long nanos) {
            if (sent) {
                submits[submitCount++] = nanos;
            } else {
                skipped++;
            }
        }

        void copied(double millis) {
            copies[copyCount++] = millis;
        }

        @Override
        public String toString() {
            double[] g = Arrays.stream(gaps, 0, gapCount).mapToDouble(n -> n / 1e6).sorted().toArray();
            double[] s = Arrays.stream(submits, 0, submitCount).mapToDouble(n -> n / 1e3).sorted().toArray();
            double[] c = Arrays.stream(copies, 0, copyCount).sorted().toArray();
            double median = at(g, 0.5);
            long late = Arrays.stream(g).filter(x -> x > 1.5 * median).count();
            return String.format("%4d | %6.3f / %6.3f | %5.1f | %6.0f / %6.0f | %6.2f / %6.2f / %6.2f / %6.2f | %d of %d | %d",
                    megabytes, at(c, 0.5), at(c, 0.99), megabytes == 0 ? 0 : megabytes * MB / 1e9 / (at(c, 0.5) / 1e3),
                    at(s, 0.5), at(s, 0.99), median, at(g, 0.95), at(g, 0.99), at(g, 1), late, gapCount, skipped);
        }

        private static double at(double[] sorted, double part) {
            return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, Math.floor(part * sorted.length))];
        }
    }

    /** A staging buffer, a device-local one for each copy in flight, and the commands between them. */
    private static final class Copies implements AutoCloseable {
        private static final FunctionDescriptor C4 = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        private static final FunctionDescriptor FREE = FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS);

        private final VulkanDevice device;
        private final Arena arena = Arena.ofConfined();
        private final long capacity;
        final int fills;
        private final MethodHandle fill;
        private final MethodHandle begin;
        private final MethodHandle end;
        private final MethodHandle copy;
        private final MethodHandle barrier;
        private final MethodHandle submit;
        private final MethodHandle status;
        private final MethodHandle reset;
        private final long pool;
        private final long[] staging;
        private final MemorySegment mapped;
        private final long[][] targets = new long[SLOTS][];
        private final MemorySegment[] commands = new MemorySegment[SLOTS];
        private final long[] fences = new long[SLOTS];
        private final GpuTimer[] timers = new GpuTimer[SLOTS];
        private final boolean[] busy = new boolean[SLOTS];
        private final Phase[] of = new Phase[SLOTS];
        private final MemorySegment beginInfo = arena.allocate(32, 8);
        private final MemorySegment region = arena.allocate(24, 8);
        private final MemorySegment barrierInfo = arena.allocate(56, 8);
        private final MemorySegment submitInfo = arena.allocate(72, 8);
        private final MemorySegment pCommand = arena.allocate(ADDRESS);
        private final MemorySegment pFence = arena.allocate(JAVA_LONG);

        Copies(GuiApp.Gpu gpu, long capacity, int fills) {
            this.fills = fills;
            this.device = gpu.device();
            this.capacity = capacity;
            MemorySegment dev = device.handle();
            begin = device.command("vkBeginCommandBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            end = device.command("vkEndCommandBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS));
            copy = device.command("vkCmdCopyBuffer",
                    FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_INT, ADDRESS));
            fill = device.command("vkCmdFillBuffer",
                    FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT));
            barrier = device.command("vkCmdPipelineBarrier", FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT,
                    JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));
            submit = device.command("vkQueueSubmit",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_LONG));
            status = device.command("vkGetFenceStatus", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
            reset = device.command("vkResetFences", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));

            staging = buffer(0x1, 0x2 | 0x4);                   // transfer source; host visible and coherent
            MemorySegment out = arena.allocate(ADDRESS);
            check(invoke(device.command("vkMapMemory", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG,
                    JAVA_LONG, JAVA_INT, ADDRESS)), dev, staging[1], 0L, capacity, 0, out), "vkMapMemory");
            mapped = out.get(ADDRESS, 0).reinterpret(capacity);

            MemorySegment info = arena.allocate(24, 8);         // VkCommandPoolCreateInfo
            info.set(JAVA_INT, 0, 39);
            info.set(JAVA_INT, 16, 0x2);                        // its buffers are recorded again
            info.set(JAVA_INT, 20, device.queueFamilyIndex());
            pool = make("vkCreateCommandPool", info);
            MemorySegment allocate = arena.allocate(32, 8);     // VkCommandBufferAllocateInfo
            allocate.set(JAVA_INT, 0, 40);
            allocate.set(JAVA_LONG, 16, pool);
            allocate.set(JAVA_INT, 28, SLOTS);
            MemorySegment buffers = arena.allocate(ADDRESS, SLOTS);
            check(invoke(device.command("vkAllocateCommandBuffers",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS)), dev, allocate, buffers), "allocate");
            MemorySegment fence = arena.allocate(24, 8);        // VkFenceCreateInfo
            fence.set(JAVA_INT, 0, 8);
            for (int i = 0; i < SLOTS; i++) {
                targets[i] = buffer(0x2 | 0x20 | 0x80, 0x1);    // transfer target, storage, vertex; device local
                commands[i] = buffers.getAtIndex(ADDRESS, i);
                fences[i] = make("vkCreateFence", fence);
                timers[i] = new GpuTimer(gpu.instance().handle(), device);
            }
            beginInfo.set(JAVA_INT, 0, 42);
            beginInfo.set(JAVA_INT, 16, 0x1);
            barrierInfo.set(JAVA_INT, 0, 44);
            barrierInfo.set(JAVA_INT, 16, 0x1000);              // transfer write
            barrierInfo.set(JAVA_INT, 20, 0x8000 | 0x10000);    // any read or write
            barrierInfo.set(JAVA_INT, 24, -1);
            barrierInfo.set(JAVA_INT, 28, -1);
            barrierInfo.set(JAVA_LONG, 48, -1L);                // the whole of it
            submitInfo.set(JAVA_INT, 0, 4);
            submitInfo.set(JAVA_INT, 40, 1);
            submitInfo.set(ADDRESS, 48, pCommand);
        }

        /** Writes all the staging from an array, as a job would. The rate of the last of a few times, in GB a second. */
        double fill() {
            byte[] from = new byte[(int) capacity];
            Arrays.fill(from, (byte) 7);
            long took = 0;
            for (int i = 0; i < 5; i++) {
                long start = System.nanoTime();
                MemorySegment.copy(MemorySegment.ofArray(from), 0, mapped, 0, capacity);
                took = System.nanoTime() - start;
            }
            return capacity / (double) took;
        }

        /** Takes the time of every copy that has finished. Never waits. */
        void collect() {
            for (int i = 0; i < SLOTS; i++) {
                if (busy[i] && invoke(status, device.handle(), fences[i]) == 0) {
                    busy[i] = false;
                    if (of[i] != null) {
                        of[i].copied(timers[i].millis());
                    }
                }
            }
        }

        /** Submits a copy of {@code bytes}, or answers false when {@link #SLOTS} are under way. */
        boolean submit(long bytes, Phase phase) {
            int slot = 0;
            while (slot < SLOTS && busy[slot]) {
                slot++;
            }
            if (slot == SLOTS) {
                return false;
            }
            MemorySegment cmd = commands[slot];
            pFence.set(JAVA_LONG, 0, fences[slot]);
            check(invoke(reset, device.handle(), 1, pFence), "vkResetFences");
            check(invoke(begin, cmd, beginInfo), "vkBeginCommandBuffer");
            barrierInfo.set(JAVA_LONG, 32, targets[slot][0]);
            for (int i = 0; i < fills; i++) {
                invokeVoid(fill, cmd, targets[slot][0], 0L, (long) FILL_MB * MB, i);
                invokeVoid(barrier, cmd, 0x1000, 0x10000, 0, 0, MemorySegment.NULL, 1, barrierInfo, 0,
                        MemorySegment.NULL);
            }
            timers[slot].begin(cmd);
            if (bytes > 0) {
                region.set(JAVA_LONG, 16, bytes);
                invokeVoid(copy, cmd, staging[0], targets[slot][0], 1, region);
                invokeVoid(barrier, cmd, 0x1000, 0x10000, 0, 0, MemorySegment.NULL, 1, barrierInfo, 0,
                        MemorySegment.NULL);
            }
            timers[slot].end(cmd);
            check(invoke(end, cmd), "vkEndCommandBuffer");
            pCommand.set(ADDRESS, 0, cmd);
            check(invoke(submit, device.queue(), 1, submitInfo, fences[slot]), "vkQueueSubmit");
            busy[slot] = true;
            of[slot] = phase;
            return true;
        }

        /** A buffer of the whole capacity and its memory: {@code {buffer, memory}}. */
        private long[] buffer(int usage, int properties) {
            MemorySegment info = arena.allocate(56, 8);         // VkBufferCreateInfo
            info.set(JAVA_INT, 0, 12);
            info.set(JAVA_LONG, 24, capacity);
            info.set(JAVA_INT, 32, usage);
            long made = make("vkCreateBuffer", info);
            MemorySegment needs = arena.allocate(24, 8);
            invokeVoid(device.command("vkGetBufferMemoryRequirements", FREE), device.handle(), made, needs);
            MemorySegment allocate = arena.allocate(32, 8);     // VkMemoryAllocateInfo
            allocate.set(JAVA_INT, 0, 5);
            allocate.set(JAVA_LONG, 16, needs.get(JAVA_LONG, 0));
            allocate.set(JAVA_INT, 24, device.findMemoryType(needs.get(JAVA_INT, 16), properties));
            long memory = make("vkAllocateMemory", allocate);
            check(invoke(device.command("vkBindBufferMemory",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG)), device.handle(), made,
                    memory, 0L), "vkBindBufferMemory");
            return new long[] {made, memory};
        }

        private long make(String command, MemorySegment info) {
            MemorySegment out = arena.allocate(JAVA_LONG);
            check(invoke(device.command(command, C4), device.handle(), info, MemorySegment.NULL, out), command);
            return out.get(JAVA_LONG, 0);
        }

        private void free(String command, long what) {
            invokeVoid(device.command(command, FREE), device.handle(), what, MemorySegment.NULL);
        }

        @Override
        public void close() {
            check(invoke(device.command("vkDeviceWaitIdle", FunctionDescriptor.of(JAVA_INT, ADDRESS)),
                    device.handle()), "vkDeviceWaitIdle");
            for (int i = 0; i < SLOTS; i++) {
                timers[i].close();
                free("vkDestroyFence", fences[i]);
                free("vkDestroyBuffer", targets[i][0]);
                free("vkFreeMemory", targets[i][1]);
            }
            free("vkDestroyCommandPool", pool);
            free("vkDestroyBuffer", staging[0]);
            free("vkFreeMemory", staging[1]);
            arena.close();
        }
    }

    private UploadCostSmoke() {
    }
}
