package dev.denismasterherobrine.argentum.launch.scan;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.reflect.Array;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ScanCache {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/scan");
    private static final int MAGIC = 0x41524753;
    private static final int FORMAT = 2;
    private static final Duration STALE_AFTER = Duration.ofDays(30);
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "argentum-scan-cache-writer");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean PRUNED = new AtomicBoolean();

    public record Key(String path, long size, long mtime) {}

    private ScanCache() {}

    public static Key keyFor(Path jar) {
        if (jar == null || jar.getFileSystem() != FileSystems.getDefault()) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(jar, BasicFileAttributes.class);
            if (!attrs.isRegularFile()) {
                return null;
            }
            return new Key(JarStamp.stablePath(jar), attrs.size(), JarStamp.of(jar, attrs));
        } catch (IOException e) {
            return null;
        }
    }


    public static Key nestedKey(Key outer, String entry) {
        return outer == null || entry == null ? null : new Key(outer.path() + "!" + entry, outer.size(), outer.mtime());
    }

    public static Key combinedKey(List<Path> jars) {
        if (jars.isEmpty()) {
            return null;
        }
        StringBuilder path = new StringBuilder();
        long size = 0;
        long mtime = 0;
        for (Path jar : jars) {
            Key key = keyFor(jar);
            if (key == null) {
                return null;
            }
            path.append(path.isEmpty() ? "" : "|").append(key.path()).append('@').append(key.size()).append(':').append(key.mtime());
            size += key.size();
            mtime = Math.max(mtime, key.mtime());
        }
        return new Key(path.toString(), size, mtime);
    }

    private static Path dir() {
        return FMLPaths.GAMEDIR.get().resolve(".argentum").resolve("scan");
    }

    private static Path fileFor(Key key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(key.path().getBytes(StandardCharsets.UTF_8));
            return dir().resolve(HexFormat.of().formatHex(digest) + ".bin");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static ModFileScanData load(Key key) {
        Path file = fileFor(key);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            ModFileScanData data = read(Files.readAllBytes(file), key);
            if (data != null) {
                WRITER.execute(() -> touch(file));
            }
            return data;
        } catch (Exception e) {
            LOG.debug("Discarding unreadable scan cache entry {}", file, e);
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {}
            return null;
        }
    }

    public static void storeAsync(Key key, ModFileScanData data) {
        WRITER.execute(() -> {
            try {
                store(key, data);
            } catch (UnsupportedValueException e) {
                LOG.debug("Not caching scan of {}: {}", key.path(), e.getMessage());
            } catch (Exception e) {
                LOG.warn("Could not write scan cache entry for {}", key.path(), e);
            }
        });
    }

    public static void pruneStaleAsync() {
        if (!PRUNED.compareAndSet(false, true)) {
            return;
        }
        WRITER.execute(() -> {
            Path dir = dir();
            if (!Files.isDirectory(dir)) {
                return;
            }
            Instant cutoff = Instant.now().minus(STALE_AFTER);
            int deleted = 0;
            try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
                for (Path entry : entries) {
                    String name = entry.getFileName().toString();
                    if (!name.endsWith(".bin") && !name.endsWith(".tmp")) {
                        continue;
                    }
                    try {
                        if (Files.getLastModifiedTime(entry).toInstant().isBefore(cutoff)) {
                            Files.deleteIfExists(entry);
                            deleted++;
                        }
                    } catch (IOException e) {
                        LOG.debug("Could not prune scan cache entry {}", entry, e);
                    }
                }
            } catch (IOException e) {
                LOG.debug("Could not list the scan cache", e);
            }
            if (deleted > 0) {
                LOG.info("Removed {} scan cache entries unused for {} days", deleted, STALE_AFTER.toDays());
            }
        });
    }

    private static void touch(Path file) {
        try {
            Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
        } catch (IOException e) {
            LOG.debug("Could not refresh scan cache entry {}", file, e);
        }
    }

    private static void store(Key key, ModFileScanData data) throws IOException {
        byte[] bytes = write(key, data);
        if (LaunchConfig.get().verify) {
            verifyRoundTrip(key, data, bytes);
        }
        Path file = fileFor(key);
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private static byte[] write(Key key, ModFileScanData data) throws IOException {
        StringPool pool = new StringPool();
        Out body = new Out();
        List<ModFileScanData.ClassData> classes = new ArrayList<>(data.getClasses());
        body.varint(classes.size());
        for (ModFileScanData.ClassData cd : classes) {
            body.varint(pool.index(cd.clazz().getInternalName()));
            body.varint(cd.parent() == null ? 0 : pool.index(cd.parent().getInternalName()) + 1);
            body.varint(cd.interfaces().size());
            for (Type t : cd.interfaces()) {
                body.varint(pool.index(t.getInternalName()));
            }
        }
        List<ModFileScanData.AnnotationData> annotations = new ArrayList<>(data.getAnnotations());
        body.varint(annotations.size());
        for (ModFileScanData.AnnotationData ad : annotations) {
            body.varint(pool.index(ad.annotationType().getDescriptor()));
            body.write(ad.targetType().ordinal());
            body.varint(pool.index(ad.clazz().getInternalName()));
            body.varint(ad.memberName() == null ? 0 : pool.index(ad.memberName()) + 1);
            writeValue(body, pool, ad.annotationData());
        }

        Out out = new Out();
        DataOutputStream header = new DataOutputStream(out);
        header.writeInt(MAGIC);
        header.writeInt(FORMAT);
        header.writeUTF(key.path());
        header.writeLong(key.size());
        header.writeLong(key.mtime());
        out.varint(pool.strings.size());
        for (String s : pool.strings) {
            out.string(s);
        }
        body.appendTo(out);
        return out.toByteArray();
    }

    private static ModFileScanData read(byte[] bytes, Key key) throws IOException {
        DataInputStream header = new DataInputStream(new java.io.ByteArrayInputStream(bytes));
        if (header.readInt() != MAGIC || header.readInt() != FORMAT) {
            return null;
        }
        String path = header.readUTF();
        long size = header.readLong();
        long mtime = header.readLong();
        if (!path.equals(key.path()) || size != key.size() || mtime != key.mtime()) {
            return null;
        }
        In in = new In(bytes, bytes.length - header.available());
        String[] strings = new String[in.count()];
        for (int i = 0; i < strings.length; i++) {
            strings[i] = in.string();
        }
        Types types = new Types(strings);

        ModFileScanData data = new ModFileScanData();
        Set<ModFileScanData.ClassData> classes = data.getClasses();
        int classCount = in.count();
        for (int i = 0; i < classCount; i++) {
            Type clazz = types.object(in.varint());
            int parent = in.varint();
            int ifaceCount = in.count();
            Set<Type> interfaces = new HashSet<>(Math.max(4, ifaceCount * 2));
            for (int j = 0; j < ifaceCount; j++) {
                interfaces.add(types.object(in.varint()));
            }
            classes.add(new ModFileScanData.ClassData(clazz, parent == 0 ? null : types.object(parent - 1), interfaces));
        }
        Set<ModFileScanData.AnnotationData> annotations = data.getAnnotations();
        int annCount = in.count();
        ElementType[] elementTypes = ElementType.values();
        for (int i = 0; i < annCount; i++) {
            Type annotationType = types.descriptor(in.varint());
            ElementType target = elementTypes[in.u8()];
            Type clazz = types.object(in.varint());
            int member = in.varint();
            @SuppressWarnings("unchecked")
            Map<String, Object> values = (Map<String, Object>) readValue(in, strings, types);
            annotations.add(new ModFileScanData.AnnotationData(annotationType, target, clazz, member == 0 ? null : strings[member - 1], values));
        }
        if (in.pos != bytes.length) {
            throw new IOException("trailing bytes in scan cache entry");
        }
        return data;
    }

    private static final int T_NULL = 0, T_STRING = 1, T_BOOLEAN = 2, T_BYTE = 3, T_SHORT = 4, T_CHAR = 5, T_INT = 6, T_LONG = 7,
            T_FLOAT = 8, T_DOUBLE = 9, T_TYPE = 10, T_ENUM = 11, T_LIST = 12, T_MAP = 13,
            T_BYTES = 20, T_BOOLEANS = 21, T_SHORTS = 22, T_CHARS = 23, T_INTS = 24, T_LONGS = 25, T_FLOATS = 26, T_DOUBLES = 27;

    private static final class UnsupportedValueException extends RuntimeException {
        UnsupportedValueException(String message) {
            super(message);
        }
    }

    private static void writeValue(Out out, StringPool pool, Object value) {
        // No pattern switch: this is compiled for Java 17.
        if (value == null) {
            out.write(T_NULL);
        } else if (value instanceof String s) {
            out.write(T_STRING);
            out.varint(pool.index(s));
        } else if (value instanceof Boolean b) {
            out.write(T_BOOLEAN);
            out.write(b ? 1 : 0);
        } else if (value instanceof Byte b) {
            out.write(T_BYTE);
            out.write(b);
        } else if (value instanceof Short s) {
            out.write(T_SHORT);
            out.fixed(s, 2);
        } else if (value instanceof Character c) {
            out.write(T_CHAR);
            out.fixed(c, 2);
        } else if (value instanceof Integer i) {
            out.write(T_INT);
            out.fixed(i, 4);
        } else if (value instanceof Long l) {
            out.write(T_LONG);
            out.fixed(l, 8);
        } else if (value instanceof Float f) {
            out.write(T_FLOAT);
            out.fixed(Float.floatToRawIntBits(f), 4);
        } else if (value instanceof Double d) {
            out.write(T_DOUBLE);
            out.fixed(Double.doubleToRawLongBits(d), 8);
        } else if (value instanceof Type t) {
            out.write(T_TYPE);
            out.varint(pool.index(t.getDescriptor()));
        } else if (value instanceof ModAnnotation.EnumHolder e) {
            out.write(T_ENUM);
            out.varint(e.desc() == null ? 0 : pool.index(e.desc()) + 1);
            out.varint(e.value() == null ? 0 : pool.index(e.value()) + 1);
        } else if (value instanceof List<?> list) {
            out.write(T_LIST);
            out.varint(list.size());
            for (Object o : list) writeValue(out, pool, o);
        } else if (value instanceof Map<?, ?> map) {
            out.write(T_MAP);
            out.varint(map.size());
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.varint(pool.index(String.valueOf(e.getKey())));
                writeValue(out, pool, e.getValue());
            }
        } else if (value instanceof byte[] a) {
            out.write(T_BYTES);
            out.varint(a.length);
            out.write(a, 0, a.length);
        } else if (value instanceof boolean[] a) {
            out.write(T_BOOLEANS);
            out.varint(a.length);
            for (boolean v : a) out.write(v ? 1 : 0);
        } else if (value instanceof short[] a) {
            out.write(T_SHORTS);
            out.varint(a.length);
            for (short v : a) out.fixed(v, 2);
        } else if (value instanceof char[] a) {
            out.write(T_CHARS);
            out.varint(a.length);
            for (char v : a) out.fixed(v, 2);
        } else if (value instanceof int[] a) {
            out.write(T_INTS);
            out.varint(a.length);
            for (int v : a) out.fixed(v, 4);
        } else if (value instanceof long[] a) {
            out.write(T_LONGS);
            out.varint(a.length);
            for (long v : a) out.fixed(v, 8);
        } else if (value instanceof float[] a) {
            out.write(T_FLOATS);
            out.varint(a.length);
            for (float v : a) out.fixed(Float.floatToRawIntBits(v), 4);
        } else if (value instanceof double[] a) {
            out.write(T_DOUBLES);
            out.varint(a.length);
            for (double v : a) out.fixed(Double.doubleToRawLongBits(v), 8);
        } else {
            throw new UnsupportedValueException("unsupported annotation value type " + value.getClass().getName());
        }
    }

    private static Object readValue(In in, String[] strings, Types types) throws IOException {
        int tag = in.u8();
        switch (tag) {
            case T_NULL: return null;
            case T_STRING: return strings[in.varint()];
            case T_BOOLEAN: return in.u8() != 0;
            case T_BYTE: return (byte) in.u8();
            case T_SHORT: return (short) in.fixed(2);
            case T_CHAR: return (char) in.fixed(2);
            case T_INT: return (int) in.fixed(4);
            case T_LONG: return in.fixed(8);
            case T_FLOAT: return Float.intBitsToFloat((int) in.fixed(4));
            case T_DOUBLE: return Double.longBitsToDouble(in.fixed(8));
            case T_TYPE: return types.descriptor(in.varint());
            case T_ENUM: {
                int desc = in.varint();
                int value = in.varint();
                return new ModAnnotation.EnumHolder(desc == 0 ? null : strings[desc - 1], value == 0 ? null : strings[value - 1]);
            }
            case T_LIST: {
                int n = in.count();
                List<Object> list = new ArrayList<>(n);
                for (int i = 0; i < n; i++) list.add(readValue(in, strings, types));
                return list;
            }
            case T_MAP: {
                int n = in.count();
                Map<String, Object> map = new HashMap<>(Math.max(4, n * 2));
                for (int i = 0; i < n; i++) {
                    String k = strings[in.varint()];
                    map.put(k, readValue(in, strings, types));
                }
                return map;
            }
            case T_BYTES: { byte[] a = new byte[in.count()]; in.read(a); return a; }
            case T_BOOLEANS: { boolean[] a = new boolean[in.count()]; for (int i = 0; i < a.length; i++) a[i] = in.u8() != 0; return a; }
            case T_SHORTS: { short[] a = new short[in.count()]; for (int i = 0; i < a.length; i++) a[i] = (short) in.fixed(2); return a; }
            case T_CHARS: { char[] a = new char[in.count()]; for (int i = 0; i < a.length; i++) a[i] = (char) in.fixed(2); return a; }
            case T_INTS: { int[] a = new int[in.count()]; for (int i = 0; i < a.length; i++) a[i] = (int) in.fixed(4); return a; }
            case T_LONGS: { long[] a = new long[in.count()]; for (int i = 0; i < a.length; i++) a[i] = in.fixed(8); return a; }
            case T_FLOATS: { float[] a = new float[in.count()]; for (int i = 0; i < a.length; i++) a[i] = Float.intBitsToFloat((int) in.fixed(4)); return a; }
            case T_DOUBLES: { double[] a = new double[in.count()]; for (int i = 0; i < a.length; i++) a[i] = Double.longBitsToDouble(in.fixed(8)); return a; }
            default: throw new IOException("unknown value tag " + tag);
        }
    }

    private static void verifyRoundTrip(Key key, ModFileScanData data, byte[] bytes) throws IOException {
        ModFileScanData back = read(bytes, key);
        boolean classesEqual = back != null && back.getClasses().equals(data.getClasses());
        boolean annotationsEqual = back != null && normalize(back.getAnnotations()).equals(normalize(data.getAnnotations()));
        if (!classesEqual || !annotationsEqual) {
            LOG.warn("VERIFY MISMATCH: scan cache round trip of {} differs (classes equal: {}, annotations equal: {})", key.path(), classesEqual, annotationsEqual);
            throw new UnsupportedValueException("round trip mismatch");
        }
    }

    private static Set<List<Object>> normalize(Set<ModFileScanData.AnnotationData> annotations) {
        Set<List<Object>> out = new HashSet<>();
        for (ModFileScanData.AnnotationData ad : annotations) {
            out.add(java.util.Arrays.asList(ad.annotationType(), ad.targetType(), ad.clazz(), ad.memberName(), normalizeValue(ad.annotationData())));
        }
        return out;
    }

    private static Object normalizeValue(Object value) {
        if (value != null && value.getClass().isArray()) {
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) list.add(Array.get(value, i));
            return List.of(value.getClass().getComponentType().getName(), list);
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            for (Object o : list) out.add(normalizeValue(o));
            return out;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> out = new HashMap<>();
            map.forEach((k, v) -> out.put(k, normalizeValue(v)));
            return out;
        }
        if (value instanceof ModAnnotation.EnumHolder e) {
            return java.util.Arrays.asList("enum", e.desc(), e.value());
        }
        return value;
    }

    private static final class StringPool {
        final List<String> strings = new ArrayList<>();
        final Map<String, Integer> indexes = new HashMap<>();

        int index(String s) {
            Objects.requireNonNull(s);
            Integer index = indexes.get(s);
            if (index == null) {
                index = strings.size();
                strings.add(s);
                indexes.put(s, index);
            }
            return index;
        }
    }

    private static final class Types {
        final String[] strings;
        final Type[] objects;
        final Type[] descriptors;

        Types(String[] strings) {
            this.strings = strings;
            this.objects = new Type[strings.length];
            this.descriptors = new Type[strings.length];
        }

        Type object(int index) {
            Type t = objects[index];
            if (t == null) {
                t = objects[index] = Type.getObjectType(strings[index]);
            }
            return t;
        }

        Type descriptor(int index) {
            Type t = descriptors[index];
            if (t == null) {
                t = descriptors[index] = Type.getType(strings[index]);
            }
            return t;
        }
    }

    private static final class Out extends java.io.OutputStream {
        byte[] buf = new byte[1 << 16];
        int count;

        @Override
        public void write(int b) {
            if (count == buf.length) {
                buf = java.util.Arrays.copyOf(buf, buf.length * 2);
            }
            buf[count++] = (byte) b;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (count + len > buf.length) {
                buf = java.util.Arrays.copyOf(buf, Math.max(buf.length * 2, count + len));
            }
            System.arraycopy(b, off, buf, count, len);
            count += len;
        }

        byte[] toByteArray() {
            return java.util.Arrays.copyOf(buf, count);
        }

        void varint(int v) {
            while ((v & ~0x7F) != 0) {
                write((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            write(v);
        }

        void fixed(long v, int bytes) {
            for (int i = bytes - 1; i >= 0; i--) {
                write((int) (v >>> (i * 8)));
            }
        }

        void string(String s) {
            boolean latin1 = true;
            for (int i = 0; i < s.length() && latin1; i++) {
                latin1 = s.charAt(i) < 0x100;
            }
            varint(s.length() << 1 | (latin1 ? 0 : 1));
            if (latin1) {
                byte[] b = s.getBytes(StandardCharsets.ISO_8859_1);
                write(b, 0, b.length);
            } else {
                for (int i = 0; i < s.length(); i++) {
                    fixed(s.charAt(i), 2);
                }
            }
        }

        void appendTo(Out out) {
            out.write(buf, 0, count);
        }
    }

    private static final class In {
        final byte[] buf;
        int pos;

        In(byte[] buf, int pos) {
            this.buf = buf;
            this.pos = pos;
        }

        int u8() throws EOFException {
            if (pos >= buf.length) throw new EOFException();
            return buf[pos++] & 0xFF;
        }

        int varint() throws IOException {
            int v = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                int b = u8();
                v |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    return v;
                }
            }
            throw new IOException("malformed varint");
        }

        int count() throws IOException {
            int n = varint();
            if (n < 0 || n > buf.length - pos) {
                throw new IOException("implausible count " + n);
            }
            return n;
        }

        long fixed(int bytes) throws EOFException {
            if (pos + bytes > buf.length) throw new EOFException();
            long v = 0;
            for (int i = 0; i < bytes; i++) {
                v = v << 8 | (buf[pos++] & 0xFF);
            }
            int shift = 64 - bytes * 8;
            return v << shift >> shift;
        }

        void read(byte[] into) throws EOFException {
            if (pos + into.length > buf.length) throw new EOFException();
            System.arraycopy(buf, pos, into, 0, into.length);
            pos += into.length;
        }

        String string() throws IOException {
            int header = varint();
            int length = header >>> 1;
            if ((header & 1) == 0) {
                if (length > buf.length - pos) throw new EOFException();
                String s = new String(buf, pos, length, StandardCharsets.ISO_8859_1);
                pos += length;
                return s;
            }
            if (length > (buf.length - pos) / 2) throw new EOFException();
            char[] chars = new char[length];
            for (int i = 0; i < length; i++) {
                chars[i] = (char) ((buf[pos] & 0xFF) << 8 | (buf[pos + 1] & 0xFF));
                pos += 2;
            }
            return new String(chars);
        }
    }
}
