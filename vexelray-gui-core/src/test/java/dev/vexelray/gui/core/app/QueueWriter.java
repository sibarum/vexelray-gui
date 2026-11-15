package dev.vexelray.gui.core.app;

import dev.supirvast.vulkan.Vk;
import dev.supirvast.vulkan.VkStructs;
import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.vulkan.present.FrameWaits;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static dev.supirvast.vulkan.Ffm.check;
import static dev.supirvast.vulkan.Ffm.invoke;
import static dev.supirvast.vulkan.Ffm.invokeVoid;
import static dev.supirvast.vulkan.Ffm.sa;
import static dev.supirvast.vulkan.Ffm.si;
import static dev.supirvast.vulkan.Ffm.sl;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * A producer on a queue of its own, for a test of a device-written feed: writes a few floats into a slot's buffer on the GPU
 * and has the submission signal the feed's timeline, optionally held back behind a gate timeline the test signals from
 * the host. One thread's, as a lent queue is; it never waits for its own work until {@link #close}.
 */
final class QueueWriter implements AutoCloseable {

    private static final GroupLayout SEMAPHORE_TYPE_CREATE_INFO = MemoryLayout.structLayout(
            JAVA_INT.withName("sType"), MemoryLayout.paddingLayout(4), ADDRESS.withName("pNext"),
            JAVA_INT.withName("semaphoreType"), MemoryLayout.paddingLayout(4), JAVA_LONG.withName("initialValue"));
    private static final GroupLayout SEMAPHORE_SIGNAL_INFO = MemoryLayout.structLayout(
            JAVA_INT.withName("sType"), MemoryLayout.paddingLayout(4), ADDRESS.withName("pNext"),
            JAVA_LONG.withName("semaphore"), JAVA_LONG.withName("value"));

    private final VulkanDevice device;
    private final MemorySegment queue;
    private final long pool;
    /** A timeline the test signals from the host to let held-back submissions run. */
    final long gate;
    private final Arena arena = Arena.ofShared();
    private final MethodHandle allocate;
    private final MethodHandle begin;
    private final MethodHandle end;
    private final MethodHandle update;
    private final MethodHandle submit;

    QueueWriter(VulkanDevice device, int family) {
        this.device = device;
        this.queue = device.queues(family).get(0);
        MemorySegment dev = device.handle();
        FunctionDescriptor c4 = FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        this.allocate = device.command("vkAllocateCommandBuffers", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
        this.begin = device.command("vkBeginCommandBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        this.end = device.command("vkEndCommandBuffer", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        this.update = device.command("vkCmdUpdateBuffer",
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS));
        this.submit = device.command("vkQueueSubmit", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_LONG));
        try (Arena a = Arena.ofConfined()) {
            MemorySegment info = a.allocate(VkStructs.COMMAND_POOL_CREATE_INFO);
            si(info, VkStructs.COMMAND_POOL_CREATE_INFO, "sType", Vk.STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO);
            si(info, VkStructs.COMMAND_POOL_CREATE_INFO, "queueFamilyIndex", family);
            MemorySegment p = a.allocate(JAVA_LONG);
            check(invoke(device.command("vkCreateCommandPool", c4), dev, info, MemorySegment.NULL, p), "vkCreateCommandPool");
            this.pool = p.get(JAVA_LONG, 0);
            MemorySegment type = a.allocate(SEMAPHORE_TYPE_CREATE_INFO);
            si(type, SEMAPHORE_TYPE_CREATE_INFO, "sType", 1000207002);
            si(type, SEMAPHORE_TYPE_CREATE_INFO, "semaphoreType", 1);
            MemorySegment sem = a.allocate(VkStructs.CREATE_INFO);
            si(sem, VkStructs.CREATE_INFO, "sType", Vk.STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            sa(sem, VkStructs.CREATE_INFO, "pNext", type);
            check(invoke(device.command("vkCreateSemaphore", c4), dev, sem, MemorySegment.NULL, p), "vkCreateSemaphore");
            this.gate = p.get(JAVA_LONG, 0);
        }
    }

    /**
     * Write {@code values} at the start of {@code buffer}, on the GPU, and signal {@code timeline} at {@code value} once
     * they are there; with {@code gateValue} above zero, only once the host has signalled {@link #gate} to it.
     */
    void write(long buffer, float[] values, long timeline, long value, long gateValue) {
        MemorySegment info = arena.allocate(VkStructs.COMMAND_BUFFER_ALLOCATE_INFO);
        si(info, VkStructs.COMMAND_BUFFER_ALLOCATE_INFO, "sType", Vk.STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO);
        sl(info, VkStructs.COMMAND_BUFFER_ALLOCATE_INFO, "commandPool", pool);
        si(info, VkStructs.COMMAND_BUFFER_ALLOCATE_INFO, "level", Vk.COMMAND_BUFFER_LEVEL_PRIMARY);
        si(info, VkStructs.COMMAND_BUFFER_ALLOCATE_INFO, "commandBufferCount", 1);
        MemorySegment pCmd = arena.allocate(ADDRESS);
        check(invoke(allocate, device.handle(), info, pCmd), "vkAllocateCommandBuffers");
        MemorySegment cmd = pCmd.get(ADDRESS, 0);
        MemorySegment b = arena.allocate(VkStructs.COMMAND_BUFFER_BEGIN_INFO);
        si(b, VkStructs.COMMAND_BUFFER_BEGIN_INFO, "sType", Vk.STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
        check(invoke(begin, cmd, b), "vkBeginCommandBuffer");
        MemorySegment data = arena.allocateFrom(java.lang.foreign.ValueLayout.JAVA_FLOAT, values);
        invokeVoid(update, cmd, buffer, 0L, (long) values.length * Float.BYTES, data);
        check(invoke(end, cmd), "vkEndCommandBuffer");

        MemorySegment signals = arena.allocate(JAVA_LONG);
        signals.set(JAVA_LONG, 0, timeline);
        MemorySegment signalValues = arena.allocate(JAVA_LONG);
        signalValues.set(JAVA_LONG, 0, value);
        MemorySegment chained = arena.allocate(FrameWaits.TIMELINE_SUBMIT_INFO);
        si(chained, FrameWaits.TIMELINE_SUBMIT_INFO, "sType", FrameWaits.STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO);
        si(chained, FrameWaits.TIMELINE_SUBMIT_INFO, "signalSemaphoreValueCount", 1);
        sa(chained, FrameWaits.TIMELINE_SUBMIT_INFO, "pSignalSemaphoreValues", signalValues);
        MemorySegment s = arena.allocate(VkStructs.SUBMIT_INFO);
        si(s, VkStructs.SUBMIT_INFO, "sType", Vk.STRUCTURE_TYPE_SUBMIT_INFO);
        sa(s, VkStructs.SUBMIT_INFO, "pNext", chained);
        si(s, VkStructs.SUBMIT_INFO, "commandBufferCount", 1);
        sa(s, VkStructs.SUBMIT_INFO, "pCommandBuffers", pCmd);
        si(s, VkStructs.SUBMIT_INFO, "signalSemaphoreCount", 1);
        sa(s, VkStructs.SUBMIT_INFO, "pSignalSemaphores", signals);
        if (gateValue > 0L) {
            MemorySegment waits = arena.allocate(JAVA_LONG);
            waits.set(JAVA_LONG, 0, gate);
            MemorySegment stages = arena.allocate(JAVA_INT);
            stages.set(JAVA_INT, 0, FrameWaits.STAGE);
            MemorySegment waitValues = arena.allocate(JAVA_LONG);
            waitValues.set(JAVA_LONG, 0, gateValue);
            si(chained, FrameWaits.TIMELINE_SUBMIT_INFO, "waitSemaphoreValueCount", 1);
            sa(chained, FrameWaits.TIMELINE_SUBMIT_INFO, "pWaitSemaphoreValues", waitValues);
            si(s, VkStructs.SUBMIT_INFO, "waitSemaphoreCount", 1);
            sa(s, VkStructs.SUBMIT_INFO, "pWaitSemaphores", waits);
            sa(s, VkStructs.SUBMIT_INFO, "pWaitDstStageMask", stages);
        }
        check(invoke(submit, queue, 1, s, 0L), "vkQueueSubmit");
    }

    /** Let every submission held back to {@code value} or below run. */
    void open(long value) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment info = a.allocate(SEMAPHORE_SIGNAL_INFO);
            si(info, SEMAPHORE_SIGNAL_INFO, "sType", 1000207005);
            sl(info, SEMAPHORE_SIGNAL_INFO, "semaphore", gate);
            sl(info, SEMAPHORE_SIGNAL_INFO, "value", value);
            check(invoke(device.command("vkSignalSemaphore", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS)),
                    device.handle(), info), "vkSignalSemaphore");
        }
    }

    /** Wait for the queue, then free what this made. */
    @Override
    public void close() {
        check(invoke(device.command("vkQueueWaitIdle", FunctionDescriptor.of(JAVA_INT, ADDRESS)), queue), "vkQueueWaitIdle");
        FunctionDescriptor d = FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, ADDRESS);
        invokeVoid(device.command("vkDestroyCommandPool", d), device.handle(), pool, MemorySegment.NULL);
        invokeVoid(device.command("vkDestroySemaphore", d), device.handle(), gate, MemorySegment.NULL);
        arena.close();
    }
}
