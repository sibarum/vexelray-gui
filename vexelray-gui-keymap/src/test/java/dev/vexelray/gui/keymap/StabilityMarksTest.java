package dev.vexelray.gui.keymap;

import dev.vexelray.gui.core.StabilityMarks;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every public member of {@link Keymap}, which an application is handed, carries a
 * {@link dev.vexelray.gui.core.Stability} mark, and the census in {@code docs/reference/stability.md} says the same:
 * the keymap module's share of the rule vexelray-gui-core's {@code StabilityMarksTest} holds for {@code Gui} and
 * {@code Settings}.
 */
class StabilityMarksTest {

    @Test
    void everyPublicMemberOfKeymapIsMarked() {
        assertEquals(List.of(), StabilityMarks.unmarked(StabilityMarks.marks(Keymap.class)),
                "public on Keymap with no @Stability: mark it FROZEN or EXPERIMENTAL (docs/reference/stability.md)");
    }

    @Test
    void theCensusSaysWhatTheMarksSay() {
        StabilityMarks.drift(Keymap.class, StabilityMarks.marks(Keymap.class), StabilityMarks.census(Keymap.class))
                .ifPresent(drift -> {
                    throw new AssertionError(drift);
                });
    }
}
