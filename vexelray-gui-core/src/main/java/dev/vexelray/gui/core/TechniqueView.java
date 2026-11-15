package dev.vexelray.gui.core;

import dev.vexelray.engine.RenderTechnique;
import dev.vexelray.engine.TechniqueBinding;
import dev.vexelray.target.ImageHandle;

import java.util.ArrayList;
import java.util.List;

/**
 * A picture whose pixels techniques record (docs/plans/device-feed.md C): what a node shows ({@link Node#image(
 * TechniqueView)}) for a 3D viewport, a simulation drawn where it is, anything a {@link RenderTechnique} draws. The
 * host owns the rest: on the device that draws the node it keeps a ring of three targets, realises the techniques
 * against the first, and records them into each frame the node is drawn in, into the next target of the ring, before
 * the pass that samples it. A target not at the view's size when its turn comes is made again at it, exactly, and the
 * old one retired behind the frames that sampled it, so a resize costs one target a frame and never a stretched
 * picture. Nothing waits for the GPU; no application code is called but the techniques' own.
 *
 * <p><b>Declared, never called.</b> The techniques are handed over here, and from then on only the host calls them,
 * on the thread that records frames, under vexelray's technique contract (one thread, nothing made in {@code record},
 * never blocking). A technique is library code, held to that contract by its own tests (threading.md T7.6).
 *
 * <p><b>What it reads, bound by name.</b> A technique's {@link RenderTechnique#bindings() bindings} are filled each
 * frame from device feeds ({@link #bind}): the slot each feed shows in that frame, which a part's asked half chooses as
 * for any feed ({@link Drawn#show}); a picture from a feed of pictures, a buffer from a feed written on the device (a
 * simulation's step). <b>Its numbers</b> (a camera, a blend) are {@link #params()}, set by the
 * asked half ({@link Drawn#param}) and read by the technique in {@code record}, so a technique holds no clock and hears
 * no message.
 *
 * <p><b>Its size</b> is the node's box in pixels, said by whoever lays it out ({@link #size}, a widget hearing
 * {@code Seams.onResize}); until it is said, the view draws nothing. Configured on the GUI thread before it is first
 * drawn; {@link #close} from it once no node shows the view.
 */
public final class TechniqueView implements ImageHandle {

    /** How many numbers {@link #params()} holds. */
    public static final int PARAMS = 32;

    private final List<RenderTechnique> techniques;
    private final List<Bound> bound = new ArrayList<>();
    private final Params params;
    private float clearR;
    private float clearG;
    private float clearB;
    private float clearA = 1f;
    private boolean depth;
    private int width;
    private int height;
    private volatile boolean closed;

    /** A picture binding filled from a feed. */
    public record Bound(RenderTechnique technique, String name, Feed feed) {
    }

    /**
     * The numbers a view's techniques read in {@code record} (a camera, a blend between two steps): made first and handed
     * to each technique as it is made and to the view ({@link #of(Params, RenderTechnique...)}), set by the view's
     * asked half ({@link Drawn#param}). The GUI thread's alone: the asked half writes them and the host records the
     * techniques that read them, both in the frame.
     */
    public static final class Params {
        private final float[] values = new float[PARAMS];

        /** Number {@code i}, as the asked half last set it; zero until it has. */
        public float get(int i) {
            return values[i];
        }

        /** Whether setting {@code value} changed it. */
        boolean set(int i, float value) {
            if (values[i] == value) {
                return false;
            }
            values[i] = value;
            return true;
        }
    }

    private TechniqueView(Params params, List<RenderTechnique> techniques) {
        if (techniques.isEmpty()) {
            throw new IllegalArgumentException("a technique view draws with a technique at least");
        }
        this.techniques = List.copyOf(techniques);
        this.params = params == null ? new Params() : params;
    }

    /** A view drawn by {@code techniques}, in order, with no numbers: the order is the composition, as in a pipeline. */
    public static TechniqueView of(RenderTechnique... techniques) {
        return new TechniqueView(null, List.of(techniques));
    }

    /** A view drawn by {@code techniques}, which read {@code params}, set by the view's asked half. */
    public static TechniqueView of(Params params, RenderTechnique... techniques) {
        return new TechniqueView(params, List.of(techniques));
    }

    /** As {@link #of(Params, RenderTechnique...)}. */
    public static TechniqueView of(Params params, List<RenderTechnique> techniques) {
        return new TechniqueView(params, techniques);
    }

    /** What each frame is cleared to before the techniques draw: opaque black unless said. */
    public TechniqueView clear(float r, float g, float b, float a) {
        clearR = r;
        clearG = g;
        clearB = b;
        clearA = a;
        return this;
    }

    /**
     * Fill {@code technique}'s binding {@code name} from {@code feed}, a device feed: each frame the slot it shows. A
     * picture binding takes a feed of pictures ({@link Feeds#picture}); a storage buffer binding takes a device-written
     * feed ({@link Feeds#buffers}), its slot shown only once the producer's value is reached and the frame waiting for
     * that value inside the GPU. Refused when the technique declares no binding of that name and kind, so a misspelt
     * name or the wrong feed fails here, not at the first frame.
     */
    public TechniqueView bind(RenderTechnique technique, String name, Feed feed) {
        if (!techniques.contains(technique)) {
            throw new IllegalArgumentException("this view does not draw with " + technique);
        }
        if (!feed.onDevice()) {
            throw new IllegalArgumentException("a technique reads a feed on the device (Feeds); " + feed + " is not");
        }
        TechniqueBinding.Kind kind = feed.deviceWritten() ? TechniqueBinding.Kind.STORAGE_BUFFER
                : TechniqueBinding.Kind.SAMPLED_IMAGE;
        boolean declared = false;
        for (TechniqueBinding b : technique.bindings()) {
            declared |= b.name().equals(name) && b.kind() == kind;
        }
        if (!declared) {
            throw new IllegalArgumentException(technique + " declares no " + (feed.deviceWritten() ? "storage buffer '"
                    : "picture '") + name + "' for " + feed + "; it declares " + technique.bindings());
        }
        bound.add(new Bound(technique, name, feed));
        return this;
    }

    /**
     * Give the targets a depth buffer, cleared to the far plane each frame, so techniques composite by depth: a march and
     * a mesh occlude each other per pixel, whatever order they record in. Without it, the default, they composite by
     * order alone. Said before the view is first drawn: its techniques build their pipelines for one or the other.
     */
    public TechniqueView depth(boolean depth) {
        this.depth = depth;
        return this;
    }

    /** Whether the targets have a depth buffer ({@link #depth(boolean)}). */
    public boolean depth() {
        return depth;
    }

    /** The node's box in pixels: what the targets are made at. Zero draws nothing. */
    public TechniqueView size(int width, int height) {
        this.width = Math.max(0, width);
        this.height = Math.max(0, height);
        return this;
    }

    /** The numbers the techniques read in {@code record}. */
    public Params params() {
        return params;
    }

    /** The asked half's, through {@link Drawn#param}: whether it changed what is drawn. */
    boolean param(int i, float value) {
        return params.set(i, value);
    }

    public List<RenderTechnique> techniques() {
        return techniques;
    }

    /** The host's: the picture bindings and the feeds that fill them. */
    public List<Bound> bound() {
        return List.copyOf(bound);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public float clearR() {
        return clearR;
    }

    public float clearG() {
        return clearG;
    }

    public float clearB() {
        return clearB;
    }

    public float clearA() {
        return clearA;
    }

    /** Done with: a node naming it draws nothing, and the host closes the techniques once no frame in flight samples it. */
    public void close() {
        closed = true;
    }

    public boolean closed() {
        return closed;
    }

    @Override
    public String toString() {
        return "TechniqueView[" + width + "x" + height + ", " + techniques.size()
                + (techniques.size() == 1 ? " technique" : " techniques") + (closed ? ", closed" : "") + "]";
    }
}
