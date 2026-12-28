package dev.denismasterherobrine.argentum.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.argentum.common.JarContentsIndex;
import dev.denismasterherobrine.argentum.common.NamespaceIndex;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.packs.PackType;
import net.neoforged.fml.jarcontents.JarContents;
import net.neoforged.fml.jarcontents.JarFileContents;
import net.neoforged.fml.jarcontents.JarResourceVisitor;
import net.neoforged.neoforge.resource.JarContentsPackResources;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(JarContentsPackResources.class)
public abstract class JarContentsPackResourcesMixin implements NamespaceIndex.Indexed {
    @Shadow
    @Final
    private JarContents contents;

    @Unique
    private volatile Map<PackType, Set<String>> argentum$namespaces;

    @Shadow
    private String addPrefix(String location) {
        throw new AssertionError();
    }

    @Override
    public NamespaceIndex.Names argentum$names(String folder) {
        JarContentsIndex index = ((Object) this).getClass() == JarContentsPackResources.class ? JarContentsIndex.of(this.contents) : null;
        String prefixed = this.addPrefix(folder);
        List<String> names = index == null ? null : index.under(prefixed);
        return names == null ? null : new NamespaceIndex.Names(names, prefixed.length());
    }

    @WrapOperation(method = {"getNamespaces", "listResources"}, at = @At(value = "INVOKE",
            target = "Lnet/neoforged/fml/jarcontents/JarContents;visitContent(Ljava/lang/String;Lnet/neoforged/fml/jarcontents/JarResourceVisitor;)V"))
    private void argentum$visitIndexed(JarContents contents, String folder, JarResourceVisitor visitor, Operation<Void> original) {
        if (!JarContentsIndex.visit(contents, folder, visitor)) {
            original.call(contents, folder, visitor);
        }
    }

    @WrapMethod(method = "getNamespaces")
    private Set<String> argentum$namespacesOnce(PackType type, Operation<Set<String>> original) {
        if (!(this.contents instanceof JarFileContents)) {
            return original.call(type);
        }
        Map<PackType, Set<String>> known = this.argentum$namespaces;
        Set<String> once = known == null ? null : known.get(type);
        if (once == null) {
            once = original.call(type);
            Map<PackType, Set<String>> more = new EnumMap<>(PackType.class);
            if (known != null) {
                more.putAll(known);
            }
            more.put(type, Set.copyOf(once));
            this.argentum$namespaces = more;
            return once;
        }
        return new HashSet<>(once);
    }
}
