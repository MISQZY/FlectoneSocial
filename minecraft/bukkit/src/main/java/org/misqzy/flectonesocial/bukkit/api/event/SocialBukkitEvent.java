package org.misqzy.flectonesocial.bukkit.api.event;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;

/**
 * Base class for all FlectoneSocial Bukkit API events with Paper/Folia-safe async thread detection.
 *
 * <p>On both Paper and Folia, {@link Bukkit#isPrimaryThread()} returns {@code true} on tick threads
 * (including region/global tick threads on Folia), matching {@code PaperEventManager}'s contract.</p>
 */
public abstract class SocialBukkitEvent extends Event {

    protected SocialBukkitEvent() {
        super(isAsyncContext());
    }

    private static boolean isAsyncContext() {
        try {
            return !Bukkit.isPrimaryThread();
        } catch (RuntimeException e) {
            return true;
        }
    }
}
