package dev.vexelray.gui.automation;

import dev.vexelray.gui.recorder.Capture;
import dev.vexelray.gui.recorder.ExportZip;
import dev.vexelray.gui.recorder.Recorder;

import dev.vexelray.runtime.automation.AutomationServer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code export <path> [from <seq> to <seq>] [--text]}: the capture written as one zip (docs/plans/export.md,
 * *Export*; {@link ExportZip}). The verb the Inspector's <i>Export…</i> and a debug menu's <i>Export diagnostics…</i>
 * are to call, and an agent can. Writes a file the caller names, so it needs the control capability, not only
 * diagnostics, but never the hand.
 */
final class Exports {

    static final String HELP = String.join("\n",
            "export <path> [from <seq> to <seq>] [--text]",
            "                         write the capture as one zip (summary.md first); a directory gets",
            "                         <app>-<time>.zip; --text keeps the tree's text, which is otherwise its length");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    private Exports() {
    }

    static String answer(Capture capture, String rest) {
        if (capture == null) {
            return "err nothing captured to export: capture takes one, as the debug.capture chord does";
        }
        String[] words = rest.trim().isEmpty() ? new String[0] : rest.trim().split("\\s+");
        String target = null;
        long from = -1;
        long to = -1;
        boolean text = false;
        try {
            for (int i = 0; i < words.length; i++) {
                String w = words[i];
                if (w.equals("--text")) {
                    text = true;
                } else if ((w.equals("from") || w.equals("to")) && i + 1 < words.length) {
                    long v = Long.parseLong(words[++i]);
                    if (w.equals("from")) {
                        from = v;
                    } else {
                        to = v;
                    }
                } else if (target == null) {
                    target = w;
                } else {
                    return "err export takes <path> [from <seq> to <seq>] [--text], not '" + w + "'";
                }
            }
        } catch (NumberFormatException e) {
            return "err from and to take a seq";
        }
        if (target == null) {
            return "err export takes a path: a .zip, or a directory to put one in";
        }
        if ((from < 0) != (to < 0) || from > to) {
            return "err export narrows with both from <seq> and to <seq>, from no later than to";
        }
        Path path = Path.of(target);
        if (Files.isDirectory(path) || target.endsWith("/") || target.endsWith("\\")) {
            path = path.resolve(app() + "-" + STAMP.format(java.time.Instant.ofEpochMilli(capture.wallNanos()
                    / 1_000_000L)) + ".zip");
        }
        Recorder rows = from < 0 ? capture.rows() : capture.rows().slice(from, to);
        try {
            ExportZip.Written w = ExportZip.write(path, capture, rows, about(), text);
            return "ok export=" + w.path().toAbsolutePath() + " bytes=" + w.bytes() + " rows=" + w.rows()
                    + " capture=" + capture.number() + " files=" + ExportZip.FILES.size()
                    + " text=" + (text ? "kept" : "redacted")
                    + " narrowed=" + (from < 0 ? "no" : from + ".." + to);
        } catch (IOException e) {
            return "err could not write " + path + ": " + e.getMessage();
        }
    }

    private static String app() {
        String app = System.getProperty("vexelray.app", System.getProperty("app.name", "vexelray"));
        return app.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** What a reader cold needs to know of the run, from what this process can say of itself. */
    private static List<String> about() {
        List<String> about = new ArrayList<>();
        about.add("os: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " "
                + System.getProperty("os.arch"));
        about.add("java: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        try {
            about.add("presenter: " + dev.vexelray.os.NativePlatform.current().presenter().orElse("vulkan swapchain"));
        } catch (RuntimeException | LinkageError e) {
            about.add("presenter: unknown (no vexelray-os platform)");
        }
        about.add("protocol: " + AutomationServer.PROTOCOL);
        about.add("build: not stamped (history-by-build's source stamps are not on this socket)");
        about.add("gpu and scale: not recorded in the rows");
        return about;
    }
}
