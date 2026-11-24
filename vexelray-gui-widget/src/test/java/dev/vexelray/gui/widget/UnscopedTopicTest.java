package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Addressed;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A widget's routed mailbox takes only a topic scoped by tree ({@code Gui.mailbox(topic, address, stage)}): an unscoped
 * one would be heard whole by every tree on a shared bus and held by each until it next drew, which is the freeze a
 * closed window used to cause. Refused where the route table is made, naming the fix.
 */
class UnscopedTopicTest {

    record Poke(Object address) implements Addressed {
    }

    @Test
    void anUnscopedTopicIsRefusedNamingTheScopedForms() {
        try (HeadlessGui h = new HeadlessGui()) {
            Topic<Poke> unscoped = Topic.edge("unscoped.poke", Poke.class);
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> h.gui.mailbox(unscoped, h.gui.address("w"), p -> { }));
            assertTrue(refused.getMessage().contains("Addressed.edge"), refused.getMessage());
            assertTrue(refused.getMessage().contains("unscoped.poke"), refused.getMessage());
        }
    }

    @Test
    void aScopedTopicIsRoutedToItsAddress() {
        try (HeadlessGui h = new HeadlessGui()) {
            Topic<Poke> scoped = Addressed.edge(Poke.class);
            String address = h.gui.address("w");
            List<Object> heard = new ArrayList<>();
            h.gui.mailbox(scoped, address, p -> heard.add(p.address()));
            h.gui.bus().publish(scoped, new Poke(address));
            h.frame();

            assertEquals(List.of(address), heard);
        }
    }
}
