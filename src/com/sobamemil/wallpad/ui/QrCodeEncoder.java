package com.sobamemil.wallpad.ui;

import java.nio.charset.StandardCharsets;

/**
 * Pure FCIS ISO/IEC 18004 QR Code encoder (Byte mode, EC Level L/M, Versions 1 to 4).
 * Zero Android or external library dependencies. Encodes URLs up to 78 UTF-8 bytes.
 */
public final class QrCodeEncoder {
    public enum EcLevel { L, M }

    // {version, totalCodewords, dataPerBlock, eccPerBlock, blocks, alignCenter}
    private static final int[][] SPECS_M = new int[][] {
            {1, 26, 16, 10, 1, 0},
            {2, 44, 28, 16, 1, 18},
            {3, 70, 44, 26, 1, 22},
            {4, 100, 32, 18, 2, 26}
    };
    private static final int[][] SPECS_L = new int[][] {
            {1, 26, 19, 7, 1, 0},
            {2, 44, 34, 10, 1, 18},
            {3, 70, 55, 15, 1, 22},
            {4, 100, 80, 20, 1, 26}
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
        for (int i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
    }

    private QrCodeEncoder() {}

    public static boolean[][] encode(String text) {
        return encode(text, EcLevel.M);
    }

    public static boolean[][] encode(String text, EcLevel level) {
        if (text == null) throw new IllegalArgumentException("QR text cannot be null");
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        EcLevel ec = level != null ? level : EcLevel.M;
        int[] spec = selectSpec(payload.length, ec);
        if (spec == null && ec == EcLevel.M) {
            ec = EcLevel.L;
            spec = selectSpec(payload.length, ec);
        }
        if (spec == null) {
            throw new IllegalArgumentException("QR payload too long for Versions 1 to 4: " + payload.length);
        }
        int version = spec[0];
        int dataPerBlock = spec[2];
        int eccPerBlock = spec[3];
        int blocks = spec[4];
        int alignCenter = spec[5];
        int size = 17 + 4 * version;

        int[] codewords = buildAllCodewords(payload, dataPerBlock, eccPerBlock, blocks);
        boolean[][] isFunc = new boolean[size][size];
        boolean[][] base = new boolean[size][size];
        drawFunctionPatterns(base, isFunc, size, alignCenter);
        placeDataBits(base, isFunc, size, codewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;
        int ecFormatBits = (ec == EcLevel.L) ? 1 : 0;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = cloneMatrix(base);
            applyMask(cand, isFunc, size, mask);
            drawFormatBits(cand, isFunc, size, ecFormatBits, mask);
            int penalty = computePenalty(cand, size);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = cand;
            }
        }
        // Keep compiler happy about bestMask used conceptually
        return bestMatrix != null ? bestMatrix : cloneMatrix(base);
    }

    private static int[] selectSpec(int byteLen, EcLevel ec) {
        int[][] table = (ec == EcLevel.L) ? SPECS_L : SPECS_M;
        for (int i = 0; i < table.length; i++) {
            int dataBytes = table[i][2] * table[i][4];
            if (byteLen + 2 <= dataBytes) return table[i];
        }
        return null;
    }

    private static int[] buildAllCodewords(byte[] payload, int dataPerBlock, int eccPerBlock, int blocks) {
        int totalData = dataPerBlock * blocks;
        int[] data = encodeByteModeData(payload, totalData);
        int[][] dataBlocks = new int[blocks][dataPerBlock];
        int[][] eccBlocks = new int[blocks][eccPerBlock];
        int[] gen = rsGeneratorPoly(eccPerBlock);
        for (int b = 0; b < blocks; b++) {
            System.arraycopy(data, b * dataPerBlock, dataBlocks[b], 0, dataPerBlock);
            eccBlocks[b] = rsComputeEcc(dataBlocks[b], gen, eccPerBlock);
        }
        int[] out = new int[totalData + eccPerBlock * blocks];
        int idx = 0;
        for (int i = 0; i < dataPerBlock; i++) {
            for (int b = 0; b < blocks; b++) out[idx++] = dataBlocks[b][i];
        }
        for (int i = 0; i < eccPerBlock; i++) {
            for (int b = 0; b < blocks; b++) out[idx++] = eccBlocks[b][i];
        }
        return out;
    }

    private static int[] encodeByteModeData(byte[] payload, int totalDataBytes) {
        int totalBits = totalDataBytes * 8;
        boolean[] bits = new boolean[totalBits];
        int pos = 0;
        pos = appendBits(bits, pos, 0x4, 4); // Byte mode indicator
        pos = appendBits(bits, pos, payload.length, 8); // Char count (V1-V9)
        for (int i = 0; i < payload.length; i++) {
            pos = appendBits(bits, pos, payload[i] & 0xFF, 8);
        }
        int termLen = Math.min(4, totalBits - pos);
        pos += termLen;
        while ((pos & 7) != 0 && pos < totalBits) pos++;

        int[] out = new int[totalDataBytes];
        int bytesWritten = pos / 8;
        for (int i = 0; i < bytesWritten; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) v = (v << 1) | (bits[i * 8 + b] ? 1 : 0);
            out[i] = v;
        }
        for (int i = bytesWritten; i < totalDataBytes; i++) {
            out[i] = ((i - bytesWritten) % 2 == 0) ? 0xEC : 0x11;
        }
        return out;
    }

    private static int appendBits(boolean[] dst, int pos, int val, int count) {
        for (int i = count - 1; i >= 0; i--) {
            dst[pos++] = ((val >>> i) & 1) != 0;
        }
        return pos;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static int[] rsGeneratorPoly(int degree) {
        int[] poly = new int[degree + 1];
        poly[0] = 1;
        for (int i = 0; i < degree; i++) {
            int root = GF_EXP[i];
            int[] next = new int[degree + 1];
            for (int j = 0; j <= i; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= gfMul(poly[j], root);
            }
            poly = next;
        }
        return poly;
    }

    private static int[] rsComputeEcc(int[] data, int[] gen, int eccLen) {
        int[] ecc = new int[eccLen];
        for (int i = 0; i < data.length; i++) {
            int factor = data[i] ^ ecc[0];
            System.arraycopy(ecc, 1, ecc, 0, eccLen - 1);
            ecc[eccLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < eccLen; j++) {
                    ecc[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        return ecc;
    }

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] f, int size, int alignCenter) {
        drawFinder(m, f, size, 0, 0);
        drawFinder(m, f, size, 0, size - 7);
        drawFinder(m, f, size, size - 7, 0);

        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i % 2 == 0);
            setFunc(m, f, 6, i, dark);
            setFunc(m, f, i, 6, dark);
        }
        if (alignCenter > 0) {
            for (int dr = -2; dr <= 2; dr++) {
                for (int dc = -2; dc <= 2; dc++) {
                    int dist = Math.max(Math.abs(dr), Math.abs(dc));
                    setFunc(m, f, alignCenter + dr, alignCenter + dc, dist != 1);
                }
            }
        }
        // Reserve format information strips + dark module
        for (int i = 0; i < 9; i++) {
            if (i != 6) {
                f[8][i] = true;
                f[i][8] = true;
            }
        }
        for (int i = 0; i < 8; i++) {
            f[8][size - 1 - i] = true;
            f[size - 1 - i][8] = true;
        }
        setFunc(m, f, size - 8, 8, true);
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int size, int top, int left) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = top + dr, c = left + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                boolean inside = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
                boolean dark = inside && (dr == 0 || dr == 6 || dc == 0 || dc == 6
                        || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
                setFunc(m, f, r, c, dark);
            }
        }
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int r, int c, boolean dark) {
        m[r][c] = dark;
        f[r][c] = true;
    }

    private static void placeDataBits(boolean[][] m, boolean[][] f, int size, int[] codewords) {
        int totalBits = codewords.length * 8;
        int bitIdx = 0;
        boolean upward = true;
        for (int rightCol = size - 1; rightCol >= 1; rightCol -= 2) {
            if (rightCol == 6) rightCol--;
            for (int step = 0; step < size; step++) {
                int r = upward ? (size - 1 - step) : step;
                for (int offset = 0; offset < 2; offset++) {
                    int c = rightCol - offset;
                    if (f[r][c]) continue;
                    boolean dark = false;
                    if (bitIdx < totalBits) {
                        dark = ((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                        bitIdx++;
                    }
                    m[r][c] = dark;
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] f, int size, int mask) {
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (f[r][c]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (r + c) % 2 == 0; break;
                    case 1: invert = r % 2 == 0; break;
                    case 2: invert = c % 3 == 0; break;
                    case 3: invert = (r + c) % 3 == 0; break;
                    case 4: invert = ((r / 2) + (c / 3)) % 2 == 0; break;
                    case 5: invert = ((r * c) % 2) + ((r * c) % 3) == 0; break;
                    case 6: invert = (((r * c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                    default: invert = (((r + c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                }
                if (invert) m[r][c] = !m[r][c];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, boolean[][] f, int size, int ecBits, int mask) {
        int data = (ecBits << 3) | (mask & 7);
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >>> i) & 1) != 0) rem ^= (0x537 << (i - 10));
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // Top-left copy (bit 14 at (8,0) .. bit 0 at (0,8))
        for (int i = 0; i <= 5; i++) m[8][i] = ((bits >>> (14 - i)) & 1) != 0;
        m[8][7] = ((bits >>> 8) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        for (int i = 0; i <= 5; i++) m[5 - i][8] = ((bits >>> (5 - i)) & 1) != 0;

        // Split copy: bottom-left (bits 14..8) and top-right (bits 7..0)
        for (int i = 0; i < 7; i++) m[size - 1 - i][8] = ((bits >>> (14 - i)) & 1) != 0;
        for (int i = 0; i < 8; i++) m[8][size - 8 + i] = ((bits >>> (7 - i)) & 1) != 0;
    }

    private static int computePenalty(boolean[][] m, int size) {
        int penalty = 0;
        // Rule 1: runs of 5+ same color in rows and columns
        for (int r = 0; r < size; r++) {
            penalty += lineRunPenalty(m, size, r, true);
            penalty += lineRunPenalty(m, size, r, false);
        }
        // Rule 2: 2x2 blocks
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) penalty += 3;
            }
        }
        // Rule 4: dark module ratio deviation from 50%
        int dark = 0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) if (m[r][c]) dark++;
        }
        int pct = (dark * 100) / (size * size);
        int k = Math.abs(pct - 50) / 5;
        penalty += k * 10;
        return penalty;
    }

    private static int lineRunPenalty(boolean[][] m, int size, int idx, boolean isRow) {
        int p = 0, run = 1;
        boolean prev = isRow ? m[idx][0] : m[0][idx];
        for (int i = 1; i < size; i++) {
            boolean cur = isRow ? m[idx][i] : m[i][idx];
            if (cur == prev) {
                run++;
            } else {
                if (run >= 5) p += 3 + (run - 5);
                prev = cur;
                run = 1;
            }
        }
        if (run >= 5) p += 3 + (run - 5);
        return p;
    }

    private static boolean[][] cloneMatrix(boolean[][] src) {
        boolean[][] out = new boolean[src.length][];
        for (int i = 0; i < src.length; i++) out[i] = src[i].clone();
        return out;
    }
}
