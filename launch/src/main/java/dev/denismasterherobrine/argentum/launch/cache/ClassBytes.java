package dev.denismasterherobrine.argentum.launch.cache;

import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;

public final class ClassBytes {
    private ClassBytes() {}

    public static long hash(byte[] bytes) {
        return hash(bytes, 0, bytes.length);
    }

    public static long hash(byte[] bytes, int offset, int length) {
        CRC32C c = new CRC32C();
        c.update(bytes, offset, length);
        CRC32 d = new CRC32();
        d.update(bytes, offset, length);
        return ((c.getValue() << 32) | d.getValue()) ^ ((long) length * 0x9E3779B97F4A7C15L);
    }

    public static long mix(long h, long v) {
        h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h * 0xBF58476D1CE4E5B9L;
    }

    public static long mix(long h, String s) {
        return mix(h, s == null ? 0 : (long) s.hashCode() * 31 + s.length());
    }

    public static long mixStrong(long h, String s) {
        if (s == null) {
            return mix(h, 0x1234L);
        }
        long a = 1125899906842597L;
        for (int i = 0; i < s.length(); i++) {
            a = 31 * a + s.charAt(i);
        }
        return mix(mix(h, a), s.hashCode());
    }

    static List<String> classReferences(byte[] b) {
        if (b.length < 10 || (b[0] & 0xFF) != 0xCA || (b[1] & 0xFF) != 0xFE || (b[2] & 0xFF) != 0xBA || (b[3] & 0xFF) != 0xBE) {
            return null;
        }
        int count = u2(b, 8);
        int[] offsets = new int[count];
        int[] classNameIndex = new int[count];
        int nClasses = 0;
        int p = 10;
        try {
            for (int i = 1; i < count; i++) {
                int tag = b[p] & 0xFF;
                offsets[i] = p;
                switch (tag) {
                    case 1 -> p += 3 + u2(b, p + 1); // Utf8
                    case 7 -> { // Class
                        classNameIndex[nClasses++] = u2(b, p + 1);
                        p += 3;
                    }
                    case 8, 16, 19, 20 -> p += 3; // String, MethodType, Module, Package
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> p += 5;
                    case 15 -> p += 4; // MethodHandle
                    case 5, 6 -> { // Long, Double: two slots
                        p += 9;
                        i++;
                    }
                    default -> {
                        return null;
                    }
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            return null;
        }
        List<String> names = new ArrayList<>(nClasses);
        for (int k = 0; k < nClasses; k++) {
            int idx = classNameIndex[k];
            if (idx <= 0 || idx >= count) {
                return null;
            }
            int q = offsets[idx];
            if ((b[q] & 0xFF) != 1) {
                return null;
            }
            String name = utf8(b, q + 3, u2(b, q + 1));
            if (name == null) {
                return null;
            }
            if (name.startsWith("[")) {
                int l = name.indexOf('L');
                if (l < 0 || !name.endsWith(";")) {
                    continue;
                }
                name = name.substring(l + 1, name.length() - 1);
            }
            names.add(name);
        }
        return names;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static String utf8(byte[] b, int p, int len) {
        char[] out = new char[len];
        int n = 0;
        int end = p + len;
        while (p < end) {
            int c = b[p++] & 0xFF;
            if (c < 0x80) {
                out[n++] = (char) c;
            } else if ((c & 0xE0) == 0xC0) {
                if (p >= end) return null;
                out[n++] = (char) (((c & 0x1F) << 6) | (b[p++] & 0x3F));
            } else if ((c & 0xF0) == 0xE0) {
                if (p + 1 >= end) return null;
                out[n++] = (char) (((c & 0x0F) << 12) | ((b[p++] & 0x3F) << 6) | (b[p++] & 0x3F));
            } else {
                return null;
            }
        }
        return new String(out, 0, n);
    }
}
