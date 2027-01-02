package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.icons.Icon;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a hand-rolled button leaves out and this one carries: the keyboard, a disabled state that means it, and a
 * chip whose pressed value the label, the colour and the callback all agree on.
 */
class ButtonTest {

    @Test
    void enterAndSpaceActivateAFocusedButton() {
        try (HeadlessGui h = new HeadlessGui()) {
            AtomicInteger presses = new AtomicInteger();
            Button b = new Button(h.gui, "Move");
            b.onPress(presses::incrementAndGet);
            h.gui.root().children(b.node());
            h.frame().focus(b.node());

            h.tap(Key.ENTER);
            assertEquals(1, presses.get(), "Enter presses it");
            h.tap(Key.SPACE);
            assertEquals(2, presses.get(), "and so does Space");
        }
    }

    @Test
    void aDisabledButtonIgnoresTheKeyboardAndLeavesTheFocusOrder() {
        try (HeadlessGui h = new HeadlessGui()) {
            AtomicInteger presses = new AtomicInteger();
            Button b = new Button(h.gui, "Delete").onPress(presses::incrementAndGet).enabled(false);
            h.gui.root().children(b.node());
            h.frame().focus(b.node());

            h.tap(Key.ENTER);
            assertEquals(0, presses.get());
            assertFalse(b.enabled());

            b.enabled(true);
            h.frame().focus(b.node());
            h.tap(Key.ENTER);
            assertEquals(1, presses.get(), "enabling it again gives the keyboard back");
        }
    }

    @Test
    void aButtonSaysWhichOfItsMessagesItNeverSends() {
        try (HeadlessGui h = new HeadlessGui()) {
            Seams seams = Seams.of(h.gui);
            Button b = new Button(h.gui, "Follow").name("follow");
            assertEquals(java.util.Set.of(Button.Toggled.class), seams.neverSays("follow").keySet());
            b.toggle(true);
            assertEquals(java.util.Map.of(Button.Pressed.class, "is a chip, and says Button.Toggled"),
                    seams.neverSays("follow"));
            b.name("lead");
            assertEquals(java.util.Set.of(Button.Pressed.class), seams.neverSays("lead").keySet(), "under its new name");
            new IconButton(h.gui, Icon.PLAY, "Play").name("play").toggle(true);
            assertEquals(java.util.Set.of(Button.Toggled.class), seams.neverSays("play").keySet());
            assertEquals(java.util.Map.of(), seams.neverSays("nobody"));
        }
    }

    /** The words' place is the text's own, so this asks where the glyphs' box is when it is as wide as the words. */
    @Test
    void wordsAreInTheMiddleOfAWideButtonOnlyWhenAsked() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button plain = new Button(h.gui, "7").unclip(Unclip.of(h.gui));
            Button mid = new Button(h.gui, "7").unclip(Unclip.of(h.gui)).centered(true);
            plain.node().width(Length.rem(10));
            mid.node().width(Length.rem(10));
            h.gui.root().children(plain.node(), mid.node());
            h.frame();
            assertEquals(0f, offMiddle(mid), 0.6f, "as far from one end as the other");
            assertTrue(offMiddle(plain) < -20f, "at its start, as ever: " + offMiddle(plain));
            mid.centered(false);
            h.frame();
            assertEquals(offMiddle(plain), offMiddle(mid), 0.01f);
        }
    }

    private static float offMiddle(Button b) {
        var button = b.node().layout().rect();
        var words = b.labelNode().layout().rect();
        return words.x() + words.w() * 0.5f - (button.x() + button.w() * 0.5f);
    }

    @Test
    void aChipFlipsAndReportsEachFlipOnce() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<Boolean> seen = new ArrayList<>();
            Button chip = new Button(h.gui, "All videos").toggle(true);
            h.gui.mailbox(Button.TOGGLED, chip.address(), t -> seen.add(t.pressed()));
            h.gui.root().children(chip.node());
            h.frame().focus(chip.node());

            h.tap(Key.ENTER);
            h.tap(Key.ENTER);
            assertEquals(List.of(true, false), seen);
            assertFalse(chip.pressed());
        }
    }

    @Test
    void showingAValueIsNotReportedAsAnEdit() {
        try (HeadlessGui h = new HeadlessGui()) {
            List<Boolean> seen = new ArrayList<>();
            Button chip = new Button(h.gui, "Today").toggle(true);
            h.gui.mailbox(Button.TOGGLED, chip.address(), t -> seen.add(t.pressed()));

            chip.show(true);
            h.frame();
            assertTrue(chip.pressed(), "the chip shows what the model chose");
            assertEquals(List.of(), seen, "and tells nobody, or the panel and the model loop");

            chip.pressed(false);
            h.frame();
            assertEquals(List.of(false), seen, "acting as the user would does tell");
        }
    }

    @Test
    void aPlainButtonIsNeverPressed() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = new Button(h.gui, "Go");
            b.show(true);
            assertFalse(b.pressed(), "only a chip holds a value");
        }
    }

    /** An icon button pressed looks pressed, not hovered: a click shows at once, before anything it does. */
    @Test
    void anIconButtonPressedLooksOtherThanHovered() {
        try (HeadlessGui h = new HeadlessGui()) {
            IconButton i = new IconButton(h.gui, Icon.CHEVRON_RIGHT, "Next");
            h.gui.root().children(i.node());
            h.frame();
            var r = i.node().layout().rect();
            float x = r.x() + r.w() / 2f;
            float y = r.y() + r.h() / 2f;

            h.hover(x, y);
            var hovered = h.retained(i.node()).background(Seams.of(h.gui).drawnTheme());
            h.press(x, y);
            var pressed = h.retained(i.node()).background(Seams.of(h.gui).drawnTheme());
            h.release(x, y);
            assertFalse(hovered.equals(pressed), "pressed was drawn as hovered");
            assertEquals(hovered, h.retained(i.node()).background(Seams.of(h.gui).drawnTheme()), "and hovered again after");
        }
    }

    /** Two quick presses of a button are two presses, and not a double click on what the button is in. */
    @Test
    void aButtonPressedTwiceQuicklyKeepsItsDoubleClickFromWhatItIsIn() {
        try (HeadlessGui h = new HeadlessGui()) {
            AtomicInteger presses = new AtomicInteger();
            AtomicInteger doubled = new AtomicInteger();
            Button b = new Button(h.gui, "Next").onPress(presses::incrementAndGet);
            IconButton i = new IconButton(h.gui, Icon.CHEVRON_RIGHT, "Next").onPress(presses::incrementAndGet);
            Node stage = h.gui.box().width(Length.FILL).height(Length.FILL).children(b.node(), i.node());
            Seams.of(h.gui).onDoubleClick(stage, doubled::incrementAndGet);
            h.gui.root().children(stage);
            h.frame();

            for (Node n : List.of(b.node(), i.node())) {
                var r = n.layout().rect();
                h.clicks(r.x() + r.w() / 2f, r.y() + r.h() / 2f, 2);
            }
            assertEquals(4, presses.get(), "each press of each button is a press");
            assertEquals(0, doubled.get(), "a button's double click reached the box it is in");

            var r = stage.layout().rect();
            h.clicks(r.x() + r.w() - 2f, r.y() + r.h() - 2f, 2);
            assertEquals(1, doubled.get(), "a double click on the box itself is the box's");
        }
    }

    @Test
    void anUnclippedButtonCutsALongLabelOffAndShowsItWholeOnHover() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = new Button(h.gui, "a-label-much-wider-than-its-button").unclip(new Unclip(h.gui));
            b.node().width(Length.dp(100));
            h.gui.root().children(b.node());
            h.frame();
            assertTrue(b.labelNode().layout().clipped(), "the button cuts the label off at its edge");

            var r = b.node().layout().rect();
            h.hover(r.x() + r.w() / 2f, r.y() + r.h() / 2f);
            h.frame();
            assertEquals(1f, h.retained(b.labelNode()).unclip(), 0.001f, "on the button: the label is drawn whole");

            h.hover(r.x() + r.w() + 50f, r.y() + r.h() / 2f);
            h.frame();
            assertEquals(0f, h.retained(b.labelNode()).unclip(), 0.001f, "off it: back under the clip");
        }
    }
}
