package dev.vexelray.gui.core;

import sibarum.atchung.Inbox;
import sibarum.atchung.Subscriber;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;
import sibarum.probe.Lane;
import sibarum.probe.Probe;

import java.util.HashMap;
import java.util.Map;

/**
 * The widgets' addressed mailboxes, one route table per topic: a message on the topic is handed to whichever mailbox
 * answers to its {@link Addressed#address()}. One subscription per topic in the GUI's widget inbox, however many
 * widgets listen on it, so routing a message costs a map lookup rather than a call per widget.
 *
 * <p>The GUI thread's alone: routes are added and removed by widgets, which are built and closed there, and messages
 * are delivered there, in the widget tick.
 */
final class Routes {

    /** How many edges one topic may hold for every widget on it between two frames. */
    private static final int CAPACITY = 4096;

    private final Inbox inbox;
    /** The mailboxes that are not one widget's, which hear no event while the window is closed. */
    final Ears plain = new Ears();
    /** The tree these routes are for: on a scoped topic, the only scope they are offered. */
    private final java.util.Set<String> tree;
    private final Map<Topic<?>, Table<?>> tables = new HashMap<>();
    /** What precedes a name in an address of this tree. */
    private final String prefix;
    /** The names given in this tree ({@code Seams.named}), one short string for each; any thread's, unlike the rest. */
    private final java.util.Set<String> names = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** What the thing at a name never says ({@code Seams.neverSays}), and why: by name, then by message. */
    private final Map<String, Map<Class<?>, String>> silent = new java.util.concurrent.ConcurrentHashMap<>();

    Routes(Inbox inbox, String tree) {
        this.inbox = inbox;
        this.tree = java.util.Set.of(tree);
        this.prefix = tree + ".";
    }

    /** Something in this tree is called {@code name}. */
    void named(String name) {
        names.add(java.util.Objects.requireNonNull(name, "name"));
    }

    /** Something is at {@code address}: its name, when the address is in this tree. */
    void namedAt(String address) {
        if (address.startsWith(prefix)) {
            names.add(address.substring(prefix.length()));
        }
    }

    /** Every name given so far, a copy. */
    java.util.Set<String> named() {
        return java.util.Set.copyOf(names);
    }

    /** What is called {@code name} says none of {@code why}'s messages, each for the reason given; the last said counts. */
    void neverSays(String name, Map<Class<?>, String> why) {
        silent.put(java.util.Objects.requireNonNull(name, "name"), Map.copyOf(why));
    }

    /** What {@code name} never says and why; empty when nothing was said of it. */
    Map<Class<?>, String> neverSays(String name) {
        return silent.getOrDefault(name, Map.of());
    }

    <T extends Addressed> Subscription add(Topic<T> topic, Object address, Subscriber<T> stage) {
        @SuppressWarnings("unchecked")
        Table<T> table = (Table<T>) tables.computeIfAbsent(topic, t -> new Table<>(topic, inbox, tree));
        return table.add(address, stage);
    }

    /** The tree is done with: every mailbox off the bus. */
    void close() {
        plain.close();
        for (Table<?> table : tables.values()) {
            table.sub.close();
        }
    }

    /** Drop whatever answers to {@code address} on {@code topic}: for a node that has left the tree. */
    void remove(Topic<?> topic, Object address) {
        Table<?> table = tables.get(topic);
        if (table != null) {
            table.routes.remove(address);
        }
    }

    /** One topic's routes, and the one subscription that feeds them. */
    private static final class Table<T extends Addressed> {
        private final Topic<T> topic;
        private final Map<Object, Subscriber<T>> routes = new HashMap<>();
        private final Subscription sub;

        Table(Topic<T> topic, Inbox inbox, java.util.Set<String> tree) {
            this.topic = topic;
            // A widget topic is scoped by tree (Addressed.edge, Addressed.state): on a bus every window shares, this
            // tree is offered only its own widgets' messages, so while its window is closed and runs no frames it holds
            // none of another window's. An unscoped one is refused rather than heard whole: every tree on the bus would
            // take each of its messages into a mailbox drained only in that tree's own frames, which is the freeze
            // ModalsSharedBusTest floods for, made impossible here rather than merely absent.
            if (!topic.hasScope()) {
                throw new IllegalArgumentException("topic '" + topic.name() + "' names no tree, so every window on "
                        + "the bus would hold its messages until it next draws: declare a widget's topic with "
                        + "Addressed.edge(type) or Addressed.state(type, key), which scope it by the address's tree");
            }
            this.sub = inbox.subscribeIn(topic, this::route, CAPACITY, tree);
        }

        private void route(T message) {
            Subscriber<T> stage = routes.get(message.address());
            if (stage != null) {
                stage.on(message);
            } else {
                // For a widget that has gone, or was never there: the shape of "the command did nothing", counted so
                // it is a row in a profile rather than a mystery.
                Probe.count(Lane.BUS, topic.name() + " unrouted");
            }
        }

        Subscription add(Object address, Subscriber<T> stage) {
            if (routes.putIfAbsent(address, stage) != null) {
                throw new IllegalStateException("two mailboxes answer to '" + address + "' on " + topic.name()
                        + ": an address is one widget's. Something many parts hear, and none owns, is not Addressed: "
                        + "key its topic and hear it with a key filter, which admits any number");
            }
            return new Subscription() {
                private boolean active = true;
                private boolean paused;

                @Override
                public boolean isActive() {
                    return active;
                }

                @Override
                public void pause() {
                    paused = true;
                    routes.remove(address, stage);
                }

                @Override
                public void resume() {
                    if (active && paused) {
                        paused = false;
                        routes.putIfAbsent(address, stage);
                    }
                }

                @Override
                public boolean isPaused() {
                    return paused;
                }

                @Override
                public void close() {
                    active = false;
                    routes.remove(address, stage);
                }
            };
        }
    }
}
