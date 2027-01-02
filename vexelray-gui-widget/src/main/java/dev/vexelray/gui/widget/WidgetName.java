package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.spi.Seams;

/**
 * What a widget is called on the bus: a name unique in its tree, chosen by whoever builds the view ("path", "save"),
 * and the {@link Gui#address address} that qualifies it by the tree, which every message the widget publishes
 * carries. Until it is given one a widget is called {@code <kind>-<node id>}, which is unique in its tree and means
 * nothing to anyone, so a view that hears a widget names it.
 *
 * <p>The vexelray-framework's {@code docs/threading.md}, T3.8: what a widget does is published as a message, addressed
 * by the widget.
 */
final class WidgetName {

    private final Gui gui;
    private volatile String name;
    /** What the widget never says, or null for nothing to tell; see {@link #neverSays}. */
    private volatile java.util.Map<Class<?>, String> silent;

    WidgetName(Gui gui, String kind, Node node) {
        this.gui = gui;
        this.name = kind + "-" + node.id();
    }

    /** The name in the tree. */
    String name() {
        return name;
    }

    /** Call the widget {@code name}. */
    void name(String name) {
        java.util.Objects.requireNonNull(name, "name");
        if (name.isEmpty()) {
            throw new IllegalArgumentException("a widget's name is not empty");
        }
        this.name = name;
        Seams.of(gui).named(name);
        tell();
    }

    /** What the widget never says as it now is, and why ({@link Seams#neverSays(String, java.util.Map)}). */
    void neverSays(java.util.Map<Class<?>, String> why) {
        this.silent = why;
        tell();
    }

    private void tell() {
        java.util.Map<Class<?>, String> why = silent;
        if (why != null) {
            Seams.of(gui).neverSays(name, why);
        }
    }

    /** {@code "<tree>.<name>"}: what the widget's messages carry. */
    String address() {
        return gui.address(name);
    }
}
