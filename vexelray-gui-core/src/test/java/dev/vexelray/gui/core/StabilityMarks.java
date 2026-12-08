package dev.vexelray.gui.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.AccessFlags;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the {@link Stability} marks off a compiled class, and the census table {@code docs/reference/stability.md}
 * keeps of them, for each owning module's {@code StabilityMarksTest}. Shared through this module's test jar.
 *
 * <p>The marks are {@code CLASS} retention, so reflection cannot see them, and that is the point: nothing reads them at
 * run time. A test reads the class file instead, with the JDK's own {@code java.lang.classfile}, which is a test's to
 * use and never the framework's.
 *
 * <p><b>What an application can reach</b> on one of these types is every public member it declares: its public
 * constructors, methods and fields, and the type itself. Synthetic and bridge methods are the compiler's and are not
 * asked for. A public nested type is a type of its own, and is not walked here.
 */
public final class StabilityMarks {

    private static final ClassDesc STABILITY = ClassDesc.of(Stability.class.getName());

    /**
     * vexelray-runtime-api's, the same two levels: {@code Settings} is vexelray-runtime-home's since the framework's move
     * onto the runtime (its runtime-migration.md, D14), and carries the marks this module's copy had under it.
     */
    private static final ClassDesc RUNTIME_STABILITY = ClassDesc.of("dev.vexelray.runtime.api.Stability");

    /** The census, from the module directory a test runs in, as {@code SeamsMapTest} finds {@code seams.md}. */
    public static final Path CENSUS = Path.of("..", "docs", "reference", "stability.md");

    private StabilityMarks() {
    }

    /**
     * Every public member {@code type} declares, by the signature the census writes it under, with its mark, or
     * {@code "unmarked"} for one that has none. The type's own mark is under its simple name.
     */
    public static Map<String, String> marks(Class<?> type) {
        ClassModel model = parse(type);
        Map<String, String> marks = new TreeMap<>();
        marks.put(type.getSimpleName(), level(model.findAttribute(Attributes.runtimeInvisibleAnnotations())
                .map(a -> a.annotations()).orElse(List.of())));
        for (MethodModel m : model.methods()) {
            AccessFlags flags = m.flags();
            if (!flags.has(AccessFlag.PUBLIC) || flags.has(AccessFlag.SYNTHETIC) || flags.has(AccessFlag.BRIDGE)
                    || m.methodName().equalsString("<clinit>")) {
                continue;
            }
            String name = m.methodName().equalsString("<init>") ? type.getSimpleName() : m.methodName().stringValue();
            String signature = name + params(m.methodTypeSymbol(), flags.has(AccessFlag.VARARGS));
            marks.put(signature, level(m.findAttribute(Attributes.runtimeInvisibleAnnotations())
                    .map(a -> a.annotations()).orElse(List.of())));
        }
        for (FieldModel f : model.fields()) {
            AccessFlags flags = f.flags();
            if (!flags.has(AccessFlag.PUBLIC) || flags.has(AccessFlag.SYNTHETIC)) {
                continue;
            }
            marks.put(f.fieldName().stringValue(), level(f.findAttribute(Attributes.runtimeInvisibleAnnotations())
                    .map(a -> a.annotations()).orElse(List.of())));
        }
        return marks;
    }

    /** The members {@code marks} found with no mark, which is what each test refuses. */
    public static List<String> unmarked(Map<String, String> marks) {
        List<String> missing = new ArrayList<>();
        marks.forEach((signature, level) -> {
            if (level.equals("unmarked")) {
                missing.add(signature);
            }
        });
        return missing;
    }

    /**
     * The census's rows for {@code type}: the table under its {@code ### Name} heading in
     * {@code docs/reference/stability.md}, as signature to mark. A row is {@code | `signature` | MARK | who calls it |}.
     */
    public static Map<String, String> census(Class<?> type) {
        String page;
        try {
            // Line endings normalised: with core.autocrlf on, a fresh Windows checkout has CRLF, and the heading and
            // row matching below are written in \n.
            page = Files.readString(CENSUS).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new UncheckedIOException("the census " + CENSUS.toAbsolutePath() + " could not be read", e);
        }
        String heading = "\n### " + type.getSimpleName() + "\n";
        int from = page.indexOf(heading);
        if (from < 0) {
            throw new AssertionError("stability.md has no '### " + type.getSimpleName() + "' section");
        }
        int to = page.indexOf("\n#", from + heading.length());
        String section = page.substring(from, to < 0 ? page.length() : to);
        Map<String, String> rows = new TreeMap<>();
        Matcher row = Pattern.compile("(?m)^\\| `([^`]+)` \\| (FROZEN|EXPERIMENTAL) \\|").matcher(section);
        while (row.find()) {
            if (rows.put(row.group(1), row.group(2)) != null) {
                throw new AssertionError("stability.md lists " + type.getSimpleName() + "'s " + row.group(1) + " twice");
            }
        }
        return rows;
    }

    private static ClassModel parse(Class<?> type) {
        String resource = type.getName().substring(type.getPackageName().length() + 1) + ".class";
        try (InputStream in = type.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("no class file for " + type.getName());
            }
            return ClassFile.of().parse(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String level(List<Annotation> annotations) {
        for (Annotation a : annotations) {
            if (a.classSymbol().equals(STABILITY) || a.classSymbol().equals(RUNTIME_STABILITY)) {
                for (AnnotationElement e : a.elements()) {
                    if (e.name().equalsString("value") && e.value() instanceof AnnotationValue.OfEnum v) {
                        return v.constantName().stringValue();
                    }
                }
            }
        }
        return "unmarked";
    }

    /** {@code (Node, boolean)}: the parameters' simple names, as a reader writes the overload. */
    private static String params(MethodTypeDesc type, boolean varargs) {
        StringBuilder out = new StringBuilder("(");
        for (int i = 0; i < type.parameterCount(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            ClassDesc p = type.parameterType(i);
            if (varargs && i == type.parameterCount() - 1 && p.isArray()) {
                out.append(simple(p.componentType())).append("...");
            } else {
                out.append(simple(p));
            }
        }
        return out.append(')').toString();
    }

    private static String simple(ClassDesc c) {
        if (c.isArray()) {
            return simple(c.componentType()) + "[]";
        }
        String name = c.displayName();
        int nested = name.lastIndexOf('$');
        return nested < 0 ? name : name.substring(nested + 1);
    }

    /** The difference between what the class files say and what the census says, one line per member. */
    public static Optional<String> drift(Class<?> type, Map<String, String> marks, Map<String, String> census) {
        List<String> lines = new ArrayList<>();
        marks.forEach((signature, level) -> {
            String row = census.get(signature);
            if (row == null) {
                lines.add("  " + signature + " is " + level + " and has no row");
            } else if (!row.equals(level)) {
                lines.add("  " + signature + " is " + level + " and its row says " + row);
            }
        });
        census.forEach((signature, level) -> {
            if (!marks.containsKey(signature)) {
                lines.add("  " + signature + " has a row and is not a public member");
            }
        });
        return lines.isEmpty()
                ? Optional.empty()
                : Optional.of(type.getSimpleName() + " and stability.md's '### " + type.getSimpleName()
                        + "' table disagree:\n" + String.join("\n", lines));
    }
}
