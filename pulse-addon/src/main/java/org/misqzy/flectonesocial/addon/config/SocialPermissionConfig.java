package org.misqzy.flectonesocial.addon.config;

import net.flectone.pulse.config.Permission;
import net.flectone.pulse.config.setting.PermissionSetting;

/**
 * Addon permission section registered into FlectonePulse's {@code permission.yml} under {@code addons.flectonesocial}.
 */
public record SocialPermissionConfig(
        Entry friend,
        Entry party,
        Entry channel,
        Entry channelCreate,
        Entry admin
) {

    public record Entry(String name, Permission.Type type) implements PermissionSetting {}

    public Entry safeFriend() { return friend != null ? friend : new Entry("flectonesocial.friend", Permission.Type.TRUE); }
    public Entry safeParty() { return party != null ? party : new Entry("flectonesocial.party", Permission.Type.TRUE); }
    public Entry safeChannel() { return channel != null ? channel : new Entry("flectonesocial.channel", Permission.Type.TRUE); }
    public Entry safeChannelCreate() { return channelCreate != null ? channelCreate : new Entry("flectonesocial.channel.create", Permission.Type.TRUE); }
    public Entry safeAdmin() { return admin != null ? admin : new Entry("flectonesocial.admin", Permission.Type.OP); }
}
