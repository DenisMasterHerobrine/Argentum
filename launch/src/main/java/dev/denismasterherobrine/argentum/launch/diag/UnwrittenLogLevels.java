package dev.denismasterherobrine.argentum.launch.diag;

import dev.denismasterherobrine.argentum.launch.Internals;
import dev.denismasterherobrine.argentum.launch.LaunchConfig;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.filter.AbstractFilterable;
import org.apache.logging.log4j.core.filter.CompositeFilter;
import org.apache.logging.log4j.core.filter.ThresholdFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class UnwrittenLogLevels {
    private static final Logger LOG = LoggerFactory.getLogger("argentum/logging");
    private static volatile LoggerContext context;
    private static volatile Configuration configuration;
    private static volatile Filter original;
    private static volatile Filter installed;
    private static volatile boolean finished;
    private static final PropertyChangeListener LISTENER = UnwrittenLogLevels::configurationChanged;

    private UnwrittenLogLevels() {}

    public static synchronized void install(LaunchConfig config) {
        if (config.disabled || !config.feature("drop_unwritten_log_events") || context != null) {
            return;
        }
        try {
            if (!(LogManager.getContext(false) instanceof LoggerContext ctx)) {
                return;
            }
            context = ctx;
            ctx.addPropertyChangeListener(LISTENER);
            StartupTimeline.onFinish(UnwrittenLogLevels::restore);
            apply(ctx.getConfiguration());
        } catch (Throwable t) {
            LOG.debug("Log level cutoff not installed", t);
        }
    }

    private static void configurationChanged(PropertyChangeEvent event) {
        if (LoggerContext.PROPERTY_CONFIG.equals(event.getPropertyName()) && event.getNewValue() instanceof Configuration cfg) {
            synchronized (UnwrittenLogLevels.class) {
                if (!finished) {
                    configuration = null;
                    installed = null;
                    original = null;
                    apply(cfg);
                }
            }
        }
    }

    private static void apply(Configuration cfg) {
        try {
            Level cutoff = mostVerboseWritten(cfg);
            if (cutoff == null || cutoff.intLevel() >= Level.TRACE.intLevel()) {
                LOG.debug("Log messages are not cut by level: {}", describe(cfg));
                return;
            }
            Filter old = cfg.getFilter();
            ThresholdFilter threshold = ThresholdFilter.createFilter(cutoff, Filter.Result.NEUTRAL, Filter.Result.DENY);
            threshold.start();
            List<Filter> chain = new ArrayList<>();
            chain.add(threshold);
            if (old instanceof CompositeFilter composite) {
                chain.addAll(List.of(composite.getFiltersArray()));
            } else if (old != null) {
                chain.add(old);
            }
            Filter combined = chain.size() == 1 ? threshold : CompositeFilter.createFilters(chain.toArray(Filter[]::new));
            combined.start();
            setFilter(cfg, combined);
            configuration = cfg;
            original = old;
            installed = combined;
            LOG.info("Log messages below {} are dropped before formatting during startup (no configured output writes them)", cutoff);
        } catch (Throwable t) {
            LOG.debug("Log level cutoff not installed", t);
        }
    }

    static synchronized void restore() {
        finished = true;
        LoggerContext ctx = context;
        if (ctx != null) {
            try {
                ctx.removePropertyChangeListener(LISTENER);
            } catch (Throwable ignored) {
                // nothing to remove
            }
        }
        Configuration cfg = configuration;
        Filter mine = installed;
        if (cfg == null || mine == null) {
            return;
        }
        try {
            if (cfg.getFilter() == mine) {
                setFilter(cfg, original);
            }
        } catch (Throwable t) {
            LOG.debug("Could not restore the original log filter", t);
        } finally {
            configuration = null;
            installed = null;
            original = null;
        }
    }

    static Level mostVerboseWritten(Configuration cfg) {
        Level most = Level.OFF;
        List<LoggerConfig> loggers = new ArrayList<>(cfg.getLoggers().values());
        loggers.add(cfg.getRootLogger());
        for (LoggerConfig logger : loggers) {
            List<AppenderRef> refs = logger.getAppenderRefs();
            if (logger.getAppenders().size() != refs.size()) {
                return null;
            }
            for (AppenderRef ref : refs) {
                Level level = ref.getLevel();
                if (level == null) {
                    return null;
                }
                if (level.intLevel() > most.intLevel()) {
                    most = level;
                }
            }
        }
        return most;
    }

    private static String describe(Configuration cfg) {
        StringBuilder sb = new StringBuilder();
        List<LoggerConfig> loggers = new ArrayList<>(cfg.getLoggers().values());
        loggers.add(cfg.getRootLogger());
        for (LoggerConfig logger : loggers) {
            if (logger.getAppenders().isEmpty() && logger.getAppenderRefs().isEmpty()) {
                continue;
            }
            sb.append(logger.getName().isEmpty() ? "<root>" : logger.getName()).append(" refs=");
            for (AppenderRef ref : logger.getAppenderRefs()) {
                sb.append(ref.getRef()).append('@').append(ref.getLevel()).append(',');
            }
            sb.append(" appenders=").append(logger.getAppenders().keySet()).append("; ");
        }
        return sb.toString();
    }

    private static void setFilter(Configuration cfg, Filter filter) throws Throwable {
        if (cfg instanceof AbstractFilterable && Internals.available()) {
            MethodHandle setter = Internals.lookup().findSetter(AbstractFilterable.class, "filter", Filter.class);
            setter.invoke((AbstractFilterable) cfg, filter);
            return;
        }
        synchronized (cfg) {
            Filter current = cfg.getFilter();
            if (current != null) {
                cfg.removeFilter(current);
            }
            if (filter != null) {
                cfg.addFilter(filter);
            }
        }
    }
}
