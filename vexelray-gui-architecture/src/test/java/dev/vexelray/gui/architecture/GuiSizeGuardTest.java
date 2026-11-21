package dev.vexelray.gui.architecture;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code Gui} may not grow past a declared number of public methods or of instance fields (gui-decomposition.md §5,
 * loudness.md D2).
 *
 * <p>The decomposition does not hold itself. Seven components took what were {@code Gui}'s concerns and its fields
 * went from about 68 to 22; by the time this guard was written they were back above seventy, one reasonable addition
 * at a time, each noticed by nobody because each was small. A cap that must be edited to be exceeded turns "the god
 * object grew again" from something noticed at review into something noticed at build: whoever raises it has decided
 * to, in a diff a reviewer reads.
 *
 * <p>Two numbers, because they measure different things. <b>Public methods</b> are what an application has to read to
 * find out whether the framework does something (the calculator's FN-1 read every one of them to establish that one
 * did not exist); a new one belongs on a component or on {@code Seams} unless a call site would otherwise be
 * unreasonably verbose. <b>Instance fields</b> are state, which is what makes a class a god object rather than an
 * index: a delegate that holds nothing cannot be the reason two features collide, and a field can.
 *
 * <p>Lower a cap when {@code Gui} shrinks, which is the point of having one; raise it only with a reason in the
 * commit.
 */
class GuiSizeGuardTest {

    private static final String GUI = "dev/vexelray/gui/core/Gui.class";

    /** Public constructors and methods declared on {@code Gui}, synthetic and bridge methods aside. */
    static final int MAX_PUBLIC_METHODS = 84;

    /** Instance fields declared on {@code Gui}. Constants are not state and are not counted. */
    static final int MAX_INSTANCE_FIELDS = 73;

    private static byte[] gui() {
        return Bytecode.read(Bytecode.classesOf(Bytecode.GUI_CORE).resolve(GUI));
    }

    @Test
    void guiStaysWithinItsDeclaredSize() {
        assertEquals(List.of(), overCap(gui(), MAX_PUBLIC_METHODS, MAX_INSTANCE_FIELDS));
    }

    /** The guard is shown able to fail: one under each count is two complaints, each naming its number. */
    @Test
    void aCapOneUnderTheCountComplains() {
        Size size = size(gui());
        List<String> complaints = overCap(gui(), size.methods() - 1, size.fields() - 1);
        assertEquals(2, complaints.size(), complaints.toString());
        assertTrue(complaints.get(0).contains(size.methods() + " public methods"), complaints.get(0));
        assertTrue(complaints.get(1).contains(size.fields() + " instance fields"), complaints.get(1));
    }

    private record Size(int methods, int fields, List<String> fieldNames) {
    }

    private static List<String> overCap(byte[] classBytes, int maxMethods, int maxFields) {
        Size size = size(classBytes);
        List<String> complaints = new ArrayList<>();
        if (size.methods() > maxMethods) {
            complaints.add("Gui has " + size.methods() + " public methods and its cap is " + maxMethods
                    + ". A new seam is a method on a component or on Seams, not on Gui"
                    + " (docs/plans/gui-decomposition.md §5); if this one belongs here, raise the cap in the same"
                    + " commit and say why.");
        }
        if (size.fields() > maxFields) {
            complaints.add("Gui has " + size.fields() + " instance fields and its cap is " + maxFields
                    + ". State belongs to the component that owns the concern (docs/plans/gui-decomposition.md §1);"
                    + " if this field belongs here, raise the cap in the same commit and say why. Fields: "
                    + size.fieldNames());
        }
        return complaints;
    }

    private static Size size(byte[] classBytes) {
        int[] methods = new int[1];
        List<String> fields = new ArrayList<>();
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                             String[] exceptions) {
                if ((access & Opcodes.ACC_PUBLIC) != 0
                        && (access & (Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) == 0) {
                    methods[0]++;
                }
                return null;
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature,
                                           Object value) {
                if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC)) == 0) {
                    fields.add(name);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE);
        if (methods[0] == 0 || fields.isEmpty()) {
            throw new IllegalStateException("read nothing from " + GUI + ": the guard would pass vacuously");
        }
        return new Size(methods[0], fields.size(), fields);
    }
}
