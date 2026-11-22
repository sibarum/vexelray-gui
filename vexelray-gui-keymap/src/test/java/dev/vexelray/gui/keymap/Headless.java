package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.InputTopics;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.text.TextLayout;
import sibarum.atchung.Atchung;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;

import java.util.List;

/**
 * A window-less {@link Gui} whose handlers run on the calling thread, driven by publishing input and stepping
 * frames — the same harness the widget tests use, cut down to what a key map needs: chords, and reading text.
 */
final class Headless implements AutoCloseable {

    static {
        Atchung.onFatal(sibarum.atchung.Fatal.THROW);
    }

    private static final float CELL = 10f;

    final Atchung bus = Atchung.create();
    final Gui gui;
    private RetainedNode last;

    Headless() {
        this.gui = new Gui(bus);
    }

    private final TextMeasurer measurer = new TextMeasurer() {
        @Override
        public float intrinsic(RetainedNode node, Axis axis, float px) {
            String s = node.textString() == null ? "" : node.textString();
            return axis == Axis.HORIZONTAL ? s.length() * CELL : CELL;
        }

        @Override
        public int offsetAt(String text, float localX, float px) {
            return text == null ? 0 : Math.max(0, Math.min(text.length(), Math.round(localX / CELL)));
        }

        @Override
        public float[] caretAdvances(String text, float px) {
            int len = text == null ? 0 : text.length();
            float[] xs = new float[len + 1];
            for (int i = 0; i <= len; i++) {
                xs[i] = i * CELL;
            }
            return xs;
        }

        @Override
        public List<TextLayout.LineSpan> lineSpans(String text, float wrapWidth, float px) {
            int len = text == null ? 0 : text.length();
            return List.of(new TextLayout.LineSpan(0, len, true));
        }
    };

    Headless frame() {
        last = Seams.of(gui).frame(800f, 600f, measurer);
        return this;
    }

    Headless down(Key k) {
        bus.publish(gui.input(), new InputEvent.KeyPressed(k, 0));
        return this;
    }

    Headless up(Key k) {
        bus.publish(gui.input(), new InputEvent.KeyReleased(k, 0));
        return this;
    }

    /** Press {@code k} with {@code held} down, dispatch, and release everything. */
    Headless chord(Key k, Key... held) {
        for (Key h : held) {
            down(h);
        }
        down(k).frame();
        up(k);
        for (Key h : held) {
            up(h);
        }
        return frame();
    }

    /** Type {@code s} as characters, a frame apiece: the text channel, as a keyboard delivers it. */
    Headless type(String s) {
        s.codePoints().forEach(cp -> {
            bus.publish(gui.input(), new InputEvent.CharTyped(cp, 0));
            frame();
        });
        return frame();
    }

    /** Publish {@code s} as characters and step no frame: a burst, as a script or a fast typist delivers it. */
    Headless chars(String s) {
        s.codePoints().forEach(cp -> bus.publish(gui.input(), new InputEvent.CharTyped(cp, 0)));
        return this;
    }

    /** A left click at (x, y), pressed and released over a frame each. */
    Headless click(float x, float y) {
        bus.publish(gui.input(), new InputEvent.ButtonPressed(sibarum.tactroller.api.MouseButton.LEFT, (int) x,
                (int) y, 0));
        frame();
        bus.publish(gui.input(), new InputEvent.ButtonReleased(sibarum.tactroller.api.MouseButton.LEFT, (int) x,
                (int) y, 0));
        return frame();
    }

    /** Move the pointer to (x, y), and dispatch. */
    Headless hover(float x, float y) {
        bus.publish(gui.input(), new InputEvent.PointerMoved((int) x, (int) y, 0, 0, 0));
        return frame();
    }

    /** The text {@code node} shows as of the last frame. */
    String text(Node node) {
        RetainedNode n = find(last, node.id());
        return n == null ? null : n.textString();
    }

    /** The text of every node in the last frame whose role is {@code role}, in tree order. */
    List<String> textsWithRole(String role) {
        List<String> out = new java.util.ArrayList<>();
        collect(last, role, out);
        return out;
    }

    private static void collect(RetainedNode n, String role, List<String> out) {
        if (n == null) {
            return;
        }
        if (role.equals(n.role())) {
            out.add(n.textString());
        }
        for (RetainedNode c : n.children) {
            collect(c, role, out);
        }
    }

    private static RetainedNode find(RetainedNode n, long id) {
        if (n == null || n.id == id) {
            return n;
        }
        for (RetainedNode c : n.children) {
            RetainedNode hit = find(c, id);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    @Override
    public void close() {
        gui.close();
    }
}
