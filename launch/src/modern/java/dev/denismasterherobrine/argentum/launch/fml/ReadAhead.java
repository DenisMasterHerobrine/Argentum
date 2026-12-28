package dev.denismasterherobrine.argentum.launch.fml;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.diag.StartupTimeline;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.neoforged.fml.classloading.ModuleClassLoader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

// Classes that Mixin or code of other mods has to change are loaded by the thread that needs them; other threads read and parse them before.
final class ReadAhead {
    // Of class files; parsed they take about fifteen times as much.
    private static final long LIMIT = 6L << 20;
    private static final long STALE_NANOS = TimeUnit.SECONDS.toNanos(3);

    private record Parsed(byte[] bytes, ClassNode node, long at) {}

    private final ModuleClassLoader loader;
    private final Map<?, ?> modules;
    private final MethodHandle classBytes;
    private final MethodHandle findLoaded;
    private final LinkedBlockingQueue<String> wanted = new LinkedBlockingQueue<>();
    private final Map<String, Parsed> parsed = new ConcurrentHashMap<>();
    private final AtomicLong buffered = new AtomicLong();
    private final AtomicInteger used = new AtomicInteger();
    private final AtomicInteger dropped = new AtomicInteger();
    private volatile boolean over;

    ReadAhead(ModuleClassLoader loader) throws Throwable {
        MethodHandles.Lookup lookup = Internals.lookup();
        this.loader = loader;
        this.modules = (Map<?, ?>) Internals.getField(loader, ModuleClassLoader.class, "packageLookup", Map.class);
        Class<?> info = Class.forName(ModuleClassLoader.class.getName() + "$ModuleInfo", false, ModuleClassLoader.class.getClassLoader());
        this.classBytes = lookup.findStatic(ModuleClassLoader.class, "getClassBytes", MethodType.methodType(byte[].class, info, String.class))
                .asType(MethodType.methodType(byte[].class, Object.class, String.class));
        this.findLoaded = lookup.findVirtual(ClassLoader.class, "findLoadedClass", MethodType.methodType(Class.class, String.class));
        for (int i = 0; i < 2; i++) {
            Thread thread = new Thread(this::work, "argentum-class-read-" + i);
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            thread.start();
        }
        StartupTimeline.addSection(this::report);
        StartupTimeline.onFinish(this::finish);
    }

    void want(String className) {
        if (!over) {
            wanted.add(className);
        }
    }

    private void work() {
        try {
            while (!over) {
                String name = wanted.poll(200, TimeUnit.MILLISECONDS);
                if (name == null) {
                    continue;
                }
                while (buffered.get() > LIMIT && !over) {
                    dropStale();
                    Thread.sleep(2);
                }
                int dot = name.lastIndexOf('.');
                Object module = dot < 0 ? null : modules.get(name.substring(0, dot));
                if (module == null || (Class<?>) findLoaded.invoke((ClassLoader) loader, name) != null) {
                    continue;
                }
                byte[] bytes = (byte[]) classBytes.invoke(module, name);
                if (bytes.length == 0) {
                    continue;
                }
                ClassNode node = new ClassNode(Opcodes.ASM9);
                new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
                if (!over && parsed.putIfAbsent(name, new Parsed(bytes, node, System.nanoTime())) == null) {
                    buffered.addAndGet(bytes.length);
                }
            }
        } catch (Throwable t) {
            // The loader reads what is missing.
        }
    }

    private void dropStale() {
        long now = System.nanoTime();
        for (Iterator<Map.Entry<String, Parsed>> it = parsed.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Parsed> entry = it.next();
            if (now - entry.getValue().at() > STALE_NANOS && parsed.remove(entry.getKey(), entry.getValue())) {
                buffered.addAndGet(-entry.getValue().bytes().length);
                dropped.incrementAndGet();
            }
        }
    }

    // Whether the node now holds the class the reader would have read into it.
    boolean fill(ClassReader reader, ClassNode node) {
        Parsed ready = parsed.remove(reader.getClassName().replace('/', '.'));
        if (ready == null) {
            return false;
        }
        buffered.addAndGet(-ready.bytes().length);
        if (!Arrays.equals(ready.bytes(), reader.b)) {
            return false;
        }
        ClassNode from = ready.node();
        node.version = from.version;
        node.access = from.access;
        node.name = from.name;
        node.signature = from.signature;
        node.superName = from.superName;
        node.interfaces = from.interfaces;
        node.sourceFile = from.sourceFile;
        node.sourceDebug = from.sourceDebug;
        node.module = from.module;
        node.outerClass = from.outerClass;
        node.outerMethod = from.outerMethod;
        node.outerMethodDesc = from.outerMethodDesc;
        node.visibleAnnotations = from.visibleAnnotations;
        node.invisibleAnnotations = from.invisibleAnnotations;
        node.visibleTypeAnnotations = from.visibleTypeAnnotations;
        node.invisibleTypeAnnotations = from.invisibleTypeAnnotations;
        node.attrs = from.attrs;
        node.innerClasses = from.innerClasses;
        node.nestHostClass = from.nestHostClass;
        node.nestMembers = from.nestMembers;
        node.permittedSubclasses = from.permittedSubclasses;
        node.recordComponents = from.recordComponents;
        node.fields = from.fields;
        node.methods = from.methods;
        used.incrementAndGet();
        return true;
    }

    private String report() {
        StringBuilder sb = new StringBuilder("Classes other code changes, read ahead\n");
        StartupTimeline.row(sb, "parsed before they were needed", used.get());
        StartupTimeline.row(sb, "parsed, not needed so far", parsed.size() + dropped.get());
        return sb.toString();
    }

    private void finish() {
        over = true;
        parsed.clear();
        wanted.clear();
    }
}
