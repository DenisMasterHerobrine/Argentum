package dev.denismasterherobrine.argentum.launch.scan;

import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.neoforged.fml.loading.FMLLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CoremodEngineWarmUp {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/discovery");
    private static final String COREMODS = "META-INF/coremods.json";
    private static final String SCRIPT = """
            var ASMAPI = Java.type('net.neoforged.coremod.api.ASMAPI');
            var Opcodes = Java.type('org.objectweb.asm.Opcodes');
            function initializeCoreMod() {
                return {
                    'argentum_warm_up_classes': {
                        'target': { 'type': 'CLASS', 'names': function(list) { return ['argentum.none.A', 'argentum.none.B']; } },
                        'transformer': function(classNode) { return classNode; }
                    },
                    'argentum_warm_up_method': {
                        'target': { 'type': 'METHOD', 'class': 'argentum.none.C', 'methodName': 'none', 'methodDesc': '()V' },
                        'transformer': function(method) { var n = Opcodes.ALOAD; return method; }
                    }
                };
            }
            """;
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private CoremodEngineWarmUp() {}

    public static void prepare(FileSystem jar) {
        if (STARTED.get() || !LaunchConfig.get().feature("parallel_mod_metadata")) {
            return;
        }
        try {
            Path json = jar.getPath(COREMODS);
            if (!Files.exists(json) || !Files.readString(json).contains(".js") || !STARTED.compareAndSet(false, true)) {
                return;
            }
        } catch (IOException | RuntimeException e) {
            return;
        }
        Thread t = new Thread(CoremodEngineWarmUp::run, "argentum-coremod-engine");
        t.setDaemon(true);
        t.start();
    }

    private static void run() {
        try {
            ClassLoader loader = FMLLoader.class.getClassLoader();
            Class<?> engineClass = Class.forName("net.neoforged.coremod.CoreModScriptingEngine", true, loader);
            Class<?> sourceClass = Class.forName("net.neoforged.coremod.ICoreModScriptSource", true, loader);
            Object source = Proxy.newProxyInstance(sourceClass.getClassLoader(), new Class<?>[] {sourceClass}, (proxy, method, args) -> switch (method.getName()) {
                case "readCoreMod" -> new StringReader(SCRIPT);
                case "getDebugSource", "getOwnerId", "toString" -> "argentum";
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                default -> throw new UnsupportedOperationException(method.getName());
            });
            Object engine = engineClass.getConstructor().newInstance();
            engineClass.getMethod("loadCoreMod", sourceClass).invoke(engine, source);
            engineClass.getMethod("initializeCoreMods").invoke(engine);
        } catch (Throwable t) {
            LOG.debug("The script engine is not warmed up ({})", t.toString());
        }
    }
}
