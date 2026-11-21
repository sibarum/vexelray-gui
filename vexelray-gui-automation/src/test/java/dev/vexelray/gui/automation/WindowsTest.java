package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.WindowControls;
import dev.vexelray.gui.core.app.WindowView;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One socket drives an application, not a window (docs/plans/todo.md §6.9).
 *
 * <p>Two windows that both have a landmark called {@code home}, because that is the case an address exists for: the
 * name alone does not say which, and {@code viewport/home} does. What is pinned is that a command naming its window
 * reaches that window's tree and no other, that the verbs without a target reach the chosen window — tree and shot
 * both — and that a window reopened under the same tree is photographed through its new controls, not its old ones.
 */
class WindowsTest {

    private static final float W = 800f;
    private static final float H = 600f;

    private static final TextMeasurer NO_TEXT = new TextMeasurer() {
        @Override
        public float intrinsic(RetainedNode node, Axis axis, float px) {
            return 0f;
        }

        @Override
        public int offsetAt(String text, float localX, float px) {
            return 0;
        }

        @Override
        public float[] caretAdvances(String text, float px) {
            return new float[text == null ? 1 : text.length() + 1];
        }
    };

    /** A window whose photograph is a file saying which window took it. */
    private record Camera(String who) implements WindowControls {
        @Override
        public void minimize() {
        }

        @Override
        public void toggleMaximize() {
        }

        @Override
        public boolean maximized() {
            return false;
        }

        @Override
        public void close() {
        }

        @Override
        public void capture(String path) {
            try {
                Files.writeString(Path.of(path), who);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public int width() {
            return (int) W;
        }

        @Override
        public int height() {
            return (int) H;
        }
    }

    /** A tree registered under {@code key}, as {@code GuiApp} registers it, with one button landmarked home. */
    private static Gui window(String key, String label, AtomicInteger clicks) {
        Gui gui = new Gui(sibarum.atchung.Atchung.create()).windowKey(key);
        Node home = gui.box().role("button").size(Length.dp(100), Length.dp(40)).children(gui.text(label));
        gui.landmark("home", home);
        Seams.of(gui).onClick(home, clicks::incrementAndGet);
        gui.root().children(home);
        Seams.of(gui).frame(W, H, NO_TEXT);
        return gui;
    }

    /**
     * A window a modal dialog blocks is disabled by the OS, and input injected beneath the window manager used to land in
     * it anyway and answer ok: a click no person can make (otter.md §3.7 rule 1). Acting on it is refused; reading it is
     * not, since a person can see a window behind a dialog.
     */
    @Test
    void aWindowBlockedByAModalDialogRefusesInputAndStillReads() {
        AtomicInteger mainClicks = new AtomicInteger();
        AtomicInteger dialogClicks = new AtomicInteger();
        try (Gui main = window("main", "Main home", mainClicks);
             Gui dialog = window("rename", "Discard", dialogClicks)) {
            WindowView dialogView = new WindowView("rename", dialog, WindowControls.NONE, false);
            Windows windows = new Windows(() -> List.of(
                    new WindowView("main", main, WindowControls.NONE, true).under(dialogView),
                    dialogView.under(dialogView)));

            String refused = windows.command("click home");
            assertTrue(refused.startsWith("err window \"main\" is blocked by the modal window \"rename\""), refused);
            Seams.of(main).frame(W, H, NO_TEXT);
            assertEquals(0, mainClicks.get(), "nothing of the click reached the blocked window");
            assertTrue(windows.command("tree").contains("\"Main home\""), "reading it still works");
            String list = windows.command("windows");
            assertTrue(list.contains(" blocked-by=rename") && list.contains(" modal"), list);

            assertTrue(windows.command("click rename/home").startsWith("ok"), "the dialog itself takes input");
            Seams.of(dialog).frame(W, H, NO_TEXT);
            assertEquals(1, dialogClicks.get());
        }
    }

    /**
     * A selector is matched in every open window and the exactly-one rule holds across them (otter.md §3.7 rules 2 and
     * 3): a node in one window is acted on there without a {@code window} command, a name in two is an ambiguity that
     * says which window each is in, and {@code in window "..."} narrows to one.
     */
    @Test
    void aSelectorFindsItsWindowAndIsAmbiguousAcrossTwo() {
        AtomicInteger mainClicks = new AtomicInteger();
        AtomicInteger viewClicks = new AtomicInteger();
        try (Gui main = window("main", "Main home", mainClicks);
             Gui view = window("viewport", "Viewport home", viewClicks)) {
            Windows windows = new Windows(() -> List.of(
                    new WindowView("main", main, WindowControls.NONE, true),
                    new WindowView("viewport", view, WindowControls.NONE, false)));

            assertTrue(windows.command("click button \"Viewport home\"").startsWith("ok"));
            Seams.of(view).frame(W, H, NO_TEXT);
            assertEquals(1, viewClicks.get(), "found in the viewport, and clicked there");
            assertEquals("ok main", windows.command("window"), "and the session's choice did not move");

            String both = windows.command("click @home");
            assertTrue(both.startsWith("err 2 nodes in 2 windows match @home:"), both);
            assertTrue(both.contains("in window \"viewport\"    try: @home in window \"viewport\""), both);

            assertTrue(windows.command("click @home in window \"viewport\"").startsWith("ok"));
            Seams.of(view).frame(W, H, NO_TEXT);
            assertEquals(2, viewClicks.get());
            assertTrue(windows.command("look window \"viewport\" cols 40").startsWith("ok look"),
                    windows.command("look window \"viewport\" cols 40"));
            assertTrue(windows.command("get button ~\"home\" in window \"nowhere\"").startsWith("err no window"));
            assertTrue(windows.command("await button \"Viewport home\" exists").startsWith("ok #"));
            assertEquals("ok absent", windows.command("await button \"Nobody\" absent"));
            assertEquals(0, mainClicks.get());
        }
    }

    @Test
    void oneSocketTreesShootsAndClicksInANamedSecondWindow(@TempDir Path dir) throws IOException {
        AtomicInteger mainClicks = new AtomicInteger();
        AtomicInteger viewClicks = new AtomicInteger();
        try (Gui main = window("main", "Main home", mainClicks);
             Gui view = window("viewport", "Viewport home", viewClicks)) {
            Windows windows = new Windows(() -> List.of(
                    new WindowView("main", main, new Camera("main"), true),
                    new WindowView("viewport", view, new Camera("viewport"), false)));

            // The address carries the window: the click lands in the viewport, though the main window is chosen.
            assertTrue(windows.command("click viewport/home").startsWith("ok"));
            Seams.of(view).frame(W, H, NO_TEXT);
            Seams.of(main).frame(W, H, NO_TEXT);
            assertEquals(1, viewClicks.get(), "the click went to the window the address names");
            assertEquals(0, mainClicks.get(), "and not to the chosen window's landmark of the same name");
            assertEquals("ok main", windows.command("window"), "a command naming its window does not move the choice");

            // The verbs with no target go to the chosen window.
            assertEquals("ok viewport", windows.command("window viewport"));
            String tree = windows.command("tree");
            assertTrue(tree.contains("\"Viewport home\"") && !tree.contains("\"Main home\""), tree);
            Path shot = dir.resolve("shot.png");
            assertTrue(windows.command("shot " + shot).startsWith("ok"));
            assertEquals("viewport", Files.readString(shot), "shot photographs the chosen window");

            // And a bare landmark means the chosen window's.
            assertTrue(windows.command("click home").startsWith("ok"));
            Seams.of(view).frame(W, H, NO_TEXT);
            assertEquals(2, viewClicks.get());
            assertEquals(0, mainClicks.get());
        }
    }

    @Test
    void aWindowReopenedUnderTheSameTreeIsPhotographedThroughItsNewControls(@TempDir Path dir) throws IOException {
        try (Gui main = window("main", "Main home", new AtomicInteger());
             Gui view = window("viewport", "Viewport home", new AtomicInteger())) {
            List<WindowView> open = new CopyOnWriteArrayList<>(List.of(
                    new WindowView("main", main, new Camera("main"), true),
                    new WindowView("viewport", view, new Camera("first"), false)));
            Windows windows = new Windows(() -> List.copyOf(open));
            windows.command("window viewport");
            Path shot = dir.resolve("shot.png");
            assertTrue(windows.command("shot " + shot).startsWith("ok"));
            assertEquals("first", Files.readString(shot));

            // Closed and reopened between two commands: the same tree, a fresh set of controls. The driver made for
            // the tree is kept, and has to ask again rather than hold the set it was first handed.
            open.set(1, new WindowView("viewport", view, new Camera("reopened"), false));
            assertTrue(windows.command("shot " + shot).startsWith("ok"));
            assertEquals("reopened", Files.readString(shot));
        }
    }

    @Test
    void aGestureCannotStartInOneWindowAndEndInAnother() {
        try (Gui main = window("main", "Main home", new AtomicInteger());
             Gui view = window("viewport", "Viewport home", new AtomicInteger())) {
            Windows windows = new Windows(() -> List.of(
                    new WindowView("main", main, WindowControls.NONE, true),
                    new WindowView("viewport", view, WindowControls.NONE, false)));
            String out = windows.command("drag main/home viewport/home");
            assertTrue(out.startsWith("err") && out.contains("another"), out);
        }
    }

    @Test
    void aWindowVerbWaitsForTheFirstWindowButNotForOneThatClosed() throws Exception {
        try (Gui main = window("main", "Main home", new AtomicInteger())) {
            List<WindowView> open = new CopyOnWriteArrayList<>();
            Windows windows = new Windows(() -> List.copyOf(open));
            // The socket is up before the window, as it is in every application: the port line comes first.
            Thread opener = new Thread(() -> {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    return;
                }
                open.add(new WindowView("main", main, WindowControls.NONE, true));
            });
            opener.start();
            String first = windows.session().command("windows");
            opener.join();
            assertTrue(first.startsWith("ok 1"), first);

            // Once a window has been seen, none open is the application's answer, given at once.
            open.clear();
            long started = System.nanoTime();
            String none = windows.session().command("windows");
            assertTrue(none.startsWith("err"), none);
            assertTrue(System.nanoTime() - started < Windows.FIRST_WINDOW_TIMEOUT_MS * 1_000_000L / 10, "waited");
        }
    }

    @Test
    void aDriverRefusesAnAddressInAnotherWindowRatherThanLookingItUpHere() {
        AtomicInteger clicks = new AtomicInteger();
        try (Gui main = window("main", "Main home", clicks)) {
            String out = new Automation(main).command("click viewport/home");
            assertTrue(out.startsWith("err") && out.contains("'viewport'"), out);
            Seams.of(main).frame(W, H, NO_TEXT);
            assertEquals(0, clicks.get(), "the same landmark here is not the one the address meant");
            assertFalse(new Automation(main).command("click main/home").startsWith("err"),
                    "its own window's name is just a longer way to say the landmark");
        }
    }
}
