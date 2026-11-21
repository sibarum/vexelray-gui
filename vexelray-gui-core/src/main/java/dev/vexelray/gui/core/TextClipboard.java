package dev.vexelray.gui.core;

/**
 * The framework's clipboard seam for text widgets — a minimal get/set over the system clipboard, kept out of
 * the input subsystem (the clipboard is a request/response service, not a device-event stream). The core ships
 * an in-memory default so widgets and tests work headless; an application installs an OS-backed implementation
 * (e.g. over {@code tactroller-clipboard}) via {@link Gui#clipboard(TextClipboard)}.
 *
 * <p><b>Formats.</b> A copy can carry HTML beside its text ({@link Clip}, docs/plans/rich-text.md §3), so a paste into
 * another rich editor keeps its formatting and one into Notepad or a terminal gets the text. {@link #get} and
 * {@link #set(String)} are the plain view of it, and an implementation that carries text alone need implement nothing
 * more: its {@link #clip()} is its text, and {@link #set(Clip)} writes the text.
 */
public interface TextClipboard {

    /**
     * What the clipboard holds: the plain text always, and the same content as an HTML fragment when the writer gave
     * one.
     *
     * @param plain the text, never null
     * @param html  an HTML fragment, or null for text alone
     */
    record Clip(String plain, String html) {
        public Clip {
            plain = plain == null ? "" : plain;
        }

        /** Text alone. */
        public static Clip plain(String text) {
            return new Clip(text, null);
        }
    }

    /** The current clipboard text, or {@code null}/empty if there is none. */
    String get();

    /** Replace the clipboard text. */
    void set(String text);

    /** What the clipboard holds, its richest format beside its text. The default is the text alone. */
    default Clip clip() {
        return Clip.plain(get());
    }

    /** Replace the clipboard with {@code clip}, every format in one write. The default writes the text alone. */
    default void set(Clip clip) {
        set(clip.plain());
    }

    /** A process-local, in-memory clipboard — the default when no OS clipboard is installed. */
    final class InMemory implements TextClipboard {
        private volatile Clip clip = Clip.plain("");

        @Override
        public String get() {
            return clip.plain();
        }

        @Override
        public void set(String text) {
            this.clip = Clip.plain(text);
        }

        @Override
        public Clip clip() {
            return clip;
        }

        @Override
        public void set(Clip clip) {
            this.clip = clip == null ? Clip.plain("") : clip;
        }
    }
}
