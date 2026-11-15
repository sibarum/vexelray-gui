package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.vulkan.present.QueueMark;

import java.util.ArrayDeque;

/**
 * How far the GPU has got through the frames a device has been given: what a device feed's slot waits on before it is
 * written again (docs/plans/device-feed.md A). A frame's picture of a slot is sampled on the GPU after the frame is
 * submitted, so the slot is free only once that frame has finished, not once the call that recorded it returned.
 *
 * <p><b>Serials, not fences, on the producer's side.</b> A slot given up on the GUI thread asks for a serial
 * ({@link #ask}); the host takes a {@link QueueMark} with that serial at the top of its next loop iteration, behind every
 * frame that could have sampled the slot, and once the mark has passed {@link #reached} moves to it. A producer on any
 * thread compares two numbers ({@link Feed#take}) and never touches a fence, so nothing of Vulkan crosses to its thread.
 *
 * <p><b>Marks only when asked.</b> An iteration in which nothing gave up a slot takes no mark, so an application with
 * no device feed, or one at rest, submits nothing for this. While a mark is pending the loop must not park on it
 * ({@link #pending}), as it does not park on a released texture's.
 *
 * <p>{@link #ask}, {@link #top}, {@link #pending} and {@link #close} on the thread that records frames;
 * {@link #reached} from any thread.
 */
public final class Retirement implements AutoCloseable {

    private final VulkanDevice device;
    private final ArrayDeque<QueueMark> marks = new ArrayDeque<>();
    private final ArrayDeque<Long> serials = new ArrayDeque<>();
    /** The serial the next mark will carry. */
    private long next = 1;
    /** Whether a serial has been asked for since the last mark was taken. */
    private boolean asked;
    /** The serial of the latest mark that has passed: every frame submitted before it has finished. */
    private volatile long reached;

    public Retirement(VulkanDevice device) {
        this.device = device;
    }

    /**
     * The serial that, once {@link #reached}, says every frame submitted until now has finished: asked by whoever has
     * just stopped showing something a frame in flight may still sample. The GUI thread, between recording frames.
     */
    public long ask() {
        asked = true;
        return next;
    }

    /** The serial of the latest mark passed. Any thread; never blocks. */
    public long reached() {
        return reached;
    }

    /**
     * The host's, at the top of each loop iteration, before any window records: take the mark asked for, behind every
     * frame submitted so far, and move {@link #reached} past every mark that has passed. Never waits.
     */
    public void top() {
        if (asked) {
            asked = false;
            marks.addLast(QueueMark.now(device));
            serials.addLast(next);
            next++;
        }
        while (!marks.isEmpty() && marks.peekFirst().passed()) {
            marks.pollFirst().close();
            reached = serials.pollFirst();
        }
    }

    /** Whether a mark is asked for or not yet passed: the loop has to come round again to move {@link #reached}. */
    public boolean pending() {
        return asked || !marks.isEmpty();
    }

    /** Close every mark, waiting for what they wait for; the device is going. */
    @Override
    public void close() {
        while (!marks.isEmpty()) {
            marks.pollFirst().close();
            reached = serials.pollFirst();
        }
    }
}
