package dev.vexelray.gui.architecture;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * No main source prints to the console, except where printing is the job (todo §6.5).
 *
 * <p>A library that says something to {@code System.err} has taken a decision about where a dropped capability goes,
 * and taken it alone: six such decisions, one at a time, is what this repo had before they were routed through
 * {@code dev.vexelray.diag.Diagnostics}, which warns once per call site into the stack's one log and records the
 * message so a test can watch it fire. Anything else worth saying goes to a named {@code sibarum.probe.Log}. A
 * seventh {@code println} in library code is the thing this guard goes red on.
 *
 * <p>Read from the bytecode, like every guard here: a {@code GETSTATIC} of {@code System.out} or {@code System.err},
 * or of {@code FileDescriptor.out} or {@code .err} (the same console by another name, which is how a print would get
 * past a guard that only looked for the first). A method reference such as {@code System.err::println} compiles to
 * the same instruction, so it is caught too.
 */
class ConsoleGuardTest {

    /**
     * The modules this guard reads: every framework module ({@link Bytecode#INSPECTED}), and the applications and
     * tools that ship from this reactor beside them, because the allow-list below is only honest if the places it
     * allows are actually looked at.
     */
    private static final List<String> SCANNED = Stream.concat(Bytecode.INSPECTED.stream(), Stream.of(
            "vexelray-gui-demo", "vexelray-gui-harness", "vexelray-gui-format-bench", "vexelray-gui-inspector-link",
            "vexelray-gui-nfd", "vexelray-gui-nfd-api", "vexelray-gui-scroll", "vexelray-gui-krono",
            "vexelray-gui-icons", "vexelray-gui-file-icons")).toList();

    /** A place where printing is the job: a class (and its nested classes), and one method of it or any. */
    private record Allowed(String owner, String method, String why) {
        boolean covers(String className, String methodName) {
            return Bytecode.outer(className).equals(owner) && (method == null || method.equals(methodName));
        }
    }

    /** Each with its reason. A new entry needs one as good: "it was easier" is the case this guard exists for. */
    private static final List<Allowed> ALLOWED = List.of(
            new Allowed("dev/vexelray/gui/automation/cli/Ottermate", "main",
                    "ottermate is a command line: its replies on standard output and its complaints on standard"
                            + " error are its whole interface"),
            new Allowed("dev/vexelray/gui/automation/Sockets", "<init>",
                    "the default announce stream: `automation: localhost:<port>` on standard output is the line"
                            + " `ottermate --launch` reads to find the socket, so it is protocol rather than a report"),
            new Allowed("dev/vexelray/gui/demo/Demo", null,
                    "the demo's own main class: an application's console is its own to write, and the showcase says"
                            + " what it started with there so a person running it can see"),
            new Allowed("dev/vexelray/gui/harness/CaptureDiff", "main",
                    "a command-line tool: one line per compared capture is its output, and usage goes to stderr"),
            new Allowed("dev/vexelray/gui/formatbench/Publish", "main",
                    "a command-line tool: it says where it wrote the comparison"));

    @Test
    void noMainSourcePrintsToTheConsole() {
        List<String> violations = new ArrayList<>();
        List<String> used = new ArrayList<>();
        for (String module : SCANNED) {
            Path classes = Bytecode.classesOf(module);
            for (Path classFile : Bytecode.classFiles(classes)) {
                for (String[] print : prints(Bytecode.read(classFile))) {
                    Allowed allowed = ALLOWED.stream().filter(a -> a.covers(print[0], print[1])).findFirst().orElse(null);
                    if (allowed == null) {
                        violations.add(module + ": " + print[0] + "." + print[1] + " reads " + print[2]);
                    } else if (!used.contains(allowed.owner())) {
                        used.add(allowed.owner());
                    }
                }
            }
        }
        assertEquals(List.of(), violations, "Main sources do not print. A capability that was asked for and not"
                + " delivered goes through dev.vexelray.diag.Diagnostics.dropped (warned once per call site, recorded"
                + " for tests); anything else worth saying goes to a named sibarum.probe.Log. If printing really is"
                + " the job, add the place to ALLOWED with the reason.");
        List<String> stale = ALLOWED.stream().map(Allowed::owner).filter(o -> !used.contains(o)).toList();
        assertEquals(List.of(), stale, "an allow-list entry that no longer prints is one that would quietly admit"
                + " the next print in that class: remove it");
    }

    /**
     * The guard's own proof of life: a class that reads {@code System.err} or {@code FileDescriptor.out} is seen, and
     * one that reads an unrelated static field is not. Without both halves, a scan that had stopped matching anything
     * would be indistinguishable from a clean codebase.
     */
    @Test
    void theGuardSeesAPrint() {
        List<String[]> err = prints(classReading("java/lang/System", "err", "Ljava/io/PrintStream;"));
        assertEquals(1, err.size(), "a read of System.err must be visible to the scan");
        assertEquals("dev/vexelray/gui/core/Probe", err.get(0)[0]);
        assertEquals("speak", err.get(0)[1], "and say which method it is in");
        assertEquals(1, prints(classReading("java/lang/System", "out", "Ljava/io/PrintStream;")).size(),
                "so must System.out");
        assertEquals(1, prints(classReading("java/io/FileDescriptor", "out", "Ljava/io/FileDescriptor;")).size(),
                "and the console by another name");
        assertTrue(prints(classReading("java/lang/System", "in", "Ljava/io/InputStream;")).isEmpty(),
                "but System.in is not a print");
        assertTrue(prints(classReading("java/util/Locale", "ROOT", "Ljava/util/Locale;")).isEmpty(),
                "and neither is any other static field");
        assertTrue(ALLOWED.stream().noneMatch(a -> a.covers("dev/vexelray/gui/core/Probe", "speak")),
                "and the allow-list does not happen to cover it");
    }

    /** Every console read in a class file, as {class, method, field}. */
    private static List<String[]> prints(byte[] classFile) {
        List<String[]> found = new ArrayList<>();
        ClassReader reader = new ClassReader(classFile);
        String className = reader.getClassName();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                             String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                        if (opcode == Opcodes.GETSTATIC && console(owner, field)) {
                            found.add(new String[]{className, name, owner.replace('/', '.') + "." + field});
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found;
    }

    private static boolean console(String owner, String field) {
        boolean stream = field.equals("out") || field.equals("err");
        return stream && (owner.equals("java/lang/System") || owner.equals("java/io/FileDescriptor"));
    }

    /** Bytecode for {@code class Probe { void speak() { <owner>.<field>; } }}. */
    private static byte[] classReading(String owner, String field, String descriptor) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "dev/vexelray/gui/core/Probe", null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "speak", "()V", null, null);
        mv.visitCode();
        mv.visitFieldInsn(Opcodes.GETSTATIC, owner, field, descriptor);
        mv.visitInsn(Opcodes.POP);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
