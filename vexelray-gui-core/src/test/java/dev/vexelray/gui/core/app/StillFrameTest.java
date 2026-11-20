package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.gui.core.input.FocusState;
import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.text.TextFaces;
import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Todo §6.6's measurement on the window's own path: a still tree emitted into the window's one canvas, and its
 * vertices and runs taken as {@code GuiWindow.draw} takes them ({@link Canvas#vertexArray()},
 * {@link Canvas#runsView()}), against the copying accessors it took them through before. The hand-over must cost
 * nothing, and does.
 *
 * <p><b>The emit is not held to nothing, because it does not cost nothing.</b> {@code TreeRenderer.emit} of this tree
 * allocated about 11 KB a frame run alone and 32 KB in the full suite's JVM when this was written (2026-11-20), and
 * §6.6 records it as still open. It is printed beside the hand-over, so the number is in every build log; when the
 * emit is brought to nothing, assert {@code viewed < frames} here.
 */
class StillFrameTest {

    private static final int W = 640;
    private static final int H = 480;
    private static long nextId = 1;

    private static RetainedNode box(float x, float y, float w, float h, Role fill) {
        RetainedNode n = new RetainedNode(nextId++);
        n.x = x;
        n.y = y;
        n.w = w;
        n.h = h;
        n.set(PropKey.BACKGROUND, fill);
        return n;
    }

    /** A page of panels, each holding a row of buttons: boxes in three roles, forty-odd of them. */
    private static RetainedNode tree() {
        RetainedNode root = box(0, 0, W, H, Role.PAGE);
        for (int p = 0; p < 4; p++) {
            RetainedNode panel = box(10 + p * 155, 10, 145, 460, Role.CHROME);
            panel.parent = root;
            root.children.add(panel);
            for (int b = 0; b < 10; b++) {
                RetainedNode button = box(panel.x + 8, panel.y + 8 + b * 44, 129, 36, Role.ACTION);
                button.parent = panel;
                panel.children.add(button);
            }
        }
        return root;
    }

    @Test
    void aStillTreeHandedOverAllocatesNothing() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        assertTrue(threads.isThreadAllocatedMemorySupported(), "this JVM counts allocation per thread");
        long me = Thread.currentThread().threadId();
        RetainedNode root = tree();
        Canvas canvas = Canvases.core(W, H);
        TextFaces faces = TextFaces.standard();
        LayoutContext context = LayoutContext.of(W, H);
        int frames = 20_000;
        for (int i = 0; i < frames; i++) {   // warm every loop below, so none is measured in the interpreter alone
            emit(root, canvas, faces, context);
            escapedVertices = canvas.toVertexArray();
            escapedRuns = canvas.runs();
            escapedVertices = canvas.vertexArray();
            escapedRuns = canvas.runsView();
        }

        long before = threads.getThreadAllocatedBytes(me);
        for (int i = 0; i < frames; i++) {
            emit(root, canvas, faces, context);
        }
        long emitOnly = threads.getThreadAllocatedBytes(me) - before;

        before = threads.getThreadAllocatedBytes(me);
        for (int i = 0; i < frames; i++) {
            emit(root, canvas, faces, context);
            escapedVertices = canvas.toVertexArray();   // escapes, so no allocation can be optimised away
            escapedRuns = canvas.runs();
        }
        long copied = threads.getThreadAllocatedBytes(me) - before;

        before = threads.getThreadAllocatedBytes(me);
        for (int i = 0; i < frames; i++) {
            emit(root, canvas, faces, context);
            escapedVertices = canvas.vertexArray();
            escapedRuns = canvas.runsView();
        }
        long viewed = threads.getThreadAllocatedBytes(me) - before;

        System.out.printf("still tree, %d floats in %d runs, bytes per frame: emit %d; emit and hand over by copy %d,"
                        + " by view %d (%d frames)%n", canvas.vertexFloats(), canvas.runsView().size(),
                emitOnly / frames, copied / frames, viewed / frames, frames);
        assertTrue((copied - emitOnly) / frames > 0, "the baseline allocates, or this measures nothing: " + copied);
        assertTrue(viewed - emitOnly < frames, "handing a still frame over allocates nothing; measured "
                + (viewed - emitOnly) + " bytes over " + frames + " frames past the emit's own");
    }

    private static void emit(RetainedNode root, Canvas canvas, TextFaces faces, LayoutContext context) {
        canvas.begin();
        TreeRenderer.emit(root, canvas, faces, Theme.DARK, FocusState.NONE, context);
    }

    private static float[] escapedVertices;
    private static List<Canvas.Run> escapedRuns;
}
