package dev.vexelray.gui.core.text;

import dev.vexelray.text.FontSet;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Something a formatting command turns on or off over a range: bold, italic, underline, or an effect by key
 * (docs/plans/rich-text.md §4). Each says how a span carries it, so toggling one is a fact of the attribute and never a
 * case somewhere else.
 *
 * <p>Colour and background are not attributes here: they are set, not toggled, and stay what {@link Span#remap} makes
 * of them as text is typed.
 */
public interface Attribute {

    /** Whether {@code span} carries this. */
    boolean in(Span span);

    /** A span of this alone over {@code [start, end)}. */
    Span over(int start, int end);

    /** {@code span} without this, or null when it would carry nothing at all. */
    Span without(Span span);

    /** The three every rich editor has. */
    enum Style implements Attribute {
        /** Weight 600 and over. */
        BOLD {
            @Override
            public boolean in(Span s) {
                return s.weight() >= 600;
            }

            @Override
            public Span over(int start, int end) {
                return Span.bold(start, end);
            }

            @Override
            public Span without(Span s) {
                return nothing(new Span(s.start(), s.end(), s.fg(), s.bg(), s.underline(), 0, s.slope(), s.effect()));
            }
        },
        /** Italic or oblique. */
        ITALIC {
            @Override
            public boolean in(Span s) {
                return s.slope() == FontSet.Slope.ITALIC || s.slope() == FontSet.Slope.OBLIQUE;
            }

            @Override
            public Span over(int start, int end) {
                return Span.italic(start, end);
            }

            @Override
            public Span without(Span s) {
                return nothing(new Span(s.start(), s.end(), s.fg(), s.bg(), s.underline(), s.weight(), null,
                        s.effect()));
            }
        },
        /** A plain underline. */
        UNDERLINE {
            @Override
            public boolean in(Span s) {
                return s.underline();
            }

            @Override
            public Span over(int start, int end) {
                return Span.underline(start, end);
            }

            @Override
            public Span without(Span s) {
                return nothing(new Span(s.start(), s.end(), s.fg(), s.bg(), false, s.weight(), s.slope(),
                        s.effect()));
            }
        }
    }

    Attribute BOLD = Style.BOLD;
    Attribute ITALIC = Style.ITALIC;
    Attribute UNDERLINE = Style.UNDERLINE;

    /** The effect {@code key} as an attribute: the node's {@link Effect} of that key draws what carries it. */
    static Attribute effect(String key) {
        return new EffectKey(Objects.requireNonNull(key, "key"));
    }

    /** An effect by key. */
    record EffectKey(String key) implements Attribute {
        @Override
        public boolean in(Span s) {
            return key.equals(s.effect());
        }

        @Override
        public Span over(int start, int end) {
            return Span.effect(start, end, key);
        }

        @Override
        public Span without(Span s) {
            return nothing(new Span(s.start(), s.end(), s.fg(), s.bg(), s.underline(), s.weight(), s.slope(), null));
        }
    }

    /** {@code s}, or null when it carries nothing. */
    private static Span nothing(Span s) {
        return s.fg() == null && s.bg() == null && !s.underline() && s.weight() == 0 && s.slope() == null
                && s.effect() == null ? null : s;
    }

    /** The attributes {@code span} carries. */
    static Set<Attribute> of(Span span) {
        Set<Attribute> out = new LinkedHashSet<>();
        for (Style s : Style.values()) {
            if (s.in(span)) {
                out.add(s);
            }
        }
        if (span.effect() != null) {
            out.add(effect(span.effect()));
        }
        return out;
    }

    /** The attributes in force at character {@code i}: every one some span over it carries. */
    static Set<Attribute> at(List<Span> spans, int i) {
        Set<Attribute> out = new LinkedHashSet<>();
        for (Span s : spans) {
            if (s.covers(i)) {
                out.addAll(of(s));
            }
        }
        return Set.copyOf(out);
    }

    /** Whether every character of {@code [start, end)} carries {@code a}; false for an empty range. */
    static boolean covers(List<Span> spans, Attribute a, int start, int end) {
        if (end <= start) {
            return false;
        }
        for (int i = start; i < end; i++) {
            boolean here = false;
            for (Span s : spans) {
                if (s.covers(i) && a.in(s)) {
                    here = true;
                    break;
                }
            }
            if (!here) {
                return false;
            }
        }
        return true;
    }

    /** {@code spans} with {@code a} taken off {@code [start, end)}: each span that carries it split around the range. */
    static List<Span> strip(List<Span> spans, Attribute a, int start, int end) {
        List<Span> out = new ArrayList<>(spans.size() + 2);
        for (Span s : spans) {
            if (!a.in(s) || s.end() <= start || s.start() >= end) {
                out.add(s);
                continue;
            }
            if (s.start() < start) {
                out.add(cut(s, s.start(), start));
            }
            Span inner = a.without(cut(s, Math.max(s.start(), start), Math.min(s.end(), end)));
            if (inner != null) {
                out.add(inner);
            }
            if (s.end() > end) {
                out.add(cut(s, end, s.end()));
            }
        }
        return out;
    }

    /**
     * {@code spans} with {@code a} over all of {@code [start, end)}: a span of it alone, joined to one of it alone that
     * it touches, so typing a bold word is one span and not one per letter.
     */
    static List<Span> add(List<Span> spans, Attribute a, int start, int end) {
        if (end <= start) {
            return spans;
        }
        List<Span> out = new ArrayList<>(strip(spans, a, start, end));
        int lo = start;
        int hi = end;
        for (int k = out.size() - 1; k >= 0; k--) {
            Span s = out.get(k);
            if (s.equals(a.over(s.start(), s.end())) && (s.end() == lo || s.start() == hi)) {
                lo = Math.min(lo, s.start());
                hi = Math.max(hi, s.end());
                out.remove(k);
            }
        }
        out.add(a.over(lo, hi));
        return out;
    }

    private static Span cut(Span s, int start, int end) {
        return new Span(start, end, s.fg(), s.bg(), s.underline(), s.weight(), s.slope(), s.effect());
    }
}
