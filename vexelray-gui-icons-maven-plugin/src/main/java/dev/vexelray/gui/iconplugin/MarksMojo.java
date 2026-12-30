package dev.vexelray.gui.iconplugin;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Makes every icon an application has from the drawings in its {@code src/main/rc}, found by their names, so that
 * changing an icon is changing its drawing and there is no list to miss one from:
 *
 * <pre>
 * pix.svg               the application's mark: /pix.ico, for the window, the executable and the installer;
 *                       /pix.sdgb, which the title bar draws; and the art pair the About window condenses
 * pix-window.svg        /pix-window.ico, which its other windows wear. Without it they wear the mark
 * pix-background.svg    /pix-background.ico, which it wears with no window on screen. Without it, the mark
 * file-&lt;type&gt;.svg       file-&lt;type&gt;.ico, a file type's icon, for the installer
 * &lt;any of them&gt;-16.svg  the same icon redrawn for 16 px and under; any side
 * </pre>
 *
 * <pre>
 * &lt;execution&gt;
 *   &lt;id&gt;marks&lt;/id&gt;
 *   &lt;goals&gt;&lt;goal&gt;marks&lt;/goal&gt;&lt;/goals&gt;
 *   &lt;configuration&gt;&lt;icon&gt;pix&lt;/icon&gt;&lt;/configuration&gt;
 * &lt;/execution&gt;
 * </pre>
 *
 * Each {@code .ico} goes to the class path's root and to {@code target/generated-rc}, where {@code rc.exe /i} and an
 * {@code installer.json} find it. One left in {@code src/main/rc} fails the build: {@code rc.exe} looks beside the
 * {@code .rc} first, so it would go into the executable in place of the one made from the drawing. That the
 * executable did get it is {@link CheckExeMojo}'s to say.
 */
@Mojo(name = "marks", defaultPhase = LifecyclePhase.GENERATE_RESOURCES, threadSafe = true)
public class MarksMojo extends MarkMaking {

    /** Where the last run's mark is named, for {@link CheckExeMojo}. */
    static final String MARK = "mark";

    /** The application's icon, by its name without {@code .ico}: {@code pix}, drawn in {@code pix.svg}. */
    @Parameter(required = true)
    private String icon;

    /** Where the drawings are. */
    @Parameter(defaultValue = "${project.basedir}/src/main/rc")
    private File directory;

    /** Other drawings to make an {@code .ico} of, by name without {@code .svg}: a file type's not named file-. */
    @Parameter
    private List<String> also = new ArrayList<>();

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        Path dir = directory.toPath();
        try {
            List<PairArt> marks = find(dir, icon.strip(), also);
            for (String variant : List.of("-window", "-background")) {
                if (marks.stream().noneMatch(m -> m.name.equals(icon.strip() + variant))) {
                    getLog().info("No " + icon.strip() + variant + ".svg: " + icon.strip() + ".ico stands in for it.");
                }
            }
            Path mark = workDirectory.toPath().resolve(MARK);
            Output.write(mark, icon.strip());
            make(marks);
        } catch (IOException e) {
            throw new MojoExecutionException("cannot read the drawings in " + dir, e);
        }
    }

    /** The marks drawn in {@code dir}, the application's own first. */
    static List<PairArt> find(Path dir, String icon, List<String> also) throws IOException, MojoFailureException {
        List<String> files;
        try (Stream<Path> in = Files.isDirectory(dir) ? Files.list(dir) : Stream.empty()) {
            files = in.map(p -> p.getFileName().toString()).sorted().toList();
        }
        if (!files.contains(icon + ".svg")) {
            throw new MojoFailureException("no " + icon + ".svg in " + dir + ", which is the drawing of the application's"
                    + " icon, " + icon + ".ico");
        }
        List<String> stale = files.stream().filter(f -> f.endsWith(".ico"))
                .filter(f -> f.equals(icon + ".ico") || f.startsWith(icon + "-") || f.startsWith("file-")
                        || also.contains(f.substring(0, f.length() - 4))).toList();
        if (!stale.isEmpty()) {
            throw new MojoFailureException("delete " + String.join(", ", stale) + " from " + dir + ": every icon is made"
                    + " from its drawing (" + icon + ".svg, " + icon + "-window.svg, " + icon + "-background.svg,"
                    + " file-<type>.svg), and rc.exe would link one left here into the executable instead");
        }
        List<PairArt> marks = new ArrayList<>();
        marks.add(mark(dir, files, icon));
        for (String variant : List.of(icon + "-window", icon + "-background")) {
            if (files.contains(variant + ".svg")) {
                marks.add(iconOnly(dir, files, variant));
            }
        }
        for (String f : files) {
            if (f.startsWith("file-") && f.endsWith(".svg") && !f.matches(".*-\\d+\\.svg")) {
                marks.add(iconOnly(dir, files, f.substring(0, f.length() - 4)));
            }
        }
        for (String name : also) {
            if (!files.contains(name + ".svg")) {
                throw new MojoFailureException("no " + name + ".svg in " + dir + ", which <also> names");
            }
            marks.add(iconOnly(dir, files, name));
        }
        return marks;
    }

    private static PairArt mark(Path dir, List<String> files, String name) {
        PairArt m = new PairArt();
        m.art = dir.resolve(name + ".svg").toFile();
        m.name = name;
        m.icon = name + ".ico";
        for (String f : files) {
            if (f.startsWith(name + "-") && f.substring(name.length()).matches("-\\d+\\.svg")) {
                m.smalls.add(f.substring(name.length() + 1, f.length() - 4) + "=" + dir.resolve(f));
            }
        }
        return m;
    }

    private static PairArt iconOnly(Path dir, List<String> files, String name) {
        PairArt m = mark(dir, files, name);
        m.pair = false;
        m.drawing = false;
        return m;
    }
}
