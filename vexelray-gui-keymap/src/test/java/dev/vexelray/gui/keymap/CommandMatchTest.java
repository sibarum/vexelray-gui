package dev.vexelray.gui.keymap;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The palette's order: five tiers a person can learn, ties in declared order, the same answer every time. */
class CommandMatchTest {

    private record Cmd(String id, String label) {
    }

    private static List<String> ranked(String query, Cmd... cmds) {
        return CommandMatch.ranked(query, List.of(cmds), Cmd::label, Cmd::id).stream().map(Cmd::label).toList();
    }

    @Test
    void anEmptyQueryKeepsTheDeclaredOrder() {
        assertEquals(List.of("Save", "Open", "Zoom in"),
                ranked("  ", new Cmd("a", "Save"), new Cmd("b", "Open"), new Cmd("c", "Zoom in")));
    }

    @Test
    void theTiersRunPrefixWordSubstringInOrderThenId() {
        Cmd fuzzy = new Cmd("x.fuzzy", "Set table");          // s..t..a in order, nothing closer
        Cmd byId = new Cmd("sta.tus", "Nothing alike");        // only the id has it
        Cmd within = new Cmd("x.within", "Restart");           // "sta" inside a word
        Cmd word = new Cmd("x.word", "Go start");              // a word starts with it
        Cmd prefix = new Cmd("x.prefix", "Stash");             // the label starts with it
        assertEquals(List.of("Stash", "Go start", "Restart", "Set table", "Nothing alike"),
                ranked("sta", fuzzy, byId, within, word, prefix));
    }

    @Test
    void caseNeverMattersAndANonMatchIsNotOffered() {
        assertEquals(List.of("Save"), ranked("SAV", new Cmd("a", "Save"), new Cmd("b", "Open")));
        assertEquals(List.of(), ranked("qqq", new Cmd("a", "Save"), new Cmd("b", "Open")));
    }

    @Test
    void lettersInOrderRankTheTighterMatchFirstAndIgnoreSpaces() {
        assertEquals(List.of("Zoom in", "Zoom reset in"),
                ranked("z i", new Cmd("b", "Zoom reset in"), new Cmd("a", "Zoom in")));
    }

    @Test
    void tiesKeepTheOrderTheyWereDeclaredIn() {
        assertEquals(List.of("Save all", "Save as"),
                ranked("save", new Cmd("a", "Save all"), new Cmd("b", "Save as")));
        assertEquals(List.of("Save as", "Save all"),
                ranked("save", new Cmd("b", "Save as"), new Cmd("a", "Save all")));
    }

    @Test
    void theSameQueryIsTheSameRankEveryTime() {
        long once = CommandMatch.rank("zi", "Zoom in", "view.zoom-in");
        for (int i = 0; i < 10; i++) {
            assertEquals(once, CommandMatch.rank("zi", "Zoom in", "view.zoom-in"));
        }
        assertTrue(once < CommandMatch.NONE);
    }
}
