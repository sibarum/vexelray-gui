package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.nav.Address;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.demo.Chapter;
import dev.vexelray.gui.demo.Console;
import dev.vexelray.gui.demo.Stage;
import dev.vexelray.gui.demo.Ui;
import dev.vexelray.gui.krono.Presence;
import dev.vexelray.gui.widget.Breadcrumb;
import dev.vexelray.gui.widget.StatusBar;
import dev.vexelray.gui.widget.TextField;
import dev.vexelray.gui.widget.Toasts;
import sibarum.kronometer.Dur;
import sibarum.kronometer.anim.Ease;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Status: what the window says without being asked. Toasts first, in the corner, each on the tree's clock; then a
 * breadcrumb and a status bar fed from the semantic read model alone, which is what they were built to test.
 */
public final class StatusChapter implements Chapter {

    @Override
    public String title() {
        return "Status";
    }

    @Override
    public String blurb() {
        return "Toasts that come and go in the corner and hold still under the pointer; a breadcrumb and a status "
                + "bar that read the semantic model and nothing else.";
    }

    @Override
    public Node build(Stage stage) {
        Gui gui = stage.gui();
        Console console = stage.console();

        // ---- toasts ---------------------------------------------------------------------------------------------

        Toasts toasts = new Toasts(gui).name("notices");
        // Arriving and leaving are the window's motion, not the stack's: enrol its toasts for a fade, which the
        // clock takes in one frame under reduced motion.
        Presence presence = Presence.on(stage.krono()).rise(0.35f);
        presence.followChildren(toasts.node(), Dur.ms(160), Ease.OUT_CUBIC);
        gui.enterMotion(presence).exitMotion(presence);
        gui.mailbox(Toasts.ACTED, toasts.address(), acted -> {
            console.good("undo pressed on \"" + acted.key() + "\"");
            toasts.show(Toasts.Toast.of("restored", "Restored draft.txt"));
        });

        AtomicInteger burst = new AtomicInteger();
        Node toastCard = Ui.strip(gui,
                Ui.heading(gui, "Toasts"),
                Ui.controls(gui,
                        Ui.button(gui, "Save", () -> toasts.show(Toasts.Toast.of("saved", "Saved"))),
                        Ui.button(gui, "Delete", () -> toasts.show(
                                Toasts.Toast.of("deleted", "Deleted draft.txt").action("Undo")
                                        .timeout(Duration.ofSeconds(8)))),
                        Ui.button(gui, "Pin one", () -> toasts.show(
                                Toasts.Toast.of("pinned", "This one stays until it is closed").sticky())),
                        Ui.button(gui, "Five at once", () -> {
                            for (int i = 0; i < 5; i++) {
                                int n = burst.incrementAndGet();
                                toasts.show(Toasts.Toast.of("burst-" + n, "Copied file " + n));
                            }
                        })),
                Ui.prose(gui, "Three on show at most, the rest waiting in the order asked. The newest goes on top, so "
                        + "an arrival moves none already there. Rest the pointer on the stack and it holds: no toast "
                        + "leaves, none arrives, and each is given its time back when the pointer goes. Save twice and "
                        + "the one toast says it again rather than stacking a second. A toast's timeout is a wait on "
                        + "the tree's clock under its own name, so settle names it rather than hanging on it."));

        // ---- read-model projections -----------------------------------------------------------------------------

        Breadcrumb<Address> crumbs = Breadcrumb.following(gui).name("where");
        // Its height reserved: empty until something is focused, and the page below must not jump when it fills.
        crumbs.node().width(Length.FILL).height(Length.rem(2f));
        StatusBar bar = StatusBar.following(gui);
        bar.node().width(Length.FILL).height(Length.rem(1.75f)).background(Role.WELL)
                .corner(Length.rem(0.3f));

        TextField name = new TextField(gui, "Ada");
        TextField notes = new TextField(gui, "first line").multiline(true);
        notes.node().height(Length.rem(4));
        Node account = gui.column().width(Length.FILL).height(Length.AUTO).gap(Length.rem(0.5f))
                .scroll(false, false).children(name.node().width(Length.FILL));
        Node journal = gui.column().width(Length.FILL).height(Length.AUTO).gap(Length.rem(0.5f))
                .scroll(false, false).children(notes.node().width(Length.FILL));
        Node settings = gui.column().width(Length.FILL).height(Length.AUTO).gap(Length.rem(0.75f))
                .scroll(false, false).children(
                        gui.text("Account").textColor(Role.DIM), account,
                        gui.text("Journal").textColor(Role.DIM), journal);
        gui.landmark("status.settings", settings)
                .landmark("status.settings.account", account)
                .landmark("status.settings.journal", journal);

        Node projectionCard = Ui.strip(gui,
                Ui.heading(gui, "From the read model"),
                crumbs.node(),
                settings,
                bar.node(),
                Ui.prose(gui, "Click into either field. The breadcrumb is the landmarks around whatever has the "
                        + "keyboard, read from the semantic snapshot; press one to go there. The bar says what has the "
                        + "keyboard and where its caret is. That is all the read model could supply: a status bar's "
                        + "usual facts — counts, selection, a control's value — are not in it."));

        return gui.column().width(Length.FILL).height(Length.FILL).gap(Ui.GAP)
                .children(toastCard, projectionCard);
    }
}
