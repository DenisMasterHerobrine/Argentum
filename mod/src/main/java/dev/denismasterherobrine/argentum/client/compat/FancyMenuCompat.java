package dev.denismasterherobrine.argentum.client.compat;

import com.mojang.logging.LogUtils;
import dev.denismasterherobrine.argentum.LaunchBridge;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import org.slf4j.Logger;

public final class FancyMenuCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String PKG = "de.keksuccino.fancymenu.";

    private FancyMenuCompat() {}

    public static void startPreLoading() {
        long start = System.nanoTime();
        int started = 0;
        try {
            ClassLoader cl = FancyMenuCompat.class.getClassLoader();
            Class<?> preLoader = Class.forName(PKG + "util.resource.preload.ResourcePreLoader", false, cl);
            Class<?> sourceClass = Class.forName(PKG + "util.resource.ResourceSource", false, cl);
            Class<?> handlers = Class.forName(PKG + "util.resource.ResourceHandlers", false, cl);
            Method sourcesOf = preLoader.getMethod("getRegisteredResourceSources", String.class);
            Method sourceType = sourceClass.getMethod("getSourceType");
            Method handlerFor = handlers.getMethod("findHandlerForSource", sourceClass, boolean.class);
            Method handlerGet = Class.forName(PKG + "util.resource.ResourceHandler", false, cl).getMethod("get", sourceClass);
            List<?> sources = (List<?>) sourcesOf.invoke(null, (Object) null);
            for (Object source : sources) {
                String kind = source.getClass().getSimpleName();
                if (kind.equals("CubicPanoramaSource")) {
                    started += startAll(cl, "customization.panorama.PanoramaHandler", "getPanorama", "getPanoramaName", source,
                            "panoramaImageSuppliers", "overlayTextureSupplier");
                } else if (kind.equals("SlideshowSource")) {
                    started += startAll(cl, "customization.slideshow.SlideshowHandler", "getSlideshow", "getSlideshowName", source,
                            "images", "overlayTexture");
                } else if (!"WEB".equals(String.valueOf(sourceType.invoke(source)))) {
                    Object handler = handlerFor.invoke(null, source, true);
                    if (handler != null && handlerGet.invoke(handler, source) != null) {
                        started++;
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("Could not start FancyMenu's pre-loading early; it runs as usual", t);
        }
        if (started > 0) {
            LaunchBridge.mark(String.format("compat.fancymenu.preload (%d resources started at once, %d ms)", started, (System.nanoTime() - start) / 1_000_000L));
        }
    }

    private static int startAll(ClassLoader cl, String handlerClass, String getter, String nameGetter, Object source, String listField, String singleField)
            throws ReflectiveOperationException {
        Object owner = Class.forName(PKG + handlerClass, false, cl).getMethod(getter, String.class)
                .invoke(null, source.getClass().getMethod(nameGetter).invoke(source));
        if (owner == null) {
            return 0;
        }
        int started = 0;
        Field list = owner.getClass().getField(listField);
        if (list.get(owner) instanceof List<?> suppliers) {
            for (Object supplier : suppliers) {
                started += supply(supplier);
            }
        }
        started += supply(owner.getClass().getField(singleField).get(owner));
        return started;
    }

    private static int supply(Object supplier) throws ReflectiveOperationException {
        if (supplier == null) {
            return 0;
        }
        return supplier.getClass().getMethod("get").invoke(supplier) != null ? 1 : 0;
    }
}
