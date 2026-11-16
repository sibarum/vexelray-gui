package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.nav.Address;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.tactroller.api.InputEvent;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * The dialogs' tree on the application's bus (vexelray-framework's {@code docs/threading.md}, T4.6, as
 * {@code SharedBusTest} holds it for any two trees): it applies only its own edits, leaks none into the
 * application's tree, and while no dialog is up — when its tree runs no frames — nothing collects for it.
 *
 * <p>The last is the failure that once kept the dialogs on a bus of their own. When a tree's topics were static, a
 * second tree on the application's bus received every edit the application made into a mailbox nothing drained
 * between two questions, and that mailbox was bounded and blocked, so the application's own setters eventually
 * stopped. Topics named by the tree closed that for edits and input; navigation, the one topic every tree shares,
 * was the same mailbox until it was judged where it is published. So this publishes more than any of those
 * mailboxes holds while the dialogs' tree is never framed, and fails by timing out if anything is still collecting.
 */
class ModalsSharedBusTest {

    private static final float W = 400f;
    private static final float H = 300f;

    /** More than the largest bounded mailbox a tree has (its edits and its navigations, 1 << 16). */
    private static final int FLOOD = (1 << 16) + 1_000;

    static {
        // An overflowing FAIL mailbox throws here instead of halting the surefire JVM (see HeadlessGui).
        Atchung.onFatal(sibarum.atchung.Fatal.THROW);
    }

    private static float noText(RetainedNode n, Axis axis, float px) {
        return 0f;
    }

    private static RetainedNode frame(Gui gui) {
        return Seams.of(gui).frame(W, H, ModalsSharedBusTest::noText);
    }

    @Test
    void theDialogsTreeAndTheApplicationsApplyOnlyTheirOwnEdits() {
        Atchung bus = Atchung.create();
        try (Gui main = new Gui(bus, "main");
             Modals modals = new Modals(null, bus, "dialogs", dialog -> { })) {
            int dialogs = frame(modals.tree()).children.size();

            main.root().children(main.box(), main.box());

            assertEquals(2, frame(main).children.size(), "the application's tree has what it was given, and none "
                    + "of the dialogs' title bar and body, built on the same bus");
            assertEquals(dialogs, frame(modals.tree()).children.size(),
                    "and the dialogs' tree none of the application's boxes");
        }
    }

    @Test
    void nothingCollectsForTheDialogsWhileNoneIsUp() {
        Atchung bus = Atchung.create();
        try (Gui main = new Gui(bus, "main");
             Modals modals = new Modals(null, bus, "dialogs", dialog -> { })) {
            // Built and framed once; from here on the dialogs' tree runs no frames, as between two questions.
            int dialogs = frame(modals.tree()).children.size();

            assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
                // The application's own edits, drained by its own frames: each a new node, so none folds into another.
                Node row = main.row().width(Length.FILL).height(Length.FILL);
                main.root().children(row);
                for (int i = 0; i < FLOOD; i++) {
                    Node box = main.box();
                    row.append(box);
                    box.remove();
                    if (i % 1_000 == 0) {
                        frame(main);
                    }
                }
                // Its input, which its own window would publish.
                for (int i = 0; i < FLOOD; i++) {
                    main.bus().publish(main.input(), new InputEvent.PointerMoved(i % 400, i % 300, 1, 0, 0L));
                    if (i % 1_000 == 0) {
                        frame(main);
                    }
                }
                // And navigation, which every tree on the bus hears: to the application's window, to a window named
                // nowhere, and to whichever window has the landmark.
                for (int i = 0; i < FLOOD; i++) {
                    bus.publish(Address.NAVIGATE, Address.of("main", "nowhere"));
                    bus.publish(Address.NAVIGATE, Address.of("settings", "theme"));
                    bus.publish(Address.NAVIGATE, Address.of("anything"));
                }
                frame(main);
            }, "a publisher blocked: something collected for the dialogs' tree while it ran no frames");

            assertEquals(dialogs, frame(modals.tree()).children.size(),
                    "the dialogs' tree, framed again, is as it was left: nothing of the application's arrived in it");
        }
    }

    @Test
    void aNameIsTheDialogsOnlyWhileTheyAreOpen() {
        Atchung bus = Atchung.create();
        Modals first = new Modals(null, bus, "dialogs", dialog -> { });
        assertThrows(IllegalStateException.class, () -> new Modals(null, bus, "dialogs", dialog -> { }),
                "two dialog trees of one name would share every topic");

        first.close();
        try (Modals again = new Modals(null, bus, "dialogs", dialog -> { })) {
            assertEquals("dialogs", again.tree().name(), "closing the dialogs gives their name back");
        }
    }

    @Test
    void theLookIsRequired() {
        assertThrows(NullPointerException.class, () -> new Modals(null, Atchung.create(), "dialogs", null),
                "no look is said as dialog -> { }, not as a null that a forgotten argument also is");
    }
}
