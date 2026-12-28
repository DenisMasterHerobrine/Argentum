package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

// The events of Fabric API for model loading (Forgified Fabric API has them on NeoForge). Minecraft up to 1.21.4 bakes models on one thread, and the
// listeners and the code that calls them rely on it: see FabricModelLoadingDispatcherMixin. Asked while mixins are applied: names no class of the game.
public final class FabricModelLoading {
    private static final String DISPATCHER = "net/fabricmc/fabric/impl/client/model/loading/ModelLoadingEventDispatcher.class";
    // What the mixin changes, with the number of parameters.
    //? if 1.21.4 {
    /*private static final Map<String, Integer> METHODS = Map.of("modifyModelBeforeBake", 4, "modifyModelAfterBake", 5, "modifyBlockModelBeforeBake", 3, "modifyBlockModelAfterBake", 4);
    *///?} else {
    private static final Map<String, Integer> METHODS = Map.of("modifyModelOnLoad", 3, "modifyModelBeforeBake", 6, "modifyModelAfterBake", 7, "loadBlockStateModels", 2);
    //?}
    private static volatile Boolean safe;

    private FabricModelLoading() {}

    // Whether models can be loaded and baked on several threads: there are no such events, or they are the ones the mixin was made for.
    public static boolean safe() {
        Boolean known = safe;
        if (known == null) {
            known = look();
            safe = known;
        }
        return known;
    }

    private static boolean look() {
        try (InputStream in = FabricModelLoading.class.getClassLoader().getResourceAsStream(DISPATCHER)) {
            if (in == null) {
                return true;
            }
            Map<String, Integer> found = new HashMap<>();
            new ClassReader(in.readAllBytes()).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    if (METHODS.containsKey(name)) {
                        found.merge(name, Type.getArgumentTypes(descriptor).length, (a, b) -> -1);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (found.equals(METHODS)) {
                return true;
            }
            LogUtils.getLogger().info("Fabric API's model loading events are not the ones Argentum knows: models are loaded and baked as usual");
        } catch (Throwable t) {
            LogUtils.getLogger().warn("Could not look at Fabric API's model loading events: models are loaded and baked as usual", t);
        }
        return false;
    }
}
