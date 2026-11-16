package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.StabilityMarks;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every public member of {@link TitleBar}, which an application is handed, carries a
 * {@link dev.vexelray.gui.core.Stability} mark, and the census in {@code docs/reference/stability.md} says the same:
 * the widget module's share of the rule vexelray-gui-core's {@code StabilityMarksTest} holds for {@code Gui} and
 * {@code Settings}.
 */
class StabilityMarksTest {

    @Test
    void everyPublicMemberOfTitleBarIsMarked() {
        assertEquals(List.of(), StabilityMarks.unmarked(StabilityMarks.marks(TitleBar.class)),
                "public on TitleBar with no @Stability: mark it FROZEN or EXPERIMENTAL (docs/reference/stability.md)");
    }

    @Test
    void theCensusSaysWhatTheMarksSay() {
        StabilityMarks.drift(TitleBar.class, StabilityMarks.marks(TitleBar.class), StabilityMarks.census(TitleBar.class))
                .ifPresent(drift -> {
                    throw new AssertionError(drift);
                });
    }
}
