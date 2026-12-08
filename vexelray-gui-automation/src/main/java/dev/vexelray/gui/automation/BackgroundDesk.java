package dev.vexelray.gui.automation;

import dev.vexelray.os.BackgroundRun;
import dev.vexelray.runtime.automation.AutomationServer;
import dev.vexelray.runtime.automation.Desk;

import java.util.function.Supplier;

/**
 * The desk a window runs at: vexelray-os's background run, its tray entry, which way the windows face, its
 * announcements and what keeps it awake (docs/plans/check-in.md). vexelray-runtime-automation's server names no OS
 * binding and is handed this; a headless runtime hands none, and nobody can check in to it (vexelray-framework's
 * runtime-migration.md, MQ5).
 *
 * <p>Installed by the window's verbs as they are made ({@link Automation}, {@link Windows}), so every host that serves a
 * window gets it without naming it, before its first socket opens.
 */
final class BackgroundDesk implements Desk {

    static final BackgroundDesk INSTANCE = new BackgroundDesk();

    private BackgroundDesk() {
    }

    /** Hand the server this desk. Idempotent. */
    static void install() {
        AutomationServer.desk(INSTANCE);
    }

    @Override
    public boolean active() {
        return BackgroundRun.active();
    }

    @Override
    public void menu(Supplier<String> label, Runnable chosen) {
        BackgroundRun.addMenuItem(label, chosen);
    }

    @Override
    public void onAnnouncementClicked(Runnable run) {
        BackgroundRun.onAnnouncementClicked(run);
    }

    @Override
    public void face(Facing to) {
        BackgroundRun.presence(to == Facing.PERSON ? BackgroundRun.Presence.PERSON : BackgroundRun.Presence.AGENT);
    }

    @Override
    public void announce(String title, String text) {
        BackgroundRun.announce(title, text);
    }

    @Override
    public Held hold() {
        BackgroundRun.Held held = BackgroundRun.hold();
        return held::close;
    }
}
