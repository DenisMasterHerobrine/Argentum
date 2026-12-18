package dev.denismasterherobrine.argentum.common;

import com.mojang.logging.LogUtils;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;

public final class MixinAudit {
    private static final Logger LOGGER = LogUtils.getLogger();

    private MixinAudit() {}

    public static void runIfAsked() {
        if (!Boolean.getBoolean("argentum.audit")) {
            return;
        }
        Set<String> own = new TreeSet<>();
        Set<String> all = new TreeSet<>();
        dev.denismasterherobrine.argentum.launch.api.ArgentumLaunch.mixinTargets().forEach((config, targets) -> {
            all.addAll(targets);
            if (config.startsWith("argentum")) {
                own.addAll(targets);
            }
            if (config.startsWith("unknown")) {
                LOGGER.error("AUDIT: {}", config);
            }
        });
        ClassLoader loader = MixinAudit.class.getClassLoader();
        int loaded = 0;
        int absent = 0;
        int failed = 0;
        for (String target : all) {
            try {
                Class<?> c = Class.forName(target.replace('/', '.'), false, loader);
                if (own.contains(target)) {
                    c.getDeclaredMethods();
                }
                loaded++;
            } catch (ClassNotFoundException e) {
                absent++;
            } catch (Throwable t) {
                failed++;
                LOGGER.error("AUDIT FAILED: {}", target, t);
            }
        }
        LOGGER.info("AUDIT: {} target classes loaded ({} of Argentum's mixins linked), {} absent, {} failed", loaded, own.size(), absent, failed);
        String then = System.getProperty("argentum.audit.then");
        if (then != null) {
            try {
                ((Runnable) Class.forName(then, true, loader).getDeclaredConstructor().newInstance()).run();
            } catch (Throwable t) {
                LOGGER.error("AUDIT: {}", then, t);
            }
        }
        Runtime.getRuntime().halt(failed == 0 ? 0 : 3);
    }
}
