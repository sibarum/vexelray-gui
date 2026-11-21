package dev.vexelray.gui.core.app;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.WindowControls;

/**
 * One open window as an outside observer sees it: what it is called, the tree in it, and the controls that
 * command it. What an instrument reaches a window through — {@code GuiApp.windows()} — without being handed the
 * loop's own bookkeeping, which lives on the main thread and is not safe to read from anywhere else.
 *
 * <p>A value, and a snapshot: the window it names may have closed since it was listed. An observer that holds one
 * across frames asks {@code windows()} again rather than trusting it.
 *
 * @param name     the key the window is registered under, or its title when it was never named. Not guaranteed
 *                 unique: two anonymous popups with one title share one
 * @param gui      the tree shown in it — each window has its own, and its own bus
 * @param controls the commands that act on this window, capture and resize included
 * @param main     whether this is the application's main window
 * @param blockedBy the name of the modal window that blocks this one ({@code GuiApp.modalWindow}), or {@code null}
 *                 when nothing does. A blocked window is disabled by the OS and takes no input, so an instrument
 *                 that injects input beneath the window manager has to ask, or it does what a person cannot
 *                 (docs/plans/otter.md §3.7). The modal window itself is not blocked, and says {@link #modal}
 * @param modal    whether this is the window every other one is blocked by
 */
public record WindowView(String name, Gui gui, WindowControls controls, boolean main, String blockedBy,
                         boolean modal) {

    /** A window with nothing modal about it. */
    public WindowView(String name, Gui gui, WindowControls controls, boolean main) {
        this(name, gui, controls, main, null, false);
    }

    /** Whether a modal window blocks this one. */
    public boolean blocked() {
        return blockedBy != null;
    }

    /** This view as it stands while {@code modal} is up: blocked by it, or the modal window itself. */
    public WindowView under(WindowView modal) {
        if (modal == null) {
            return this;
        }
        return modal.gui() == gui ? new WindowView(name, gui, controls, main, null, true)
                : new WindowView(name, gui, controls, main, modal.name(), false);
    }
}
