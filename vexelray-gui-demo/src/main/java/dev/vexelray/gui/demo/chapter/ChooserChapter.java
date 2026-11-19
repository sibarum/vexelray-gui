package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Timing;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.style.Role;
import dev.vexelray.gui.demo.Chapter;
import dev.vexelray.gui.demo.Console;
import dev.vexelray.gui.demo.Stage;
import dev.vexelray.gui.demo.Ui;
import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.style.Hex;
import dev.vexelray.gui.widget.Check;
import dev.vexelray.gui.widget.Field;
import dev.vexelray.gui.widget.Lattice;
import dev.vexelray.gui.widget.NumberField;
import dev.vexelray.gui.widget.RadioGroup;
import dev.vexelray.gui.widget.Segment;
import dev.vexelray.gui.widget.Select;
import dev.vexelray.gui.widget.SelectionModel;
import dev.vexelray.gui.widget.Slider;
import dev.vexelray.text.TextLayout;
import sibarum.kronometer.Dur;
import sibarum.kronometer.anim.Ease;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleFunction;

/**
 * Choosing: the same question in three shapes, and which one is right is a fact about how many answers there are.
 *
 * <p>Three controls across the top ask <em>which of these?</em> and differ only in that. A {@code Segment} shows
 * all of them, which is right for three words and impossible for three hundred. A {@code Select} hides all but
 * the chosen one, which costs a click to see the alternatives and buys a control that is one line high whatever
 * the list holds. The third is the same {@code Select} over ten thousand options, and the counter under it is the
 * argument: the popup holds a screenful of rows however long the list is, because it <em>is</em> a
 * {@code ListView}.
 *
 * <p>The second card is the claim worth the page. <b>Multi-select is not a fourth control</b> — it is the same
 * {@code Select} handed a {@code SelectionModel.range()} instead of a {@code single()}. Everything that differs
 * follows from that one answer, and the keyboard is where it shows: in the single-choice popups an arrow key
 * selects where it lands, and in this one it moves an outlined cursor and chooses nothing until Space says so.
 * That is one call in the widget, not a branch — {@code lead} degrades to {@code at} wherever only one thing may
 * be held.
 *
 * <p>The console separates the two events every chooser has and most conflate. Moving through the options prints
 * a <em>preview</em>; the popup closing on a choice prints one <em>commit</em>. Escape prints neither and puts
 * back what the popup opened with, which is why a preview can be free with itself.
 *
 * <p>The last card is the commit protocol ({@code Field}): a hex colour, a number and a slider's typed entry, each
 * agreeing a value only on Enter or focus leaving and putting it back on Escape or nonsense — beside a
 * {@code RadioGroup} and a select-all {@code Check} whose mixed state the application computes.
 */
public final class ChooserChapter implements Chapter {

    /** A shading mode: three words, so all three go on show. */
    private enum Shading { SOLID, ADDITIVE, SSS }

    private static final List<String> SIZES =
            List.of("Extra small", "Small", "Medium", "Large", "Extra large", "Enormous");

    private static final List<String> TAGS = List.of(
            "annotated", "archived", "binary", "compressed", "draft", "encrypted",
            "generated", "indexed", "linked", "pinned", "shared", "signed");

    /** What the counter last said, so a line that has not changed is not written again. */
    private String lastCount = "";

    @Override
    public String title() {
        return "Choosers";
    }

    @Override
    public String blurb() {
        return "One of a handful with all of them on show, one of ten thousand behind a chevron, and several at "
                + "once — which is the same control in a different mode, not a different control. And a number "
                + "that may only rest on a lattice, with the lattice on the track. Then typed values that commit or "
                + "revert, a radio group that is one tab stop, and a box with a third state.";
    }

    @Override
    public Node build(Stage stage) {
        Gui gui = stage.gui();
        Console console = stage.console();

        // ---- all on show ------------------------------------------------------------------------------------

        Segment<Shading> shading = new Segment<>(gui);
        for (Shading s : Shading.values()) {
            shading.option(word(s.name()), s);
        }
        gui.mailbox(Segment.CHANGED, shading.address(),
                s -> console.good("shading: " + word(((Shading) s.value()).name())));

        // ---- one of a handful, behind a chevron -------------------------------------------------------------

        Select<String> size = new Select<>(gui, s -> s);
        size.options(SIZES).placeholder("Pick a size").show("Medium");
        gui.mailbox(Select.CHANGED, size.address(), c -> console.note("size preview: " + oneOf(c.chosen())));
        gui.mailbox(Select.COMMITTED, size.address(), c -> console.good("size chosen: " + oneOf(c.chosen())));

        // ---- one of ten thousand, at the same cost ----------------------------------------------------------

        List<String> many = new ArrayList<>(10_000);
        for (int i = 0; i < 10_000; i++) {
            many.add("swatch-" + String.format("%05d", i));
        }
        Select<String> deep = new Select<>(gui, s -> s);
        deep.options(many).placeholder("Pick a swatch").show("swatch-06000");
        gui.mailbox(Select.COMMITTED, deep.address(), c -> console.good("swatch chosen: " + oneOf(c.chosen())));

        Node counter = gui.text("").width(Length.FILL).height(Length.rem(1.5f))
                .textSize(Length.rem(0.9375f)).textColor(Role.DIM)
                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE);
        // Read on every published layout, written only when it changed — a text write invalidates the layout that
        // produced it, so a counter that wrote unconditionally would relayout for ever.
        Seams.of(gui).layout().onCommit(snapshot -> {
            String now = many.size() + " options  ·  " + deep.list().realizedRows() + " rows exist  ·  "
                    + (deep.isOpen() ? "open" : "shut");
            if (!now.equals(lastCount)) {
                lastCount = now;
                counter.text(now);
            }
        });

        // ---- several at once, which is the same control ------------------------------------------------------

        Select<String> tags = new Select<>(gui, s -> s, SelectionModel.range());
        tags.options(TAGS).placeholder("No tags");
        // A framework cannot write "3 selected" — that is an English sentence, and minting one is the same
        // category of mistake as minting a colour. An application knows what its things are called, so it says.
        tags.summary(chosen -> chosen.size() <= 2
                ? String.join(", ", chosen)
                : chosen.size() + " tags");
        gui.mailbox(Select.CHANGED, tags.address(), c -> console.note("tags now: " + (c.chosen().isEmpty() ? "none"
                : String.join(", ", c.chosen().stream().map(String::valueOf).toList()))));
        gui.mailbox(Select.COMMITTED, tags.address(), c -> console.good("tags committed: " + c.chosen().size()));

        Node choosers = gui.row().width(Length.FILL).height(Length.AUTO).gap(Ui.GAP)
                .alignItems(AlignItems.START).scroll(false, false)
                .children(
                        field(gui, "Shading", Length.grow(1), shading.node()),
                        field(gui, "Size", Length.grow(1), size.node()),
                        field(gui, "Swatch", Length.grow(1), deep.node()));

        Node notes = Ui.strip(gui,
                Ui.heading(gui, "Why there are two shapes and not one styled two ways"),
                Ui.prose(gui, "A menu hides every option but the chosen one, so it costs a click and a guess to "
                        + "find out what the alternatives even are — fine for a long list, wrong for three "
                        + "words. Three switches say the wrong thing in the other direction: nothing in their "
                        + "shape forbids turning two on, so the exclusivity lives in a handler and the user "
                        + "meets it by being corrected. Picking between a Segment and a Select is picking which "
                        + "of those costs you can afford, and it is decided by the number of options."),
                Ui.heading(gui, "A cursor is not a selection"),
                Ui.prose(gui, "Open the tags and press Down twice: an outline moves and nothing is chosen. "
                        + "Space flips whatever it is on, Shift+Down ranges, Escape puts back what the popup "
                        + "opened with. In the two single-choice popups the same Down key selects where it "
                        + "lands — the widget makes one call either way, because an operation a mode does not "
                        + "permit degrades to the nearest one it does. Without that fourth operation the only "
                        + "way to reach the fourth tag would be to select it, and reaching it is exactly what "
                        + "must not select it."),
                Ui.controls(gui,
                        Ui.label(gui, "Try:", Length.rem(3)),
                        Ui.button(gui, "Open the swatches", () -> {
                            deep.open();
                            console.note("opened at swatch-06000 — the popup scrolled to the value, not to the "
                                    + "top, and built the rows around it");
                        }),
                        Ui.button(gui, "Tag it twice", () -> {
                            tags.selection().set(List.of("draft", "pinned"));
                            console.note("set from the application: no commit, because nobody chose");
                        }),
                        Ui.button(gui, "Clear the tags", () -> {
                            tags.selection().clear();
                            console.note("cleared");
                        })));

        // ---- a number on a lattice ---------------------------------------------------------------------------

        Timing settle = Timing.millis(140, Timing.Curve.OUT_CUBIC);
        // Four zooms an octave apart: the lattice is four points across the whole card, and the track says so.
        Node zoom = lattice(gui, console, "Zoom", Lattice.intervals(3), settle, 2f / 3f,
                f -> Math.round(25 * Math.pow(2, f * 3)) + "%");
        // Fifty steps: too close to dot every one at this width, so the ticks thin like a ruler's, and the hold is
        // slight.
        Node opacity = lattice(gui, console, "Opacity", Lattice.intervals(50), settle, 0.8f,
                f -> Math.round(f * 100) + "%");
        // Octaves again, but here the scale is the point: an eighth to eight, the same travel per doubling.
        Node speed = lattice(gui, console, "Speed", Lattice.intervals(6), settle, 0.5f,
                f -> speed(Math.pow(2, Math.round(f * 6) - 3)));
        Node free = lattice(gui, console, "Free", Lattice.none(), settle, 0.35f,
                f -> String.format(java.util.Locale.ROOT, "%.3f", f));

        Node numbers = Ui.strip(gui,
                Ui.heading(gui, "A number on a lattice"),
                zoom, opacity, speed, free,
                Ui.prose(gui, "Each track is told where its value may rest, and draws those places. Drag across "
                        + "Zoom: the thumb holds at each dot for a fifth of the gap and crosses the rest a little "
                        + "faster than the pointer, so the steps are felt rather than leapt between, and on "
                        + "release it settles onto the one the value names. The hold is a share of the gap, not "
                        + "a distance, so Opacity's fifty points barely hold at all — and Free, which has no "
                        + "points, is the same code with nothing to rest on. Click a track and use the arrow "
                        + "keys to step one point."));

        return gui.column().width(Length.FILL).height(Length.FILL).gap(Ui.GAP)
                .children(
                        Ui.strip(gui, Ui.heading(gui, "One of these"), choosers, counter),
                        Ui.strip(gui, Ui.heading(gui, "Several of these — the same control, a different mode"),
                                field(gui, "Tags", Length.rem(18), tags.node())),
                        numbers,
                        commits(gui, console),
                        notes);
    }

    // ---- commit or revert --------------------------------------------------------------------------------------

    /**
     * Typed values, a radio group and a tri-state box: the commit protocol, and the two choosers whose invariants are
     * about the keyboard and about a third state rather than about how they look.
     */
    private static Node commits(Gui gui, Console console) {
        // A colour typed as hex: a Field of Color, the same protocol as a NumberField with a different T.
        Field<Color> tint = new Field<>(gui, Hex.parse("#ff8800").orElseThrow(),
                Field.Format.of(Hex::parse, Hex::format)).name("tint");
        tint.node().width(Length.rem(7));
        gui.mailbox(Field.CHANGED, tint.address(), c -> console.good("tint agreed: " + Hex.format((Color) c.value())));

        NumberField width = new NumberField(gui, 1.5, 0.1, 0, 10).name("width");
        gui.mailbox(NumberField.CHANGED, width.address(), c -> console.good("width agreed: " + c.value()));

        // A slider with a typed entry beside it: two views of one value, each showing what the other agreed.
        Slider level = new Slider(gui, 0.5f).lattice(Lattice.intervals(100));
        Field<Integer> entry = new Field<>(gui, 50, Field.Format.of(ChooserChapter::percent, v -> v + "%"))
                .clamp(v -> Math.clamp(v, 0, 100))
                .step((v, direction) -> v + direction)
                .name("level");
        entry.node().width(Length.rem(4));
        gui.mailbox(Field.CHANGED, entry.address(), c -> {
            level.show((Integer) c.value() / 100f);
            console.good("level typed: " + c.value() + "%");
        });
        gui.mailbox(Slider.CHANGED, level.address(), c -> entry.show((int) Math.round(c.value() * 100)));

        Node typed = gui.row().width(Length.FILL).height(Length.AUTO).gap(Ui.GAP)
                .alignItems(AlignItems.START).scroll(false, false)
                .children(
                        field(gui, "Tint (hex)", Length.rem(8), tint.node()),
                        field(gui, "Width (0–10)", Length.rem(6), width.node()),
                        field(gui, "Level", Length.grow(1), gui.row().width(Length.FILL).height(Length.AUTO)
                                .gap(Length.rem(0.75f)).alignItems(AlignItems.CENTER).scroll(false, false)
                                .children(level.node().width(Length.grow(1)), entry.node())));

        RadioGroup<String> units = new RadioGroup<String>(gui)
                .option("Millimetres", "mm").option("Centimetres", "cm").option("Inches", "in")
                .name("units");
        gui.mailbox(RadioGroup.CHANGED, units.address(), c -> console.good("units: " + c.value()));

        // A select-all over three: mixed is the application's to say, because only it can see the three.
        Check all = new Check(gui, "All subtitles", Check.State.OFF).name("all");
        List<Check> each = List.of(
                new Check(gui, "English", Check.State.ON).name("english"),
                new Check(gui, "Deutsch", Check.State.OFF).name("deutsch"),
                new Check(gui, "Français", Check.State.OFF).name("francais"));
        Runnable summarise = () -> {
            long on = each.stream().filter(Check::checked).count();
            all.show(on == 0 ? Check.State.OFF : on == each.size() ? Check.State.ON : Check.State.MIXED);
        };
        summarise.run();
        gui.mailbox(Check.CHANGED, all.address(), c -> {
            // The box resolved by a click: checked from mixed, never unchecked. The three follow it.
            each.forEach(one -> one.show(c.state()));
            console.good("all subtitles: " + c.state().word());
        });
        for (Check one : each) {
            gui.mailbox(Check.CHANGED, one.address(), c -> {
                summarise.run();
                console.note(c.check().substring(c.check().lastIndexOf('.') + 1) + ": " + c.state().word() + ", so all is " + all.state().word());
            });
        }
        Node checks = gui.column().width(Length.AUTO).height(Length.AUTO).gap(Length.rem(0.25f))
                .scroll(false, false)
                .children(all.node(),
                        gui.column().width(Length.AUTO).height(Length.AUTO).gap(Length.rem(0.25f))
                                .padding(Length.rem(0), Length.rem(1.2f)).scroll(false, false)
                                .children(each.stream().map(Check::node).toArray(Node[]::new)));

        // Named, so a driver can reach each one by what it is rather than by a ref that means nothing next run.
        gui.landmark("commit.tint", tint.node());
        gui.landmark("commit.width", width.node());
        gui.landmark("commit.level", entry.node());
        gui.landmark("commit.units", units.node());
        gui.landmark("commit.all", all.node());
        gui.landmark("commit.english", each.get(0).node());
        gui.landmark("commit.deutsch", each.get(1).node());
        gui.landmark("commit.francais", each.get(2).node());

        Node pickers = gui.row().width(Length.FILL).height(Length.AUTO).gap(Ui.GAP)
                .alignItems(AlignItems.START).scroll(false, false)
                .children(
                        field(gui, "Units", Length.rem(10), units.node()),
                        field(gui, "Subtitles", Length.rem(12), checks));

        return Ui.strip(gui,
                Ui.heading(gui, "Commit or revert"),
                typed,
                Ui.prose(gui, "What is on screen and what has been agreed are two things. Type half a colour into "
                        + "Tint — #ff8 is not one yet — and nothing is judged until Enter or a click elsewhere; "
                        + "type nonsense and the agreed value comes back; press Escape and it comes back without "
                        + "committing. Up and Down step Width and Level, exactly, and each typed commit is one "
                        + "Ctrl+Z. The slider and the entry beside it are two views of one value, and each only "
                        + "shows what the other agreed."),
                pickers,
                Ui.prose(gui, "Tab reaches the units once, on the chosen one, and the next Tab leaves; the arrow "
                        + "keys walk within them and choose as they go. Tick one subtitle and All goes mixed — "
                        + "the application said so, because only it can see the three. Click a mixed All and it "
                        + "checks, never unchecks."));
    }

    /** {@code "40"}, {@code "40%"} or {@code " 40 % "} as forty; anything else is no percentage. */
    private static java.util.Optional<Integer> percent(String text) {
        String s = text.strip();
        if (s.endsWith("%")) {
            s = s.substring(0, s.length() - 1).strip();
        }
        try {
            return java.util.Optional.of(Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return java.util.Optional.empty();
        }
    }

    /** A captioned slider on {@code lattice}, with its value read out beside it in the caller's words. */
    private static Node lattice(Gui gui, Console console, String caption, Lattice lattice, Timing settle,
                                float initial, DoubleFunction<String> text) {
        Node readout = gui.text("").width(Length.rem(4)).height(Length.rem(1.5f))
                .textSize(Length.rem(0.875f))
                .align(TextLayout.HAlign.RIGHT, TextLayout.VAlign.MIDDLE);
        Slider slider = new Slider(gui, initial).lattice(lattice).transition(settle);
        readout.text(text.apply(slider.value()));
        gui.mailbox(Slider.CHANGED, slider.address(), c -> {
            float f = (float) c.value();
            readout.text(text.apply(f));
            console.note(caption.toLowerCase(java.util.Locale.ROOT) + ": " + text.apply(f));
        });
        return gui.row().width(Length.FILL).height(Length.AUTO).gap(Length.rem(0.75f))
                .alignItems(AlignItems.CENTER).scroll(false, false)
                .children(
                        gui.text(caption).width(Length.rem(5)).height(Length.rem(1.5f))
                                .textSize(Length.rem(0.875f))
                                .textColor(Role.DIM)
                                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE),
                        slider.node().width(Length.grow(1)),
                        readout);
    }

    /** A playback speed as people say it: ⅛× is "1/8×", not "0.125×". */
    private static String speed(double s) {
        return s >= 1 ? Math.round(s) + "×" : "1/" + Math.round(1 / s) + "×";
    }

    /**
     * A captioned control in a column, so the three across the top line up on their labels.
     *
     * <p>The width is the caller's because the two uses want different answers: three side by side share what
     * the card has ({@code grow}), and one on its own would look absurd stretched to the same width, so it
     * states a size. A control that decided this for itself would be wrong in one of the two places.
     */
    private static Node field(Gui gui, String caption, Length width, Node control) {
        return gui.column().width(width).height(Length.AUTO).gap(Length.rem(0.25f))
                .scroll(false, false)
                .children(
                        gui.text(caption).width(Length.FILL).height(Length.rem(1.25f))
                                .textSize(Length.rem(0.8125f))
                                .textColor(Role.FAINT)
                                .align(TextLayout.HAlign.LEFT, TextLayout.VAlign.MIDDLE),
                        control);
    }

    /** The one thing in a set, or a word for none — the read-out a single-choice console line wants. */
    private static String oneOf(Set<?> chosen) {
        return chosen.isEmpty() ? "nothing" : String.valueOf(chosen.iterator().next());
    }

    /** {@code EXTRA_LARGE} as {@code Extra large}: an enum constant is not a label until somebody says so. */
    private static String word(String constant) {
        String lower = constant.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        return constant.length() <= 3
                ? constant                                  // SSS stays SSS
                : Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }
}
