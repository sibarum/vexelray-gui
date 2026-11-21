package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code look} (docs/plans/otter.md §3.5): golden text over a tree of fixed geometry, and the case the verb exists for, a
 * label the layout cuts off is cut off in the readout too.
 */
class LookTest {

    /** A 400 x 120 window at 40 columns: a cell is 10 px across and 20 down, one character of {@link OtterVerbsTest#MONO}. */
    private static Gui fixture() {
        Gui gui = OtterVerbsTest.gui();
        Node title = gui.text("Files");
        Node list = gui.column().size(Length.dp(200), Length.dp(80))
                .children(gui.text("report.txt"), gui.text("notes.md"));
        Node narrow = gui.row().size(Length.dp(50), Length.dp(20)).children(gui.text("Documents").role("treeitem"));
        gui.root().children(title, gui.row().children(list, narrow));
        gui.landmark("list", list);
        Seams.of(gui).frame(400, 120, OtterVerbsTest.MONO);
        return gui;
    }

    @Test
    void theReadoutIsTheVisibleTextOnAGridWithLandmarksBoxed() {
        try (Gui gui = fixture()) {
            String look = new Automation(gui).command("look cols 40");
            String[] lines = look.split("\n", -1);
            assertTrue(lines[0].startsWith("ok look 40x6 cell=10x20px of 0,0 400x120; text only"), lines[0]);
            String body = String.join("\n", java.util.Arrays.copyOfRange(lines, 1, lines.length));
            assertEquals(String.join("\n",
                    "Files",
                    "report.txt---------+Docum",
                    "notes.md           |",
                    "|                  |",
                    "+@list-------------+",
                    ""), body, look);
        }
    }

    @Test
    void aLabelTheLayoutCutsOffIsCutOffInTheReadout() {
        try (Gui gui = fixture()) {
            Automation a = new Automation(gui);
            String look = a.command("look cols 40");
            assertTrue(look.contains("Docum") && !look.contains("Docume"), look);
            assertEquals("ok", a.command("expect treeitem \"Documents\" clipped"));
            String one = a.command("look treeitem \"Documents\" cols 10");
            assertTrue(one.lines().anyMatch("Docum"::equals), one);
        }
    }
}
