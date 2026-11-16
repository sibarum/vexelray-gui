package dev.vexelray.gui.core;

import dev.vexelray.gui.core.app.Settings;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every public member of {@link Gui} and {@link Settings}, the two of the four types an application is handed that this
 * module owns, carries a {@link Stability} mark, and the census in {@code docs/reference/stability.md} says the same
 * (vexelray-framework's {@code docs/TODO.md}, <i>the seventh surface</i>, ruled 2026-11-16). {@code TitleBar}'s and
 * {@code Keymap}'s are held the same way in their own modules.
 *
 * <p>A new public method fails the first test, naming it, until it is marked: frozen only if an application calls it or
 * it is plainly the other half of one that is called, experimental otherwise. A mark changed without the census, or the
 * census without the mark, fails the second.
 */
class StabilityMarksTest {

    @Test
    void everyPublicMemberOfGuiIsMarked() {
        assertEquals(List.of(), StabilityMarks.unmarked(StabilityMarks.marks(Gui.class)),
                "public on Gui with no @Stability: mark it FROZEN or EXPERIMENTAL (docs/reference/stability.md)");
    }

    @Test
    void everyPublicMemberOfSettingsIsMarked() {
        assertEquals(List.of(), StabilityMarks.unmarked(StabilityMarks.marks(Settings.class)),
                "public on Settings with no @Stability: mark it FROZEN or EXPERIMENTAL (docs/reference/stability.md)");
    }

    @Test
    void theCensusSaysWhatTheMarksSay() {
        for (Class<?> type : List.of(Gui.class, Settings.class)) {
            Map<String, String> marks = StabilityMarks.marks(type);
            StabilityMarks.drift(type, marks, StabilityMarks.census(type)).ifPresent(drift -> {
                throw new AssertionError(drift);
            });
        }
    }
}
