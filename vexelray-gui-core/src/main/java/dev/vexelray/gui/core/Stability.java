package dev.vexelray.gui.core;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Says whether a public type or member an application can reach is part of what v1 promises, so a reader can tell
 * without asking. vexelray-gui's own marker: vexelray-framework's {@code @Stability} says the same of the framework's
 * types, but sits above this repo in the dependency order, and an application holds {@link Gui}, {@code TitleBar},
 * {@code Keymap} and {@link dev.vexelray.gui.core.app.Settings} directly (the framework's {@code docs/v1.md}, <i>a
 * seventh surface</i>), so v1 is no more stable than they are.
 *
 * <p>{@link Level#FROZEN} means a change an application would notice is a breaking change: a removal, a rename, a new
 * parameter, a different behaviour under the same signature. What earns it is use, not age: some application on the
 * stack, or the code vexelray-framework's template writes into every new one, calls it; or it is plainly one half of a
 * pair whose other half is called (a getter and its setter, an overload that is sugar for a frozen one, the inverse of a
 * frozen operation, the typed accessors of one store), and each of those says so where it is marked.
 * {@link Level#EXPERIMENTAL} means it works and its shape may still move: renamed, restructured, moved onto
 * {@link dev.vexelray.gui.core.spi.Seams}, or deleted, before the freeze. Using one is not wrong; it is a bet that it
 * stays. A public member left unmarked is one nobody has looked at, which is not the same as either, and on the types
 * an application is handed the build refuses one (each owning module's {@code StabilityMarksTest}).
 *
 * <p>On a type the mark is the type's own: that it exists under this name. Each member says its own beside it, so a
 * frozen type can have experimental members, which is the ruling for {@link Gui} (vexelray-framework's
 * {@code docs/TODO.md}, ruled 2026-09-28): the subset applications use is frozen and the remainder is experimental.
 * {@code docs/reference/stability.md} is the census each mark was taken from.
 *
 * <p>This is a marker and nothing reads it at run time. No processor checks a use of an experimental member, and a
 * build is not rejected for one; a check there would be a new compile error, which is exactly what v1 says a release may
 * not add. It is {@code CLASS} retention for the framework marker's reason: nothing reflects, and a tool (or a test)
 * that wants the list reads it off the class files.
 */
@Stability(Stability.Level.EXPERIMENTAL)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD})
@Retention(RetentionPolicy.CLASS)
public @interface Stability {

    /** Which side of the freeze the type or member is on. */
    Level value();

    /** The two sides. There is deliberately no third: a member is either promised or it is not. */
    enum Level {
        /** Covered by the v1 promise: an application calls it, or it is plainly the other half of one that is called. */
        FROZEN,
        /** Works, and may be renamed, restructured, moved or deleted before the freeze. */
        EXPERIMENTAL
    }
}
