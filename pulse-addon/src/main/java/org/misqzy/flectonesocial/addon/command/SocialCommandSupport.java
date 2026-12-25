package org.misqzy.flectonesocial.addon.command;

import net.flectone.pulse.checker.PermissionChecker;
import net.flectone.pulse.config.AddonConfig;
import net.flectone.pulse.constant.SettingText;
import net.flectone.pulse.library.adventure.text.Component;
import net.flectone.pulse.library.adventure.text.minimessage.tag.resolver.TagResolver;
import net.flectone.pulse.model.entity.FPlayer;
import net.flectone.pulse.pipeline.MessagePipeline;
import net.flectone.pulse.platform.registry.ProxyRegistry;
import net.flectone.pulse.service.FPlayerService;
import net.flectone.pulse.service.SocialService;
import org.misqzy.flectonesocial.addon.bridge.NetworkPresenceCache;
import org.misqzy.flectonesocial.addon.bridge.PulseChatRegistrar;
import org.misqzy.flectonesocial.addon.bridge.PulseMessageSender;
import org.misqzy.flectonesocial.addon.bridge.PulsePlayerLookup;
import org.misqzy.flectonesocial.addon.bridge.SocialChatDispatcher;
import org.misqzy.flectonesocial.addon.bridge.VoiceBridge;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialCommandConfig;
import org.misqzy.flectonesocial.addon.config.SocialLocalization;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;
import org.misqzy.flectonesocial.common.di.SocialCore;
import org.misqzy.flectonesocial.common.domain.ChannelRole;
import org.misqzy.flectonesocial.common.domain.ChatMode;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.domain.SocialSettings;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Shared command services, chat mode synchronization, pagination, and formatting helpers.
 */
final class SocialCommandSupport {

    final SocialCore core;
    final PulseMessageSender sender;
    final SocialChatDispatcher chatDispatcher;
    final FPlayerService fPlayerService;
    final SocialService pulseSocialService;
    final ProxyRegistry proxyRegistry;
    final PermissionChecker permissionChecker;
    final MessagePipeline pipeline;
    final AddonConfig<SocialAddonConfig> addonConfig;
    final AddonConfig<SocialCommandConfig> commandConfig;
    final AddonConfig<SocialPermissionConfig> permissionConfig;
    final NetworkPresenceCache presenceCache;

    SocialCommandSupport(SocialCore core, PulseMessageSender sender, SocialChatDispatcher chatDispatcher,
                         FPlayerService fPlayerService, SocialService pulseSocialService,
                         ProxyRegistry proxyRegistry, PermissionChecker permissionChecker,
                         MessagePipeline pipeline,
                         AddonConfig<SocialAddonConfig> addonConfig,
                         AddonConfig<SocialCommandConfig> commandConfig,
                         AddonConfig<SocialPermissionConfig> permissionConfig,
                         NetworkPresenceCache presenceCache) {
        this.core = core;
        this.sender = sender;
        this.chatDispatcher = chatDispatcher;
        this.fPlayerService = fPlayerService;
        this.pulseSocialService = pulseSocialService;
        this.proxyRegistry = proxyRegistry;
        this.permissionChecker = permissionChecker;
        this.pipeline = pipeline;
        this.addonConfig = addonConfig;
        this.commandConfig = commandConfig;
        this.permissionConfig = permissionConfig;
        this.presenceCache = presenceCache;
    }

    void runAsync(Runnable task) {
        if (core.isClosed()) return;
        core.platform().scheduler().runAsync(() -> {
            if (core.isClosed()) return;
            task.run();
        });
    }

    /** Resolves a player's live online status across the proxy (with short-TTL cached DB fallback). */
    FPlayer resolveLivePlayer(UUID uuid) {
        return PulsePlayerLookup.resolveLivePlayer(fPlayerService, proxyRegistry, presenceCache, uuid);
    }

    /** Resolves a target player UUID asynchronously and sends {@code playerNotFound} if unresolved. */
    void withResolvedTarget(FPlayer actor, String targetName, Consumer<UUID> action) {
        if (actor.isConsole()) return;
        runAsync(() -> {
            UUID targetUuid = resolveUuid(targetName).orElse(null);
            if (targetUuid == null) {
                sender.sendSystem(actor, SocialLocalization::playerNotFound, Map.of("target", targetName));
                return;
            }
            action.accept(targetUuid);
        });
    }

    boolean isPulseChatActive(FPlayer actor, String pulseChatName, boolean fallback) {
        if (pulseSocialService == null) return fallback;
        String current = pulseSocialService.getSetting(actor, SettingText.CHAT_NAME);
        return pulseChatName.equalsIgnoreCase(current);
    }

    /** Must be called asynchronously (persists settings to storage). */
    void setPulseChatMode(FPlayer actor, ChatMode mode, String activeChannelName) {
        core.friends().setChatMode(actor.uuid(), actor.name(), mode, activeChannelName);
        if (pulseSocialService == null) return;
        String pulseChat = switch (mode) {
            case PARTY -> PulseChatRegistrar.CHAT_PARTY;
            case FRIENDS -> PulseChatRegistrar.CHAT_FRIENDS;
            case CHANNEL -> PulseChatRegistrar.CHAT_CHANNEL;
            case DEFAULT -> null;
        };
        pulseSocialService.saveSetting(actor, SettingText.CHAT_NAME, pulseChat);
    }

    /** Must be called asynchronously (may persist settings to storage). */
    void clearPulseChatIf(FPlayer actor, String expectedChatName) {
        if (actor == null || actor.isUnknown()) return;
        if (pulseSocialService != null) {
            String current = pulseSocialService.getSetting(actor, SettingText.CHAT_NAME);
            if (expectedChatName.equalsIgnoreCase(current)) {
                pulseSocialService.saveSetting(actor, SettingText.CHAT_NAME, null);
            }
        }
        SocialSettings s = core.friends().getSettings(actor.uuid(), actor.name());
        if ((PulseChatRegistrar.CHAT_PARTY.equals(expectedChatName) && s.chatMode() == ChatMode.PARTY)
                || (PulseChatRegistrar.CHAT_CHANNEL.equals(expectedChatName) && s.chatMode() == ChatMode.CHANNEL)) {
            core.friends().setChatMode(actor.uuid(), actor.name(), ChatMode.DEFAULT,
                    PulseChatRegistrar.CHAT_CHANNEL.equals(expectedChatName) ? null : s.activeChannelName());
        }
    }

    /** Clears channel chat mode for a member (online or offline) if their active channel matches. */
    void clearChannelChatForMember(UUID memberUuid, String channelName) {
        String resolvedName = core.friends().resolveName(memberUuid);
        SocialSettings settings = core.friends().getSettings(memberUuid, resolvedName);
        if (!channelName.equalsIgnoreCase(settings.activeChannelName())) {
            return;
        }
        ChatMode nextMode = settings.chatMode() == ChatMode.CHANNEL ? ChatMode.DEFAULT : settings.chatMode();
        core.friends().setChatMode(memberUuid, resolvedName, nextMode, null);
        if (pulseSocialService == null) return;
        FPlayer fp = fPlayerService.getFPlayer(memberUuid);
        if (fp != null && !fp.isUnknown()) {
            String current = pulseSocialService.getSetting(fp, SettingText.CHAT_NAME);
            if (PulseChatRegistrar.CHAT_CHANNEL.equalsIgnoreCase(current)) {
                pulseSocialService.saveSetting(fp, SettingText.CHAT_NAME, null);
            }
        }
    }

    TagResolver targetTagFor(FPlayer viewer, int index, UUID targetUuid, String fallbackName) {
        FPlayer fp = targetUuid != null ? fPlayerService.getFPlayer(targetUuid) : null;
        if (fp != null && !fp.isUnknown()) {
            return pipeline.targetTag("target_" + index, viewer, fp);
        }
        return pipeline.resolver("target_" + index, Component.text(fallbackName != null ? fallbackName : "?"));
    }

    static String formatFooter(String footerTemplate, String command, int page, int countPage) {
        return PulseMessageSender.applyPlaceholders(
                footerTemplate,
                Map.of(),
                Map.of(
                        "command", command,
                        "prev_page", String.valueOf(page - 1),
                        "next_page", String.valueOf(page + 1),
                        "current_page", String.valueOf(page),
                        "last_page", String.valueOf(countPage)
                )
        );
    }

    static String formatPartyRole(SocialLocalization loc, PartyRole role) {
        if (loc == null || loc.roles() == null || loc.roles().party() == null) return role.name();
        return switch (role) {
            case LEADER -> loc.roles().party().leader();
            case MODERATOR -> loc.roles().party().moderator();
            case MEMBER -> loc.roles().party().member();
        };
    }

    static String formatChannelRole(SocialLocalization loc, ChannelRole role) {
        if (loc == null || loc.roles() == null || loc.roles().channel() == null) return role.name();
        return switch (role) {
            case OWNER -> loc.roles().channel().owner();
            case MODERATOR -> loc.roles().channel().moderator();
            case MEMBER -> loc.roles().channel().member();
        };
    }

    static String formatChatMode(SocialLocalization loc, ChatMode mode, String channelName) {
        return switch (mode) {
            case DEFAULT -> loc.labels().chatDefault();
            case FRIENDS -> loc.labels().chatFriends();
            case PARTY -> loc.labels().chatParty();
            case CHANNEL -> loc.labels().chatChannel()
                    .replace("<channel>", channelName != null ? channelName : "");
        };
    }

    String defaultPartyName(FPlayer actor) {
        SocialLocalization loc = sender.localization(actor);
        String template = (loc != null && loc.party() != null && loc.party().defaultName() != null)
                ? loc.party().defaultName()
                : "<leader>'s Party";
        return template.replace("<leader>", actor.name());
    }

    void sendUsage(FPlayer actor, String command, String syntax) {
        sender.sendSystem(actor, SocialLocalization::usage,
                Map.of("syntax", syntax),
                Map.of("command", command),
                false, false);
    }

    boolean isLocalPlayer(FPlayer fp) {
        return chatDispatcher != null ? chatDispatcher.isLocalPlayer(fp) : (fp != null && !fp.isUnknown() && fp.isOnline());
    }

    VoiceBridge voiceBridge() {
        return chatDispatcher != null ? chatDispatcher.voiceBridge() : VoiceBridge.NOOP;
    }

    void notifyParty(Party party, org.misqzy.flectonesocial.common.network.SyncMessage.PartyNoticeKind kind, String subject) {
        chatDispatcher.notifyParty(party, kind, subject);
    }

    void notifyParty(Party party, org.misqzy.flectonesocial.common.network.SyncMessage.PartyNoticeKind kind, String subject, UUID extraRecipient) {
        chatDispatcher.notifyParty(party, kind, subject, extraRecipient);
    }

    boolean canSee(FPlayer viewer, FPlayer target) {
        return PulsePlayerLookup.canSee(pulseSocialService, core.featureConfig().respectVanish(), viewer, target);
    }

    boolean isIgnoredBy(FPlayer target, FPlayer actor) {
        return PulsePlayerLookup.isIgnoredBy(pulseSocialService, core.featureConfig().respectIgnores(), target, actor);
    }

    /**
     * Resolves a player by name with live cross-server DB online status in proxy mode
     * so invites work reliably when the target is connected to another backend server.
     */
    FPlayer resolveLivePlayer(String name) {
        return PulsePlayerLookup.resolveLivePlayer(fPlayerService, proxyRegistry, core.friends(), name);
    }

    Optional<UUID> resolveUuid(String name) {
        FPlayer fp = fPlayerService.getFPlayer(name);
        if (fp != null && !fp.isUnknown()) return Optional.of(fp.uuid());
        return core.friends().resolveUuidByName(name);
    }

    static int parsePageOrInvalid(String raw) {
        if (raw == null || raw.isBlank()) return 1;
        return parsePositiveInt(raw).orElse(-1);
    }

    static Optional<Integer> parsePositiveInt(String raw) {
        if (raw == null || raw.isBlank()) return Optional.empty();
        try {
            int n = Integer.parseInt(raw.trim());
            return n > 0 ? Optional.of(n) : Optional.empty();
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    static String prefixOf(String token) {
        return token == null ? "" : token.toLowerCase(Locale.ROOT);
    }

    static boolean matches(String candidate, String lowerPrefix) {
        return lowerPrefix.isEmpty() || candidate.toLowerCase(Locale.ROOT).startsWith(lowerPrefix);
    }

    static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    static String joinArgs(String arg1, String rest) {
        if (arg1 == null || arg1.isBlank()) return rest;
        if (rest == null || rest.isBlank()) return arg1;
        return arg1 + " " + rest;
    }

    static String firstToken(String rest) {
        if (rest == null || rest.isBlank()) return null;
        String trimmed = rest.trim();
        int idx = trimmed.indexOf(' ');
        return idx < 0 ? trimmed : trimmed.substring(0, idx);
    }
}
