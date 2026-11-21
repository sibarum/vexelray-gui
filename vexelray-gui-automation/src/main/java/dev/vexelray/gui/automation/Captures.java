package dev.vexelray.gui.automation;

import dev.vexelray.gui.recorder.Capture;
import dev.vexelray.gui.recorder.Recorder;
import dev.vexelray.gui.recorder.Replies;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The process's capture (docs/plans/export.md, *Capture*): at most one, replaced by the next. Taken by the
 * {@code debug.capture} chord in a debug run, or by an agent's {@code capture} verb; read by {@code export}.
 * Shared by every connection, as the ring it is frozen from is.
 */
final class Captures {

    static final String HELP = String.join("\n",
            "capture [reach_ms] [note]  freeze the last reach_ms (30000) of the ring and this window's tree, as the",
            "                         debug.capture chord does; a second capture replaces the first",
            "captured                 what the capture holds, without taking one");

    private final AtomicReference<Capture> last = new AtomicReference<>();
    private final AtomicLong taken = new AtomicLong();

    /** The capture, or {@code null} before the first. */
    Capture last() {
        return last.get();
    }

    /** Take one, replacing any before it. */
    Capture take(Recorder ring, long reachMs, String note, Supplier<Map.Entry<String, String>> tree) {
        Capture c = Capture.take(taken.incrementAndGet(), ring, reachMs, note, tree);
        last.set(c);
        return c;
    }

    /** The reply that says what a capture holds; {@code replaced} when it took the place of an earlier one. */
    static String describe(Capture c, boolean replaced) {
        return Replies.text(c) + (replaced ? " replaced=yes" : " replaced=no");
    }
}
