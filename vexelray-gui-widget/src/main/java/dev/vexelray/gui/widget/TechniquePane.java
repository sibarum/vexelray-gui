package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.TechniqueView;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;

/**
 * A box that shows what a {@link TechniqueView}'s techniques draw (vexelray-gui's docs/plans/device-feed.md C): a 3D
 * viewport, a simulation drawn where it is. It fills the room it is given and tells the view its size in pixels each
 * time layout changes it ({@code Seams.onResize}), so the host draws at exactly the box's size, and a pane that has not
 * been laid out yet draws nothing rather than a picture of the wrong size.
 *
 * <p>Nothing else: the view's techniques, its bindings and its numbers are the application's (made with the view; the
 * numbers set by its {@code @Draw} through {@code Drawn.param}), and closing the view is its owner's once the pane is
 * out of the tree. Built on the GUI thread, as every widget is.
 */
public final class TechniquePane {

    private final Node box;
    private final TechniqueView view;

    /** A pane showing {@code view}, filling its parent's width and growing into the height it is given. */
    public TechniquePane(Gui gui, TechniqueView view) {
        this.view = view;
        this.box = gui.box().width(Length.FILL).height(Length.grow(1f)).image(view);
        Seams.of(gui).onResize(box, layout -> view.size(Math.round(layout.rect().w()), Math.round(layout.rect().h())));
    }

    public Node node() {
        return box;
    }

    public TechniqueView view() {
        return view;
    }
}
