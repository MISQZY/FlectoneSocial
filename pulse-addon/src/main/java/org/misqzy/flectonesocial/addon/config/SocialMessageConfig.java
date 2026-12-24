package org.misqzy.flectonesocial.addon.config;

import net.flectone.pulse.model.value.Destination;

/**
 * Addon message section registered into FlectonePulse's {@code message.yml} under {@code addons.flectonesocial}.
 */
public record SocialMessageConfig(
        boolean enable,
        Destination destination,
        Destination notifyDestination
) {

    public Destination safeDestination() {
        return destination != null ? destination : Destination.EMPTY_CHAT;
    }

    public Destination safeNotifyDestination() {
        return notifyDestination != null ? notifyDestination : safeDestination();
    }
}
