package dev.vexelray.gui.core;

import dev.supirvast.vulkan.VulkanDevice;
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
     * vexelray-canvas's {@code PlaneShader}, whose SPIR-V is lowered once for every feed.
     */
    FeedSlots slots(int width, int height, int slots, boolean picture, PlaneLayout planes) {
        if (closed) {
            throw new IllegalStateException("the device these feeds were on is closed");
        }
        if (planes == null) {
            return new FeedSlots(device, width, height, slots, picture);
        }
        return new FeedSlots(device, width, height, slots, picture, planes, Shaders.VERTEX, Shaders.FRAGMENT);
    }

    /** The conversion's two stages, lowered the first time a feed is staged as planes. */
    private static final class Shaders {
        static final byte[] VERTEX = dev.vexelray.canvas.PlaneShader.vertexSpirv();
        static final byte[] FRAGMENT = dev.vexelray.canvas.PlaneShader.fragmentSpirv();
    }

    /** The device the feeds are on. */
    public VulkanDevice device() {
        return device;
    }

    /**
     * The host's, at the top of a loop iteration: take out every feed closed since, and add its slots to {@code out}, to
     * be freed once no frame in flight samples them, as a released texture is.
     */
    public void sweep(List<AutoCloseable> out) {
        for (Feed f : made) {
            if (f.closed()) {
                made.remove(f);
                FeedSlots s;
                synchronized (f) {   // a stage under way finishes first; one after the close is refused
                    s = f.deviceSlots();
                }
                if (s != null) {
                    out.add(s);
                }
            }
        }
    }

    /** Free every feed's slots: the host's, after the device has gone idle and before it is closed. */
    @Override
    public void close() {
        closed = true;
        for (Feed f; (f = made.poll()) != null; ) {
            f.close();
            FeedSlots s;
            synchronized (f) {
                s = f.deviceSlots();
            }
            if (s != null) {
                s.close();
            }
        }
    }
}
