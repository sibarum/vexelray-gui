package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.MouseButton;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The CharTyped text channel and caret-from-click, both routed by the dispatcher. */
class TextInputTest {

    private static final Topic<ClickEvent> CLICKS = Topic.of("test.clicks", ClickEvent.class);

    private static RetainedNode textNode(long id, String text, float x, float w) {
        RetainedNode n = new RetainedNode(id);
        n.x = x;
        n.y = 0;
        n.w = w;
        n.h = 20;
        n.textSizePx = 16f;
        n.set(PropKey.TEXT, text);
        return n;
    }

    @Test
    void charTypedGoesToFocusedCharHandler() {
        Atchung bus = Atchung.create();
        InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
        RetainedNode field = textNode(1, "", 0, 100);

        StringBuilder typed = new StringBuilder();
        d.onChar(1, cp -> typed.appendCodePoint(cp));
        d.focus(1);

        bus.publish(InputTopics.input("test"), new InputEvent.CharTyped('h', 0));
        bus.publish(InputTopics.input("test"), new InputEvent.CharTyped('i', 0));
        d.dispatch(field);

        assertEquals("hi", typed.toString(), "typed text reaches the focused editable node");
    }

    /**
     * MainFrame's v0.2 FN-8: a scripted burst delivered in one frame made a widget publish an edge per key, more than a
     * view's mailbox holds. A frame now delivers at most {@link InputDispatcher#KEYS_PER_FRAME}; the rest follow in the
     * next frames, in order, and a frame with keys still waiting owes the next one.
     */
    @Test
    void aBurstOfKeysIsSpreadOverFramesInOrder() {
        Atchung bus = Atchung.create();
        InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
        RetainedNode field = textNode(1, "", 0, 100);
        StringBuilder typed = new StringBuilder();
        d.onChar(1, cp -> typed.appendCodePoint(cp));
        d.focus(1);

        StringBuilder burst = new StringBuilder();
        for (int i = 0; i < 150; i++) {
            char c = (char) ('a' + i % 26);
            burst.append(c);
            bus.publish(InputTopics.input("test"), new InputEvent.CharTyped(c, 0));
        }
        int per = InputDispatcher.KEYS_PER_FRAME;
        assertEquals(true, d.dispatch(field), "keys still waiting owe the next frame");
        assertEquals(per, typed.length(), "one frame's share");
        int frames = 1;
        while (typed.length() < 150 && frames < 100) {
            d.dispatch(field);
            frames++;
            assertEquals(Math.min(150, per * frames), typed.length(), "a share a frame");
        }
        assertEquals(burst.toString(), typed.toString(), "every key, in order");
        assertEquals((150 + per - 1) / per, frames);
    }

    @Test
    void charTypedIgnoredWhenNotFocused() {
        Atchung bus = Atchung.create();
        InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
        RetainedNode field = textNode(1, "", 0, 100);

        StringBuilder typed = new StringBuilder();
        d.onChar(1, cp -> typed.appendCodePoint(cp));
        // no focus

        bus.publish(InputTopics.input("test"), new InputEvent.CharTyped('x', 0));
        d.dispatch(field);

        assertEquals("", typed.toString(), "no focus means no text delivery");
    }

    // Note: caret placement from a click/drag is no longer a dispatcher concern — it moved to the widget, which
    // maps the pointer to an offset via the layout read-model (node.layout().text()). See TextFieldTest /
    // TextMetricsTest in the widget module. The dispatcher just delivers raw pointer events (onDrag) and focus.
}
