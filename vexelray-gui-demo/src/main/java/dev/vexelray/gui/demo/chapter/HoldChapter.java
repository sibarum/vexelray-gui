package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.Hold;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.demo.Chapter;
import dev.vexelray.gui.demo.Console;
import dev.vexelray.gui.demo.Stage;
import dev.vexelray.gui.demo.Ui;
import dev.vexelray.gui.keymap.Keymap;
import dev.vexelray.gui.krono.Scheduled;
import dev.vexelray.gui.widget.Button;
import sibarum.kronometer.Dur;
import sibarum.tactroller.api.Key;

import java.util.Set;

/**
 * Hold: a command that lasts as long as something is held (docs/plans/hold.md). Three consumers of one state, side by
 * side, because a hold is a clock of time held and each of them is a different function of it: a jog that moves by the
 * time held since it last looked (continuous), push to talk that is on while the hold is down and counts the holds
 * begun (discrete), and a spinner that steps once at the press and then repeats after a pause (stepped).
 *
 * <p>Each is held by its button and by a chord the demo's keymap declares ({@link #declare}), so pressing the key lights
 * the button: the look follows the command. The page runs frames only while something is held.
 */
public final class HoldChapter implements Chapter {

    private static final String JOG_BACK = "demo.jog-back";
    private static final String JOG_FORWARD = "demo.jog-forward";
    private static final String TALK = "demo.talk";
    private static final String STEP_DOWN = "demo.step-down";
    private static final String STEP_UP = "demo.step-up";

    /** How far the jog moves per second held, in percent of the timeline. */
    private static final double JOG_PER_SECOND = 25.0;
    /** A spinner's first repeat waits this long, then repeats every {@link #REPEAT_NANOS}. */
    private static final long DELAY_NANOS = 400_000_000L;
    private static final long REPEAT_NANOS = 80_000_000L;

    /**
     * The chords, declared on the gallery's keymap: function keys, which type nothing, so holding one never takes a
     * character from a field on another page. Rebindable from the key button, marked there as holds.
     */
    public static void declare(Keymap keys) {
        keys.hold(JOG_BACK, "Jog back", Shortcut.of(Key.F7));
        keys.hold(JOG_FORWARD, "Jog forward", Shortcut.of(Key.F8));
        keys.hold(TALK, "Push to talk", Shortcut.of(Key.F9));
    }

    // GUI thread or the clock's: every field below is read and written under this chapter's lock.
    private Hold back;
    private Hold forward;
    private Hold talk;
    private Hold down;
    private Hold up;
    /** How much of each jog hold's time has already moved the playhead. */
    private long backSeen;
    private long forwardSeen;
    private double position = 50.0;
    /** The spinner's value without the open hold's repeats, and what each step hold had closed when it opened. */
    private int committed;
    private long downOpenedAt;
    private long upOpenedAt;
    private Scheduled ticking;

    private Node playhead;
    private Node jogReadout;
    private Node air;
    private Node talkReadout;
    private Node value;
    private Console console;
    private Stage stage;

    @Override
    public String title() {
        return "Hold";
    }

    @Override
    public String blurb() {
        return "Commands that last as long as something is held: one state, a clock of time held, read three ways.";
    }

    @Override
    public Node build(Stage stage) {
        this.stage = stage;
        Gui gui = stage.gui();
        this.console = stage.console();
        back = Hold.idle(gui.address(JOG_BACK));
        forward = Hold.idle(gui.address(JOG_FORWARD));
        talk = Hold.idle(gui.address(TALK));
        down = Hold.idle(gui.address(STEP_DOWN));
        up = Hold.idle(gui.address(STEP_UP));

        // ---- continuous: a jog ---------------------------------------------------------------------------------

        Button jogBack = new Button(gui, "Back").holds(JOG_BACK).ripple(stage.cues());
        Button jogForward = new Button(gui, "Forward").holds(JOG_FORWARD).ripple(stage.cues());
        playhead = gui.box().width(Length.percent(50f)).height(Length.FILL).background(Role.ACCENT)
                .corner(Length.rem(0.2f));
        Node track = gui.row().width(Length.FILL).height(Length.rem(0.6f)).background(Role.WELL)
                .corner(Length.rem(0.2f)).scroll(false, false).children(playhead);
        jogReadout = gui.text("50%").textColor(Role.DIM).width(Length.rem(4f));
        Node jogCard = Ui.strip(gui,
                Ui.heading(gui, "Continuous: jog"),
                Ui.controls(gui, jogBack.node(), jogForward.node(), jogReadout),
                track,
                Ui.prose(gui, "Hold Back or Forward, or F7 or F8, and the playhead moves by the time held since the "
                        + "last frame, from the keys' own timestamps: a press and release inside one frame still "
                        + "moves it by exactly as long as it was held. Hold both and they cancel out; hold the key "
                        + "and the button together and it is one hold, not two."));

        // ---- discrete: push to talk ----------------------------------------------------------------------------

        Button talking = new Button(gui, "Hold to talk").holds(TALK).ripple(stage.cues());
        air = gui.text("Off air").textColor(Role.DIM).width(Length.rem(5f));
        talkReadout = gui.text("Not spoken yet").textColor(Role.DIM);
        Node talkCard = Ui.strip(gui,
                Ui.heading(gui, "Discrete: push to talk"),
                Ui.controls(gui, talking.node(), air, talkReadout),
                Ui.prose(gui, "On air exactly while the hold is down, from either holder. Alt-tab away mid-hold, or "
                        + "press Escape, and it ends cancelled rather than released: the button rings once to say "
                        + "it was not you that let go. A tap too quick to show On air is still counted."));

        // ---- stepped: a spinner --------------------------------------------------------------------------------

        Button minus = new Button(gui, "-").holds(STEP_DOWN).ripple(stage.cues());
        Button plus = new Button(gui, "+").holds(STEP_UP).ripple(stage.cues());
        value = gui.text("0").width(Length.rem(3f));
        Node stepCard = Ui.strip(gui,
                Ui.heading(gui, "Stepped: a spinner"),
                gui.row().gap(Length.rem(0.5f)).alignItems(AlignItems.CENTER).scroll(false, false)
                        .children(minus.node(), value, plus.node()),
                Ui.prose(gui, "One step at the press, then after a pause a step every 80 ms for as long as it is "
                        + "held. Tab to a button and hold Space: the keyboard holds it as the pointer does."));

        hear(gui, JOG_BACK, h -> back = h);
        hear(gui, JOG_FORWARD, h -> forward = h);
        hear(gui, TALK, this::talked);
        hear(gui, STEP_DOWN, h -> stepped(h, -1));
        hear(gui, STEP_UP, h -> stepped(h, +1));

        return gui.column().width(Length.FILL).height(Length.FILL).gap(Ui.GAP)
                .children(jogCard, talkCard, stepCard);
    }

    /** Hear the hold this tree calls {@code name}, by key: a hold is heard by as many as like, and owned by none. */
    private void hear(Gui gui, String name, java.util.function.Consumer<Hold> heard) {
        gui.mailbox(Hold.HELD, h -> {
            synchronized (this) {
                heard.accept(h);
                show(System.nanoTime());
            }
        }, 1, Set.of(gui.address(name)));
    }

    /** Push to talk: on air while down; every hold begun is counted, and a cancel is said as one. */
    private void talked(Hold h) {
        boolean ended = talk.down() && !h.down() || h.starts() > talk.starts() && !h.down();
        talk = h;
        if (ended && h.end() == Hold.End.CANCELLED) {
            console.say("talk cancelled: it was not let go of");
        }
    }

    /** A spinner hold: each start is a step; the open hold's repeats are committed when it ends. */
    private void stepped(Hold h, int dir) {
        Hold was = dir < 0 ? down : up;
        long begun = h.starts() - was.starts();
        if (was.down() && (!h.down() || begun > 0)) {
            committed += dir * repeats(h.heldNanos() - (dir < 0 ? downOpenedAt : upOpenedAt));
        }
        committed += (int) (dir * begun);
        if (h.down() && (begun > 0 || !was.down())) {
            if (dir < 0) {
                downOpenedAt = h.heldNanos();
            } else {
                upOpenedAt = h.heldNanos();
            }
        }
        if (dir < 0) {
            down = h;
        } else {
            up = h;
        }
    }

    /** How many repeats a hold of {@code held} gives after its first step: none before the pause, then one a period. */
    private static int repeats(long held) {
        return held < DELAY_NANOS ? 0 : 1 + (int) ((held - DELAY_NANOS) / REPEAT_NANOS);
    }

    /** Bring every readout to {@code now}, and keep the frames coming while anything is held. Under the lock. */
    private void show(long now) {
        long b = back.heldUntil(now);
        long f = forward.heldUntil(now);
        position += (f - forwardSeen - (b - backSeen)) * JOG_PER_SECOND / 1e9;
        position = Math.max(0.0, Math.min(100.0, position));
        backSeen = b;
        forwardSeen = f;
        playhead.width(Length.percent((float) position));
        jogReadout.text(Math.round(position) + "%");

        air.text(talk.down() ? "On air" : "Off air").textColor(talk.down() ? Role.ACCENT : Role.DIM);
        talkReadout.text(talk.starts() == 0 ? "Not spoken yet"
                : "Spoken " + talk.starts() + (talk.starts() == 1 ? " time" : " times")
                + (talk.down() ? "" : talk.end() == Hold.End.CANCELLED ? ", last one cancelled" : ""));

        int open = (down.down() ? -repeats(down.heldUntil(now) - downOpenedAt) : 0)
                + (up.down() ? repeats(up.heldUntil(now) - upOpenedAt) : 0);
        value.text(String.valueOf(committed + open));

        boolean anyDown = back.down() || forward.down() || down.down() || up.down();
        if (anyDown && ticking == null) {
            ticking = stage.krono().every("hold: readouts", Dur.ms(16), () -> {
                synchronized (this) {
                    show(System.nanoTime());
                }
            });
        } else if (!anyDown && ticking != null) {
            ticking.cancel();
            ticking = null;
        }
    }
}
