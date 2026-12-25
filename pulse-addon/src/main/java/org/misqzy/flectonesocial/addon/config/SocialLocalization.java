package org.misqzy.flectonesocial.addon.config;

/**
 * Addon localization schema registered into FlectonePulse's {@code localizations/*.yml} under {@code addons.flectonesocial}.
 */
public record SocialLocalization(
        String prefix,
        String noPermission,
        String playerNotFound,
        String targetIgnoring,
        String featureDisabled,
        String storageError,
        String reloaded,
        String chatModeSet,
        String settingUpdated,
        String usage,
        String nullPage,
        String statusFormat,
        String voiceUnavailable,
        String voiceNotConnected,
        Labels labels,
        Roles roles,
        FriendMessages friend,
        PartyMessages party,
        ChannelMessages channel
) {

    public record Labels(
            String enabled,
            String disabled,
            String statusOk,
            String statusError,
            String proxyEnabled,
            String proxyLocal,
            String chatDefault,
            String chatFriends,
            String chatParty,
            String chatChannel,
            String settingRequests,
            String settingNotify,
            String settingParty,
            String settingVoice,
            String visibilityPublic,
            String visibilityPrivate,
            String visibilityPassword,
            String partyOpenTag,
            String mutedTag,
            String voiceTag,
            String onlineSymbol,
            String offlineSymbol
    ) {}

    public record Roles(
            PartyRoles party,
            ChannelRoles channel
    ) {}

    public record PartyRoles(
            String leader,
            String moderator,
            String member
    ) {}

    public record ChannelRoles(
            String owner,
            String moderator,
            String member
    ) {}

    public record FriendMessages(
            String requestSent,
            String requestReceived,
            String requestAccepted,
            String requestDenied,
            String requestCancelled,
            String removed,
            String alreadyFriends,
            String alreadyRequested,
            String notFriends,
            String requestNotFound,
            String requestsDisabled,
            String maxReached,
            String selfError,
            String listHeader,
            String listLineOnline,
            String listLineOffline,
            String listFooter,
            String listEmpty,
            String requestsEmpty,
            String requestsHeader,
            String requestsLineIncoming,
            String requestsLineOutgoing,
            String requestsFooter,
            String joinNotify,
            String quitNotify
    ) {}

    public record PartyMessages(
            String defaultName,
            String created,
            String invited,
            String inviteReceived,
            String joined,
            String left,
            String kicked,
            String disbanded,
            String leaderTransferred,
            String notInParty,
            String alreadyInParty,
            String targetInParty,
            String partyFull,
            String inviteNotFound,
            String invitesDisabled,
            String listHeader,
            String listLine,
            String listLineLeaderPromote,
            String listLineLeaderDemote,
            String listFooter,
            String opened,
            String closed,
            String notOpen,
            String promoted,
            String demoted,
            String invalidRoleChange,
            String renamed,
            String voiceJoined,
            String voiceLeft
    ) {}

    public record ChannelMessages(
            String created,
            String joined,
            String left,
            String deleted,
            String passwordUpdated,
            String alreadyExists,
            String notFound,
            String invalidName,
            String wrongPassword,
            String privateChannel,
            String notMember,
            String alreadyMember,
            String ownerCannotLeave,
            String limitReached,
            String listHeader,
            String listLineJoin,
            String listLinePassword,
            String listLineJoined,
            String listFooter,
            String listEmpty,
            String invited,
            String inviteReceived,
            String kicked,
            String muted,
            String unmuted,
            String youAreMuted,
            String visibilityPublic,
            String visibilityPrivate,
            String promoted,
            String demoted,
            String ownerTransferred,
            String infoFormat,
            String renamed,
            String voiceJoined,
            String voiceLeft
    ) {}
}
