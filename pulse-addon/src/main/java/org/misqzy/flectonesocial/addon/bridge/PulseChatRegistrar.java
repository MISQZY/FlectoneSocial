package org.misqzy.flectonesocial.addon.bridge;

import net.flectone.pulse.config.Command;
import net.flectone.pulse.config.Localization;
import net.flectone.pulse.config.Message;
import net.flectone.pulse.config.Permission;
import net.flectone.pulse.file.FileFacade;
import net.flectone.pulse.model.value.Cooldown;
import net.flectone.pulse.model.value.Destination;
import net.flectone.pulse.model.value.Range;
import net.flectone.pulse.model.value.Sound;
import net.flectone.pulse.platform.registry.PermissionRegistry;
import org.misqzy.flectonesocial.addon.config.SocialAddonConfig;
import org.misqzy.flectonesocial.addon.config.SocialPermissionConfig;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Registers and persists FlectoneSocial's social chats ({@code party}, {@code friends}, {@code channel})
 * directly into FlectonePulse's native configuration files:
 * <ul>
 *     <li>{@code message.yml → chat.types.{party, friends, channel}}</li>
 *     <li>{@code permission.yml → message.chat.types.{party, friends, channel}}</li>
 *     <li>{@code command.yml → chatsetting.menu.chat.types}</li>
 *     <li>{@code localizations/*.yml → message.chat.types & command.chatsetting.menu.chat.types}</li>
 * </ul>
 *
 * <p>Uses {@code putIfAbsent} semantics and calls {@link FileFacade#saveFiles()} only when
 * missing defaults were added, so server admin edits in FlectonePulse's files are always preserved.</p>
 */
public final class PulseChatRegistrar {

    public static final String CHAT_PARTY = "party";
    public static final String CHAT_FRIENDS = "friends";
    public static final String CHAT_CHANNEL = "channel";

    public static final String DEFAULT_PARTY_TRIGGER = "@p";
    public static final String DEFAULT_FRIENDS_TRIGGER = "@f";
    public static final String DEFAULT_CHANNEL_TRIGGER = "#";

    private static final int DEFAULT_PRIORITY = 10;

    private static final String RU_PARTY_FORMAT = "<fcolor:1>[Группа] <display_name><fcolor:1>: <fcolor:3><message>";
    private static final String EN_PARTY_FORMAT = "<fcolor:1>[Party] <display_name><fcolor:1>: <fcolor:3><message>";

    private static final String RU_FRIENDS_FORMAT = "<fcolor:1>[Друзья] <display_name><fcolor:1>: <fcolor:3><message>";
    private static final String EN_FRIENDS_FORMAT = "<fcolor:1>[Friends] <display_name><fcolor:1>: <fcolor:3><message>";

    private static final String RU_CHANNEL_FORMAT = "<fcolor:1>[<tag>] <display_name><fcolor:1>: <fcolor:3><message>";
    private static final String EN_CHANNEL_FORMAT = "<fcolor:1>[<tag>] <display_name><fcolor:1>: <fcolor:3><message>";

    private static final String RU_PARTY_MENU = "<fcolor:2>Чат группы<br><fcolor:1>Ты будешь писать только в <fcolor:2>чат группы";
    private static final String EN_PARTY_MENU = "<fcolor:2>Party chat<br><fcolor:1>Your messages will only go to <fcolor:2>your party";

    private static final String RU_FRIENDS_MENU = "<fcolor:2>Чат друзей<br><fcolor:1>Ты будешь писать только <fcolor:2>друзьям";
    private static final String EN_FRIENDS_MENU = "<fcolor:2>Friends chat<br><fcolor:1>Your messages will only go to <fcolor:2>friends";

    private static final String RU_CHANNEL_MENU = "<fcolor:2>Чат канала<br><fcolor:1>Ты будешь писать в <fcolor:2>активный канал";
    private static final String EN_CHANNEL_MENU = "<fcolor:2>Channel chat<br><fcolor:1>Your messages will go to your <fcolor:2>active channel";

    private PulseChatRegistrar() {}

    public static void registerChats(FileFacade fileFacade,
                                     PermissionRegistry permissionRegistry,
                                     SocialAddonConfig addonCfg,
                                     SocialPermissionConfig permCfg) {
        if (fileFacade == null || addonCfg == null) return;

        SocialAddonConfig.Parties parties = addonCfg.safeParties();
        SocialAddonConfig.Friends friends = addonCfg.safeFriends();
        SocialAddonConfig.Channels channels = addonCfg.safeChannels();

        Permission.Message.Chat.Type defaultPartyPerm = buildChatPermission(permCfg.safeParty(), CHAT_PARTY);
        Permission.Message.Chat.Type defaultFriendsPerm = buildChatPermission(permCfg.safeFriend(), CHAT_FRIENDS);
        Permission.Message.Chat.Type defaultChannelPerm = buildChatPermission(permCfg.safeChannel(), CHAT_CHANNEL);

        AtomicBoolean dirty = new AtomicBoolean(false);

        fileFacade.updateFilePack(pack -> {
            // 1. message.yml -> chat.types
            Message.Chat chatCfg = pack.message().chat();
            Map<String, Message.Chat.Type> chatTypes = new LinkedHashMap<>(chatCfg.types());
            if (parties.enable() && !chatTypes.containsKey(CHAT_PARTY)) {
                chatTypes.put(CHAT_PARTY, buildChatType(true, DEFAULT_PARTY_TRIGGER));
                dirty.set(true);
            }
            if (friends.enable() && !chatTypes.containsKey(CHAT_FRIENDS)) {
                chatTypes.put(CHAT_FRIENDS, buildChatType(true, DEFAULT_FRIENDS_TRIGGER));
                dirty.set(true);
            }
            if (channels.enable() && !chatTypes.containsKey(CHAT_CHANNEL)) {
                chatTypes.put(CHAT_CHANNEL, buildChatType(true, DEFAULT_CHANNEL_TRIGGER));
                dirty.set(true);
            }
            Message updatedMessage = pack.message().withChat(chatCfg.withTypes(chatTypes));

            // 2. permission.yml -> message.chat.types
            Permission.Message.Chat permChat = pack.permission().message().chat();
            Map<String, Permission.Message.Chat.Type> permTypes = new LinkedHashMap<>(permChat.types());
            if (parties.enable() && !permTypes.containsKey(CHAT_PARTY)) {
                permTypes.put(CHAT_PARTY, defaultPartyPerm);
                dirty.set(true);
            }
            if (friends.enable() && !permTypes.containsKey(CHAT_FRIENDS)) {
                permTypes.put(CHAT_FRIENDS, defaultFriendsPerm);
                dirty.set(true);
            }
            if (channels.enable() && !permTypes.containsKey(CHAT_CHANNEL)) {
                permTypes.put(CHAT_CHANNEL, defaultChannelPerm);
                dirty.set(true);
            }
            Permission updatedPermission = pack.permission().withMessage(
                    pack.permission().message().withChat(permChat.withTypes(permTypes))
            );

            // 3. command.yml -> chatsetting.menu.chat.types
            Command.Chatsetting chatsetting = pack.command().chatsetting();
            Command.Chatsetting.Menu.Chat menuChat = chatsetting.menu().chat();
            List<Command.Chatsetting.Menu.Chat.Type> menuTypes = new ArrayList<>(menuChat.types());
            if (parties.enable() && !hasMenuChat(menuTypes, CHAT_PARTY)) {
                menuTypes.add(new Command.Chatsetting.Menu.Chat.Type(CHAT_PARTY, "CYAN_DYE"));
                dirty.set(true);
            }
            if (friends.enable() && !hasMenuChat(menuTypes, CHAT_FRIENDS)) {
                menuTypes.add(new Command.Chatsetting.Menu.Chat.Type(CHAT_FRIENDS, "LIME_DYE"));
                dirty.set(true);
            }
            if (channels.enable() && !hasMenuChat(menuTypes, CHAT_CHANNEL)) {
                menuTypes.add(new Command.Chatsetting.Menu.Chat.Type(CHAT_CHANNEL, "LIGHT_BLUE_DYE"));
                dirty.set(true);
            }
            Command updatedCommand = pack.command().withChatsetting(
                    chatsetting.withMenu(chatsetting.menu().withChat(menuChat.withTypes(menuTypes)))
            );

            // 4. localizations/*.yml -> message.chat.types & command.chatsetting.menu.chat.types
            Map<String, Localization> updatedLocalizations = new LinkedHashMap<>();
            for (Map.Entry<String, Localization> entry : pack.localizations().entrySet()) {
                String localeKey = entry.getKey();
                boolean russian = localeKey != null && localeKey.toLowerCase(Locale.ROOT).contains("ru");
                Localization loc = entry.getValue();

                Map<String, String> locChatTypes = new LinkedHashMap<>(loc.message().chat().types());
                if (parties.enable() && !locChatTypes.containsKey(CHAT_PARTY)) {
                    locChatTypes.put(CHAT_PARTY, russian ? RU_PARTY_FORMAT : EN_PARTY_FORMAT);
                    dirty.set(true);
                }
                if (friends.enable() && !locChatTypes.containsKey(CHAT_FRIENDS)) {
                    locChatTypes.put(CHAT_FRIENDS, russian ? RU_FRIENDS_FORMAT : EN_FRIENDS_FORMAT);
                    dirty.set(true);
                }
                if (channels.enable() && !locChatTypes.containsKey(CHAT_CHANNEL)) {
                    locChatTypes.put(CHAT_CHANNEL, russian ? RU_CHANNEL_FORMAT : EN_CHANNEL_FORMAT);
                    dirty.set(true);
                }
                Localization withChatLoc = loc.withMessage(
                        loc.message().withChat(loc.message().chat().withTypes(locChatTypes))
                );

                Localization.Command.Chatsetting.Menu.SubMenu locMenuChat = withChatLoc.command().chatsetting().menu().chat();
                Map<String, String> menuLocTypes = new LinkedHashMap<>(locMenuChat.types());
                if (parties.enable() && !menuLocTypes.containsKey(CHAT_PARTY)) {
                    menuLocTypes.put(CHAT_PARTY, russian ? RU_PARTY_MENU : EN_PARTY_MENU);
                    dirty.set(true);
                }
                if (friends.enable() && !menuLocTypes.containsKey(CHAT_FRIENDS)) {
                    menuLocTypes.put(CHAT_FRIENDS, russian ? RU_FRIENDS_MENU : EN_FRIENDS_MENU);
                    dirty.set(true);
                }
                if (channels.enable() && !menuLocTypes.containsKey(CHAT_CHANNEL)) {
                    menuLocTypes.put(CHAT_CHANNEL, russian ? RU_CHANNEL_MENU : EN_CHANNEL_MENU);
                    dirty.set(true);
                }
                Localization fullyUpdated = withChatLoc.withCommand(
                        withChatLoc.command().withChatsetting(
                                withChatLoc.command().chatsetting().withMenu(
                                        withChatLoc.command().chatsetting().menu().withChat(
                                                locMenuChat.withTypes(menuLocTypes)
                                        )
                                )
                        )
                );

                updatedLocalizations.put(localeKey, fullyUpdated);
            }

            return pack
                    .withMessage(updatedMessage)
                    .withPermission(updatedPermission)
                    .withCommand(updatedCommand)
                    .withLocalizations(updatedLocalizations);
        });

        // Persist newly added chat entries into message.yml / permission.yml / command.yml / localizations/*.yml
        if (dirty.get()) {
            fileFacade.saveFiles();
        }

        if (permissionRegistry != null) {
            Map<String, Permission.Message.Chat.Type> activePerms = fileFacade.permission().message().chat().types();
            if (parties.enable()) {
                registerChatPerm(permissionRegistry, activePerms.getOrDefault(CHAT_PARTY, defaultPartyPerm));
            }
            if (friends.enable()) {
                registerChatPerm(permissionRegistry, activePerms.getOrDefault(CHAT_FRIENDS, defaultFriendsPerm));
            }
            if (channels.enable()) {
                registerChatPerm(permissionRegistry, activePerms.getOrDefault(CHAT_CHANNEL, defaultChannelPerm));
            }
        }
    }

    public static String resolveTrigger(FileFacade fileFacade, String chatKey, String fallback) {
        if (fileFacade == null || fileFacade.message() == null || fileFacade.message().chat() == null) {
            return fallback;
        }
        Message.Chat.Type type = fileFacade.message().chat().types().get(chatKey);
        return (type != null && type.trigger() != null) ? type.trigger() : fallback;
    }

    public static String defaultFormat(String chatKey) {
        return switch (chatKey) {
            case CHAT_PARTY -> EN_PARTY_FORMAT;
            case CHAT_FRIENDS -> EN_FRIENDS_FORMAT;
            default -> EN_CHANNEL_FORMAT;
        };
    }

    private static void registerChatPerm(PermissionRegistry registry, Permission.Message.Chat.Type perm) {
        if (perm == null) return;
        registry.register(perm);
        if (perm.cooldownBypass() != null) registry.register(perm.cooldownBypass());
        if (perm.sound() != null) registry.register(perm.sound());
    }

    private static Message.Chat.Type buildChatType(boolean enable, String trigger) {
        return new Message.Chat.Type(
                enable,
                true,
                Range.get(Range.Type.PROXY),
                DEFAULT_PRIORITY,
                trigger == null ? "" : trigger,
                new Message.Chat.Type.NullReceiver(false, Destination.EMPTY_CHAT),
                Destination.EMPTY_CHAT,
                Cooldown.DEFAULT,
                Sound.DEFAULT
        );
    }

    private static Permission.Message.Chat.Type buildChatPermission(SocialPermissionConfig.Entry basePerm, String chatKey) {
        return new Permission.Message.Chat.Type(
                basePerm.name(),
                basePerm.type(),
                new Permission.PermissionEntry("flectonesocial.chat." + chatKey + ".cooldown.bypass", Permission.Type.OP),
                new Permission.PermissionEntry("flectonesocial.chat." + chatKey + ".sound", Permission.Type.TRUE)
        );
    }

    private static boolean hasMenuChat(List<Command.Chatsetting.Menu.Chat.Type> list, String name) {
        for (Command.Chatsetting.Menu.Chat.Type type : list) {
            if (name.equalsIgnoreCase(type.name())) return true;
        }
        return false;
    }
}
