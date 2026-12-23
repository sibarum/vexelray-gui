package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.WindowEdge;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The drawn resize controls (docs/plans/window-grips.md): where they are, when they are lit, and when they go. */
class WindowGripsTest {

    private static final float BAR = 32f;
    private static final float BAND = 6f;

    /** Controls whose window is maximized when the test says so. */
    private static final class Screen implements WindowControls {
        boolean maximized;

        @Override
        public void minimize() {
        }

        @Override
        public void toggleMaximize() {
        }

        @Override
        public boolean maximized() {
            return maximized;
        }

        @Override
        public void close() {
        }

        @Override
        public void capture(String path) {
        }
    }

    private static Node mount(HeadlessGui h, WindowControls controls, WindowGrips.Style style) {
        TitleBar bar = new TitleBar(h.gui, controls, "Test");
        Node body = h.gui.box().width(Length.FILL).height(Length.FILL);
        h.gui.root().children(bar.node(), body);
        WindowGrips.install(h.gui, style);
        h.frames(3);
        return body;
    }

    private static List<RetainedNode> grips(HeadlessGui h, WindowEdge edge) {
        List<RetainedNode> out = new ArrayList<>();
        for (RetainedNode n : h.retained(h.gui.root()).children) {
            if (n.windowEdge() == edge && n.visible()) {
                out.add(n);
            }
        }
        return out;
    }

    private static boolean lit(HeadlessGui h, WindowEdge edge) {
        return grips(h, edge).getFirst().background() == Role.ACCENT;
    }

    @Test
    void theContentIsLaidOutInsideTheFrame() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rect r = mount(h, WindowControls.NONE, WindowGrips.Style.FRAME).layout().rect();
            assertEquals(new Rect(BAND, BAR, 800f - 2 * BAND, 600f - BAR - BAND), r);
        }
    }

    @Test
    void theFrameLeavesTheTitleBarAlone() {
        try (HeadlessGui h = new HeadlessGui()) {
            mount(h, WindowControls.NONE, WindowGrips.Style.FRAME);
            Set<WindowEdge> found = EnumSet.noneOf(WindowEdge.class);
            for (WindowEdge edge : WindowEdge.values()) {
                for (RetainedNode n : grips(h, edge)) {
                    found.add(edge);
                    assertTrue(n.y >= BAR, edge + " starts below the bar: " + n.y);
                    assertTrue(n.x + n.w <= 800f && n.y + n.h <= 600f, edge + " is inside the window");
                }
            }
            assertEquals(EnumSet.of(WindowEdge.LEFT, WindowEdge.RIGHT, WindowEdge.BOTTOM, WindowEdge.BOTTOM_LEFT,
                    WindowEdge.BOTTOM_RIGHT), found);
        }
    }

    @Test
    void onlyTheGripUnderThePointerIsLit() {
        try (HeadlessGui h = new HeadlessGui()) {
            Node body = mount(h, WindowControls.NONE, WindowGrips.Style.FRAME);
            Rect before = body.layout().rect();
            assertFalse(lit(h, WindowEdge.LEFT));
            h.hover(2f, 300f).frame();
            assertTrue(lit(h, WindowEdge.LEFT));
            assertFalse(lit(h, WindowEdge.RIGHT));
            assertEquals(before, body.layout().rect(), "nothing moves for a hover");
            h.hover(400f, 300f).frame();
            assertFalse(lit(h, WindowEdge.LEFT));
        }
    }

    @Test
    void aCornerIsLitAsOneFromEitherArm() {
        try (HeadlessGui h = new HeadlessGui()) {
            mount(h, WindowControls.NONE, WindowGrips.Style.FRAME);
            h.hover(2f, 580f).frame();
            for (RetainedNode arm : grips(h, WindowEdge.BOTTOM_LEFT)) {
                assertEquals(Role.ACCENT, arm.background());
            }
            assertFalse(lit(h, WindowEdge.LEFT), "the side under the corner's arm is not what would be dragged");
        }
    }

    @Test
    void aGripStaysLitForTheWholeResizeWhereverThePointerIs() {
        try (HeadlessGui h = new HeadlessGui()) {
            mount(h, WindowControls.NONE, WindowGrips.Style.FRAME);
            Seams.of(h.gui).resizing(WindowEdge.RIGHT);
            h.frames(2);
            assertTrue(lit(h, WindowEdge.RIGHT));
            h.hover(400f, 300f).frame();
            assertTrue(lit(h, WindowEdge.RIGHT));
            Seams.of(h.gui).resizing(null);
            h.frames(2);
            assertFalse(lit(h, WindowEdge.RIGHT));
        }
    }

    @Test
    void aMaximizedWindowHasNoGripsAndTheContentHasTheirSpace() {
        try (HeadlessGui h = new HeadlessGui()) {
            Screen screen = new Screen();
            TitleBar bar = new TitleBar(h.gui, WindowControls.NONE, "Test");
            Node body = h.gui.box().width(Length.FILL).height(Length.FILL);
            h.gui.root().children(bar.node(), body);
            WindowGrips.install(h.gui, WindowGrips.Style.FRAME);
            h.frames(2);
            screen.maximized = true;
            bar.controls(screen);   // bound after the grips are built, as every real window is
            h.frames(2);
            assertTrue(grips(h, WindowEdge.LEFT).isEmpty());
            assertEquals(800f, body.layout().rect().w());
            screen.maximized = false;
            bar.controls(screen);
            h.frames(2);
            assertNotEquals(0, grips(h, WindowEdge.LEFT).size());
        }
    }

    @Test
    void theCornerAloneReservesNothing() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rect r = mount(h, WindowControls.NONE, WindowGrips.Style.CORNER).layout().rect();
            assertEquals(800f, r.w());
            assertEquals(1, grips(h, WindowEdge.BOTTOM_RIGHT).size());
            assertTrue(grips(h, WindowEdge.LEFT).isEmpty());
        }
    }

    @Test
    void aWindowHasOneSetOfGrips() {
        try (HeadlessGui h = new HeadlessGui()) {
            WindowGrips.install(h.gui, WindowGrips.Style.FRAME);
            assertThrows(IllegalStateException.class, () -> WindowGrips.install(h.gui, WindowGrips.Style.CORNER));
        }
    }
}
