package dev.vexelray.gui.core.text;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.text.FontSet;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Spans as HTML and back, for a clipboard that carries formatting (docs/plans/rich-text.md §3).
 *
 * <p><b>Writing is unambiguous</b> and is the framework's, as {@code Svg} is for pictures: one element per run of equal
 * attributes, {@code <b>}, {@code <i>} and {@code <u>}, and the colour and background as an inline {@code style} in the
 * colours they are drawn in now (another application has no theme to resolve a role in). An effect is written as its
 * key in {@code data-effect} and otherwise dropped, since no other application can draw it.
 *
 * <p><b>Reading is a parser</b>, and the framework holds no opinion on markup (typeset.md §2): {@link #read} is the
 * default {@link ClipReader}'s, and keeps only what a span can hold (bold, italic, underline, colour, background, and an
 * effect key written by {@link #write}). Everything else is dropped rather than guessed at: a table is its cells' text, a
 * heading is a line, a link is its words. An application that wants more installs a reader of its own.
 */
public final class SpanHtml {

    private SpanHtml() {
    }

    // --- writing ---

    /**
     * {@code text[from, to)} with {@code spans} as an HTML fragment, its colours as {@code theme} draws them. A line
     * break is {@code <br>}.
     */
    public static String write(String text, int from, int to, List<Span> spans, Theme theme) {
        Objects.requireNonNull(theme, "theme");
        from = Math.max(0, Math.min(from, text.length()));
        to = Math.max(from, Math.min(to, text.length()));
        StringBuilder out = new StringBuilder();
        int i = from;
        while (i < to) {
            Format f = Format.at(spans, i);
            int j = i + 1;
            while (j < to && Format.at(spans, j).equals(f)) {
                j++;
            }
            f.open(out, theme);
            escape(text, i, j, out);
            f.close(out);
            i = j;
        }
        return out.toString();
    }

    /** The attributes in force at one character, as {@link #write} groups them. */
    private record Format(boolean bold, boolean italic, boolean underline, Paint fg, Paint bg, String effect) {

        /** The spans over {@code i}, the later of two overlapping ones winning, as the renderer draws them. */
        static Format at(List<Span> spans, int i) {
            int weight = 0;
            FontSet.Slope slope = null;
            boolean underline = false;
            Paint fg = null;
            Paint bg = null;
            String effect = null;
            for (Span sp : spans) {
                if (!sp.covers(i)) {
                    continue;
                }
                weight = sp.weight() != 0 ? sp.weight() : weight;
                slope = sp.slope() != null ? sp.slope() : slope;
                underline |= sp.underline();
                fg = sp.fg() != null ? sp.fg() : fg;
                bg = sp.bg() != null ? sp.bg() : bg;
                effect = sp.effect() != null ? sp.effect() : effect;
            }
            return new Format(weight >= 600, slope == FontSet.Slope.ITALIC || slope == FontSet.Slope.OBLIQUE,
                    underline, fg, bg, effect);
        }

        void open(StringBuilder out, Theme theme) {
            if (bold) {
                out.append("<b>");
            }
            if (italic) {
                out.append("<i>");
            }
            if (underline) {
                out.append("<u>");
            }
            if (fg != null || bg != null || effect != null) {
                out.append("<span");
                if (fg != null || bg != null) {
                    out.append(" style=\"");
                    if (fg != null) {
                        out.append("color:").append(css(fg.in(theme)));
                    }
                    if (bg != null) {
                        out.append(fg != null ? ";" : "").append("background-color:").append(css(bg.in(theme)));
                    }
                    out.append('"');
                }
                if (effect != null) {
                    out.append(" data-effect=\"");
                    escape(effect, 0, effect.length(), out);
                    out.append('"');
                }
                out.append('>');
            }
        }

        void close(StringBuilder out) {
            if (fg != null || bg != null || effect != null) {
                out.append("</span>");
            }
            if (underline) {
                out.append("</u>");
            }
            if (italic) {
                out.append("</i>");
            }
            if (bold) {
                out.append("</b>");
            }
        }
    }

    /** A colour as CSS: {@code #rrggbb}, or {@code rgba(...)} when it is not opaque. */
    private static String css(Color c) {
        int r = channel(c.r());
        int g = channel(c.g());
        int b = channel(c.b());
        if (c.a() >= 1f) {
            return String.format(Locale.ROOT, "#%02x%02x%02x", r, g, b);
        }
        return String.format(Locale.ROOT, "rgba(%d,%d,%d,%.3f)", r, g, b, Math.max(0f, c.a()));
    }

    private static int channel(float v) {
        return Math.round(Math.max(0f, Math.min(1f, v)) * 255f);
    }

    private static void escape(String s, int from, int to, StringBuilder out) {
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\n' -> out.append("<br>");
                case '\r' -> { }
                default -> out.append(c);
            }
        }
    }

    // --- reading ---

    /**
     * {@code html} as text and the spans it can hold, offsets from 0: bold, italic, underline, colour, background and
     * an effect key, each a span of its own over its runs. Whitespace collapses as a browser collapses it, except in
     * {@code <pre>}; a block element or {@code <br>} breaks the line; what is inside {@code <script>},
     * {@code <style>}, {@code <head>} and {@code <title>} is not text.
     */
    public static ClipReader.Pasted read(String html) {
        return new Reader(html).run();
    }

    private static final java.util.Set<String> BLOCKS = java.util.Set.of("p", "div", "li", "ul", "ol", "tr", "table",
            "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "section", "article", "header", "footer");
    private static final java.util.Set<String> HIDDEN = java.util.Set.of("script", "style", "head", "title");
    private static final java.util.Set<String> VOID = java.util.Set.of("br", "img", "hr", "meta", "link", "input",
            "col", "wbr", "area", "base", "source");

    /** One open element and the attributes in force inside it. */
    private record Frame(String name, boolean bold, boolean italic, boolean underline, Color fg, Color bg,
                         String effect, boolean pre, boolean hidden) {
    }

    private static final class Reader {
        private final String html;
        private final StringBuilder text = new StringBuilder();
        /** The frame each character of {@link #text} was written under. */
        private final List<Frame> under = new ArrayList<>();
        private final List<Frame> stack = new ArrayList<>();
        private boolean pendingBreak;

        Reader(String html) {
            this.html = html;
            stack.add(new Frame("", false, false, false, null, null, null, false, false));
        }

        ClipReader.Pasted run() {
            int i = 0;
            int n = html.length();
            StringBuilder run = new StringBuilder();
            while (i < n) {
                char c = html.charAt(i);
                if (c == '<') {
                    flush(run);
                    if (html.startsWith("<!--", i)) {
                        int end = html.indexOf("-->", i + 4);
                        i = end < 0 ? n : end + 3;
                        continue;
                    }
                    int end = tagEnd(i + 1);
                    tag(html.substring(i + 1, Math.min(end, n)));
                    i = end + 1;
                } else {
                    run.append(c);
                    i++;
                }
            }
            flush(run);
            return new ClipReader.Pasted(text.toString(), spans());
        }

        /** Where the tag starting after {@code from}'s '<' ends: its '>', past any quoted attribute value. */
        private int tagEnd(int from) {
            char quote = 0;
            for (int i = from; i < html.length(); i++) {
                char c = html.charAt(i);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '>') {
                    return i;
                }
            }
            return html.length();
        }

        private void tag(String body) {
            boolean closing = body.startsWith("/");
            String rest = closing ? body.substring(1) : body;
            int k = 0;
            while (k < rest.length() && !Character.isWhitespace(rest.charAt(k)) && rest.charAt(k) != '/') {
                k++;
            }
            String name = rest.substring(0, k).toLowerCase(Locale.ROOT);
            if (name.isEmpty() || name.startsWith("!") || name.startsWith("?")) {
                return;   // a doctype or a processing instruction
            }
            if (closing) {
                for (int s = stack.size() - 1; s > 0; s--) {
                    if (stack.get(s).name().equals(name)) {
                        while (stack.size() > s) {
                            stack.remove(stack.size() - 1);
                        }
                        break;
                    }
                }
                if (BLOCKS.contains(name)) {
                    pendingBreak = true;
                }
                return;
            }
            if (name.equals("br")) {
                if (!top().hidden()) {
                    append('\n');
                }
                return;
            }
            if (BLOCKS.contains(name)) {
                pendingBreak = true;
            }
            if (VOID.contains(name) || rest.endsWith("/")) {
                return;
            }
            stack.add(frame(top(), name, rest.substring(k)));
        }

        private Frame top() {
            return stack.get(stack.size() - 1);
        }

        private static Frame frame(Frame p, String name, String attributes) {
            boolean bold = p.bold() || name.equals("b") || name.equals("strong");
            boolean italic = p.italic() || name.equals("i") || name.equals("em");
            boolean underline = p.underline() || name.equals("u") || name.equals("ins");
            Color fg = p.fg();
            Color bg = p.bg();
            String effect = p.effect();
            String colour = attribute(attributes, "color");
            if (name.equals("font") && colour != null) {
                fg = colour(colour, fg);
            }
            String style = attribute(attributes, "style");
            if (style != null) {
                for (String decl : style.split(";")) {
                    int colon = decl.indexOf(':');
                    if (colon < 0) {
                        continue;
                    }
                    String prop = decl.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String value = decl.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
                    if (prop.equals("color")) {
                        fg = colour(value, fg);
                    } else if (prop.equals("background-color") || prop.equals("background")) {
                        bg = colour(value.split("\\s+")[0], bg);
                    } else if (prop.equals("font-weight")) {
                        bold = weight(value, bold);
                    } else if (prop.equals("font-style")) {
                        italic = value.startsWith("italic") || value.startsWith("oblique")
                                || (!value.startsWith("normal") && italic);
                    } else if (prop.equals("text-decoration") || prop.equals("text-decoration-line")) {
                        underline = value.contains("underline") || (!value.contains("none") && underline);
                    }
                }
            }
            String key = attribute(attributes, "data-effect");
            if (key != null && !key.isEmpty()) {
                effect = key;
            }
            return new Frame(name, bold, italic, underline, fg, bg, effect, p.pre() || name.equals("pre"),
                    p.hidden() || HIDDEN.contains(name));
        }

        private static boolean weight(String value, boolean was) {
            if (value.startsWith("bold")) {
                return true;
            }
            if (value.startsWith("normal") || value.startsWith("lighter")) {
                return false;
            }
            try {
                return Integer.parseInt(value.trim()) >= 600;
            } catch (NumberFormatException e) {
                return was;
            }
        }

        /** The value of attribute {@code name} in a tag's attribute text, entities decoded; null when absent. */
        private static String attribute(String attributes, String name) {
            int i = 0;
            String lower = attributes.toLowerCase(Locale.ROOT);
            while (i < attributes.length()) {
                int at = lower.indexOf(name, i);
                if (at < 0) {
                    return null;
                }
                boolean starts = at == 0 || Character.isWhitespace(lower.charAt(at - 1));
                int j = at + name.length();
                while (j < attributes.length() && Character.isWhitespace(attributes.charAt(j))) {
                    j++;
                }
                if (!starts || j >= attributes.length() || attributes.charAt(j) != '=') {
                    i = at + name.length();
                    continue;
                }
                j++;
                while (j < attributes.length() && Character.isWhitespace(attributes.charAt(j))) {
                    j++;
                }
                if (j >= attributes.length()) {
                    return "";
                }
                char q = attributes.charAt(j);
                int end;
                if (q == '"' || q == '\'') {
                    end = attributes.indexOf(q, j + 1);
                    end = end < 0 ? attributes.length() : end;
                    return entities(attributes.substring(j + 1, end));
                }
                end = j;
                while (end < attributes.length() && !Character.isWhitespace(attributes.charAt(end))
                        && attributes.charAt(end) != '>') {
                    end++;
                }
                return entities(attributes.substring(j, end));
            }
            return null;
        }

        /** The characters collected since the last tag, as text under the open frame. */
        private void flush(StringBuilder run) {
            if (run.isEmpty()) {
                return;
            }
            String s = entities(run.toString());
            run.setLength(0);
            Frame f = top();
            if (f.hidden()) {
                return;
            }
            if (f.pre()) {
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    if (c != '\r') {
                        append(c);
                    }
                }
                return;
            }
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f') {
                    // Collapsed: never at a line's start, never twice.
                    if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n'
                            && text.charAt(text.length() - 1) != ' ' && !pendingBreak) {
                        append(' ');
                    }
                } else {
                    append(c == ' ' ? ' ' : c);
                }
            }
        }

        private void append(char c) {
            if (pendingBreak && c != '\n') {
                if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') {
                    if (text.charAt(text.length() - 1) == ' ') {
                        text.setLength(text.length() - 1);
                        under.remove(under.size() - 1);
                    }
                    text.append('\n');
                    under.add(top());
                }
            }
            pendingBreak = false;
            text.append(c);
            under.add(top());
        }

        /** Each attribute's runs as spans of their own, in the order bold, italic, underline, colour, background. */
        private List<Span> spans() {
            List<Span> out = new ArrayList<>();
            runs(out, Frame::bold, (a, b) -> Span.bold(a, b));
            runs(out, Frame::italic, (a, b) -> Span.italic(a, b));
            runs(out, Frame::underline, (a, b) -> Span.underline(a, b));
            valued(out, Frame::fg, (a, b, c) -> Span.foreground(a, b, Paint.of(c)));
            valued(out, Frame::bg, (a, b, c) -> Span.background(a, b, Paint.of(c)));
            valued(out, Frame::effect, Span::effect);
            return out;
        }

        private void runs(List<Span> out, java.util.function.Predicate<Frame> has,
                          java.util.function.BiFunction<Integer, Integer, Span> make) {
            valued(out, f -> has.test(f) ? Boolean.TRUE : null, (a, b, v) -> make.apply(a, b));
        }

        private <T> void valued(List<Span> out, java.util.function.Function<Frame, T> value, Make<T> make) {
            int i = 0;
            while (i < under.size()) {
                T v = value.apply(under.get(i));
                if (v == null) {
                    i++;
                    continue;
                }
                int j = i + 1;
                while (j < under.size() && v.equals(value.apply(under.get(j)))) {
                    j++;
                }
                out.add(make.make(i, j, v));
                i = j;
            }
        }
    }

    @FunctionalInterface
    private interface Make<T> {
        Span make(int start, int end, T value);
    }

    /** {@code &amp;}, {@code &lt;}, {@code &gt;}, {@code &quot;}, {@code &apos;}, {@code &nbsp;} and numeric ones. */
    static String entities(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            int semi = c == '&' ? s.indexOf(';', i) : -1;
            if (semi < 0 || semi - i > 10) {
                out.append(c);
                i++;
                continue;
            }
            String name = s.substring(i + 1, semi);
            String decoded = switch (name) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                case "nbsp" -> " ";
                default -> numeric(name);
            };
            if (decoded == null) {
                out.append(c);
                i++;
            } else {
                out.append(decoded);
                i = semi + 1;
            }
        }
        return out.toString();
    }

    private static String numeric(String name) {
        if (!name.startsWith("#") || name.length() < 2) {
            return null;
        }
        try {
            int cp = name.charAt(1) == 'x' || name.charAt(1) == 'X'
                    ? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1));
            return Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * A CSS colour, {@code #rgb}, {@code #rrggbb}, {@code #rrggbbaa}, {@code rgb(...)} or {@code rgba(...)}, as the
     * colour it names: a pasted document's content, which means itself in every theme. {@code was} for anything else
     * (a name, {@code inherit}, a variable), rather than a guess.
     */
    static Color colour(String css, Color was) {
        String v = css.trim().toLowerCase(Locale.ROOT);
        try {
            if (v.startsWith("#")) {
                String h = v.substring(1);
                if (h.length() == 3) {
                    h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
                }
                if (h.length() == 6) {
                    return Color.rgb(Integer.parseInt(h, 16));
                }
                if (h.length() == 8) {
                    int rgba = (int) Long.parseLong(h, 16);
                    return Color.argb((rgba >>> 8) | (rgba << 24));
                }
                return was;
            }
            if (v.startsWith("rgb")) {
                int open = v.indexOf('(');
                int close = v.indexOf(')');
                if (open < 0 || close < open) {
                    return was;
                }
                String[] parts = v.substring(open + 1, close).split("[,\\s/]+");
                if (parts.length < 3) {
                    return was;
                }
                float r = component(parts[0]);
                float g = component(parts[1]);
                float b = component(parts[2]);
                float a = parts.length > 3 ? alpha(parts[3]) : 1f;
                return Color.rgba(r, g, b, a);
            }
        } catch (NumberFormatException e) {
            return was;
        }
        return was;
    }

    private static float component(String s) {
        if (s.endsWith("%")) {
            return clamp(Float.parseFloat(s.substring(0, s.length() - 1)) / 100f);
        }
        return clamp(Float.parseFloat(s) / 255f);
    }

    private static float alpha(String s) {
        if (s.endsWith("%")) {
            return clamp(Float.parseFloat(s.substring(0, s.length() - 1)) / 100f);
        }
        return clamp(Float.parseFloat(s));
    }

    private static float clamp(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
