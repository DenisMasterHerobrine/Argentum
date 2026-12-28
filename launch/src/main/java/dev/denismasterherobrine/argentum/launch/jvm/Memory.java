package dev.denismasterherobrine.argentum.launch.jvm;

import dev.denismasterherobrine.argentum.launch.Internals;
import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

final class Memory {
    private final MethodHandle getLong;
    private final MethodHandle putLong;
    private final MethodHandle getByte;
    private final MethodHandle putByte;
    private final MethodHandle find;

    Memory() throws Throwable {
        MethodHandles.Lookup l = Internals.lookup();
        Class<?> unsafe = Class.forName("jdk.internal.misc.Unsafe");
        Object u = l.findStatic(unsafe, "getUnsafe", MethodType.methodType(unsafe)).invoke();
        this.getLong = l.findVirtual(unsafe, "getLong", MethodType.methodType(long.class, long.class)).bindTo(u);
        this.putLong = l.findVirtual(unsafe, "putLong", MethodType.methodType(void.class, long.class, long.class)).bindTo(u);
        this.getByte = l.findVirtual(unsafe, "getByte", MethodType.methodType(byte.class, long.class)).bindTo(u);
        this.putByte = l.findVirtual(unsafe, "putByte", MethodType.methodType(void.class, long.class, byte.class)).bindTo(u);
        Class<?> library = Class.forName("jdk.internal.loader.NativeLibrary");
        Object jvm;
        if (Runtime.version().feature() >= 19) {
            Class<?> libraries = Class.forName("jdk.internal.loader.RawNativeLibraries");
            Object all = l.findStatic(libraries, "newInstance", MethodType.methodType(libraries, MethodHandles.Lookup.class)).invoke(l);
            jvm = l.findVirtual(libraries, "load", MethodType.methodType(library, Path.class)).invoke(all, jvmLibrary());
        } else {
            Class<?> libraries = Class.forName("jdk.internal.loader.NativeLibraries");
            Object all = l.findStatic(libraries, "rawNativeLibraries", MethodType.methodType(libraries, Class.class, boolean.class)).invoke(Object.class, false);
            jvm = l.findVirtual(libraries, "loadLibrary", MethodType.methodType(library, Class.class, File.class)).invoke(all, Object.class, jvmLibrary().toFile());
        }
        if (jvm == null) {
            throw new IllegalStateException("the JVM's library cannot be opened");
        }
        this.find = l.findVirtual(library, "find", MethodType.methodType(long.class, String.class)).bindTo(jvm);
    }

    private static Path jvmLibrary() {
        Path home = Path.of(System.getProperty("java.home"));
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        Path file = os.startsWith("windows") ? home.resolve("bin").resolve("server").resolve("jvm.dll")
                : home.resolve("lib").resolve("server").resolve(os.contains("mac") ? "libjvm.dylib" : "libjvm.so");
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException("no " + file);
        }
        return file;
    }

    long symbol(String name) throws Throwable {
        long address = (long) find.invoke(name);
        if (address == 0) {
            throw new IllegalStateException("no symbol " + name);
        }
        return address;
    }

    long getLong(long address) throws Throwable {
        return (long) getLong.invoke(address);
    }

    void putLong(long address, long value) throws Throwable {
        putLong.invoke(address, value);
    }

    byte getByte(long address) throws Throwable {
        return (byte) getByte.invoke(address);
    }

    void putByte(long address, byte value) throws Throwable {
        putByte.invoke(address, value);
    }

    String string(long address) throws Throwable {
        if (address == 0) {
            return null;
        }
        byte[] bytes = new byte[256];
        for (int n = 0; n < bytes.length; n++) {
            byte b = (byte) getByte.invoke(address + n);
            if (b == 0) {
                return new String(bytes, 0, n, StandardCharsets.ISO_8859_1);
            }
            bytes[n] = b;
        }
        throw new IllegalStateException("not a name");
    }
}
