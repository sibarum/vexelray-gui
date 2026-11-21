package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.CanvasShader;
import dev.vexelray.diag.Diagnostics;
import dev.vexelray.gui.core.style.Theme;
import dev.vexelray.gui.core.style.ThemeCode;
import dev.vexelray.shader.ComposedShader;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The canvas shader a device draws with, as the themes its trees ask for decide it (runtime-themes.md R4): the
 * application's composition with the {@link ThemeCode} of the theme in force, and the lowering of another when a tree
 * asks for a theme whose code differs.
 *
 * <p><b>Lowered on a worker, built on the main thread.</b> Composing and lowering to SPIR-V is pure Java and runs on
 * one daemon thread; what it hands back is bytes. The pipeline is Vulkan, and Vulkan stays on the main thread: the
 * application builds it there when {@link #landed} says the lowering is done.
 *
 * <p><b>The last ask wins.</b> A theme asked for while another is lowering replaces it: the one before is cancelled if
 * it has not started, and its result is dropped if it has, so only the last one asked for is built.
 *
 * <p><b>A code seen before is a cache hit.</b> Lowered shaders are kept by {@link ThemeCode}, which has value equality,
 * so a swap back to a theme already drawn skips the lowering, and the driver's own cache answers for most of the
 * pipeline (R0: about a millisecond).
 *
 * <p>Main thread, but for the lowering itself.
 */
final class ThemeCompositions {

    /** A composition lowered: what {@link DeviceImages#recompose} takes. */
    record Lowered(ThemeCode code, CanvasShader.Composed shader, ComposedShader fragment) {
    }

    private static final ExecutorService LOWERING = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vexelray-theme-lowering");
        t.setDaemon(true);
        return t;
    });

    private final CanvasShader.Composed base;
    private final Map<ThemeCode, Lowered> lowered = new HashMap<>();
    private final Set<ThemeCode> failed = new HashSet<>();
    private ThemeCode inForce = ThemeCode.NONE;
    private ThemeCode asked;
    private Future<Lowered> pending;

    /** {@code base} is the application's composition, drawn as it is for {@link ThemeCode#NONE}. */
    ThemeCompositions(CanvasShader.Composed base, ComposedShader baseFragment) {
        this.base = base;
        lowered.put(ThemeCode.NONE, new Lowered(ThemeCode.NONE, base, baseFragment));
    }

    /** The code the device draws with now. */
    ThemeCode inForce() {
        return inForce;
    }

    /** {@code code} is now the device's ({@link #landed}'s, after the application built it). */
    void inForce(ThemeCode code) {
        this.inForce = code;
    }

    /**
     * Whether {@code theme} can be drawn by the shader in force: its code is that shader's, or its code could not be
     * lowered (said once), so it is drawn without it. Otherwise its lowering is asked for, and the answer is no: the
     * gate a tree's swaps pass ({@code Seams.themeGate}).
     */
    boolean drawable(Theme theme) {
        ThemeCode code = theme.code();
        if (code.equals(inForce) || failed.contains(code)) {
            return true;
        }
        ask(code);
        return false;
    }

    /** Whether a lowering is under way. */
    boolean lowering() {
        return pending != null;
    }

    private void ask(ThemeCode code) {
        if (code.equals(asked)) {
            return;
        }
        if (pending != null) {
            pending.cancel(false);
        }
        asked = code;
        Lowered known = lowered.get(code);
        pending = known != null ? java.util.concurrent.CompletableFuture.completedFuture(known)
                : LOWERING.submit(() -> lower(code));
    }

    /**
     * What the last ask lowered, once it is done: the composition to build and swap in, or a lowering with no shader
     * (its {@code fragment} null) when it failed, said once, and the theme is to be drawn without its code. Null while
     * it is still lowering, or with nothing asked.
     */
    Lowered landed() {
        if (pending == null || !pending.isDone()) {
            return null;
        }
        Future<Lowered> done = pending;
        ThemeCode code = asked;
        pending = null;
        asked = null;
        try {
            Lowered l = done.get();
            lowered.put(code, l);
            return l;
        } catch (ExecutionException e) {
            failed.add(code);
            Diagnostics.dropped("theme-code:" + code, "the theme's code " + code,
                    "its composition could not be lowered (" + e.getCause() + "), so the theme is drawn with the "
                            + "shader in force and without its own shadelets");
            return new Lowered(code, null, null);
        } catch (InterruptedException | java.util.concurrent.CancellationException e) {
            return null;
        }
    }

    /** {@code code}'s composition lowered here and now: for the first frame, which has nothing to show meanwhile. */
    Lowered lowerNow(ThemeCode code) {
        Lowered known = lowered.get(code);
        if (known != null) {
            return known;
        }
        Lowered l = lower(code);
        lowered.put(code, l);
        return l;
    }

    private Lowered lower(ThemeCode code) {
        CanvasShader.Composed shader = new Themed(code, code.over(base.composition()));
        return new Lowered(code, shader, CanvasShader.fragment(shader));
    }

    /**
     * A theme's composition as a shader source: named by its manifest like any other, so one an application's build
     * pre-compiled under that name would be loaded; one no build knew is lowered, and said once.
     */
    private static final class Themed extends CanvasShader.Composed {
        private final ThemeCode code;

        Themed(ThemeCode code, dev.vexelray.canvas.shadelet.Composition composition) {
            super(composition);
            this.code = code;
        }

        /**
         * The manifest's name and the code's: a manifest names shadelets and layouts, not their code, so a theme that
         * replaces a shadelet with one of the same name and style has the application's manifest, and would be handed
         * the application's pre-compiled SPIR-V under it. Each contributed shadelet's name and class say whose code it
         * is.
         */
        @Override
        public String name() {
            long h = 0xcbf29ce484222325L;
            for (dev.vexelray.canvas.shadelet.Shadelet s : code.shadelets()) {
                String part = s.name() + '@' + s.getClass().getName() + ';';
                for (int k = 0; k < part.length(); k++) {
                    h ^= part.charAt(k);
                    h *= 0x100000001b3L;
                }
            }
            return super.name() + ".theme." + Long.toHexString(h);
        }
    }
}
