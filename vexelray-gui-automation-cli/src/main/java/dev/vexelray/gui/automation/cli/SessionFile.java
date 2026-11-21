package dev.vexelray.gui.automation.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * The session {@code ottermate start} leaves behind (vexelray-gui {@code docs/plans/otter.md} §3.6): which port the
 * application it launched listens on, and which processes are its, in {@code .ottermate/session} under the working
 * directory. Every later {@code ottermate} given none of {@code --port}, {@code --app}, {@code --pid} or
 * {@code --launch} attaches to it, and {@code ottermate stop} takes it down. That is what makes "one action at a time"
 * real: start once, then look, act, look, each a separate call against a live application.
 *
 * <p><b>Checked, never trusted.</b> A session file whose processes are gone is said to have ended and is removed. It is
 * never a reason to fall through to the default port: driving some other application and reporting success is the
 * failure this tool exists to prevent.
 *
 * @param pid     the process {@code start} launched (a {@code mvn} or a shell, often)
 * @param appPid  the application's own process, from its {@code hello}, or {@code -1} when it did not say
 * @param log     where the application's output goes, since nobody is reading its pipe once {@code start} returns
 */
record SessionFile(Path file, int port, long pid, long appPid, String command, Path log) {

    /** How long a stopped application is given to go quietly before it is made to. */
    private static final int GRACE_SECONDS = 5;

    /** The session file in {@code folder}, or nothing when there is none. */
    static Optional<SessionFile> read(Path folder) {
        Path file = folder.resolve("session");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        Map<String, String> kv = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq > 0) {
                    kv.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                }
            }
            return Optional.of(new SessionFile(file, Integer.parseInt(kv.getOrDefault("port", "-1")),
                    Long.parseLong(kv.getOrDefault("pid", "-1")), Long.parseLong(kv.getOrDefault("app.pid", "-1")),
                    kv.getOrDefault("command", ""), Path.of(kv.getOrDefault("log", folder.resolve("session.log")
                    .toString()))));
        } catch (IOException | RuntimeException e) {
            // Unreadable is not "no session": it is a session nobody can vouch for, and is reported as ended.
            return Optional.of(new SessionFile(file, -1, -1, -1, "", folder.resolve("session.log")));
        }
    }

    /** Write it, beside its name and moved into place, so a reader never meets half a file. */
    void write() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling("session.tmp");
        Files.writeString(tmp, String.join("\n", List.of(
                "port=" + port, "pid=" + pid, "app.pid=" + appPid, "command=" + command, "log=" + log,
                "started=" + java.time.Instant.now())) + "\n", StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Whether the application is still there: its own process when it said which, else the one launched. */
    boolean alive() {
        return running(appPid >= 0 ? appPid : pid);
    }

    private static boolean running(long pid) {
        return pid >= 0 && ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    /** The application, for a message: {@code pid 3444 on localhost:63779}. */
    String describe() {
        return "pid " + (appPid >= 0 ? appPid : pid) + " on localhost:" + port;
    }

    /**
     * Take the application down as {@code --launch} does at the end of a run, a {@code mvn} grandchild included:
     * descendants first, snapshotted before the parent goes, then the parent, then by force after the grace.
     */
    void stop() {
        for (long p : new long[]{pid, appPid}) {
            ProcessHandle.of(p).ifPresent(SessionFile::destroy);
        }
    }

    private static void destroy(ProcessHandle process) {
        if (!process.isAlive()) {
            return;
        }
        List<ProcessHandle> children = process.descendants().toList();
        children.forEach(ProcessHandle::destroy);
        process.destroy();
        try {
            process.onExit().get(GRACE_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            children.forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    /** Remove the file; quietly, since a file already gone is what was wanted. */
    void delete() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            // Nothing to do about it here; the next reader checks the processes anyway.
        }
    }
}
