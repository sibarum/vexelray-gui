package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowEdge;
import dev.vexelray.gui.core.input.InteractionState;
import dev.vexelray.gui.core.layout.Dock;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.draw.Ink;
import dev.vexelray.gui.draw.Picture;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * The controls a window is resized with, drawn where they are: a frame down the sides and along the bottom, and a mark
 * in the bottom-right corner. Each lights in the accent while the pointer is on it and for the whole of a resize
 * (docs/plans/window-grips.md).
 *
 * <p><b>What is drawn is what can be grabbed.</b> A window with grips is resized from them and from nowhere else, so
 * there is no invisible band to find, and content beside a grip keeps every one of its clicks. The top is the title
 * bar's: the window is moved from there.
 *
 * <p><b>Nothing moves on hover.</b> The frame's space is reserved, docked to the window like the title bar, so the
 * content is laid out inside it with nothing for the application to do. Only colours change, and the tree's own
 * {@code paintMotion} fades them.
 *
 * <p><b>A window that fills the screen has none.</b> Maximized or full screen, there is no edge to drag, so the grips
 * are hidden and the content has the space back: a scrollbar at the right is then at the screen's edge, where it is
 * easiest to hit. That is read through the tree's {@link TitleBar}, which has the window's controls.
 *
 * <p>Add them after the root's own children, with {@link #install}: they are children of the root, so a later
 * {@code root().children(...)} takes them out, and the window goes back to the platform's band.
 */
public final class WindowGrips {

    /** Which grips a window has. */
    public enum Style {
        /** The frame on the left, right and bottom, its two corners, and the mark in the bottom-right one. */
        FRAME(true, true),
        /** The mark in the bottom-right corner alone. Reserves nothing: it lies over the corner of the content. */
        CORNER(false, true),
        /** None: the platform's own invisible band along every edge. */
        SYSTEM(false, false);

        private final boolean frame;
        private final boolean mark;

        Style(boolean frame, boolean mark) {
            this.frame = frame;
            this.mark = mark;
        }
    }

    /** How thick the frame is, all of it the target. In dp, as the window's other controls are: it does not zoom. */
    private static final Length BAND = Length.dp(6);
    /** How far along each side a corner reaches: far enough to land on without aiming at the very corner. */
    private static final Length REACH = Length.dp(24);
    /** The corner mark's box, measured from the window's corner. */
    private static final Length MARK = Length.dp(20);
    private static final Length FAR = Length.percent(100);

    private static final Map<Gui, WeakReference<WindowGrips>> GRIPS = Collections.synchronizedMap(new WeakHashMap<>());

    private final Gui gui;
    private final Style style;
    private final List<Grip> grips = new ArrayList<>();
    private final List<Node> nodes = new ArrayList<>();

    private WindowGrips(Gui gui, Style style) {
        this.gui = gui;
        this.style = style;
    }

    /**
     * Give {@code gui}'s window grips in {@code style}, over the children its root has now. Once per tree, after its
     * {@link TitleBar} is built: the frame's sides start below the bar.
     */
    public static WindowGrips install(Gui gui, Style style) {
        WindowGrips made = new WindowGrips(gui, style);
        if (GRIPS.putIfAbsent(gui, new WeakReference<>(made)) != null) {
            throw new IllegalStateException("this window already has grips: WindowGrips.install is once per Gui");
        }
        made.build();
        return made;
    }

    /** Give {@code gui}'s window the grips {@code host}'s has, if it has any. */
    static void like(Gui host, Gui gui) {
        WeakReference<WindowGrips> ref = GRIPS.get(host);
        WindowGrips worn = ref == null ? null : ref.get();
        if (worn != null) {
            install(gui, worn.style);
        }
    }

    /** What {@code edge}'s grip is called in the tree: {@code grip-bottom-right}. */
    public static String landmark(WindowEdge edge) {
        return "grip-" + edge.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** Which grips these are. */
    public Style style() {
        return style;
    }

    private void build() {
        if (style == Style.SYSTEM) {
            return;
        }
        TitleBar bar = TitleBar.of(gui);
        if (style.frame) {
            Length top = bar == null ? Length.ZERO : TitleBar.BAR_H;
            Length side = FAR.less(top);
            new Grip(WindowEdge.LEFT).band(Length.ZERO, top, BAND, side, Dock.LEFT);
            new Grip(WindowEdge.RIGHT).band(FAR, top, BAND, side, Dock.RIGHT);
            new Grip(WindowEdge.BOTTOM).band(Length.ZERO, FAR, Length.FILL, BAND, Dock.BOTTOM);
            // The corners over the ends of the sides, an arm along each, so the content's own corner is left alone.
            new Grip(WindowEdge.BOTTOM_LEFT)
                    .band(Length.ZERO, FAR, BAND, REACH, null)
                    .band(Length.ZERO, FAR, REACH, BAND, null);
        }
        if (style.mark) {
            Grip corner = new Grip(WindowEdge.BOTTOM_RIGHT);
            if (style.frame) {
                corner.band(FAR, FAR, BAND, REACH, null).band(FAR, FAR, REACH, BAND, null);
            }
            corner.mark();
        }
        for (Node n : nodes) {
            gui.root().append(n);
        }
        // Lit by the window's own word while it is being sized: the pointer is the window manager's until it ends.
        Seams.of(gui).resizing().onCommit(v -> {
            WindowEdge edge = v.value().orElse(null);
            for (Grip g : grips) {
                g.sizing(g.edge == edge);
            }
        });
        if (bar != null) {
            // Every way of filling the screen changes the viewport, whoever asked for it (as TitleBar's own glyph).
            Seams.of(gui).viewport().onCommit(v -> sync(bar));
            bar.onControls(() -> sync(bar));
            sync(bar);
        }
    }

    private void sync(TitleBar bar) {
        boolean shown = !bar.fillsTheScreen();
        for (Node n : nodes) {
            n.visible(shown);
        }
    }

    /** One edge or corner: the nodes that are its target, lit together. */
    private final class Grip {
        final WindowEdge edge;
        private final List<Node> bands = new ArrayList<>();
        /** Guarded by {@code this}: the bands the pointer is on, and whether the window is being sized from here. */
        private final Set<Node> under = new HashSet<>();
        private boolean sizing;
        /** The corner mark at rest and lit, one shown at a time and faded between; null for a grip without one. */
        private Node resting;
        private Node glowing;

        Grip(WindowEdge edge) {
            this.edge = edge;
            grips.add(this);
        }

        /** A strip of the frame, against the far edge when its offset is {@link #FAR}. */
        Grip band(Length x, Length y, Length w, Length h, Dock dock) {
            Node n = target(x, y, w, h).background(Role.LINE);
            if (dock != null) {
                n.dock(dock);
            }
            bands.add(n);
            return this;
        }

        /** Three diagonal strokes in the corner, the mark a resizable window has always had. */
        void mark() {
            Node box = target(FAR, FAR, MARK, MARK);
            resting = stroke(1f);
            glowing = stroke(0f);
            box.children(resting, glowing);
            Seams.of(gui).onResize(box, laid -> {
                resting.picture(strokes(laid.rect(), Role.DIM));
                glowing.picture(strokes(laid.rect(), bands.isEmpty() ? Role.ACCENT : Role.INK));
            });
        }

        private Node stroke(float opacity) {
            return gui.box().floatAt(Length.ZERO, Length.ZERO).width(Length.FILL).height(Length.FILL)
                    .hitInert(true).scroll(false, false).opacity(opacity);
        }

        private Node target(Length x, Length y, Length w, Length h) {
            Node n = gui.box().role("windowgrip").width(w).height(h).floatAt(x, y)
                    .scroll(false, false).windowRegion(edge);
            gui.cursor(n, edge.cursor());
            if (bands.isEmpty()) {
                gui.landmark(landmark(edge), n);
            }
            Seams.of(gui).onState(n, s -> {
                synchronized (this) {
                    if (s == InteractionState.NORMAL) {
                        under.remove(n);
                    } else {
                        under.add(n);
                    }
                }
                paint();
            });
            nodes.add(n);
            return n;
        }

        void sizing(boolean now) {
            synchronized (this) {
                if (sizing == now) {
                    return;
                }
                sizing = now;
            }
            paint();
        }

        private synchronized void paint() {
            boolean lit = sizing || !under.isEmpty();
            for (Node b : bands) {
                b.background(lit ? Role.ACCENT : Role.LINE);
            }
            if (resting != null) {
                resting.opacity(lit ? 0f : 1f);
                glowing.opacity(lit ? 1f : 0f);
            }
        }
    }

    private static Picture strokes(Rect box, Ink ink) {
        double w = box.w();
        double h = box.h();
        double u = w / 20.0;
        double inset = 3 * u;
        List<Picture.Mark> lines = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            double reach = 4.5 * i * u;
            lines.add(new Picture.Line(w - inset - reach, h - inset, w - inset, h - inset - reach, 1.4 * u, ink, null));
        }
        return Picture.of(lines.toArray(new Picture.Mark[0]));
    }
}
