package dev.vexelray.gui.demo.chapter;

import dev.vexelray.gui.core.Pixels;

/**
 * A five-pointed star as a signed distance field, made here so the focus chapter has a node that is nothing but a field:
 * {@link #SIDE} texels square with {@link #SPREAD} of margin round the star's square, each texel
 * {@code 0.5 + d / (2 * spread)} with {@code d} the distance to the edge in texels, positive inside, as
 * {@code Canvas.field} reads it. The margin is half the star's square each side, room for a ring to stand clear of it.
 */
final class StarField {

    static final int SIDE = 96;
    static final int SPREAD = 24;

    /** One instance, so it is uploaded once per device. */
    static final Pixels PIXELS = new Pixels() {
        private final byte[] texels = texels();

        @Override
        public int width() {
            return SIDE;
        }

        @Override
        public int height() {
            return SIDE;
        }

        @Override
        public byte[] rgba() {
            return texels.clone();
        }
    };

    private StarField() {
    }

    private static byte[] texels() {
        // The star's ten corners, about the texture's centre, its points reaching the inner square's edge.
        float c = SIDE / 2f;
        float outer = (SIDE - 2f * SPREAD) / 2f;
        float inner = outer * 0.45f;
        float[] xs = new float[10];
        float[] ys = new float[10];
        for (int k = 0; k < 10; k++) {
            double a = -Math.PI / 2 + k * Math.PI / 5;
            float r = k % 2 == 0 ? outer : inner;
            xs[k] = c + r * (float) Math.cos(a);
            ys[k] = c + r * (float) Math.sin(a) + outer * 0.1f;   // a star's centroid sits low: lift it to centre
        }
        byte[] out = new byte[SIDE * SIDE * 4];
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                float px = x + 0.5f;
                float py = y + 0.5f;
                float d = distance(xs, ys, px, py);
                float v = Math.max(0f, Math.min(1f, 0.5f + d / (2f * SPREAD)));
                int i = (y * SIDE + x) * 4;
                byte b = (byte) Math.round(v * 255f);
                out[i] = b;
                out[i + 1] = b;
                out[i + 2] = b;
                out[i + 3] = (byte) 255;
            }
        }
        return out;
    }

    /** The signed distance from {@code (px, py)} to the polygon, positive inside. */
    private static float distance(float[] xs, float[] ys, float px, float py) {
        float best = Float.MAX_VALUE;
        boolean inside = false;
        for (int i = 0, j = xs.length - 1; i < xs.length; j = i++) {
            float ex = xs[i] - xs[j];
            float ey = ys[i] - ys[j];
            float wx = px - xs[j];
            float wy = py - ys[j];
            float t = Math.max(0f, Math.min(1f, (wx * ex + wy * ey) / (ex * ex + ey * ey)));
            float dx = wx - ex * t;
            float dy = wy - ey * t;
            best = Math.min(best, dx * dx + dy * dy);
            if ((ys[i] > py) != (ys[j] > py) && px < ex * (py - ys[j]) / ey + xs[j]) {
                inside = !inside;
            }
        }
        float d = (float) Math.sqrt(best);
        return inside ? d : -d;
    }
}
