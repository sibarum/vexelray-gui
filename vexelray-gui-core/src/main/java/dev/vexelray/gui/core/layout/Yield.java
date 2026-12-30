package dev.vexelray.gui.core.layout;

import java.util.Objects;

/**
 * How a child gives up room when its row or column is short of it ({@code Node.yields}): the lowest {@code order}
 * first, down to {@code least}, before the next order gives any.
 *
 * @param order when it gives, lowest first; those of one order share, by how much each can give
 * @param least the least it is left with along the flow, its border and padding included
 */
public record Yield(int order, Length least) {
    public Yield {
        Objects.requireNonNull(least, "least");
    }
}
