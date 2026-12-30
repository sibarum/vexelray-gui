package dev.vexelray.gui.iconplugin;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Fails the build unless the executable it made has the application's icon, every size of it, as the one Windows
 * shows: opened and compared with what {@link MarksMojo} made from the drawing. Nothing else in the build looks, and
 * a wrong icon there is seen only in Explorer.
 *
 * <p>It runs in {@code package}, after the native image. Maven runs a phase's plugins in the order the pom has them,
 * so the profile that builds the executable names this plugin after {@code native-maven-plugin}.
 */
@Mojo(name = "check-exe", defaultPhase = LifecyclePhase.PACKAGE, threadSafe = true)
public class CheckExeMojo extends AbstractMojo {

    /** The executable. */
    @Parameter(defaultValue = "${project.build.directory}/${native.imageName}.exe", required = true)
    private File exe;

    /** The icon's name without {@code .ico}; the {@code marks} goal's, unless the {@code pair} goal made it. */
    @Parameter
    private String icon;

    @Parameter(defaultValue = "${project.build.directory}/generated-rc")
    private File rcDirectory;

    @Parameter(defaultValue = "${project.build.directory}/vexelray-pairs")
    private File workDirectory;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        try {
            Path mark = workDirectory.toPath().resolve(MarksMojo.MARK);
            if (icon == null && !Files.isRegularFile(mark)) {
                throw new MojoFailureException("no mark was made in this build to check " + exe + " for: give the icon"
                        + " plugin's marks goal an execution, or name the pair goal's as <icon>");
            }
            String name = icon != null ? icon.strip() : Files.readString(mark);
            check(exe.toPath(), rcDirectory.toPath().resolve(name + ".ico"));
            getLog().info(exe.getName() + " has the icon " + name + ".ico, every size. If Explorer shows another, that is"
                    + " its cache: a copy of the file under a new name shows what is in it.");
        } catch (IOException e) {
            throw new MojoExecutionException("cannot check the icon of " + exe + ": " + e.getMessage(), e);
        }
    }

    static void check(Path exe, Path ico) throws IOException, MojoFailureException {
        if (!Files.isRegularFile(exe)) {
            throw new MojoFailureException("there is no " + exe + " to check the icon of. This runs after the native"
                    + " image: in the profile, name this plugin after native-maven-plugin");
        }
        List<ExeIcon.Frame> wanted = ExeIcon.ofIco(ico);
        String difference = ExeIcon.difference(ExeIcon.ofExe(exe), wanted);
        if (difference != null) {
            throw new MojoFailureException(exe + " does not have the application's icon, " + ico + ": " + difference
                    + ". Its .rc should have the line  1 ICON \"" + ico.getFileName() + "\"  and no icon numbered or"
                    + " named before it, rc.exe should be given /i " + ico.getParent() + ", and the .res it makes should"
                    + " be linked (-H:NativeLinkerOption=)");
        }
    }
}
