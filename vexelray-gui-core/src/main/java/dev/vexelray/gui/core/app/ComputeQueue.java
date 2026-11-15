package dev.vexelray.gui.core.app;

import dev.supirvast.vulkan.VulkanDevice;
import dev.supirvast.vulkan.VulkanInstance;
import dev.vexelray.gui.core.app.GuiApp.Compute;

/**
 * A queue of the application's device that computes beside the one that draws, lent to one owner: whoever holds
 * it is the only one that submits to it, from one thread of its own. Got once, from {@link GuiApp#lendComputeQueue}.
 *
 * <p><b>The one part of Vulkan that is not the main thread's.</b> The window, present and the queue that draws stay
 * there. A queue is externally synchronised, so a second one, which nothing on the main thread submits to, can be
 * another thread's without a lock: a simulation that runs back to back on a thread of its own, and never makes a
 * frame wait for it. Lending it once is what keeps it one thread's.
 *
 * <p>Not {@linkplain #available() available} where the device has no compute-only queue family, or where the
 * application did not ask for one ({@link Compute#OWN_QUEUE}): then there is nothing to lend that the main thread
 * does not already submit to, and {@link #why()} says which. The queue that draws may then be offered instead, through
 * the main thread ({@link #drawingQueue()}).
 */
public final class ComputeQueue {

    private final VulkanInstance instance;
    private final VulkanDevice device;
    private final int family;
    private final String why;
    private final DrawingQueue drawing;

    private ComputeQueue(VulkanInstance instance, VulkanDevice device, int family, String why, DrawingQueue drawing) {
        this.instance = instance;
        this.device = device;
        this.family = family;
        this.why = why;
        this.drawing = drawing;
    }

    static ComputeQueue of(VulkanInstance instance, VulkanDevice device, int family) {
        return new ComputeQueue(instance, device, family, null, null);
    }

    /** None of its own; {@code drawing} is the queue that draws where it computes, or null. */
    static ComputeQueue none(String why, DrawingQueue drawing) {
        return new ComputeQueue(null, null, -1, why, drawing);
    }

    /**
     * Where there is no queue of its own ({@link #available()} is false): the queue that draws, reached through the
     * main thread, when it can compute. Empty where there is a queue of its own, or the queue that draws cannot.
     */
    public java.util.Optional<DrawingQueue> drawingQueue() {
        return java.util.Optional.ofNullable(drawing);
    }

    /** Whether there is a queue here to compute on. */
    public boolean available() {
        return why == null;
    }

    /** Why there is no queue here, or {@code null} when there is. */
    public String why() {
        return why;
    }

    /** The instance the device was made from. */
    public VulkanInstance instance() {
        require();
        return instance;
    }

    /**
     * The application's device. Its buffers are what the window's pictures can read where they are; which of them
     * this queue may write while a frame reads them is a matter of what the two signal and wait for.
     */
    public VulkanDevice device() {
        require();
        return device;
    }

    /** The queue family lent, a compute-only one: {@code GpuContext.on(instance, device, family)} submits to it. */
    public int family() {
        require();
        return family;
    }

    /** Whether {@link #takeBack} has run: the device is closing, and nothing may be made on this queue again. */
    private volatile boolean takenBack;

    /**
     * Take the queue back: the lender's, at shutdown, after its owner has stopped and closed what it made on it and
     * before the device is closed (vexelray-framework's threading.md T6.6). From here every accessor refuses, by name, so
     * a part that outlived its own close fails with a reason rather than on a device that is gone. Idempotent.
     */
    public void takeBack() {
        takenBack = true;
    }

    /** Whether the queue has been taken back ({@link #takeBack}). */
    public boolean takenBack() {
        return takenBack;
    }

    private void require() {
        if (why != null) {
            throw new IllegalStateException("no compute queue to lend: " + why);
        }
        if (takenBack) {
            throw new IllegalStateException("the compute queue was taken back at shutdown, before its device closed: "
                    + "whatever still asks for it outlived its owner's close (threading.md T6.6)");
        }
    }
}
