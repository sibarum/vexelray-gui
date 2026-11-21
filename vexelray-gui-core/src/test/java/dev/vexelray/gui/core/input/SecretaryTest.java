package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.MouseButton;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The message secretary (docs/plans/frame-loop.md §D): continuous input merged by its kind's rule until the end of
 * the drain, discrete input delivered every one and in order, and the application's choice per kind.
 */
class SecretaryTest {

    private static InputEvent.PointerMoved move(int x, int y, int dx, int dy) {
        return new InputEvent.PointerMoved(x, y, dx, dy, 0);
    }

    @Test
    void movesKeepTheLatestPositionAndAddUpTheDeltas() {
        Secretary s = new Secretary();
        List<InputEvent> out = new ArrayList<>();
        s.offer(move(10, 10, 1, 1), out::add);
        s.offer(move(12, 13, 2, 3), out::add);
        s.offer(move(15, 11, 3, -2), out::add);
        assertEquals(List.of(), out, "nothing continuous goes out before the end of the drain");
        s.flush(out::add);
        assertEquals(List.of(move(15, 11, 6, 2)), out);
    }

    @Test
    void scrollsAddUpAtTheLatestPosition() {
        Secretary s = new Secretary();
        List<InputEvent> out = new ArrayList<>();
        s.offer(new InputEvent.Scrolled(0, 1, 5, 5, 0), out::add);
        s.offer(new InputEvent.Scrolled(0.5, 2, 6, 7, 0), out::add);
        s.flush(out::add);
        assertEquals(List.of(new InputEvent.Scrolled(0.5, 3, 6, 7, 0)), out);
    }

    @Test
    void aWaitingMoveGoesOutBeforeADiscreteEventSoAClickLandsWhereThePointerWas() {
        Secretary s = new Secretary();
        List<InputEvent> out = new ArrayList<>();
        InputEvent press = new InputEvent.ButtonPressed(MouseButton.LEFT, 20, 20, 0);
        InputEvent key = new InputEvent.KeyPressed(Key.A, 0);
        s.offer(move(20, 20, 5, 5), out::add);
        s.offer(press, out::add);
        s.offer(key, out::add);
        s.offer(move(30, 30, 10, 10), out::add);
        s.flush(out::add);
        assertEquals(List.of(move(20, 20, 5, 5), press, key, move(30, 30, 10, 10)), out);
    }

    @Test
    void theApplicationChoosesPerKind() {
        Secretary s = new Secretary().every(InputEvent.PointerMoved.class).latest(InputEvent.Scrolled.class)
                .filter(InputEvent.KeyPressed.class, k -> k.key() != Key.F1);
        List<InputEvent> out = new ArrayList<>();
        s.offer(move(1, 1, 1, 1), out::add);
        s.offer(move(2, 2, 1, 1), out::add);
        s.offer(new InputEvent.Scrolled(0, 1, 0, 0, 0), out::add);
        s.offer(new InputEvent.Scrolled(0, 4, 0, 0, 0), out::add);
        s.offer(new InputEvent.KeyPressed(Key.F1, 0), out::add);
        s.offer(new InputEvent.KeyPressed(Key.F2, 0), out::add);
        s.flush(out::add);
        assertEquals(List.of(move(1, 1, 1, 1), move(2, 2, 1, 1), new InputEvent.Scrolled(0, 4, 0, 0, 0),
                new InputEvent.KeyPressed(Key.F2, 0)), out, "the waiting scroll goes out ahead of the key after it");

        s.byDefault(InputEvent.PointerMoved.class);
        out.clear();
        s.offer(move(1, 1, 1, 1), out::add);
        s.offer(move(2, 2, 1, 1), out::add);
        s.flush(out::add);
        assertEquals(List.of(move(2, 2, 2, 2)), out);
    }

    @Test
    void aCustomRuleMerges() {
        Secretary s = new Secretary().merge(InputEvent.PointerMoved.class,
                (waiting, next) -> waiting);   // keep the first move of a drain
        List<InputEvent> out = new ArrayList<>();
        s.offer(move(1, 1, 1, 1), out::add);
        s.offer(move(9, 9, 8, 8), out::add);
        s.flush(out::add);
        assertEquals(List.of(move(1, 1, 1, 1)), out);
    }

    @Test
    void anInputSourceCanAskWhetherEveryMoveIsWanted() {
        // What decides whether tactroller keeps the points between two samples (frame-loop.md step 5).
        Secretary s = new Secretary();
        assertEquals(false, s.deliversEvery(InputEvent.PointerMoved.class), "merged by default");
        assertEquals(true, s.deliversEvery(InputEvent.KeyPressed.class));
        s.every(InputEvent.PointerMoved.class);
        assertEquals(true, s.deliversEvery(InputEvent.PointerMoved.class));
        s.byDefault(InputEvent.PointerMoved.class);
        assertEquals(false, s.deliversEvery(InputEvent.PointerMoved.class));
    }

    @Test
    void discreteKindsCannotBeSetToMerge() {
        Secretary s = new Secretary();
        assertThrows(IllegalArgumentException.class, () -> s.latest(InputEvent.KeyPressed.class));
        assertThrows(IllegalArgumentException.class, () -> s.latest(InputEvent.CharTyped.class));
        assertThrows(IllegalArgumentException.class, () -> s.merge(InputEvent.ButtonReleased.class, (a, b) -> b));
        assertThrows(IllegalArgumentException.class, () -> s.accumulate(InputEvent.FocusChanged.class));
        assertThrows(IllegalArgumentException.class, () -> s.accumulate(InputEvent.TouchpadChanged.class),
                "no sum for contacts: merge(...) names the rule");
    }

    @Test
    void everythingPublishedOnTheTreesTopicComesThroughIt() {
        // What the automation socket and the harness do: publish on the tree's input topic. Three moves in one drain
        // reach the tree as one, at the last position, exactly as a hand's moves sampled once a frame would.
        Atchung bus = Atchung.create();
        Topic<ClickEvent> clicks = Topic.of("secretary.clicks", ClickEvent.class);
        InputDispatcher dispatcher = new InputDispatcher(bus, "sec", clicks);
        RetainedNode root = new RetainedNode(0);
        root.w = 200;
        root.h = 200;
        AtomicInteger heard = new AtomicInteger();
        dispatcher.onPointer(0, e -> heard.incrementAndGet());
        Topic<InputEvent> input = InputTopics.input("sec");
        bus.publish(input, move(10, 10, 1, 1));
        bus.publish(input, move(20, 20, 1, 1));
        bus.publish(input, move(30, 40, 1, 1));
        dispatcher.dispatch(root);
        assertEquals(1, heard.get());
        assertEquals(30f, dispatcher.pointerX());
        assertEquals(40f, dispatcher.pointerY());

        dispatcher.secretary().every(InputEvent.PointerMoved.class);
        bus.publish(input, move(11, 11, 1, 1));
        bus.publish(input, move(21, 21, 1, 1));
        dispatcher.dispatch(root);
        assertEquals(3, heard.get());
    }
}
