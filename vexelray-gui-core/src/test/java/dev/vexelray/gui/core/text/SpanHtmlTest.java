package dev.vexelray.gui.core.text;

import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.style.Paint;
import dev.vexelray.gui.core.style.Theme;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Spans as HTML and back (docs/plans/rich-text.md §3). */
class SpanHtmlTest {

    private static final Color RED = Color.rgb(0xff0000);
    private static final Color YELLOW = Color.rgb(0xffff00);

    @Test
    void writingIsOneElementPerRunOfEqualAttributes() {
        String text = "a bold <word>\nred";
        List<Span> spans = List.of(Span.bold(2, 6), Span.foreground(14, 17, RED), Span.effect(7, 13, "hot"));
        String html = SpanHtml.write(text, 0, text.length(), spans, Theme.DARK);
        assertEquals("a <b>bold</b> <span data-effect=\"hot\">&lt;word&gt;</span><br>"
                + "<span style=\"color:#ff0000\">red</span>", html);
    }

    @Test
    void whatIsWrittenReadsBackAsTheSameFormatting() {
        String text = "plain bold italic under red on yellow\nsecond line";
        List<Span> spans = List.of(Span.bold(6, 17), Span.italic(11, 17), Span.underline(18, 23),
                new Span(24, 37, Paint.of(RED), Paint.of(YELLOW), false), Span.bold(38, 44), Span.effect(0, 5, "k"));
        ClipReader.Pasted back = SpanHtml.read(SpanHtml.write(text, 0, text.length(), spans, Theme.DARK));
        assertEquals(text, back.text());
        for (int i = 0; i < text.length(); i++) {
            assertEquals(format(spans, i), format(back.spans(), i), "the formatting at " + i);
        }
    }

    @Test
    void aBrowsersCopyKeepsBoldItalicAndColourAndDropsTheRest() {
        String html = "<meta charset='utf-8'><style>p{}</style><p style=\"margin:0\">Hello <span style=\"font-weight: "
                + "700; color: rgb(0, 128, 255);\">blue&nbsp;bold</span> and <em>this</em>&amp;<a href=\"x\">link</a>"
                + "</p><p>next</p><script>alert(1)</script>";
        ClipReader.Pasted p = SpanHtml.read(html);
        assertEquals("Hello blue bold and this&link\nnext", p.text());
        int blue = p.text().indexOf("blue");
        assertTrue(p.spans().contains(Span.bold(blue, blue + 9)), p.spans().toString());
        assertTrue(p.spans().contains(Span.foreground(blue, blue + 9, Color.rgb(0x0080ff))), p.spans().toString());
        int em = p.text().indexOf("this");
        assertTrue(p.spans().contains(Span.italic(em, em + 4)), p.spans().toString());
        assertEquals(3, p.spans().size(), "the link, the paragraph's margin and the script are dropped");
    }

    @Test
    void cssColoursAreTheColoursTheyName() {
        assertEquals(Color.rgb(0x112233), SpanHtml.colour("#123", null));
        assertEquals(Color.rgb(0xabcdef), SpanHtml.colour("#ABCDEF", null));
        assertEquals(Color.rgba(1f, 0f, 0f, 0.5f), SpanHtml.colour("rgba(255, 0, 0, 0.5)", null));
        assertEquals(null, SpanHtml.colour("rebeccapurple", null), "a name is not guessed at");
    }

    private static String format(List<Span> spans, int i) {
        int weight = 0;
        Object slope = null;
        boolean under = false;
        Color fg = null;
        Color bg = null;
        String effect = null;
        for (Span s : spans) {
            if (s.covers(i)) {
                weight = s.weight() != 0 ? s.weight() : weight;
                slope = s.slope() != null ? s.slope() : slope;
                under |= s.underline();
                fg = s.fg() != null ? s.fg().in(Theme.DARK) : fg;
                bg = s.bg() != null ? s.bg().in(Theme.DARK) : bg;
                effect = s.effect() != null ? s.effect() : effect;
            }
        }
        return (weight >= 600) + "/" + slope + "/" + under + "/" + fg + "/" + bg + "/" + effect;
    }
}
