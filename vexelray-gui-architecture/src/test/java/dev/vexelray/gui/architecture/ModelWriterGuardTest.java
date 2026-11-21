package dev.vexelray.gui.architecture;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Rule 4 of docs/plans/architecture-proof.md §2: only the declared stages write the retained model.
 *
 * <p>{@code RetainedNode}'s fields are public, because the stages that legitimately write them span four packages
 * and Java has no friend mechanism. That openness is exactly why this guard exists: it enumerates the stages
 * allowed to write and fails on anything else.
 *
 * <p>It is not hypothetical. {@code TreeRenderer} used to resolve caret-follow scroll by assigning
 * {@code n.scrollX} mid-draw, and because {@code TreeRenderer.emit} runs only from {@code GuiApp}, that made a
 * text field behave one way on screen and another way headless or over a wire — silently falsifying claim C1 for
 * as long as it went unnoticed. The behaviour now lives in the compute phase (layout-read-model.md §2.1); this
 * guard is what stops it, or anything like it, drifting back into a read path.
 *
 * <p>{@code Displacement} is admitted for the reason {@code TreeRenderer} was not: it runs inside
 * {@code Gui.frame}, in every host, so a transition looks identical headless and on screen. That placement is
 * also what keeps a {@code LayoutMotion} implementation — {@code Transitions} in gui-krono, or anything an
 * application writes — out of the model entirely: a motion source reports two floats per node and never touches
 * a field, so this guard already covers every one that will ever exist without having to name any of them.
 *
 * <p>{@code Clip} was admitted on the same terms, and the guard is the reason it is a stage at all: the clipped
 * rectangle was first worked out in {@code publishLayout}, where it would have been arithmetic in a projection —
 * the exact thing layout-read-model.md §9 forbids and this test enforces. It runs inside {@code Gui.frame},
 * after displacement, in every host, and writes nothing but derived geometry.
 */
class ModelWriterGuardTest {

    /**
     * The stages permitted to write the retained model, by top-level class (internal form). Each corresponds to a
     * phase of {@code Gui.frame}. Adding an entry here is a deliberate architectural decision — it widens who may
     * mutate the model — and is never the right way to fix a failing build.
     */
    private static final Set<String> STAGES = Set.of(
            "dev/vexelray/gui/core/model/RetainedNode",     // the model's own typed accessors
            "dev/vexelray/gui/core/model/Reconciler",       // command stage: applies Mutations (the single writer)
            "dev/vexelray/gui/core/input/InputDispatcher",  // dispatch stage: proposes scroll offsets, focus state
            "dev/vexelray/gui/core/input/ScrollGlide",      // dispatch stage: the wheel's offsets, stepped per frame
            "dev/vexelray/gui/core/layout/FlexLayout",      // compute stage: boxes, viewport, overflow, scroll clamp
            "dev/vexelray/gui/core/layout/Displacement",    // motion stage: where a node is drawn vs laid out
            "dev/vexelray/gui/core/layout/Clip",            // compute stage: what survives the ancestors' clips
            "dev/vexelray/gui/core/text/TextGeometry",      // compute stage: text metrics + caret-follow scroll
            "dev/vexelray/gui/core/layout/Scrolling",       // reveal stage: scroll offsets that bring a node into view
            "dev/vexelray/gui/core/layout/ReadModels",      // compute stage: the walk that resolves derived geometry
            "dev/vexelray/gui/core/layout/LayoutShadow");   // test check: a full pass beside the frame's, put back as it was

    @Test
    void onlyTheDeclaredStagesWriteTheRetainedModel() {
        List<String> violations = new ArrayList<>();
        for (String module : Bytecode.INSPECTED) {
            Path classes = Bytecode.classesOf(module);
            for (Path classFile : Bytecode.classFiles(classes)) {
                violations.addAll(ModelWriters.writesOutside(STAGES, Bytecode.read(classFile)));
            }
        }
        assertEquals(List.of(), violations,
                "only a declared stage of Gui.frame may write RetainedNode (architecture-proof-plan.md §2 rule 4, "
                        + "layout-read-model.md §2.1). A renderer, a widget, or the publish step writing model "
                        + "state means behaviour that exists only in that host — the class of bug CaretScrollTest "
                        + "was written for. Computed values belong in the compute phase; publish only copies.");
    }

    /**
     * The guard's own proof of life: a synthesized class that writes {@code RetainedNode.scrollX} from a
     * disallowed package must be reported. Without this, a detector that silently matched nothing would look
     * exactly like a clean codebase.
     */
    @Test
    void theGuardReportsAWriteFromADisallowedStage() {
        byte[] renderer = classWritingScrollX("dev/vexelray/gui/core/app/PretendRenderer");

        assertEquals(List.of("dev/vexelray/gui/core/app/PretendRenderer.draw() writes RetainedNode.scrollX"),
                ModelWriters.writesOutside(STAGES, renderer),
                "the detector must catch exactly the write TreeRenderer.updateHScroll used to make");
    }

    /** And the converse: the same write from a declared stage is legitimate and must not be reported. */
    @Test
    void theGuardPermitsAWriteFromADeclaredStage() {
        // Was Gui, which is no longer one: docs/plans/gui-decomposition.md moved every write it had onto a named
        // stage, so the composition root writes no model field at all and has left the list.
        byte[] computeStage = classWritingScrollX("dev/vexelray/gui/core/layout/Scrolling");

        assertEquals(List.of(), ModelWriters.writesOutside(STAGES, computeStage));
    }

    /** Bytecode for {@code class <name> { static void draw(RetainedNode n) { n.scrollX = 0f; } }}. */
    private static byte[] classWritingScrollX(String internalName) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "draw",
                "(L" + ModelWriters.MODEL + ";)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.FCONST_0);
        mv.visitFieldInsn(Opcodes.PUTFIELD, ModelWriters.MODEL, "scrollX", "F");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
