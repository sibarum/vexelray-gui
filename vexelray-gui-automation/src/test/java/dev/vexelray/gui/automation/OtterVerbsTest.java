package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Otter's verbs through the driver an agent talks to (docs/plans/otter.md §3): selectors in every target slot,
 * {@code find} given a selector, and the forms of {@code drag} that end on a node or at a distance.
 */
class OtterVerbsTest {

    /** Ten pixels a character, twenty a line: enough geometry for a target to have a centre. */
    static final TextMeasurer MONO = new TextMeasurer() {
        @Override
        public float intrinsic(RetainedNode node, Axis axis, float px) {
            String t = node.textString();
            return axis == Axis.VERTICAL ? 20f : 10f * (t == null ? 0 : t.length());
        }

        @Override
        public int offsetAt(String text, float localX, float px) {
            return Math.max(0, Math.round(localX / 10f));
        }

        @Override
        public float[] caretAdvances(String text, float px) {
            int n = text == null ? 0 : text.length();
            float[] a = new float[n + 1];
            for (int i = 0; i <= n; i++) {
                a[i] = 10f * i;
            }
            return a;
        }
    };

    static Gui gui() {
        return new Gui(sibarum.atchung.Atchung.create());
    }

    /** Run {@code line} on a thread of its own while this one draws frames, as a host loop would. */
    static String withFrames(Gui gui, Automation a, String line) {
        java.util.concurrent.CompletableFuture<String> answer = new java.util.concurrent.CompletableFuture<>();
        Thread driver = new Thread(() -> answer.complete(a.command(line)), "test-driver");
        driver.setDaemon(true);
        driver.start();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!answer.isDone() && System.nanoTime() < deadline) {
            Seams.of(gui).frame(800, 600, MONO);
            Thread.onSpinWait();
        }
        return answer.getNow("err the driver never answered");
    }

    static String centre(Gui gui, Node n) {
        Rect r = gui.layoutSnapshot().node(n.id()).visibleRect();
        return Math.round(r.centreX()) + "," + Math.round(r.centreY());
    }

    @Test
    void aSelectorAimsWhereALegacyTargetDoes() {
        try (Gui gui = gui()) {
            Node save = gui.row().role("button").size(Length.dp(100), Length.dp(30)).children(gui.text("Save"));
            Node open = gui.row().role("button").size(Length.dp(100), Length.dp(30)).children(gui.text("Open"));
            gui.root().children(open, save);
            gui.landmark("save", save);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);

            assertEquals("ok " + centre(gui, save), a.command("move button \"Save\""));
            assertEquals("ok " + centre(gui, open), a.command("move button ~\"OPEN\""));
            assertEquals("ok " + centre(gui, save), a.command("move @save"));
            assertEquals("ok " + centre(gui, save), a.command("move save"));
            String two = a.command("move button");
            assertTrue(two.startsWith("err IllegalArgumentException: no landmark 'button'"),
                    "a bare role is still a landmark: " + two);
            String ambiguous = a.command("move button [unclipped]");
            assertTrue(ambiguous.startsWith("err 2 nodes match button [unclipped]:"), ambiguous);
            assertTrue(ambiguous.contains("try: @save"), ambiguous);
        }
    }

    @Test
    void findGivenASelectorListsEveryMatchWithTheSelectorThatNamesItAlone() {
        try (Gui gui = gui()) {
            Node list = gui.column().role("list").name("Files");
            for (int i = 0; i < 3; i++) {
                list.append(gui.row().role("row").size(Length.dp(200), Length.dp(20)).children(gui.text("f" + i)));
            }
            gui.root().children(list);
            gui.landmark("list", list);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);

            String found = a.command("find row in @list");
            assertTrue(found.startsWith("ok 3\n"), found);
            assertTrue(found.contains("try: row \"f1\" in @list"), found);
            assertEquals("ok (nothing matches row \"zz\")", a.command("find row \"zz\""));
            // Text without a sigil is still text.
            assertTrue(a.command("find f1").startsWith("ok "), a.command("find f1"));
        }
    }

    @Test
    void aDragEndsOnANodeOrAtADistanceInEm() {
        try (Gui gui = gui()) {
            Node grip = gui.box().role("separator").name("grip").size(Length.dp(10), Length.dp(100));
            Node bin = gui.box().role("button").name("Bin").size(Length.dp(60), Length.dp(60));
            gui.root().children(grip, bin);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);
            Rect g = gui.layoutSnapshot().node(grip.id()).visibleRect();
            float em = Seams.of(gui).rootEmPx() * Seams.of(gui).zoom().value() * Seams.of(gui).dpi().value();

            String by = withFrames(gui, a, "drag separator \"grip\" by 2em,0");
            assertEquals("ok " + (Math.round(g.centreX()) + Math.round(2 * em)) + "," + Math.round(g.centreY()), by);
            assertEquals("ok " + centre(gui, bin), withFrames(gui, a, "drag separator \"grip\" to button \"Bin\""));
            assertEquals("ok " + centre(gui, bin), withFrames(gui, a, "drag " + grip.id() + " " + bin.id()));
            String px = withFrames(gui, a, "drag separator \"grip\" by 0,-5px");
            assertEquals("ok " + Math.round(g.centreX()) + "," + (Math.round(g.centreY()) - 5), px);
        }
    }

    @Test
    void getPrintsOnePublishedFactPerLineAndRefusesWhatIsNotPublished() {
        try (Gui gui = gui()) {
            Node save = gui.row().role("button").size(Length.dp(100), Length.dp(30)).children(gui.text("Save"));
            Node panel = gui.column().size(Length.dp(100), Length.dp(300)).children(save);
            gui.root().children(panel);
            gui.landmark("panel", panel);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);
            Rect r = gui.layoutSnapshot().node(save.id()).rect();
            String box = Math.round(r.x()) + "," + Math.round(r.y()) + " " + Math.round(r.w()) + "x" + Math.round(r.h());

            String all = a.command("get button \"Save\"");
            assertTrue(all.startsWith("ok #" + save.id() + "\nrole      button\nname      Save\nlandmark\n"), all);
            assertTrue(all.contains("\nbox       " + box + "\n"), all);
            assertTrue(all.contains("\nclipped   no\n"), all);
            assertTrue(all.endsWith("\nin        @panel"), all);
            assertEquals("ok " + box, a.command("get button \"Save\" box"));
            assertEquals("ok no", a.command("get button \"Save\" focused"));
            assertTrue(a.command("get button \"Save\" unclip").startsWith("err unclip is not published: it needs the paint"),
                    a.command("get button \"Save\" unclip"));
            assertTrue(a.command("get button \"Save\" text").startsWith("err node " + save.id() + " has no text"));
            assertTrue(a.command("get button \"Save\" colour").startsWith("err no key 'colour'"));
        }
    }

    @Test
    void expectTurnsAFactIntoAVerdictWithWhatWasThere() {
        try (Gui gui = gui()) {
            Node save = gui.row().role("button").size(Length.dp(100), Length.dp(30)).children(gui.text("Save"));
            Node tall = gui.box().role("row").name("tall").size(Length.dp(100), Length.dp(200));
            Node scroller = gui.column().size(Length.dp(100), Length.dp(50)).children(tall);
            gui.root().children(save, scroller);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);

            assertEquals("ok", a.command("expect button \"Save\" exists"));
            assertEquals("ok", a.command("expect button \"Open\" absent"));
            assertEquals("ok", a.command("expect button \"Save\" name = Save"));
            assertEquals("ok", a.command("expect button \"Save\" name ~ sav"));
            assertEquals("ok", a.command("expect button \"Save\" name ~\"SAV\""));
            assertEquals("ok", a.command("expect row \"tall\" clipped"));
            assertEquals("ok", a.command("expect button \"Save\" unclipped"));
            String no = a.command("expect row \"tall\" clipped = no");
            assertTrue(no.startsWith("err expected clipped = no, was yes (box "), no);
            assertTrue(no.contains(", visible "), no);
            assertTrue(a.command("expect button \"Save\" name != Save").startsWith("err expected name != Save, was Save"));
            assertTrue(a.command("expect button \"Save\" absent").startsWith("err expected button \"Save\" absent, and 1"));
            assertTrue(a.command("expect button \"Open\" exists").startsWith("err no node matches button \"Open\""));
        }
    }

    @Test
    void awaitASelectorWaitsForExactlyOneOrNone() {
        try (Gui gui = gui()) {
            Node save = gui.row().role("button").size(Length.dp(100), Length.dp(30)).children(gui.text("Save"));
            gui.root().children(save);
            Seams.of(gui).frame(800, 600, MONO);
            Automation a = new Automation(gui);
            assertEquals("ok #" + save.id() + " button \"Save\"", a.command("await button \"Save\" exists"));
            assertEquals("ok absent", a.command("await button \"Open\" absent"));
            // The form from before: a bare landmark and text, even when the text is the word exists.
            assertEquals(null, Automation.AwaitSelector.parse("status exists"));
            assertEquals(null, Automation.AwaitSelector.parse("status \"ready\""));
            assertTrue(Automation.AwaitSelector.parse("@status exists").present());
        }
    }

    @Test
    void goGivenASelectorNavigatesToItsNodesLandmarkOrSaysItHasNone() {
        try (Gui gui = gui()) {
            Node plain = gui.box().role("button").name("Plain").size(Length.dp(60), Length.dp(30));
            gui.root().children(plain);
            Seams.of(gui).frame(800, 600, MONO);
            String reply = new Automation(gui).command("go button \"Plain\"");
            assertTrue(reply.startsWith("err go navigates to a landmark, and node " + plain.id()), reply);
        }
    }
}
