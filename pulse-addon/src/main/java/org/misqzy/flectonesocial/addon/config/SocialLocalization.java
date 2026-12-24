package org.misqzy.flectonesocial.addon.config;

/**
 * Addon localization schema registered into FlectonePulse's {@code localizations/*.yml} under {@code addons.flectonesocial}.
 */
public record SocialLocalization(
        String prefix,
        String noPermission,
        String playerNotFound,
        String featureDisabled,
        String reloaded,
        String chatModeSet,
        String statusFormat,
        FriendMessages friend,
        PartyMessages party,
        ChannelMessages channel
) {

    public record FriendMessages(
            String requestSent,
            String requestReceived,
            String requestAccepted,
            String requestDenied,
            String removed,
            String alreadyFriends,
            String alreadyRequested,
            String notFriends,
            String requestNotFound,
            String requestsDisabled,
            String maxReached,
            String selfError,
            String listHeader,
            String listEntryOnline,
            String listEntryOffline,
            String listEmpty,
            String requestsEmpty,
            String requestsIncomingHeader,
            String requestsIncomingEntry,
            String requestsOutgoingHeader,
            String joinNotify,
            String quitNotify,
            String chatFormat
    ) {}

    public record PartyMessages(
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
            String listHeader,
            String listEntry,
            String listEntryLeaderPromote,
            String listEntryLeaderDemote,
            String chatFormat,
            String opened,
            String closed,
            String notOpen,
            String promoted,
            String demoted,
            String invalidRoleChange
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
            String listEntryJoin,
            String listEntryPassword,
            String listEntryJoined,
            String listEmpty,
            String chatFormat,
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
            String infoFormat
    ) {}
}
