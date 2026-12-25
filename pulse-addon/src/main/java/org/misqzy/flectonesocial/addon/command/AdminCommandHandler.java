package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.model.entity.FPlayer;
import org.misqzy.flectonesocial.addon.BuildVersion;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;

import java.util.Map;

/**
 * Handles {@code /flectonesocial reload|status}.
 */
final class AdminCommandHandler {

    private final SocialCommandSupport support;
    private final Runnable reloadAction;

    AdminCommandHandler(SocialCommandSupport support, Runnable reloadAction) {
        this.support = support;
        this.reloadAction = reloadAction;
    }

    void dispatch(FPlayer actor, String root, String rawAction) {
        String action = SocialCommandSupport.lower(rawAction);
        if ("reload".equals(action)) {
            support.runAsync(() -> {
                try {
                    reloadAction.run();
                } catch (RuntimeException e) {
                    support.sender.sendSystem(actor, SocialLocalization::storageError, Map.of());
                    return;
                }
                if (support.core.isClosed() || !support.addonConfig.get().enable()) {
                    support.sender.sendSystem(actor, SocialLocalization::featureDisabled, Map.of());
                    return;
                }
                support.sender.sendSystem(actor, SocialLocalization::reloaded,
                        Map.of("storage", support.core.storage().type().name()));
            });
            return;
        }
        if (!"status".equals(action)) {
            support.sendUsage(actor, root, root + " <reload|status>");
            return;
        }
        support.runAsync(() -> {
            SocialLocalization loc = support.sender.localization(actor);
            boolean dbOk = support.core.storage().testConnection();
            boolean proxyActive = support.core.featureConfig().proxySyncEnabled()
                    && support.proxyRegistry != null && support.proxyRegistry.hasEnabledProxy();
            support.sender.sendSystem(actor, SocialLocalization::statusFormat,
                    Map.of(
                            "version", BuildVersion.VERSION,
                            "storage", support.core.storage().type().name(),
                            "proxy", proxyActive ? loc.labels().proxyEnabled() : loc.labels().proxyLocal(),
                            "parties", String.valueOf(support.core.parties().allParties().size()),
                            "channels", String.valueOf(support.core.channels().getAllChannels().size())
                    ),
                    Map.of(
                            "db_ok", dbOk ? loc.labels().statusOk() : loc.labels().statusError()
                    ));
        });
    }
}
