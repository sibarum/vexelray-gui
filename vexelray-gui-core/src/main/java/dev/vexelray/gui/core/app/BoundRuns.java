package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.target.ImageHandle;
import dev.vexelray.vulkan.present.SampledImage;
import dev.vexelray.vulkan.present.WindowedPresenter;

import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * A window's run list, bound: each {@link Canvas.Run}'s opaque image handle resolved to the descriptor set to bind,
 * clipped to the vertices that reached the buffer ({@link GuiApp#bind}'s rule), in storage the window owns.
 *
 * <p><b>Why it is storage and not a function.</b> The bind runs inside the frame budget, once per frame per window, and
 * used to answer with a new {@code ArrayList} and a new {@link WindowedPresenter.Run} for every run, every time
 * (todo §6.6). A still window binds the same list every frame, so this keeps the last answer and hands it back when
 * nothing in it changed: no list, and no run. When something did, only the runs that differ are new, and the list is
 * one immutable copy — which is also what the presenter's {@code setRuns} copies with {@code List.copyOf}, so the
 * presenter does not copy it a second time.
 *
 * <p>Main thread, like the window that owns it. The answer is never mutated after it is handed out, so a presenter
 * holding it across frames holds what it was given.
 */
final class BoundRuns {

    /** What a run's handle draws with on this device: {@code DeviceImages.resolve}. */
    private final UnaryOperator<ImageHandle> resolve;
    /** Bound for a run whose image is not a {@link SampledImage}, or not this device's. */
    private final SampledImage noImage;
    /** Set 0 per face: the glyph atlases, in face order. */
    private final List<? extends SampledImage> atlases;
    /** Where this frame's runs are assembled before it is known whether they changed. */
    private WindowedPresenter.Run[] scratch = new WindowedPresenter.Run[8];
    /** The last answer, handed back unchanged while nothing in it changes. */
    private List<WindowedPresenter.Run> bound = List.of();

    BoundRuns(UnaryOperator<ImageHandle> resolve, SampledImage noImage, List<? extends SampledImage> atlases) {
        this.resolve = resolve;
        this.noImage = noImage;
        this.atlases = atlases;
    }

    /**
     * The runs of {@code runs} that start inside the first {@code vertexCount} vertices, each clipped to them, with the
     * descriptor sets they draw with. The same list as last time, by identity, when every run is.
     */
    List<WindowedPresenter.Run> bind(List<Canvas.Run> runs, int vertexCount) {
        int size = runs.size();
        if (scratch.length < size) {
            scratch = Arrays.copyOf(scratch, Math.max(size, scratch.length * 2));
        }
        List<WindowedPresenter.Run> last = bound;
        int n = 0;
        boolean changed = false;
        for (int i = 0; i < size; i++) {   // indexed: an iterator per frame is the allocation this class removes
            Canvas.Run r = runs.get(i);
            if (r.firstVertex() >= vertexCount) {
                break;   // runs are in submission order, so the first one past the end ends the frame
            }
            int count = Math.min(r.vertexCount(), vertexCount - r.firstVertex());
            long set1 = resolve.apply(r.image()) instanceof SampledImage img
                    && GuiApp.bindable(img.device(), noImage.device())
                    ? img.descriptorSet()
                    : noImage.descriptorSet();
            // Set 0 is the atlas of the face the run's glyphs came from. Every face id a canvas can name is one this
            // application's FontSet gave out, and every face of that set was uploaded, so it is always in range.
            long set0 = atlases.get(r.face()).descriptorSet();
            WindowedPresenter.Run was = n < last.size() ? last.get(n) : null;
            if (was != null && was.descriptorSet0() == set0 && was.descriptorSet1() == set1
                    && was.firstVertex() == r.firstVertex() && was.vertexCount() == count) {
                scratch[n] = was;
            } else {
                scratch[n] = new WindowedPresenter.Run(set0, set1, r.firstVertex(), count);
                changed = true;
            }
            n++;
        }
        if (!changed && n == last.size()) {
            Arrays.fill(scratch, 0, n, null);
            return last;
        }
        bound = List.of(Arrays.copyOf(scratch, n));
        Arrays.fill(scratch, 0, n, null);   // the answer holds them now; the scratch keeps no frame alive
        return bound;
    }
}
