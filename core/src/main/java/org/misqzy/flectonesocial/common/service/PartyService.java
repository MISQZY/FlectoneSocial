package org.misqzy.flectonesocial.common.service;

import org.misqzy.flectonesocial.common.config.SocialFeatureConfig;
import org.misqzy.flectonesocial.common.domain.Party;
import org.misqzy.flectonesocial.common.domain.PartyInvite;
import org.misqzy.flectonesocial.common.domain.PartyMember;
import org.misqzy.flectonesocial.common.domain.PartyRole;
import org.misqzy.flectonesocial.common.event.SocialEventListener;
import org.misqzy.flectonesocial.common.network.NetworkMessenger;
import org.misqzy.flectonesocial.common.network.SyncMessage;
import org.misqzy.flectonesocial.common.platform.Platform;
import org.misqzy.flectonesocial.common.storage.Storage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Manages ephemeral parties, invitations, roles, and cross-server party state sync.
 */
public final class PartyService {

    public enum Status {
        SUCCESS,
        FEATURE_DISABLED,
        ALREADY_IN_PARTY,
        NOT_IN_PARTY,
        TARGET_ALREADY_IN_PARTY,
        TARGET_NOT_IN_PARTY,
        TARGET_INVITES_DISABLED,
        NO_PERMISSION,
        PARTY_FULL,
        INVITE_NOT_FOUND,
        SELF_NOT_ALLOWED,
        PARTY_NOT_FOUND,
        PARTY_NOT_OPEN,
        INVALID_ROLE_CHANGE,
        INVALID_NAME
    }

    public record PartyResult(Status status, Party party, PartyInvite invite) {
        public static PartyResult of(Status status) {
            return new PartyResult(status, null, null);
        }

        public static PartyResult ok(Party party) {
            return new PartyResult(Status.SUCCESS, party, null);
        }
    }

    public static final int MAX_PARTY_NAME_LENGTH = 48;

    private final Platform platform;
    private final NetworkMessenger messenger;
    private final Supplier<Storage> storageSupplier;
    private final Supplier<SocialFeatureConfig> configSupplier;
    private final FriendService friendService;
    private volatile LimitResolver limitResolver = LimitResolver.DEFAULT;
    private volatile SocialEventListener eventListener = SocialEventListener.NOOP;

    private final Map<UUID, Party> partiesById = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> partyIdByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, PartyInvite>> invitesByTarget = new ConcurrentHashMap<>();
    private final Map<UUID, Long> emptySinceByParty = new ConcurrentHashMap<>();
    private final Object partyLock = new Object();

    public PartyService(Platform platform, NetworkMessenger messenger,
                        Supplier<SocialFeatureConfig> configSupplier, FriendService friendService) {
        this(platform, messenger, null, configSupplier, friendService);
    }

    public PartyService(Platform platform, NetworkMessenger messenger, Supplier<Storage> storageSupplier,
                        Supplier<SocialFeatureConfig> configSupplier, FriendService friendService) {
        this.platform = platform;
        this.messenger = messenger;
        this.storageSupplier = storageSupplier;
        this.configSupplier = configSupplier;
        this.friendService = friendService;
    }

    public void loadAllFromStorage() {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage == null) return;
        List<Party> loaded = storage.loadAllParties();
        synchronized (partyLock) {
            partiesById.clear();
            partyIdByPlayer.clear();
            emptySinceByParty.clear();
            for (Party p : loaded) {
                partiesById.put(p.id(), p);
                for (UUID memberUuid : p.members().keySet()) {
                    partyIdByPlayer.put(memberUuid, p.id());
                }
            }
        }
    }

    /**
     * Synchronizes a joining/switching player's party from shared SQL storage so switching to
     * a server that was empty (and missed Velocity plugin-message broadcasts) preserves the party.
     */
    public void syncPlayerPartyFromStorage(UUID playerUuid) {
        if (playerUuid == null) return;
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage == null) return;
        Optional<Party> loadedOpt = storage.loadPartyForPlayer(playerUuid);
        synchronized (partyLock) {
            if (loadedOpt.isPresent()) {
                Party incoming = loadedOpt.get();
                Party old = partiesById.put(incoming.id(), incoming);
                if (old != null) {
                    for (UUID oldMember : old.members().keySet()) {
                        if (!incoming.isMember(oldMember)) {
                            partyIdByPlayer.remove(oldMember, incoming.id());
                        }
                    }
                }
                for (UUID member : incoming.members().keySet()) {
                    partyIdByPlayer.put(member, incoming.id());
                }
                emptySinceByParty.remove(incoming.id());
            } else {
                UUID cachedPartyId = partyIdByPlayer.get(playerUuid);
                if (cachedPartyId != null) {
                    Party cached = partiesById.get(cachedPartyId);
                    if (cached != null) {
                        // Party was disbanded on another server while this server was empty
                        removePartyLocked(cachedPartyId);
                    }
                }
            }
        }
    }

    public void setEventListener(SocialEventListener listener) {
        this.eventListener = listener == null ? SocialEventListener.NOOP : listener;
    }

    public void setLimitResolver(LimitResolver limitResolver) {
        this.limitResolver = limitResolver == null ? LimitResolver.DEFAULT : limitResolver;
    }

    public Optional<Party> getPartyOf(UUID playerUuid) {
        if (playerUuid == null) return Optional.empty();
        UUID partyId = partyIdByPlayer.get(playerUuid);
        return partyId == null ? Optional.empty() : Optional.ofNullable(partiesById.get(partyId));
    }

    public Optional<Party> getPartyById(UUID partyId) {
        return partyId == null ? Optional.empty() : Optional.ofNullable(partiesById.get(partyId));
    }

    public boolean areInSameParty(UUID first, UUID second) {
        if (first == null || second == null) return false;
        UUID firstParty = partyIdByPlayer.get(first);
        return firstParty != null && firstParty.equals(partyIdByPlayer.get(second));
    }

    public Collection<Party> allParties() {
        return List.copyOf(partiesById.values());
    }

    public List<Party> getOpenParties() {
        return partiesById.values().stream()
                .filter(Party::open)
                .toList();
    }

    public List<PartyInvite> getInvitesFor(UUID targetUuid) {
        long now = System.currentTimeMillis();
        Map<UUID, PartyInvite> map = invitesByTarget.get(targetUuid);
        if (map == null) return List.of();
        map.values().removeIf(i -> i.isExpired(now) || !partiesById.containsKey(i.partyId()));
        return List.copyOf(map.values());
    }

    public PartyResult createParty(UUID leaderUuid, String leaderName, String customName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party created;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(leaderUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            long now = System.currentTimeMillis();
            UUID partyId = UUID.randomUUID();
            String name = sanitizePartyName(customName, leaderName);
            Map<UUID, PartyMember> members = new LinkedHashMap<>();
            members.put(leaderUuid, new PartyMember(leaderUuid, leaderName, PartyRole.LEADER, now));
            created = new Party(partyId, name, leaderUuid, false, now, members);
            partiesById.put(partyId, created);
            partyIdByPlayer.put(leaderUuid, partyId);
        }

        broadcastPartyUpdated(created);
        eventListener.onPartyCreated(created);
        return PartyResult.ok(created);
    }

    public PartyResult invite(UUID inviterUuid, String inviterName, UUID targetUuid, String targetName) {
        return invite(inviterUuid, inviterName, targetUuid, targetName, null);
    }

    public PartyResult invite(UUID inviterUuid, String inviterName, UUID targetUuid, String targetName,
                              String defaultPartyName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (inviterUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        if (!friendService.getSettings(targetUuid, targetName).partyInvitesEnabled()) {
            return PartyResult.of(Status.TARGET_INVITES_DISABLED);
        }

        Party party;
        PartyInvite invite;
        boolean newlyCreated = false;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(targetUuid)) {
                return PartyResult.of(Status.TARGET_ALREADY_IN_PARTY);
            }
            UUID existingId = partyIdByPlayer.get(inviterUuid);
            if (existingId == null) {
                int maxSize = limitResolver.maxPartySize(inviterUuid, cfg.maxPartySize());
                if (maxSize > 0 && maxSize <= 1) {
                    return PartyResult.of(Status.PARTY_FULL);
                }
                long now = System.currentTimeMillis();
                UUID partyId = UUID.randomUUID();
                Map<UUID, PartyMember> members = new LinkedHashMap<>();
                members.put(inviterUuid, new PartyMember(inviterUuid, inviterName, PartyRole.LEADER, now));
                String resolvedName = sanitizePartyName(defaultPartyName, inviterName);
                party = new Party(partyId, resolvedName, inviterUuid, false, now, members);
                partiesById.put(partyId, party);
                partyIdByPlayer.put(inviterUuid, partyId);
                newlyCreated = true;
            } else {
                party = partiesById.get(existingId);
                if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
                PartyMember inviterMember = party.member(inviterUuid).orElse(null);
                if (inviterMember == null || !inviterMember.role().canInvite()) {
                    return PartyResult.of(Status.NO_PERMISSION);
                }
                int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
                if (maxSize > 0 && party.size() >= maxSize) {
                    return PartyResult.of(Status.PARTY_FULL);
                }
            }
            long expiresAt = System.currentTimeMillis() + Math.max(10L, cfg.partyInviteExpireSeconds()) * 1_000L;
            invite = new PartyInvite(party.id(), inviterUuid, inviterName, targetUuid, expiresAt);
            invitesByTarget.computeIfAbsent(targetUuid, ignored -> new ConcurrentHashMap<>()).put(party.id(), invite);
        }

        if (newlyCreated) {
            broadcastPartyUpdated(party);
            eventListener.onPartyCreated(party);
        }
        if (cfg.proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.PartyInviteSent(
                    platform.serverId(), party.id(), inviterUuid, inviterName, targetUuid, invite.expiresAtMillis()));
        }
        return new PartyResult(Status.SUCCESS, party, invite);
    }

    public PartyResult acceptInvite(UUID playerUuid, String playerName, UUID inviterOrPartyUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party updated;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(playerUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            long now = System.currentTimeMillis();
            Map<UUID, PartyInvite> map = invitesByTarget.get(playerUuid);
            PartyInvite chosen = null;
            if (map != null) {
                map.values().removeIf(i -> i.isExpired(now));
                for (PartyInvite inv : map.values()) {
                    if (inviterOrPartyUuid == null
                            || inv.partyId().equals(inviterOrPartyUuid)
                            || inv.inviterUuid().equals(inviterOrPartyUuid)) {
                        chosen = inv;
                        break;
                    }
                }
            }
            if (chosen == null) return PartyResult.of(Status.INVITE_NOT_FOUND);

            Party party = partiesById.get(chosen.partyId());
            if (party == null) {
                map.remove(chosen.partyId());
                return PartyResult.of(Status.PARTY_NOT_FOUND);
            }
            int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
            if (maxSize > 0 && party.size() >= maxSize) {
                return PartyResult.of(Status.PARTY_FULL);
            }
            updated = party.withMember(new PartyMember(playerUuid, playerName, PartyRole.MEMBER, now));
            partiesById.put(updated.id(), updated);
            partyIdByPlayer.put(playerUuid, updated.id());
            map.remove(chosen.partyId());
        }

        broadcastPartyUpdated(updated);
        eventListener.onPartyMemberJoined(updated, playerUuid);
        return PartyResult.ok(updated);
    }

    public PartyResult leave(UUID playerUuid) {
        Party previous;
        Party updated = null;
        boolean disbanded = false;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.remove(playerUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            previous = partiesById.get(partyId);
            if (previous == null) return PartyResult.of(Status.NOT_IN_PARTY);

            Party remaining = previous.withoutMember(playerUuid);
            if (remaining.size() == 0) {
                partiesById.remove(partyId);
                disbanded = true;
            } else {
                if (remaining.isLeader(playerUuid)) {
                    UUID nextLeader = pickNextLeader(remaining);
                    remaining = remaining.withLeader(nextLeader);
                }
                partiesById.put(partyId, remaining);
                updated = remaining;
            }
        }

        eventListener.onPartyMemberLeft(previous, playerUuid, false);
        if (disbanded) {
            broadcastPartyDisbanded(previous.id(), playerUuid);
            eventListener.onPartyDisbanded(previous, playerUuid);
            return PartyResult.ok(previous);
        }
        broadcastPartyUpdated(updated);
        return PartyResult.ok(updated);
    }

    public PartyResult kick(UUID actorUuid, UUID targetUuid) {
        if (actorUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);

            PartyMember actor = party.member(actorUuid).orElse(null);
            PartyMember target = party.member(targetUuid).orElse(null);
            if (target == null) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);
            if (actor == null || !actor.role().canKick(target.role())) {
                return PartyResult.of(Status.NO_PERMISSION);
            }

            updated = party.withoutMember(targetUuid);
            partiesById.put(partyId, updated);
            partyIdByPlayer.remove(targetUuid);
        }

        broadcastPartyUpdated(updated);
        eventListener.onPartyMemberLeft(updated, targetUuid, true);
        return PartyResult.ok(updated);
    }

    public PartyResult transferLeader(UUID actorUuid, UUID newLeaderUuid) {
        if (actorUuid.equals(newLeaderUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);
            if (!party.isMember(newLeaderUuid)) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);

            updated = party.withLeader(newLeaderUuid);
            partiesById.put(partyId, updated);
        }

        broadcastPartyUpdated(updated);
        return PartyResult.ok(updated);
    }

    public PartyResult setMemberRole(UUID actorUuid, UUID targetUuid, PartyRole newRole) {
        if (actorUuid.equals(targetUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);
        if (newRole == null || newRole == PartyRole.LEADER) return PartyResult.of(Status.INVALID_ROLE_CHANGE);

        Party updated;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            PartyMember target = party.member(targetUuid).orElse(null);
            if (target == null) return PartyResult.of(Status.TARGET_NOT_IN_PARTY);
            if (target.role() == newRole) return PartyResult.of(Status.INVALID_ROLE_CHANGE);

            updated = party.withMember(target.withRole(newRole));
            partiesById.put(partyId, updated);
        }

        broadcastPartyUpdated(updated);
        return PartyResult.ok(updated);
    }

    public void onPlayerOnline(UUID playerUuid) {
        if (playerUuid == null) return;
        UUID partyId = partyIdByPlayer.get(playerUuid);
        if (partyId != null) {
            emptySinceByParty.remove(partyId);
        }
    }

    public void onPlayerOffline(UUID playerUuid, Predicate<UUID> isOnline) {
        if (playerUuid == null) return;
        long now = System.currentTimeMillis();
        Party disbanded = null;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(playerUuid);
            if (partyId == null) return;
            Party party = partiesById.get(partyId);
            if (party == null) return;

            boolean anyOtherOnline = party.members().keySet().stream()
                    .anyMatch(id -> !id.equals(playerUuid) && isOnline.test(id));
            if (!anyOtherOnline) {
                SocialFeatureConfig cfg = configSupplier.get();
                long graceSeconds = cfg.partyDisbandEmptySeconds();
                // On proxy networks, avoid instant disband on server switch even when graceSeconds == 0
                boolean proxyActive = cfg.proxySyncEnabled() && messenger.isEnabled();
                if (graceSeconds == 0 && !proxyActive) {
                    disbanded = removePartyLocked(partyId);
                } else if (graceSeconds >= 0) {
                    emptySinceByParty.putIfAbsent(partyId, now);
                }
            }
        }
        if (disbanded != null) {
            broadcastPartyDisbanded(disbanded.id(), disbanded.leaderUuid());
            eventListener.onPartyDisbanded(disbanded, disbanded.leaderUuid());
        }
    }

    public int purgeEmptyParties(Predicate<UUID> isOnline, long nowMillis) {
        SocialFeatureConfig cfg = configSupplier.get();
        long graceSeconds = cfg.partyDisbandEmptySeconds();
        if (graceSeconds < 0) return 0;
        boolean proxyActive = cfg.proxySyncEnabled() && messenger.isEnabled();
        // Enforce a minimum 15s grace window on proxy networks so cross-server switches never disband active parties
        long effectiveGraceSeconds = (proxyActive && graceSeconds < 15L) ? 15L : graceSeconds;
        long graceMillis = effectiveGraceSeconds * 1_000L;

        List<Party> toDisband = new ArrayList<>();
        synchronized (partyLock) {
            for (Party party : new ArrayList<>(partiesById.values())) {
                boolean anyOnline = party.members().keySet().stream().anyMatch(isOnline);
                if (anyOnline) {
                    emptySinceByParty.remove(party.id());
                } else {
                    Long since = emptySinceByParty.putIfAbsent(party.id(), nowMillis);
                    if (since != null && (nowMillis - since) >= graceMillis) {
                        Party removed = removePartyLocked(party.id());
                        if (removed != null) toDisband.add(removed);
                    } else if (since == null && graceMillis == 0L) {
                        Party removed = removePartyLocked(party.id());
                        if (removed != null) toDisband.add(removed);
                    }
                }
            }
        }
        for (Party p : toDisband) {
            broadcastPartyDisbanded(p.id(), p.leaderUuid());
            eventListener.onPartyDisbanded(p, p.leaderUuid());
        }
        return toDisband.size();
    }

    private Party removePartyLocked(UUID partyId) {
        emptySinceByParty.remove(partyId);
        Party removed = partiesById.remove(partyId);
        if (removed != null) {
            for (UUID memberUuid : removed.members().keySet()) {
                partyIdByPlayer.remove(memberUuid, partyId);
            }
        }
        return removed;
    }

    public PartyResult renameParty(UUID actorUuid, String rawNewName) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (rawNewName == null || rawNewName.isBlank()) return PartyResult.of(Status.INVALID_NAME);

        String trimmed = rawNewName.trim();
        if (trimmed.length() > MAX_PARTY_NAME_LENGTH) {
            trimmed = trimmed.substring(0, MAX_PARTY_NAME_LENGTH).trim();
        }
        if (trimmed.isEmpty()) return PartyResult.of(Status.INVALID_NAME);

        Party updated;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            updated = party.withName(trimmed);
            partiesById.put(partyId, updated);
        }

        broadcastPartyUpdated(updated);
        return PartyResult.ok(updated);
    }

    public PartyResult toggleOpen(UUID actorUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);

        Party updated;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            updated = party.withOpen(!party.open());
            partiesById.put(partyId, updated);
        }

        broadcastPartyUpdated(updated);
        return PartyResult.ok(updated);
    }

    public PartyResult joinOpenParty(UUID playerUuid, String playerName, UUID leaderUuid) {
        SocialFeatureConfig cfg = configSupplier.get();
        if (!cfg.partiesEnabled()) return PartyResult.of(Status.FEATURE_DISABLED);
        if (playerUuid.equals(leaderUuid)) return PartyResult.of(Status.SELF_NOT_ALLOWED);

        Party updated;
        synchronized (partyLock) {
            if (partyIdByPlayer.containsKey(playerUuid)) {
                return PartyResult.of(Status.ALREADY_IN_PARTY);
            }
            UUID partyId = partyIdByPlayer.get(leaderUuid);
            if (partyId == null) return PartyResult.of(Status.PARTY_NOT_FOUND);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.PARTY_NOT_FOUND);
            if (!party.open()) return PartyResult.of(Status.PARTY_NOT_OPEN);
            int maxSize = limitResolver.maxPartySize(party.leaderUuid(), cfg.maxPartySize());
            if (maxSize > 0 && party.size() >= maxSize) {
                return PartyResult.of(Status.PARTY_FULL);
            }

            updated = party.withMember(new PartyMember(playerUuid, playerName, PartyRole.MEMBER, System.currentTimeMillis()));
            partiesById.put(partyId, updated);
            partyIdByPlayer.put(playerUuid, partyId);

            Map<UUID, PartyInvite> targetInvites = invitesByTarget.get(playerUuid);
            if (targetInvites != null) targetInvites.remove(partyId);
        }

        broadcastPartyUpdated(updated);
        eventListener.onPartyMemberJoined(updated, playerUuid);
        return PartyResult.ok(updated);
    }

    public PartyResult disband(UUID actorUuid) {
        Party removed;
        synchronized (partyLock) {
            UUID partyId = partyIdByPlayer.get(actorUuid);
            if (partyId == null) return PartyResult.of(Status.NOT_IN_PARTY);
            Party party = partiesById.get(partyId);
            if (party == null) return PartyResult.of(Status.NOT_IN_PARTY);
            if (!party.isLeader(actorUuid)) return PartyResult.of(Status.NO_PERMISSION);

            removed = removePartyLocked(partyId);
        }

        broadcastPartyDisbanded(removed.id(), actorUuid);
        eventListener.onPartyDisbanded(removed, actorUuid);
        return PartyResult.ok(removed);
    }

    public void applyRemotePartyUpdated(SyncMessage.PartyUpdated msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        Party incoming = msg.party();
        synchronized (partyLock) {
            Party old = partiesById.put(incoming.id(), incoming);
            if (old != null) {
                for (UUID oldMember : old.members().keySet()) {
                    if (!incoming.isMember(oldMember)) {
                        partyIdByPlayer.remove(oldMember, incoming.id());
                    }
                }
            }
            for (UUID member : incoming.members().keySet()) {
                partyIdByPlayer.put(member, incoming.id());
            }
        }
    }

    public void applyRemotePartyDisbanded(SyncMessage.PartyDisbanded msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        synchronized (partyLock) {
            Party removed = removePartyLocked(msg.partyId());
            if (removed != null) {
                // Cleaned up via removePartyLocked
            }
        }
    }

    public void applyRemotePartyInvite(SyncMessage.PartyInviteSent msg) {
        if (msg.originServer().equals(platform.serverId())) return;
        PartyInvite invite = new PartyInvite(
                msg.partyId(), msg.inviterUuid(), msg.inviterName(), msg.targetUuid(), msg.expiresAtMillis());
        invitesByTarget.computeIfAbsent(msg.targetUuid(), ignored -> new ConcurrentHashMap<>())
                .put(msg.partyId(), invite);
    }

    public void purgeExpiredInvites() {
        long now = System.currentTimeMillis();
        invitesByTarget.forEach((uuid, map) -> {
            map.values().removeIf(i -> i.isExpired(now) || !partiesById.containsKey(i.partyId()));
            if (map.isEmpty()) {
                invitesByTarget.remove(uuid, map);
            }
        });
    }

    private static UUID pickNextLeader(Party party) {
        List<PartyMember> members = new ArrayList<>(party.memberList());
        for (PartyMember m : members) {
            if (m.role() == PartyRole.MODERATOR) return m.uuid();
        }
        return members.getFirst().uuid();
    }

    private void broadcastPartyUpdated(Party party) {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage != null) {
            storage.saveParty(party);
        }
        if (configSupplier.get().proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.PartyUpdated(platform.serverId(), party));
        }
    }

    private void broadcastPartyDisbanded(UUID partyId, UUID actorUuid) {
        Storage storage = storageSupplier != null ? storageSupplier.get() : null;
        if (storage != null) {
            storage.deleteParty(partyId);
        }
        if (configSupplier.get().proxySyncEnabled() && messenger.isEnabled()) {
            messenger.send(new SyncMessage.PartyDisbanded(platform.serverId(), partyId, actorUuid));
        }
    }

    private static String sanitizePartyName(String raw, String leaderName) {
        String candidate = (raw == null || raw.isBlank()) ? leaderName + "'s Party" : raw.trim();
        if (candidate.length() > MAX_PARTY_NAME_LENGTH) {
            candidate = candidate.substring(0, MAX_PARTY_NAME_LENGTH).trim();
        }
        return candidate.isEmpty() ? leaderName + "'s Party" : candidate;
    }
}
