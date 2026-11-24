package dev.vexelray.gui.core.app;

import dev.vexelray.diag.Diagnostics;
import dev.vexelray.canvas.CanvasShader;
import dev.vexelray.canvas.shadelet.CoreLooks;
import dev.vexelray.canvas.shadelet.LookTable;
import dev.vexelray.gui.core.Feed;
import dev.vexelray.gui.core.Pixels;
import dev.vexelray.shader.ComposedShader;
import dev.vexelray.target.ImageHandle;
import dev.vexelray.vulkan.present.AtlasTexture;
import dev.vexelray.vulkan.present.FeedBuffers;
import dev.vexelray.vulkan.present.FeedSlots;
import dev.vexelray.vulkan.present.FrameWaits;
import dev.vexelray.engine.embedded.SampledTechniqueHost;
import dev.vexelray.vulkan.present.Recorder;
import dev.vexelray.vulkan.present.SampledColorTarget;
import dev.vexelray.vulkan.present.SampledImage;
import dev.vexelray.vulkan.present.StreamTexture;
import dev.supirvast.vulkan.VulkanDevice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The images a device draws that no application uploaded: the placeholder a run with no image binds, and every
 * {@link Pixels} a tree names, uploaded the first frame it is drawn and kept until the device goes. And the canvas
 * shader the application composed, with its look table, which are not images but are the same kind of thing:
 * device-wide, drawn with by every window, never uploaded by an application. One per device,
 * shared by every window on it, closed with it. GUI thread only, as everything that touches the device is.
 *
 * <p>And every {@link Feed} a tree names: a stream texture per feed on this device, made the first frame the feed is
 * drawn, given the slot the feed shows whenever that changes, and let go when the feed is closed
 * ({@link #closedFeeds}), through the owner's release so that no frame in flight samples it.
 */
final class DeviceImages implements AutoCloseable {

    private final VulkanDevice device;
    private final AtlasTexture placeholder;
    private ComposedShader fragment;
    private LookTable looks;
    private final Map<Pixels, AtlasTexture> uploaded = new HashMap<>();
    private final Map<Feed, Fed> feeds = new HashMap<>();
    private final Runnable wake;

    /**
     * A feed's texture on this device, and which writing of which slot it holds: for a still, one texture made when its
     * one slot is first handed over, which never changes; for a feed that does, a stream of two, one shown and one
     * landing.
     */
    private static final class Fed {
        final StreamTexture stream;
        AtlasTexture still;
        int slot = -1;
        long generation;

        Fed(StreamTexture stream) {
            this.stream = stream;
        }

        SampledImage shown() {
            return stream != null ? stream.live() : still;
        }

        AutoCloseable texture() {
            return stream != null ? stream : still;
        }
    }

    /**
     * {@code shader} is the canvas fragment stage every pipeline on this device is built with; {@code wake} asks the
     * windows on it for a frame from any thread, and is what a feed drawn here runs when a slot is handed over (null for
     * a device that draws once, a headless capture).
     */
    DeviceImages(VulkanDevice device, CanvasShader.Composed shader, Runnable wake) {
        this.device = device;
        this.wake = wake;
        // The table first: a composition without the whole core set is refused here, before anything is allocated.
        this.looks = CoreLooks.table(shader.composition());
        this.fragment = CanvasShader.fragment(shader);
        this.placeholder = AtlasTexture.placeholder(device);
    }

    /** One transparent texel: what a run with no image binds, and what a pipeline layout is built against. */
    SampledImage placeholder() {
        return placeholder;
    }

    /**
     * The canvas fragment stage of the application's composition, loaded or lowered once: every window, its
     * offscreen capture and the headless capture build their pipelines with this one, so they draw alike.
     */
    ComposedShader fragment() {
        return fragment;
    }

    /**
     * The looks every canvas on this device names, written against {@link #fragment()}'s composition: the kinds'
     * own first, at the offsets every table has. Each window copies it into its {@link ShadeletTables} when it grows.
     */
    LookTable looks() {
        return looks;
    }

    /**
     * Draw from now on with {@code shader}, lowered as {@code fragment}: a theme whose code differs (runtime-themes.md
     * R4). The look table is made again for it, since a new manifest renumbers the shadelets; looks are keyed by value,
     * so every look a canvas draws next is written into it again as it is first drawn, and the slots of the paint table
     * with them. Each window then builds its pipeline from {@link #fragment()} and points its canvas at
     * {@link #looks()}. Main thread.
     */
    void recompose(CanvasShader.Composed shader, ComposedShader fragment) {
        LookTable table = CoreLooks.table(shader.composition());
        this.fragment = fragment;
        this.looks = table;
    }

    /**
     * What a run's image handle draws with on this device: a {@link Pixels} uploaded here (the first time it is asked
     * for), a {@link Feed}'s texture with the slot it shows, anything else as it is. Pixels that cannot be read draw as
     * the placeholder, and say so once; so does a feed that is closed or has nothing handed over yet.
     */
    ImageHandle resolve(ImageHandle image) {
        if (image instanceof dev.vexelray.canvas.Canvas.GroupTarget g) {
            // an SDG group drawn apart: the target this frame's pre-pass draws it into (GroupPasses)
            return g.bound() instanceof ImageHandle bound ? bound : placeholder;
        }
        if (image instanceof Feed feed) {
            return fed(feed);
        }
        if (image instanceof dev.vexelray.gui.core.TechniqueView view) {
            return hosted(view);
        }
        if (!(image instanceof Pixels pixels)) {
            return image;
        }
        AtlasTexture t = uploaded.get(pixels);
        if (t == null) {
            try {
                t = new AtlasTexture(device, pixels.width(), pixels.height(), pixels.rgba());
            } catch (RuntimeException e) {
                Diagnostics.dropped("DeviceImages.resolve/" + pixels.getClass().getName(),
                        "pixels that could not be read or uploaded: " + e.getMessage(),
                        "the placeholder is drawn in their place, so what they show is blank");
                t = placeholder;
            }
            uploaded.put(pixels, t);
        }
        return t;
    }

    /**
     * The feed's texture here, holding the slot it shows. The copy is queued now, before the frame that draws it is
     * submitted, so the same queue orders it first; a still uploads once, and a slot written again uploads again.
     */
    private SampledImage fed(Feed feed) {
        if (feed.closed() || feed.deviceWritten()) {
            return placeholder;   // a device-written feed holds buffers a technique binds, never a picture
        }
        FeedSlots onDevice = feed.deviceSlots();
        if (feed.onDevice() && onDevice == null) {
            if (wake != null) {
                feed.wake(wake);   // its first hand-over asks for the frame that shows it
            }
            return placeholder;   // not staged yet, so nothing handed over: nothing to draw
        }
        if (onDevice != null && onDevice.image(0).device() == device) {
            return landed(feed, onDevice);
        }
        Fed f = feeds.get(feed);
        if (f == null) {
            f = new Fed(feed.slots() == 1 ? null
                    : new StreamTexture(device, feed.width(), feed.height(), 2, feed.picture()));
            feeds.put(feed, f);
            if (wake != null) {
                feed.wake(wake);
            }
        }
        int slot = feed.select();
        if (slot >= 0 && (slot != f.slot || feed.generation(slot) != f.generation)) {
            if (f.stream == null) {
                // A still's one slot, once: shown, it is never free to be written again.
                f.still = new AtlasTexture(device, feed.width(), feed.height(), feed.chain(slot), feed.picture());
                f.slot = slot;
                f.generation = feed.generation(slot);
            } else {
                StreamTexture.Slot s = f.stream.take();
                if (s != null) {
                    s.write(feed.chain(slot));
                    f.stream.submit(s);
                    f.stream.show(s);
                    f.slot = slot;
                    f.generation = feed.generation(slot);
                }
            }
        }
        return f.slot < 0 ? placeholder : f.shown();
    }

    /**
     * A device feed on this device: the picture of the slot it shows, which is already on the device. A slot shown for
     * the first time since it was written is landed by the frame being recorded ({@link #takeLandings}), before anything
     * samples it, and only once however many windows draw it. Nothing is copied here.
     */
    private SampledImage landed(Feed feed, FeedSlots slots) {
        if (wake != null) {
            feed.wake(wake);
        }
        int slot = feed.select();
        if (slot < 0) {
            return placeholder;
        }
        if (feed.landNow(slot)) {
            if (landings.size() == landingSlots.length) {
                landingSlots = java.util.Arrays.copyOf(landingSlots, landingSlots.length * 2);
            }
            landingSlots[landings.size()] = slot;
            landings.add(slots);
            landingFeeds.add(feed);
        }
        return slots.image(slot);
    }

    /** Device feeds' slots to land in the frame being recorded, in pairs with {@link #landingSlots}. */
    private final List<FeedSlots> landings = new ArrayList<>();
    /** The feed each landing is of, for a lent one's placement. */
    private final List<Feed> landingFeeds = new ArrayList<>();
    private int[] landingSlots = new int[4];

    /**
     * What the frame being recorded must land before anything in it samples a device feed's slot: every slot
     * {@link #resolve} has shown for the first time since the last call, as one recorder for the frame's pre-pass, which
     * lands them the first time it is recorded and does nothing if recorded again. Null when there is nothing to land.
     * Call once per frame, after every run of it (its groups' included) has been resolved.
     */
    Recorder takeLandings() {
        if (landings.isEmpty() && recording.isEmpty()) {
            return null;
        }
        FeedSlots[] slots = landings.toArray(new FeedSlots[0]);
        int[] which = java.util.Arrays.copyOf(landingSlots, slots.length);
        Feed[] of = landingFeeds.toArray(new Feed[0]);
        landings.clear();
        landingFeeds.clear();
        // The technique views drawn in this frame, each into the target it was given: after the landings, which their
        // bindings may read.
        Hosted[] views = recording.toArray(new Hosted[0]);
        SampledColorTarget[] into = new SampledColorTarget[views.length];
        for (int i = 0; i < views.length; i++) {
            into[i] = views[i].current;
        }
        recording.clear();
        // What the views read that a producer's queue wrote: the frame's submission waits for it (device-feed.md A).
        FrameWaits reads = new FrameWaits();
        reads.addAll(waits);
        waits.clear();
        // A slot handed over in a decoder's image is landed from it where it is, and this frame waits for its decode
        // inside the GPU too (open question 5): reached on the host already, the wait makes its writes visible here.
        dev.vexelray.vulkan.present.ImportedImage[] images = new dev.vexelray.vulkan.present.ImportedImage[slots.length];
        for (int i = 0; i < slots.length; i++) {
            if (slots[i].lent()) {
                images[i] = of[i].lentImage(which[i]);
                if (images[i] != null) {
                    reads.add(images[i].semaphore(), of[i].signalled(which[i]));
                }
            }
        }
        return new Recorder() {
            private boolean done;

            @Override
            public void record(java.lang.foreign.MemorySegment cmd, int w, int h) {
                if (done) {
                    return;   // a frame recorded again over the same pre-pass: landing twice would write what may be read
                }
                done = true;
                for (int i = 0; i < slots.length; i++) {
                    if (slots[i].isClosed()) {
                        continue;
                    }
                    if (slots[i].lent()) {
                        // Straight from where the decoder put it: the slot holds its token until this frame finishes.
                        int s = which[i];
                        if (images[i] != null) {
                            slots[i].land(cmd, s, images[i]);
                        } else {
                            slots[i].land(cmd, s, of[i].lentChunk(s), of[i].lentOffsets(s), of[i].lentStrides(s),
                                    of[i].lentLayout(s));
                        }
                    } else {
                        slots[i].land(cmd, which[i]);
                    }
                }
                for (int i = 0; i < views.length; i++) {
                    Hosted v = views[i];
                    if (!v.view.closed()) {
                        v.host.record(cmd, into[i], v.view.clearR(), v.view.clearG(), v.view.clearB(), v.view.clearA());
                    }
                }
            }

            @Override
            public void waits(FrameWaits out) {
                out.addAll(reads);
            }
        };
    }

    /** The timeline values the views resolved since the last {@link #takeLandings} read: device-written slots. */
    private final FrameWaits waits = new FrameWaits();

    /** Targets a technique view draws into in turn: more than the frames in flight, so none is drawn while sampled. */
    static final int VIEW_RING = 3;

    /** Every technique view drawn on this device, and the host running it. */
    private final Map<dev.vexelray.gui.core.TechniqueView, Hosted> hosted = new HashMap<>();
    /** The views to record in the frame being recorded, each once. */
    private final List<Hosted> recording = new ArrayList<>();
    /** Targets made again at another size, to free once no frame in flight samples them. */
    private final List<AutoCloseable> retired = new ArrayList<>();

    /** A technique view's host on this device: its techniques, the ring of targets, and the one this frame draws. */
    private static final class Hosted implements AutoCloseable {
        final dev.vexelray.gui.core.TechniqueView view;
        final SampledColorTarget[] ring = new SampledColorTarget[VIEW_RING];
        SampledTechniqueHost host;
        SampledColorTarget current;
        int next;

        Hosted(dev.vexelray.gui.core.TechniqueView view) {
            this.view = view;
        }

        @Override
        public void close() {
            if (host != null) {
                host.close();   // the techniques: no frame in flight samples what they drew by now
            }
            for (SampledColorTarget t : ring) {
                if (t != null) {
                    t.close();
                }
            }
        }
    }

    /**
     * A technique view on this device: the target its techniques draw into in this frame, recorded in the frame's
     * pre-pass ({@link #takeLandings}). Each frame takes the next target of the ring, made again at the view's size
     * when it is not, the old one retired; the first is what the techniques are realised against, and every one after
     * is compatible with it. A view with no size yet, or a binding whose feed has shown nothing, draws the placeholder.
     */
    private SampledImage hosted(dev.vexelray.gui.core.TechniqueView view) {
        if (view.closed() || view.width() == 0 || view.height() == 0) {
            return placeholder;
        }
        Hosted h = hosted.get(view);
        if (h == null) {
            h = new Hosted(view);
            hosted.put(view, h);
        }
        if (recording.contains(h)) {
            return h.current;   // a second run of the same node, or a group drawing it: one picture a frame
        }
        // Every picture binding needs a slot shown; until each feed has one, there is nothing to draw from.
        for (dev.vexelray.gui.core.TechniqueView.Bound b : view.bound()) {
            if (b.feed().deviceWritten()) {
                // A buffer a producer wrote on the device: shown once its value is reached (Feed.poll), nothing to land.
                Feed feed = b.feed();
                if (feed.closed() || feed.deviceBuffers().device() != device) {
                    return placeholder;
                }
                if (wake != null) {
                    feed.wake(wake);
                }
                if (feed.select() < 0) {
                    return placeholder;
                }
                continue;
            }
            FeedSlots s = b.feed().deviceSlots();
            if (b.feed().closed() || s == null || s.image(0).device() != device) {
                return placeholder;
            }
            landed(b.feed(), s);
            int slot = b.feed().shown();
            if (slot < 0) {
                return placeholder;
            }
        }
        int k = h.next;
        SampledColorTarget t = h.ring[k];
        if (t == null || t.width() != view.width() || t.height() != view.height()) {
            if (t != null) {
                retired.add(t);
            }
            t = new SampledColorTarget(device, view.width(), view.height(), view.depth());
            h.ring[k] = t;
        }
        if (h.host == null) {
            h.host = new SampledTechniqueHost(t, view.techniques());
        }
        for (dev.vexelray.gui.core.TechniqueView.Bound b : view.bound()) {
            Feed feed = b.feed();
            int slot = feed.shown();
            if (feed.deviceWritten()) {
                FeedBuffers fb = feed.deviceBuffers();
                feed.landNow(slot);   // read by this frame: given up, it waits out the frames that read it
                h.host.bindings(b.technique()).buffer(b.name(), fb.buffer(slot), 0L,
                        dev.vexelray.engine.embedded.TechniqueBindings.WHOLE);
                waits.add(fb.timeline(), feed.signalled(slot));
                continue;
            }
            FeedSlots s = feed.deviceSlots();
            h.host.bindings(b.technique()).picture(b.name(), s.view(slot), s.sampler());
        }
        h.next = (k + 1) % VIEW_RING;
        h.current = t;
        recording.add(h);
        return t;
    }

    /** {@code first} then {@code second}, either of which may be null: one pre-pass from two. */
    static Recorder then(Recorder first, Recorder second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return new Recorder() {
            @Override
            public void record(java.lang.foreign.MemorySegment cmd, int w, int h) {
                first.record(cmd, w, h);
                second.record(cmd, w, h);
            }

            @Override
            public void waits(FrameWaits into) {
                first.waits(into);
                second.waits(into);
            }
        };
    }

    /**
     * Let go of {@code pixels}' texture here, freed with the closed feeds once no frame in flight samples it: for
     * pixels shown for a while and never again, as the frame a theme swap cross-fades from (runtime-themes.md R5).
     */
    void forget(Pixels pixels) {
        AtlasTexture t = uploaded.remove(pixels);
        if (t != null && t != placeholder) {
            retired.add(t);
        }
    }

    /**
     * Take out every feed closed since the last call, and add its texture to {@code out}, for the owner to release once
     * no frame in flight samples it. A feed closed before anything was handed over has none.
     */
    void closedFeeds(List<AutoCloseable> out) {
        for (Iterator<Map.Entry<Feed, Fed>> it = feeds.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Feed, Fed> e = it.next();
            if (e.getKey().closed()) {
                AutoCloseable t = e.getValue().texture();
                if (t != null) {
                    out.add(t);
                }
                it.remove();
            }
        }
        // A closed technique view's host and targets, and targets a view made again at another size, alike.
        for (Iterator<Map.Entry<dev.vexelray.gui.core.TechniqueView, Hosted>> it = hosted.entrySet().iterator();
             it.hasNext(); ) {
            Map.Entry<dev.vexelray.gui.core.TechniqueView, Hosted> e = it.next();
            if (e.getKey().closed()) {
                out.add(e.getValue());
                it.remove();
            }
        }
        out.addAll(retired);
        retired.clear();
    }

    @Override
    public void close() {
        for (Hosted h : hosted.values()) {
            h.close();
        }
        hosted.clear();
        for (AutoCloseable t : retired) {
            try {
                t.close();
            } catch (Exception e) {
                Diagnostics.dropped("DeviceImages.close/view", "a technique view's target would not close: "
                        + e.getMessage(), "the device is closing with it");
            }
        }
        retired.clear();
        for (AtlasTexture t : uploaded.values()) {
            if (t != placeholder) {
                t.close();
            }
        }
        uploaded.clear();
        for (Fed f : feeds.values()) {
            AutoCloseable t = f.texture();
            if (t != null) {
                try {
                    t.close();
                } catch (Exception e) {
                    Diagnostics.dropped("DeviceImages.close/feed", "a feed's texture would not close: " + e.getMessage(),
                            "the device is closing with it");
                }
            }
        }
        feeds.clear();
        placeholder.close();
    }
}
