package dev.vexelray.gui.core.text;

import dev.vexelray.gui.core.TextClipboard;

import java.util.List;

/**
 * How a paste becomes text and spans (docs/plans/rich-text.md §3). Reading HTML is a parser, and the framework holds no
 * opinion on markup, so a field reads through one of these, which the application may install
 * ({@code TextField.clipReader}). {@link #SPANS} is the default; {@link #PLAIN} takes the text alone.
 */
@FunctionalInterface
public interface ClipReader {

    /**
     * What a paste inserts: the text, and the spans over it with offsets from its start.
     *
     * @param text  what is inserted
     * @param spans over {@code text}, offsets from 0
     */
    record Pasted(String text, List<Span> spans) {
        public Pasted {
            spans = List.copyOf(spans);
        }

        /** Text with no formatting. */
        public static Pasted plain(String text) {
            return new Pasted(text == null ? "" : text, List.of());
        }
    }

    /** {@code clip} as a paste. */
    Pasted read(TextClipboard.Clip clip);

    /**
     * The HTML when the clipboard carries it, through {@link SpanHtml#read}, keeping only what spans can hold; the
     * plain text otherwise.
     */
    ClipReader SPANS = clip -> clip.html() != null && !clip.html().isBlank()
            ? SpanHtml.read(clip.html()) : Pasted.plain(clip.plain());

    /** The plain text, whatever else the clipboard carries. */
    ClipReader PLAIN = clip -> Pasted.plain(clip.plain());
}
