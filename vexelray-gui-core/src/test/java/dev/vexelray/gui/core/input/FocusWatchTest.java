package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A node hears its own focus ({@link InputDispatcher#onFocus}) and focus anywhere inside it
 * ({@link InputDispatcher#onFocusWithin}) without filtering the window's whole focus topic for its id.
 */
class FocusWatchTest {

    private static final Topic<ClickEvent> CLICKS = Topic.of("test.clicks", ClickEvent.class);

    /** root(0) holds panel(1), which holds a(2) and b(3), and outside(4) beside it. */
    private final Map<Long, RetainedNode> tree = new HashMap<>();
    private final InputDispatcher d = new InputDispatcher(Atchung.create(), "test", CLICKS);
    private final RetainedNode root = node(0, null);

    {
        RetainedNode panel = node(1, root);
        node(2, panel);
        node(3, panel);
        node(4, root);
        d.nodeLookup(tree::get);
        for (long id = 1; id <= 4; id++) {
            d.setFocusable(id, true);
        }
    }

    private RetainedNode node(long id, RetainedNode parent) {
        RetainedNode n = new RetainedNode(id);
        n.w = 10;
        n.h = 10;
        if (parent != null) {
            n.parent = parent;
            parent.children.add(n);
        }
        tree.put(id, n);
        return n;
    }

    @Test
    void aNodeHearsOnlyItsOwnFocus() {
        List<FocusEvent> heard = new ArrayList<>();
        d.onFocus(2, heard::add);

        d.focus(4);
        d.focus(2);
        d.focus(3);
        d.focus(4);

        assertEquals(List.of(new FocusEvent(2, true, FocusCause.PROGRAM), new FocusEvent(2, false, FocusCause.PROGRAM)),
                heard, "the moves among other nodes say nothing to it");
    }

    @Test
    void aRegionHearsFocusComeInAndGoOutAndNothingInBetween() {
        List<FocusEvent> heard = new ArrayList<>();
        d.onFocusWithin(1, heard::add);

        d.focus(2);
        d.focus(3);   // inside to inside: nothing
        d.focus(1);   // the region itself is inside it
        d.focus(4);

        assertEquals(List.of(new FocusEvent(1, true, FocusCause.PROGRAM), new FocusEvent(1, false, FocusCause.PROGRAM)),
                heard);
    }

    @Test
    void regionsLeftAreToldInnermostFirstAndRegionsEnteredOutermostFirst() {
        List<String> heard = new ArrayList<>();
        d.onFocusWithin(0, e -> heard.add("root " + e.gained()));
        d.onFocusWithin(1, e -> heard.add("panel " + e.gained()));
        d.onFocus(2, e -> heard.add("a " + e.gained()));

        d.focus(2);
        d.focus(-1);

        assertEquals(List.of("root true", "panel true", "a true", "a false", "panel false", "root false"), heard);
    }

    @Test
    void aRegionStillThereHearsFocusLeaveWhenTheFocusedNodeIsRemoved() {
        List<FocusEvent> heard = new ArrayList<>();
        d.onFocusWithin(1, heard::add);
        d.focus(2);

        // The reconciler cuts the node from its parent before its handlers are dropped.
        RetainedNode a = tree.remove(2L);
        a.parent.children.remove(a);
        a.parent = null;
        d.clearHandlers(2);

        assertEquals(List.of(new FocusEvent(1, true, FocusCause.PROGRAM), new FocusEvent(1, false, FocusCause.PROGRAM)),
                heard);
    }

    @Test
    void aRegionRemovedWithFocusInsideIsNotToldAnything() {
        List<FocusEvent> heard = new ArrayList<>();
        d.focus(2);
        d.onFocusWithin(1, heard::add);
        d.dispatch(root);
        heard.clear();

        d.clearHandlers(1);
        d.clearHandlers(2);

        assertEquals(List.of(), heard, "it is gone with its watch");
    }

    @Test
    void aWatchRegisteredWhileFocusIsAlreadyThereIsToldAtTheNextDispatch() {
        d.focus(2);
        List<FocusEvent> own = new ArrayList<>();
        List<FocusEvent> region = new ArrayList<>();
        List<FocusEvent> elsewhere = new ArrayList<>();
        d.onFocus(2, own::add);
        d.onFocusWithin(1, region::add);
        d.onFocusWithin(4, elsewhere::add);

        d.dispatch(root);
        d.dispatch(root);   // and once only

        assertEquals(List.of(new FocusEvent(2, true, FocusCause.PROGRAM)), own);
        assertEquals(List.of(new FocusEvent(1, true, FocusCause.PROGRAM)), region);
        assertEquals(List.of(), elsewhere, "a node focus is not in hears nothing");
    }

    @Test
    void watchesAccumulate() {
        List<String> heard = new ArrayList<>();
        d.onFocus(2, e -> heard.add("widget"));
        d.onFocus(2, e -> heard.add("view"));

        d.focus(2);

        assertEquals(List.of("widget", "view"), heard);
    }
}
