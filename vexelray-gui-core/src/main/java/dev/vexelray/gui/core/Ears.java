package dev.vexelray.gui.core;

import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.List;

/**
 * A tree's plain mailboxes, and whether its window is open: closed, the ones on edge topics are paused, so an event
 * published then is dropped where it is published and nothing is kept for a window that may never open. One on a state
 * topic goes on, since what it hears is what is so now, and only the latest of it waits.
 *
 * <p>Whoever made a mailbox may pause it as well, and the two do not undo each other: it hears when neither has.
 */
final class Ears {

    private final List<Ear> all = new ArrayList<>();
    private boolean open = true;

    <T> Subscription add(Topic<T> topic, Subscription sub) {
        Ear ear = new Ear(sub, topic.kind() == Topic.Kind.EDGE);
        synchronized (all) {
            all.add(ear);
            ear.settle();
        }
        return ear;
    }

    void open(boolean open) {
        synchronized (all) {
            this.open = open;
            all.forEach(Ear::settle);
        }
    }

    /** The tree is done with: every mailbox off the bus. */
    void close() {
        synchronized (all) {
            for (Ear ear : List.copyOf(all)) {
                ear.close();
            }
        }
    }

    private final class Ear implements Subscription {
        private final Subscription sub;
        private final boolean event;
        /** What whoever made the mailbox asked for, whatever the window does. */
        private boolean paused;

        Ear(Subscription sub, boolean event) {
            this.sub = sub;
            this.event = event;
        }

        private void settle() {
            if (paused || event && !open) {
                sub.pause();
            } else {
                sub.resume();
            }
        }

        @Override
        public boolean isActive() {
            return sub.isActive();
        }

        @Override
        public void pause() {
            synchronized (all) {
                paused = true;
                settle();
            }
        }

        @Override
        public void resume() {
            synchronized (all) {
                paused = false;
                settle();
            }
        }

        @Override
        public boolean isPaused() {
            synchronized (all) {
                return paused;
            }
        }

        @Override
        public void close() {
            synchronized (all) {
                all.remove(this);
            }
            sub.close();
        }
    }
}
