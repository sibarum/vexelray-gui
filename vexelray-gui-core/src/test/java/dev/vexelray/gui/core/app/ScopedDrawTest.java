package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.canvas.CanvasVertex;
import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.input.FocusState;
import dev.vexelray.gui.core.layout.LayoutContext;
import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.text.TextFaces;
import org.junit.jupiter.api.Test;

import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The renderer draws a subtree put in a theme of its own ({@code PropKey.THEME}) in that theme, and the rest of the
 * tree in the tree's: the walk carries the theme down and puts it back on the way out.
 */
class ScopedDrawTest {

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

    private static RetainedNode adopt(RetainedNode parent, RetainedNode child) {
        child.parent = parent;
        parent.children.add(child);
        return child;
    }

    /** Whether any vertex is {@code c}'s colour. */
    private static boolean drawn(Canvas canvas, Color c) {
        float[] d = canvas.toVertexArray();
        int stride = CanvasVertex.FLOATS_PER_VERTEX;
        int rgba = CanvasVertex.OFF_COLOR / Float.BYTES;
        for (int i = 0; i < canvas.vertexCount(); i++) {
            int v = i * stride;
            if (Math.abs(d[v + rgba] - c.r()) < 1e-5f && Math.abs(d[v + rgba + 1] - c.g()) < 1e-5f
                    && Math.abs(d[v + rgba + 2] - c.b()) < 1e-5f) {
                return true;
            }
        }
        return false;
    }

    @Test
    void aScopedSubtreeIsDrawnInItsThemeAndItsSiblingInTheTrees() {
        RetainedNode root = box(0, 0, 400, 200, Role.NONE);
        RetainedNode scoped = adopt(root, box(0, 0, 200, 200, Role.NONE));
        UnaryOperator<Theme> light = t -> Theme.LIGHT;
        scoped.set(PropKey.THEME, light);
        adopt(scoped, box(10, 10, 50, 50, Role.ACTION));
        adopt(root, box(210, 10, 50, 50, Role.CHROME));   // after the scope: the walk must have put DARK back

        Canvas canvas = Canvases.core(400, 200);
        TreeRenderer.emit(root, canvas, TextFaces.standard(), Theme.DARK, FocusState.NONE, LayoutContext.of(400f, 200f));
        assertTrue(drawn(canvas, Theme.LIGHT.color(Role.ACTION)), "the scoped box is the light look's");
        assertTrue(!drawn(canvas, Theme.DARK.color(Role.ACTION)), "and not the dark one's");
        assertTrue(drawn(canvas, Theme.DARK.color(Role.CHROME)), "its sibling after it is the tree's again");
        assertTrue(!drawn(canvas, Theme.LIGHT.color(Role.CHROME)));
    }
}
