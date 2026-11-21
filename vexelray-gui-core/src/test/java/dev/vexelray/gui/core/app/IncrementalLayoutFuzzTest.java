package dev.vexelray.gui.core.app;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.layout.LayoutShadow;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.layout.TextMeasurer;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.text.TextLayout.LineSpan;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Random sequences of edits over a tree of rows, columns, scrollers and wrapping labels, a frame after each, with the
 * shadow layout on (docs/plans/incremental-layout.md §S6): every frame's incremental layout must match a full one. An
 * input the dirty bits miss (§S2), or a subtree skipped whose box or inputs changed (§S4), fails here with the edit
 * sequence's seed and step.
 */
class IncrementalLayoutFuzzTest {

    private static final float W = 480f;
    private static final float H = 360f;

    /** 8px a character, 16px a line, wrapping greedily at the width: so text has a height that depends on it. */
    private static final TextMeasurer WRAPS = new TextMeasurer() {
        @Override
        public float intrinsic(RetainedNode n, Axis axis, float px) {
            String s = n.textString();
            if (axis == Axis.VERTICAL) {
                return 16f;
            }
            int widest = 0;
            for (String line : (s == null ? "" : s).split("\n", -1)) {
                widest = Math.max(widest, line.length());
            }
            return 8f * widest;
        }

        @Override
        public float[] caretAdvances(String text, float px) {
            float[] a = new float[text.length() + 1];
            for (int i = 1; i < a.length; i++) {
                a[i] = 8f * i;
            }
            return a;
        }

        @Override
        public List<LineSpan> lineSpans(String text, float wrapWidth, float px) {
            List<LineSpan> lines = new ArrayList<>();
            int per = wrapWidth <= 0f ? Integer.MAX_VALUE : Math.max(1, (int) (wrapWidth / 8f));
            int start = 0;
            for (int i = 0; i <= text.length(); i++) {
                boolean hard = i < text.length() && text.charAt(i) == '\n';
                if (hard || i == text.length() || i - start >= per) {
                    lines.add(new LineSpan(start, i, hard));
                    start = hard ? i + 1 : i;
                }
            }
            return lines;
        }
    };

    private static final String WORDS = "the quick brown fox jumps over a lazy dog while the layout keeps up";

    @Test
    void everyFrameOfARandomEditSequenceMatchesAFullLayout() {
        assertTrue(LayoutShadow.on(), "this test means nothing without the shadow: -D" + LayoutShadow.PROPERTY + "=true");
        for (long seed = 1; seed <= 12; seed++) {
            run(seed, 400, false);
        }
    }

    /**
     * The same, with a part's offset walked in on every frame (Seams.ask), so every layout starts from drawn rects that
     * must be put back where layout left them before it skips anything (Displacement.undisplace).
     */
    @Test
    void andWithAPartOffsettingANodeOnEveryFrame() {
        for (long seed = 101; seed <= 112; seed++) {
            run(seed, 300, true);
        }
    }

    private static void run(long seed, int steps, boolean offsets) {
        Random rnd = new Random(seed);
        try (Gui gui = new Gui(Atchung.create())) {
            List<Node> boxes = new ArrayList<>();
            List<Node> labels = new ArrayList<>();
            List<Node> all = new ArrayList<>();
            if (offsets) {
                Random drift = new Random(seed * 31);
                Seams.of(gui).ask((frame, out) -> {
                    if (!all.isEmpty()) {
                        out.offset(all.get(drift.nextInt(all.size())), drift.nextInt(9) - 4, drift.nextInt(9) - 4);
                    }
                    return frame.presentNanos();
                });
            }
            Node top = gui.column().width(Length.FILL).height(Length.FILL);
            boxes.add(top);
            gui.root().children(top);
            for (int i = 0; i < 12; i++) {
                grow(gui, rnd, boxes, labels, all);
            }
            Seams.of(gui).frame(W, H, WRAPS);
            int step = 0;
            try {
                for (step = 0; step < steps; step++) {
                    edit(gui, rnd, boxes, labels, all);
                    Seams.of(gui).frame(W, H, WRAPS);
                }
            } catch (RuntimeException e) {
                throw new AssertionError("seed " + seed + ", step " + step + ": " + e.getMessage(), e);
            }
        }
    }

    private static Node pick(Random rnd, List<Node> from) {
        return from.get(rnd.nextInt(from.size()));
    }

    /** Add a box or a label under a random box. */
    private static void grow(Gui gui, Random rnd, List<Node> boxes, List<Node> labels, List<Node> all) {
        Node parent = pick(rnd, boxes);
        Node n;
        int kind = rnd.nextInt(4);
        if (kind == 0) {
            n = gui.text(words(rnd)).wordWrap(rnd.nextBoolean());
            labels.add(n);
        } else if (kind == 1) {
            n = gui.row();
            boxes.add(n);
        } else if (kind == 2) {
            n = gui.column();
            boxes.add(n);
        } else {
            n = gui.column().height(Length.dp(60 + rnd.nextInt(80))).scroll(false, true);
            boxes.add(n);
        }
        all.add(n);
        parent.append(n);
    }

    private static String words(Random rnd) {
        int from = rnd.nextInt(WORDS.length() - 5);
        int to = Math.min(WORDS.length(), from + 3 + rnd.nextInt(40));
        String s = WORDS.substring(from, to);
        return rnd.nextInt(6) == 0 ? s + "\n" + s : s;
    }

    private static Length length(Random rnd) {
        return switchOf(rnd.nextInt(6), rnd);
    }

    private static Length switchOf(int i, Random rnd) {
        if (i == 0) {
            return Length.AUTO;
        }
        if (i == 1) {
            return Length.FILL;
        }
        if (i == 2) {
            return Length.grow(1 + rnd.nextInt(2));
        }
        if (i == 3) {
            return Length.percent(20 + rnd.nextInt(60));
        }
        return Length.dp(10 + rnd.nextInt(200));
    }

    private static void edit(Gui gui, Random rnd, List<Node> boxes, List<Node> labels, List<Node> all) {
        int what = rnd.nextInt(19);
        if (what == 0 && all.size() < 60) {
            grow(gui, rnd, boxes, labels, all);
        } else if (what == 1 && !labels.isEmpty()) {
            pick(rnd, labels).text(words(rnd));
        } else if (what == 2 && !all.isEmpty()) {
            pick(rnd, all).width(length(rnd));
        } else if (what == 3 && !all.isEmpty()) {
            pick(rnd, all).height(length(rnd));
        } else if (what == 4 && !all.isEmpty()) {
            pick(rnd, all).padding(Length.dp(rnd.nextInt(12)));
        } else if (what == 5 && !all.isEmpty()) {
            pick(rnd, all).margin(Length.dp(rnd.nextInt(10)));
        } else if (what == 6) {
            pick(rnd, boxes).gap(Length.dp(rnd.nextInt(12)));
        } else if (what == 7 && !all.isEmpty()) {
            Node n = pick(rnd, all);
            n.visible(rnd.nextInt(3) != 0);
        } else if (what == 8) {
            pick(rnd, boxes).alignItems(AlignItems.values()[rnd.nextInt(AlignItems.values().length)]);
        } else if (what == 9) {
            pick(rnd, boxes).justify(Justify.values()[rnd.nextInt(Justify.values().length)]);
        } else if (what == 10) {
            pick(rnd, boxes).direction(rnd.nextBoolean() ? Direction.ROW : Direction.COLUMN);
        } else if (what == 11) {
            pick(rnd, boxes).scrollTo(Float.NaN, rnd.nextInt(300));
        } else if (what == 12 && !labels.isEmpty()) {
            pick(rnd, labels).wordWrap(rnd.nextBoolean());
        } else if (what == 13 && all.size() > 4) {
            Node n = all.remove(rnd.nextInt(all.size()));
            boxes.remove(n);
            labels.remove(n);
            n.remove();
        } else if (what == 14 && !all.isEmpty()) {
            pick(rnd, all).textSize(Length.rem(0.75f + rnd.nextInt(3) * 0.25f));
        } else if (what == 16 && !labels.isEmpty()) {
            pick(rnd, labels).overhang(rnd.nextBoolean());
        } else if (what == 17 && all.size() > 2) {
            Node n = pick(rnd, all);
            n.floatAt(Length.dp(rnd.nextInt(40)), Length.dp(rnd.nextInt(40)));
        } else if (what == 18) {
            pick(rnd, boxes).clip(rnd.nextBoolean());
        } else if (what == 15 && all.size() > 2) {
            // Move a node elsewhere: under a box that is not inside it.
            Node n = pick(rnd, all);
            Node to = pick(rnd, boxes);
            if (to != n && !under(gui, to, n)) {
                to.append(n);
            }
        }
    }

    /**
     * Whether {@code node} is {@code ancestor} or inside it, read off the retained tree; true, so that nothing is
     * moved, when either is not in the tree (a subtree removed and not yet let go of is outside it, and a move into it
     * could put a node inside itself).
     */
    private static boolean under(Gui gui, Node node, Node ancestor) {
        RetainedNode root = Seams.of(gui).frame(W, H, WRAPS);
        RetainedNode n = find(root, node.id());
        if (n == null || find(root, ancestor.id()) == null) {
            return true;
        }
        for (RetainedNode a = n; a != null; a = a.parent) {
            if (a.id == ancestor.id()) {
                return true;
            }
        }
        return false;
    }

    private static RetainedNode find(RetainedNode n, long id) {
        if (n.id == id) {
            return n;
        }
        for (RetainedNode c : n.children) {
            RetainedNode f = find(c, id);
            if (f != null) {
                return f;
            }
        }
        return null;
    }
}
