package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.layout.NodeLayout;
import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.text.TextMetrics;

import java.util.List;
import java.util.Locale;

/**
 * {@code look [<target>] [cols <n>]}: the visible text of the window, or of one node, drawn onto a character grid
 * (docs/plans/otter.md §3.5). What a screenshot shows as pixels, said as text an agent can {@code grep} and {@code diff}.
 *
 * <ul>
 *   <li><b>The grid.</b> {@code cols} wide (120 by default); a cell is {@code width / cols} pixels across and twice
 *       that tall, the shape of a terminal cell, so the picture keeps its proportions.</li>
 *   <li><b>Text.</b> Each visual line of every text node is written from the cell its line starts in, and <b>only the
 *       characters that are wholly inside the node's visible rectangle</b>: a name a column cuts off is cut off here
 *       too, which is the point. "Document" where "Documents" should be is something {@code grep} can catch.</li>
 *   <li><b>Overlap.</b> In paint order, floating nodes last, so the one on top wins a cell.</li>
 *   <li><b>Frames.</b> Landmarks are boxed in ASCII and labelled {@code @name}; only landmarks, to begin with (§7 leaves
 *       which roles deserve a frame to the first real use). A frame is drawn into the cells text left blank, since a
 *       landmark's edge shares cells with its first line and the text is the fact; its label goes on the top edge,
 *       or the bottom when text fills the top. The focused node is bracketed {@code >...<}.</li>
 * </ul>
 *
 * <p>Read-models only, and the header line says what that leaves out: it shows text, not paint (a plot, an icon or a
 * marched viewport is blank), and until a paint read-model exists it cannot show a node lifted over its neighbours.
 */
final class Look {

    static final int DEFAULT_COLS = 120;
    private static final int MAX_COLS = 400;

    private Look() {
    }

    /** {@code look}'s reply, over the frame {@code v}. */
    static String answer(Selector.View v, String rest) {
        List<Selector.Token> t = Selector.tokens(rest);
        int cols = DEFAULT_COLS;
        int end = t.size();
        if (end >= 1 && t.get(end - 1).isWord("refs")) {
            return "err look refs is not built yet (otter.md §5); tree gives every ref";
        }
        if (end >= 2 && t.get(end - 2).isWord("cols")) {
            try {
                cols = Integer.parseInt(t.get(end - 1).text());
            } catch (NumberFormatException e) {
                return "err look cols wants a number of columns, like cols 120";
            }
            if (cols < 10 || cols > MAX_COLS) {
                return "err look cols is 10 to " + MAX_COLS + ", not " + cols;
            }
            end -= 2;
        }
        if (!v.sem().root().present()) {
            return "ok (no tree yet)";
        }
        long scope;
        if (end == 0) {
            scope = v.sem().rootId();
        } else {
            Selector.Parsed p = Selector.prefix(t, 0);
            if (p.next() != end) {
                return "err look takes one target, then cols <n>; '" + t.get(p.next()).source() + "' is extra";
            }
            scope = p.selector().resolve(v);
        }
        NodeLayout box = v.layout().node(scope);
        if (!box.present() || box.clippedAway() || !v.sem().node(scope).visible()) {
            return "err node " + scope + " is not on screen, so there is nothing of it to look at";
        }
        return draw(v, scope, box.visibleRect(), cols);
    }

    private static String draw(Selector.View v, long scope, Rect area, int cols) {
        float cw = area.w() / cols;
        float ch = cw * 2;
        int rows = Math.max(1, (int) Math.ceil(area.h() / ch));
        char[][] grid = new char[rows][cols];
        for (char[] row : grid) {
            java.util.Arrays.fill(row, ' ');
        }
        Grid g = new Grid(grid, area, cw, ch);
        List<Long> shown = new java.util.ArrayList<>();
        for (long id : Selector.paintOrder(v.sem())) {
            SemanticNode n = v.sem().node(id);
            NodeLayout box = v.layout().node(id);
            if (Selector.within(v.sem(), id, scope) && n.visible() && box.present() && !box.clippedAway()) {
                shown.add(id);
            }
        }
        // Text first, in paint order, so the one on top wins a cell; then the frames, into the cells text left blank.
        // A landmark's edge shares cells with its first line and first column, and the text is the fact: a frame is
        // only where to aim next.
        for (long id : shown) {
            SemanticNode n = v.sem().node(id);
            NodeLayout box = v.layout().node(id);
            if (n.text() != null && box.text() != null) {
                g.text(n.text(), box.text(), box.visibleRect());
            }
            if (n.focused()) {
                g.focus(box.visibleRect());
            }
        }
        for (long id : shown) {
            SemanticNode n = v.sem().node(id);
            if (!n.landmark().isEmpty() && id != scope) {
                g.frame(v.layout().node(id).visibleRect(), "@" + n.landmark());
            }
        }
        StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                "ok look %dx%d cell=%sx%spx of %s; text only (no paint, icons or a lifted node)",
                cols, rows, number(cw), number(ch), Facts.rect(area)));
        for (char[] row : grid) {
            String line = new String(row).stripTrailing();
            // A line holding only "." would end the reply early: the wire has no escape for it (AutomationClient).
            sb.append('\n').append(line.equals(".") ? ". " : line);
        }
        return sb.toString();
    }

    private static String number(float f) {
        return f == Math.rint(f) ? String.valueOf((int) f) : String.format(Locale.ROOT, "%.1f", f);
    }

    /** The character grid over {@code area}, and the three things written onto it. */
    private record Grid(char[][] cells, Rect area, float cw, float ch) {

        int col(float x) {
            return (int) Math.floor((x - area.x()) / cw);
        }

        int row(float y) {
            return (int) Math.floor((y - area.y()) / ch);
        }

        void put(int r, int c, char x) {
            if (r >= 0 && r < cells.length && c >= 0 && c < cells[r].length) {
                cells[r][c] = x;
            }
        }

        /** Each visual line from the cell it starts in, only the characters wholly inside {@code visible}. */
        void text(String text, TextMetrics metrics, Rect visible) {
            int c0 = col(visible.x());
            int c1 = col(visible.x() + visible.w() - 0.01f);
            for (TextMetrics.VisualLine line : metrics.lines()) {
                float mid = line.top() + line.height() / 2;
                if (mid < visible.y() || mid > visible.y() + visible.h()) {
                    continue;
                }
                int r = row(mid);
                int start = col(line.xs()[0]);
                int last = Math.min(line.end(), text.length());
                for (int i = line.start(); i < last; i++) {
                    int k = i - line.start();
                    if (k + 1 >= line.xs().length) {
                        break;
                    }
                    float left = line.xs()[k];
                    float right = line.xs()[k + 1];
                    char x = text.charAt(i);
                    boolean inside = left >= visible.x() - 0.5f && right <= visible.x() + visible.w() + 0.5f;
                    int c = start + k;
                    if (inside && c >= c0 && c <= c1 && x != '\n' && x != '\r') {
                        put(r, c, Character.isISOControl(x) ? ' ' : x);
                    }
                }
            }
        }

        /** An ASCII box on {@code r}'s cells, labelled on its top edge. */
        void frame(Rect r, String label) {
            int c0 = col(r.x());
            int c1 = col(r.x() + r.w() - 0.01f);
            int r0 = row(r.y());
            int r1 = row(r.y() + r.h() - 0.01f);
            if (c1 - c0 < 2 || r1 - r0 < 1) {
                return;
            }
            // The label first, where a whole run of blanks will take it: the top edge, else the bottom.
            for (int edge : new int[]{r0, r1}) {
                if (blank(edge, c0 + 1, Math.min(c1 - 1, c0 + label.length()))) {
                    for (int i = 0; i < label.length() && c0 + 1 + i < c1; i++) {
                        fill(edge, c0 + 1 + i, label.charAt(i));
                    }
                    break;
                }
            }
            fill(r0, c0, '+');
            fill(r0, c1, '+');
            fill(r1, c0, '+');
            fill(r1, c1, '+');
            for (int c = c0; c <= c1; c++) {
                fill(r0, c, '-');
                fill(r1, c, '-');
            }
            for (int y = r0; y <= r1; y++) {
                fill(y, c0, '|');
                fill(y, c1, '|');
            }
        }

        /** Write {@code x} only where nothing has been written yet. */
        void fill(int r, int c, char x) {
            if (r >= 0 && r < cells.length && c >= 0 && c < cells[r].length && cells[r][c] == ' ') {
                cells[r][c] = x;
            }
        }

        private boolean blank(int r, int from, int to) {
            if (r < 0 || r >= cells.length) {
                return false;
            }
            for (int c = Math.max(0, from); c <= Math.min(to, cells[r].length - 1); c++) {
                if (cells[r][c] != ' ') {
                    return false;
                }
            }
            return true;
        }

        /** {@code >} just left of the focused node and {@code <} just right, on its middle row. */
        void focus(Rect r) {
            int y = row(r.y() + r.h() / 2);
            put(y, col(r.x()) - 1, '>');
            put(y, col(r.x() + r.w() - 0.01f) + 1, '<');
        }
    }
}
