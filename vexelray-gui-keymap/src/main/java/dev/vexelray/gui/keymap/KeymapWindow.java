package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.WindowInstrument;
import dev.vexelray.gui.core.app.AppWindow;
import dev.vexelray.gui.core.app.GuiApp;
import dev.vexelray.gui.core.app.WindowSpec;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.widget.Button;
import dev.vexelray.gui.widget.TitleBar;
import dev.vexelray.gui.widget.ZoomKeys;
import dev.vexelray.os.Decorations;
import dev.vexelray.os.WindowConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The {@link KeymapEditor} in a window of its own, and the title-bar button that opens it — the opt-in way to
 * offer rebinding without finding a place for it in the application's UI:
 *
 * {@snippet :
 * titleBar.instruments(List.of(SaveScreenshot.instrument(), KeymapWindow.instrument(app, gui, keymap)));
 * }
 *
 * <p>One window, however often it is asked for: a second click raises the one that is open ({@link AppWindow}).
 * It wears the main window's theme, following it when it changes, and client-drawn chrome; and its tree outlives it,
 * so a filter typed and the window closed is still there when it comes back. Its bar has no mark and no app menu: an
 * application that has those builds the window itself round a {@link KeymapEditor}, as vexelray-framework does.
 * Each opening is a visit: the editor's Cancel puts back what the bindings were when the window opened, and
 * closes it.
 */
public final class KeymapWindow {

    /** The name the window is registered under, so an application can reach it as {@code app.window("keymap")}. */
    public static final String KEY = "keymap";

    private static final String TITLE = "Key bindings";

    private KeymapWindow() {
    }

    /**
     * The key-bindings button for a title bar: opens (or raises) the editor for {@code keymap}, themed like
     * {@code main}. Built lazily, so a button nobody clicks costs a closure.
     */
    public static WindowInstrument instrument(GuiApp app, Gui main, Keymap keymap) {
        return WindowInstrument.keymap("Key bindings…", controls -> window(app, main, keymap).show())
                .icon(dev.vexelray.gui.icons.Icon.KEYBOARD);
    }

    /** {@link WindowInstrument#standard()} with the key-bindings button after the screenshot. */
    public static List<WindowInstrument> withStandard(GuiApp app, Gui main, Keymap keymap) {
        List<WindowInstrument> tools = new ArrayList<>(WindowInstrument.standard());
        tools.add(instrument(app, main, keymap));
        return List.copyOf(tools);
    }

    /** The editor's window, registered on first use — {@code show()} it from a menu item or a shortcut of its own. */
    public static AppWindow window(GuiApp app, Gui main, Keymap keymap) {
        return app.window(KEY, () -> {
            Gui g = new Gui();
            // The main tree's theme, and every theme it is given after this: a light/dark choice made while the window
            // is open reaches it, and fades with it. Heard in the main tree's frame; the swap lands in this tree's next.
            g.theme(main.theme());
            Seams.of(main).onTheme(() -> g.theme(main.theme()));
            // Readable at the zoom the person chose for the window they opened it from, and zoomable on its own.
            float zoom = ZoomKeys.follow(g, main);
            TitleBar bar = new TitleBar(g, WindowControls.NONE, TITLE);
            // Cancel undoes what was changed since this window opened, and closes it. Only this window's presses are
            // heard: closed, it runs no frame to take in the application's, and they would pile up and overflow.
            KeymapEditor editor = new KeymapEditor(g, keymap);
            String cancel = editor.cancelAddress();
            g.mailbox(Button.PRESSED, pressed -> {
                if (cancel.equals(pressed.address())) {
                    app.window(KEY).ifPresent(AppWindow::close);
                }
            }, 16, Set.of(g.name()));
            // The bar is a child of the root and the padding is the editor's own, below it: a bar inset from the
            // window edge is a bar with a gap the window manager still treats as caption.
            Node body = g.column().width(Length.FILL).height(Length.FILL).children(editor.node());
            g.root().background(Role.PAGE).children(bar.node(), body);
            return bar.commands(WindowSpec.of(
                    WindowConfig.of(TITLE, Math.round(680 * zoom), Math.round(520 * zoom))
                            .decorations(Decorations.CLIENT), g)
                    .onCreated(w -> editor.checkpoint()));
        });
    }
}
