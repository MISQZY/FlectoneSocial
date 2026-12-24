package org.misqzy.flectonesocial.bukkit.integration;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;
import org.misqzy.flectonesocial.common.service.LimitResolver;

import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class BukkitPermissionLimitResolverTest {

    @Test
    void snapshotsPermissionsOnRefreshAndServesAsyncCallsFromCacheWithoutTouchingPlayer() {
        UUID uuid = UUID.randomUUID();
        AtomicInteger effectivePermCalls = new AtomicInteger();

        Player player = fakePlayer(uuid, effectivePermCalls, List.of(
                "flectonesocial.friends.limit.10",
                "flectonesocial.party.size.14",
                "flectonesocial.channels.limit.unlimited"
        ));

        BukkitPermissionLimitResolver resolver = new BukkitPermissionLimitResolver(LimitResolver.DEFAULT);
        resolver.refresh(player);
        assertEquals(1, effectivePermCalls.get());

        // Subsequent lookups (e.g. from async thread where Bukkit server isn't running) read cache only
        assertEquals(10, resolver.maxFriends(uuid, 50));      // overrides default downward
        assertEquals(14, resolver.maxPartySize(uuid, 8));     // overrides default upward
        assertEquals(0, resolver.maxChannelsOwned(uuid, 3));  // unlimited
        assertEquals(1, effectivePermCalls.get());

        // Invalidate on quit -> falls back to default
        resolver.invalidate(uuid);
        assertEquals(50, resolver.maxFriends(uuid, 50));
        assertEquals(8, resolver.maxPartySize(uuid, 8));
        assertEquals(3, resolver.maxChannelsOwned(uuid, 3));
    }

    private static Player fakePlayer(UUID uuid, AtomicInteger callCounter, List<String> grantedPerms) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> {
                    if ("getUniqueId".equals(method.getName())) return uuid;
                    if ("getEffectivePermissions".equals(method.getName())) {
                        callCounter.incrementAndGet();
                        Set<PermissionAttachmentInfo> set = new LinkedHashSet<>();
                        for (String perm : grantedPerms) {
                            set.add(new PermissionAttachmentInfo((Player) proxy, perm, null, true));
                        }
                        return set;
                    }
                    if ("hashCode".equals(method.getName())) return uuid.hashCode();
                    if ("equals".equals(method.getName())) return proxy == args[0];
                    if ("toString".equals(method.getName())) return "FakePlayer[" + uuid + "]";
                    return null;
                });
    }
}
