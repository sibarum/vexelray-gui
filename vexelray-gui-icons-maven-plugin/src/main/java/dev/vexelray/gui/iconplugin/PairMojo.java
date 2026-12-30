package dev.vexelray.gui.iconplugin;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;

import java.util.List;

/**
 * Makes an application's marks from their drawings ({@link PairArt}): each drawing as an SDG, and from the SDG its art
 * pair for the About window and its icon for the OS, every one of them a conversion in vexelray-fields-convert, named
 * by its hops in the build's log.
 *
 * <pre>
 * &lt;execution&gt;
 *   &lt;id&gt;marks&lt;/id&gt;
 *   &lt;goals&gt;&lt;goal&gt;pair&lt;/goal&gt;&lt;/goals&gt;
 *   &lt;configuration&gt;
 *     &lt;pairs&gt;
 *       &lt;pair&gt;&lt;art&gt;src/main/rc/pix.svg&lt;/art&gt;&lt;name&gt;pix&lt;/name&gt;&lt;icon&gt;pix.ico&lt;/icon&gt;&lt;/pair&gt;
 *     &lt;/pairs&gt;
 *   &lt;/configuration&gt;
 * &lt;/execution&gt;
 * </pre>
 *
 * <p>An application's own icons are made by {@link MarksMojo}, which needs no list. This goal is for the other marks:
 * a wordmark, or a logo with a part to lift.
 *
 * <p>Generated under {@code target} and added to the build's resources, so nothing generated is committed; a mark whose
 * drawings and configuration are unchanged is not made again. An icon also goes to {@link #rcDirectory}, where an
 * application's {@code .rc} finds it with {@code rc.exe /i}.
 */
@Mojo(name = "pair", defaultPhase = LifecyclePhase.GENERATE_RESOURCES, threadSafe = true)
public class PairMojo extends MarkMaking {

    /** The marks to make. */
    @Parameter(required = true)
    private List<PairArt> pairs;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        make(pairs);
    }
}
