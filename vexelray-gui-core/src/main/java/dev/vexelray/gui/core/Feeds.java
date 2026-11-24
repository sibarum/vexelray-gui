package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
import dev.vexelray.gui.core.app.ComputeQueue;
import dev.vexelray.gui.core.app.DrawingQueue;
import dev.vexelray.vulkan.present.FeedBuffers;
import dev.vexelray.vulkan.present.FeedSlots;
import dev.vexelray.vulkan.present.PlaneLayout;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Where device feeds are made: the application's device, and what their slots wait on (docs/plans/device-feed.md A).
 * One per device, made by its host ({@code GuiApp.feeds()}), and asked for by a job or a source that makes pictures,
 * which may make a feed on any thread: allocating on a device is not a queue's business.
 *
 * <p>A device feed is the same {@link Feed} to whoever shows it and whoever writes it, with its slots on the device:
 * the producer writes {@link Feed#staging} and the frame that first shows a slot lands it. A feed made here cannot
 * outlive the device: when it is closed its slots are given back through the host, once no frame samples them
 * ({@link #sweep}), and whatever is left is freed with the device ({@link #close}).
 *
 * <p>A device-free feed ({@link Feed#of}) is still the one for a picture made before there is a device, or one that
 * changes once.
 */
public final class Feeds implements AutoCloseable {

    private final VulkanDevice device;
    private final Retirement retirement;
    /** Every feed made here and not yet given back: any thread adds, the host's thread takes out. */
    private final ConcurrentLinkedQueue<Feed> made = new ConcurrentLinkedQueue<>();
    /** The device-written ones among them, whose timelines the host polls ({@link #poll}). */
    private final ConcurrentLinkedQueue<Feed> written = new ConcurrentLinkedQueue<>();
    private volatile boolean closed;

    /** Feeds on {@code device}, whose slots wait on {@code retirement}: its host's, or a test's. */
    public Feeds(VulkanDevice device, Retirement retirement) {
        this.device = device;
        this.retirement = retirement;
    }

    /**
     * A feed of {@code slots} pictures of {@code width x height} on the device: sRGB texels read in linear light, each
     * landed with a mip chain the GPU makes, as {@code GuiApp.picture} uploads. Four slots for a picture that plays: one
     * shown, one waiting out the frames that showed it, one landing, one being written.
     */
    public Feed picture(int width, int height, int slots) {
        return of(width, height, slots, true);
    }

    /** As {@link Feed#of}, with the slots on the device: {@code picture} for sRGB with mips, else plain RGBA8. */
    public Feed of(int width, int height, int slots, boolean picture) {
        if (closed) {
            throw new IllegalStateException("the device these feeds were on is closed");
        }
        Feed f = new Feed(this, width, height, slots, picture, retirement);
        made.add(f);
        return f;
    }

    /**
     * A feed's slots, made when it is staged ({@link Feed#stage}): RGBA8, or {@code planes} converted on the GPU with
     * vexelray-canvas's {@code PlaneShader}, whose SPIR-V is lowered once for every feed; {@code lent}, landed from
     * memory they lend the producer ({@link Feed#stageLent}) or a decoder's images ({@link Feed#stageImages}), with no
     * layout of their own when {@code planes} is null.
     */
    FeedSlots slots(int width, int height, int slots, boolean picture, PlaneLayout planes, boolean lent) {
        if (closed) {
            throw new IllegalStateException("the device these feeds were on is closed");
        }
        if (planes == null && !lent) {
            return new FeedSlots(device, width, height, slots, picture);
        }
        return new FeedSlots(device, width, height, slots, picture, planes, Shaders.VERTEX, Shaders.FRAGMENT, lent);
    }

    /** The conversion's two stages, lowered the first time a feed is staged as planes. */
    private static final class Shaders {
        static final byte[] VERTEX = dev.vexelray.canvas.PlaneShader.vertexSpirv();
        static final byte[] FRAGMENT = dev.vexelray.canvas.PlaneShader.fragmentSpirv();
    }

    /**
     * A feed of {@code slots} buffers of {@code bytes} each, written on the device by {@code writer}'s queue
     * (docs/plans/device-feed.md A, 4d): what a simulation keeps its steps in, and a technique binds
     * ({@link TechniqueView#bind}). The producer writes a taken slot's {@link Feed#buffer} in its own commands, has the
     * submission that finishes them signal {@link Feed#timeline} at {@link Feed#signal}, and hands the slot over once it
     * has submitted. Shared between the family that draws and the writer's where they differ.
     *
     * <p>{@code writer} is the queue lent to the producer ({@code Shell.computeQueue()}); where the device has no
     * compute queue of its own and the producer computes on the queue that draws instead
     * ({@link ComputeQueue#drawingQueue}), the buffers are that family's alone. Four slots for a step shown with the one
     * before it: two shown, one waiting out the frames that showed it, one being written; three where one is shown.
     */
    public Feed buffers(int slots, long bytes, ComputeQueue writer) {
        if (closed) {
            throw new IllegalStateException("the device these feeds were on is closed");
        }
        int family;
        if (writer.available()) {
            if (writer.device() != device) {
                throw new IllegalArgumentException("the writer's queue is on another device than these feeds");
            }
            family = writer.family();
        } else {
            family = writer.drawingQueue().map(DrawingQueue::family).orElseThrow(() -> new IllegalStateException(
                    "nothing on this device can write a feed: " + writer.why()));
        }
        Feed f = new Feed(this, new FeedBuffers(device, bytes, slots, family), retirement);
        made.add(f);
        written.add(f);
        return f;
    }

    /** The device the feeds are on. */
    public VulkanDevice device() {
        return device;
    }

    /**
     * Whether a feed made here will be {@linkplain Feed#shared shared} once it is staged: its device imports host
     * memory and this system makes sections, so a producer in another process can write it.
     */
    public boolean shares() {
        return device.extensionEnabled(FeedSlots.EXTERNAL_MEMORY_HOST) && dev.vexelray.os.Section.supported();
    }

    /**
     * Whether a feed made here may be handed a decoder's images, decoded on this device's GPU in another process
     * ({@link Feed#importImage}): the device was made able to import them, and this system takes handles from another
     * process.
     */
    public boolean importsImages() {
        return dev.vexelray.vulkan.present.ImportedImage.importable(device) && dev.vexelray.os.Handles.supported();
    }

    /** The host polls {@code feed}'s semaphores from now: it holds a decoder's images ({@link Feed#importImage}). */
    void watch(Feed feed) {
        if (!written.contains(feed)) {
            written.add(feed);
        }
    }

    /**
     * The host's, at the top of a loop iteration, before any asked half runs: read each device-written feed's timeline
     * and land the slots whose values it has reached ({@link Feed#poll}), waking the windows that draw them. Never
     * waits; nothing to do, and nothing allocated, when no feed is written on the device.
     */
    public void poll() {
        if (written.isEmpty()) {
            return;
        }
        for (Feed f : written) {
            f.poll();
        }
    }

    /**
     * The host's: whether a device-written feed has a slot handed over and not landed yet, so the loop must come round
     * again to {@link #poll} rather than park. A slot lands within a step's GPU time of being handed over, so this
     * holds the loop at its frame rate for that long and no longer.
     */
    public boolean pending() {
        if (written.isEmpty()) {
            return false;
        }
        for (Feed f : written) {
            if (f.waiting()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The host's, at the top of a loop iteration: take out every feed closed since, and add its slots to {@code out}, to
     * be freed once no frame in flight samples them, as a released texture is. A device-written feed's are taken out
     * only once its timeline has reached the last value its producer was given, so no submission still writes them.
     */
    public void sweep(List<AutoCloseable> out) {
        for (Feed f : made) {
            if (f.closed()) {
                FeedBuffers b = f.deviceBuffers();
                if (b != null) {
                    if (b.counter() < f.lastSignal()) {
                        continue;   // the producer's last submission is still on the GPU
                    }
                    made.remove(f);
                    written.remove(f);
                    out.add(b);
                    continue;
                }
                if (!f.letGone()) {
                    continue;   // a decoder may still write the memory it was lent: kept until its producer lets go
                }
                made.remove(f);
                written.remove(f);   // its decoder's images, if any, are freed with its slots
                FeedSlots s;
                synchronized (f) {   // a stage under way finishes first; one after the close is refused
                    s = f.deviceSlots();
                }
                if (s != null) {
                    out.add(s);
                }
            }
        }
        // A decoder's images its producer is done with, once no slot holds a frame of them.
        for (Feed f : written) {
            if (f.deviceBuffers() == null && !f.closed()) {
                f.sweepImages(out);
            }
        }
    }

    /** Free every feed's slots: the host's, after the device has gone idle and before it is closed. */
    @Override
    public void close() {
        closed = true;
        written.clear();
        for (Feed f; (f = made.poll()) != null; ) {
            f.close();
            if (f.deviceBuffers() != null) {
                f.deviceBuffers().close();
                continue;
            }
            if (!f.letGone()) {
                // A decoder may still be writing the memory it was lent: given a moment to stop, and then the memory
                // is left to the device's own end rather than unmapped under it.
                boolean gone;
                try {
                    gone = f.awaitLetGo(LET_GO_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    gone = false;
                }
                if (!gone) {
                    continue;
                }
            }
            FeedSlots s;
            synchronized (f) {
                s = f.deviceSlots();
            }
            if (s != null) {
                s.close();
            }
        }
    }

    /** How long the device's close waits for a lent feed's producer to stop writing what it was lent. */
    private static final long LET_GO_MILLIS = 1000;
}
