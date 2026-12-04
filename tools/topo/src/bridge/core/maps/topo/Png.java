package bridge.core.maps.topo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * A small PNG reader for the elevation tiles (8-bit RGB or RGBA, not interlaced: what Terrain Tiles serve), in plain Java so it runs on
 * the phone and on a computer alike (no android.graphics, no javax.imageio).
 */
public final class Png {
    private Png() {}

    /** The pixels as 0xRRGGBB, row by row; size[0] = width, size[1] = height. */
    public static int[] rgb(byte[] png, int[] size) throws IOException {
        if (png == null || png.length < 33 || (png[0] & 0xff) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') throw new IOException("not a PNG");
        int w = 0, h = 0, depth = 0, colour = -1, interlace = 0;
        ByteArrayOutputStream idat = new ByteArrayOutputStream();
        int i = 8;
        while (i + 8 <= png.length) {
            int len = be(png, i);
            String type = new String(png, i + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (len < 0 || i + 12 + len > png.length) throw new IOException("PNG cut off");
            if ("IHDR".equals(type)) { w = be(png, i + 8); h = be(png, i + 12); depth = png[i + 16] & 0xff; colour = png[i + 17] & 0xff; interlace = png[i + 20] & 0xff; }
            else if ("IDAT".equals(type)) idat.write(png, i + 8, len);
            else if ("IEND".equals(type)) break;
            i += 12 + len;
        }
        if (depth != 8 || (colour != 2 && colour != 6) || interlace != 0 || w <= 0 || h <= 0 || w > 4096 || h > 4096)
            throw new IOException("unsupported PNG (depth " + depth + ", colour type " + colour + ")");
        int bpp = colour == 2 ? 3 : 4, stride = w * bpp;
        byte[] raw = new byte[(stride + 1) * h];
        Inflater inf = new Inflater();
        try {
            inf.setInput(idat.toByteArray());
            int n = 0;
            while (n < raw.length) {
                int k = inf.inflate(raw, n, raw.length - n);
                if (k == 0) { if (inf.finished() || inf.needsInput()) break; if (inf.needsDictionary()) throw new IOException("PNG needs a dictionary"); }
                n += k;
            }
            if (n < raw.length) throw new IOException("PNG data cut off");
        } catch (DataFormatException e) { throw new IOException("bad PNG data"); }
        finally { inf.end(); }
        int[] out = new int[w * h];
        byte[] prev = new byte[stride], cur = new byte[stride];
        for (int y = 0; y < h; y++) {
            int f = raw[y * (stride + 1)] & 0xff, base = y * (stride + 1) + 1;
            for (int x = 0; x < stride; x++) {
                int v = raw[base + x] & 0xff, a = x >= bpp ? cur[x - bpp] & 0xff : 0, b = prev[x] & 0xff, c = x >= bpp ? prev[x - bpp] & 0xff : 0;
                switch (f) {
                    case 0: break;
                    case 1: v += a; break;
                    case 2: v += b; break;
                    case 3: v += (a + b) >> 1; break;
                    case 4: { int p = a + b - c, pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c); v += pa <= pb && pa <= pc ? a : pb <= pc ? b : c; break; }
                    default: throw new IOException("bad PNG filter " + f);
                }
                cur[x] = (byte) v;
            }
            for (int x = 0; x < w; x++) out[y * w + x] = ((cur[x * bpp] & 0xff) << 16) | ((cur[x * bpp + 1] & 0xff) << 8) | (cur[x * bpp + 2] & 0xff);
            byte[] t = prev; prev = cur; cur = t;
        }
        size[0] = w; size[1] = h;
        return out;
    }

    private static int be(byte[] b, int i) { return ((b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16) | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff); }
}
