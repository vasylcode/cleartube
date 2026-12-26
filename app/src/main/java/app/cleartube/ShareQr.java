package app.cleartube;

import java.nio.charset.StandardCharsets;

// Fixed QR version 3-L: one block, byte mode, mask 0. Only used for short ASCII LAN URLs.
final class ShareQr {
    static final int SIZE = 29, BORDER = 4;
    private final boolean[][] dark = new boolean[SIZE][SIZE];
    private final boolean[][] reserved = new boolean[SIZE][SIZE];

    ShareQr(String url) {
        for (int i = 0; i < SIZE; i++) {
            mark(6, i, i % 2 == 0);
            mark(i, 6, i % 2 == 0);
        }
        target(3, 3, 4);
        target(25, 3, 4);
        target(3, 25, 4);
        target(22, 22, 2);
        // Two copies of the precomputed L/0 format bits.
        for (int i = 0; i < 15; i++) {
            boolean bit = (0x77c4 & (1 << i)) != 0;
            if (i < 8) mark(8, i < 6 ? i : i + 1, bit);
            else mark(i == 8 ? 7 : 14 - i, 8, bit);
            if (i < 8) mark(28 - i, 8, bit);
            else mark(8, 14 + i, bit);
        }
        mark(8, 21, true);
        int[] words = encode(url);
        int index = 0;
        boolean up = true;
        for (int right = 28; right > 0; right -= 2) {
            if (right == 6) right--;
            for (int row = 0; row < SIZE; row++) {
                int y = up ? 28 - row : row;
                for (int x = right; x >= right - 1; x--) {
                    if (reserved[y][x]) continue;
                    boolean bit = index < 560 && (words[index / 8] & (128 >> (index % 8))) != 0;
                    dark[y][x] = bit ^ ((x + y) % 2 == 0);
                    index++;
                }
            }
            up = !up;
        }
    }

    boolean dark(int x, int y) { return dark[y][x]; }

    private void mark(int x, int y, boolean value) {
        if (x < 0 || y < 0 || x >= SIZE || y >= SIZE) return;
        dark[y][x] = value;
        reserved[y][x] = true;
    }

    private void target(int cx, int cy, int radius) {
        for (int y = -radius; y <= radius; y++) for (int x = -radius; x <= radius; x++) {
            int d = Math.max(Math.abs(x), Math.abs(y));
            mark(cx + x, cy + y, radius == 4 ? d != 2 && d != 4 : d != 1);
        }
    }

    private static int[] encode(String url) {
        byte[] text = url.getBytes(StandardCharsets.US_ASCII);
        if (text.length > 53) throw new IllegalArgumentException("Sharing URL too long");
        int[] words = new int[70];
        words[0] = 0x40 | (text.length >> 4);
        words[1] = (text.length & 15) << 4;
        for (int i = 0; i < text.length; i++) {
            words[i + 1] |= text[i] >> 4;
            words[i + 2] = (text[i] & 15) << 4;
        }
        for (int i = text.length + 2; i < 55; i++) words[i] = (i - text.length) % 2 == 0 ? 236 : 17;

        // Reed-Solomon generator of degree 15 over the QR field.
        int[] generator = new int[16];
        generator[0] = 1;
        int root = 1;
        for (int i = 1; i <= 15; i++) {
            for (int j = i; j > 0; j--) generator[j] ^= multiply(generator[j - 1], root);
            root = multiply(root, 2);
        }
        int[] remainder = words.clone();
        for (int i = 0; i < 55; i++) {
            int factor = remainder[i];
            for (int j = 1; j <= 15; j++) remainder[i + j] ^= multiply(generator[j], factor);
        }
        System.arraycopy(remainder, 55, words, 55, 15);
        return words;
    }

    private static int multiply(int a, int b) {
        int product = 0;
        while (b != 0) {
            if ((b & 1) != 0) product ^= a;
            a <<= 1;
            if (a >= 256) a ^= 0x11d;
            b >>= 1;
        }
        return product;
    }
}
