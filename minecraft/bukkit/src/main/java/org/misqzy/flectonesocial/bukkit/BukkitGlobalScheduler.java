package org.misqzy.flectonesocial.bukkit;

import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.misqzy.flectonesocial.common.platform.ScheduledTask;

import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * Folia-compatible global-thread scheduler for Bukkit lifecycle tasks
 * (resolves {@code GlobalRegionScheduler} reflectively so a single JAR works on Spigot, Paper, and Folia).
 */
public final class BukkitGlobalScheduler {

    private static final long MILLIS_PER_TICK = 50L;
    private static final FoliaBridge FOLIA = FoliaBridge.tryInit();

    private final JavaPlugin plugin;

    public BukkitGlobalScheduler(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public static boolean isFolia() {
        return FOLIA != null;
    }

    public void runGlobal(Runnable task) {
        if (!plugin.isEnabled()) return;
        if (FOLIA != null) {
            if (FOLIA.isGlobalTickThread()) {
                task.run();
            } else {
                FOLIA.runGlobal(plugin, task);
            }
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException ignored) {
            // Plugin disabled between check and schedule
        }
    }

    public ScheduledTask runGlobalTimer(Runnable task, long delayMillis, long periodMillis) {
        if (!plugin.isEnabled()) return noopTask();
        long delayTicks = Math.max(1L, delayMillis / MILLIS_PER_TICK);
        long periodTicks = Math.max(1L, periodMillis / MILLIS_PER_TICK);
        if (FOLIA != null) {
            return FOLIA.runGlobalTimer(plugin, task, delayTicks, periodTicks);
        }
        try {
            BukkitTask bukkitTask = Bukkit.getScheduler().runTaskTimer(plugin, task, delayTicks, periodTicks);
            return new ScheduledTask() {
                @Override public void cancel() { bukkitTask.cancel(); }
                @Override public boolean isCancelled() { return bukkitTask.isCancelled(); }
            };
        } catch (IllegalPluginAccessException ignored) {
            return noopTask();
        }
    }

    private static ScheduledTask noopTask() {
        return new ScheduledTask() {
            @Override public void cancel() {}
            @Override public boolean isCancelled() { return true; }
        };
    }

    private static final class FoliaBridge {
        private final Method getGlobalScheduler;
        private final Method isGlobalTickThread;
        private final Method run;
        private final Method runAtFixedRate;
        private final Method cancelTask;
        private final Method isCancelledTask;

        private FoliaBridge(Method getGlobalScheduler, Method isGlobalTickThread,
                            Method run, Method runAtFixedRate,
                            Method cancelTask, Method isCancelledTask) {
            this.getGlobalScheduler = getGlobalScheduler;
            this.isGlobalTickThread = isGlobalTickThread;
            this.run = run;
            this.runAtFixedRate = runAtFixedRate;
            this.cancelTask = cancelTask;
            this.isCancelledTask = isCancelledTask;
        }

        static FoliaBridge tryInit() {
            try {
                Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
                Method getGlobal = Bukkit.class.getMethod("getGlobalRegionScheduler");
                Method isGlobal = Bukkit.class.getMethod("isGlobalTickThread");
                Class<?> schedulerClass = getGlobal.getReturnType();
                Method run = schedulerClass.getMethod("run", Plugin.class, Consumer.class);
                Method runTimer = schedulerClass.getMethod("runAtFixedRate", Plugin.class, Consumer.class, long.class, long.class);
                Class<?> taskClass = runTimer.getReturnType();
                Method cancel = taskClass.getMethod("cancel");
                Method isCancelled = taskClass.getMethod("isCancelled");
                return new FoliaBridge(getGlobal, isGlobal, run, runTimer, cancel, isCancelled);
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }

        boolean isGlobalTickThread() {
            try {
                return Boolean.TRUE.equals(isGlobalTickThread.invoke(null));
            } catch (ReflectiveOperationException e) {
                return false;
            }
        }

        void runGlobal(Plugin plugin, Runnable task) {
            try {
                Object scheduler = getGlobalScheduler.invoke(null);
                run.invoke(scheduler, plugin, (Consumer<Object>) ignored -> task.run());
            } catch (ReflectiveOperationException ignored) {
                // Best effort
            }
        }

        ScheduledTask runGlobalTimer(Plugin plugin, Runnable task, long delayTicks, long periodTicks) {
            try {
                Object scheduler = getGlobalScheduler.invoke(null);
                Object handle = runAtFixedRate.invoke(scheduler, plugin,
                        (Consumer<Object>) ignored -> task.run(), delayTicks, periodTicks);
                return new ScheduledTask() {
                    @Override
                    public void cancel() {
                        try {
                            cancelTask.invoke(handle);
                        } catch (ReflectiveOperationException ignored) {}
                    }

                    @Override
                    public boolean isCancelled() {
                        try {
                            return Boolean.TRUE.equals(isCancelledTask.invoke(handle));
                        } catch (ReflectiveOperationException e) {
                            return true;
                        }
                    }
                };
            } catch (ReflectiveOperationException e) {
                return noopTask();
            }
        }
    }
}
