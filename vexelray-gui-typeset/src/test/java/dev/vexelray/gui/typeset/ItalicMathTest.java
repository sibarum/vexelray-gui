package dev.vexelray.gui.typeset;

import dev.vexelray.gui.core.text.TextFaces;
import dev.vexelray.text.FontSet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * P5's gate (docs/reference/typeset.md §10), measured half: with vexelray-text's Noto Sans Italic baked, binding
 * {@code mathItalic} to the sans family's italic puts variables in that face, at that face's own advances. The
 * drawn half is the demo's Typeset chapter, by eye.
 */
class ItalicMathTest {

    private static final String LETTERS = "abcdefghijklmnopqrstuvwxyz";
    private static final double BASE = 16.0;

    private static final FaceKeys BOUND = FaceKeys.builder()
            .bind(Profile.FACE_MATH, "sans")
            .bind(Profile.FACE_MATH_ITALIC, "sans", 400, FontSet.Slope.ITALIC)
            .build();

    @Test
    void aVariableIsDrawnInTheItalicFace() {
        TextFaces faces = TextFaces.standard();
        Typeset engine = new Typeset(faces, Profile.math(), BOUND);
        FontSet.Face italic = faces.face(engine.styleOf(Profile.FACE_MATH_ITALIC));
        assertEquals("italic", italic.style(), "the shipped set has an italic, so the binding finds it");
        assertEquals("regular", faces.face(engine.styleOf(Profile.FACE_MATH)).style());

        for (int cp : LETTERS.codePoints().toArray()) {
            assertEquals(italic.atlas().glyph(cp).advance(), engine.glyphOf(Profile.FACE_MATH_ITALIC, cp).advance(),
                    () -> "'" + Character.toString(cp) + "' measures at the italic's own advance");
        }
    }

    /** Not regular under another name: the italic alphabet sets to a different width, and the block follows it. */
    @Test
    void theBlockIsMeasuredInTheFaceItDraws() {
        Typeset bound = new Typeset(TextFaces.standard(), Profile.math(), BOUND);
        Typeset upright = new Typeset(TextFaces.standard(), Profile.math(), FaceKeys.single());
        double italicWidth = bound.layout(Recipes.variable(LETTERS), BASE).width();
        double uprightWidth = upright.layout(Recipes.variable(LETTERS), BASE).width();
        assertNotEquals(uprightWidth, italicWidth, 1e-6);
        assertEquals(bound.advanceOf(Profile.FACE_MATH_ITALIC, LETTERS) * BASE, italicWidth, 1e-9);
    }
}
