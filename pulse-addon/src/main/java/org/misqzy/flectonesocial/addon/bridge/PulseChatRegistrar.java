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

    private record ChatSpec(
            String key,
            boolean enabled,
            String trigger,
            String menuMaterial,
            String enFormat,
            String ruFormat,
            String enMenu,
            String ruMenu,
            Permission.Message.Chat.Type defaultPerm
    ) {}

    private PulseChatRegistrar() {}

    public static void registerChats(FileFacade fileFacade,
                                     PermissionRegistry permissionRegistry,
                                     SocialAddonConfig addonCfg,
                                     SocialPermissionConfig permCfg) {
        if (fileFacade == null || addonCfg == null) return;

        List<ChatSpec> specs = List.of(
                new ChatSpec(CHAT_PARTY, addonCfg.safeParties().enable(), DEFAULT_PARTY_TRIGGER, "CYAN_DYE",
                        EN_PARTY_FORMAT, RU_PARTY_FORMAT, EN_PARTY_MENU, RU_PARTY_MENU,
                        buildChatPermission(permCfg.safeParty(), CHAT_PARTY)),
                new ChatSpec(CHAT_FRIENDS, addonCfg.safeFriends().enable(), DEFAULT_FRIENDS_TRIGGER, "LIME_DYE",
                        EN_FRIENDS_FORMAT, RU_FRIENDS_FORMAT, EN_FRIENDS_MENU, RU_FRIENDS_MENU,
                        buildChatPermission(permCfg.safeFriend(), CHAT_FRIENDS)),
                new ChatSpec(CHAT_CHANNEL, addonCfg.safeChannels().enable(), DEFAULT_CHANNEL_TRIGGER, "LIGHT_BLUE_DYE",
                        EN_CHANNEL_FORMAT, RU_CHANNEL_FORMAT, EN_CHANNEL_MENU, RU_CHANNEL_MENU,
                        buildChatPermission(permCfg.safeChannel(), CHAT_CHANNEL))
        );

        AtomicBoolean dirty = new AtomicBoolean(false);

        fileFacade.updateFilePack(pack -> {
            // 1. message.yml -> chat.types
            Message.Chat chatCfg = pack.message().chat();
            Map<String, Message.Chat.Type> chatTypes = new LinkedHashMap<>(chatCfg.types());
            for (ChatSpec spec : specs) {
                if (spec.enabled() && !chatTypes.containsKey(spec.key())) {
                    chatTypes.put(spec.key(), buildChatType(true, spec.trigger()));
                    dirty.set(true);
                }
            }
            Message updatedMessage = pack.message().withChat(chatCfg.withTypes(chatTypes));

            // 2. permission.yml -> message.chat.types
            Permission.Message.Chat permChat = pack.permission().message().chat();
            Map<String, Permission.Message.Chat.Type> permTypes = new LinkedHashMap<>(permChat.types());
            for (ChatSpec spec : specs) {
                if (spec.enabled() && !permTypes.containsKey(spec.key())) {
                    permTypes.put(spec.key(), spec.defaultPerm());
                    dirty.set(true);
                }
            }
            Permission updatedPermission = pack.permission().withMessage(
                    pack.permission().message().withChat(permChat.withTypes(permTypes))
            );

            // 3. command.yml -> chatsetting.menu.chat.types
            Command.Chatsetting chatsetting = pack.command().chatsetting();
            Command.Chatsetting.Menu.Chat menuChat = chatsetting.menu().chat();
            List<Command.Chatsetting.Menu.Chat.Type> menuTypes = new ArrayList<>(menuChat.types());
            for (ChatSpec spec : specs) {
                if (spec.enabled() && !hasMenuChat(menuTypes, spec.key())) {
                    menuTypes.add(new Command.Chatsetting.Menu.Chat.Type(spec.key(), spec.menuMaterial()));
                    dirty.set(true);
                }
            }
            Command updatedCommand = pack.command().withChatsetting(
                    chatsetting.withMenu(chatsetting.menu().withChat(menuChat.withTypes(menuTypes)))
            );

            // 4. localizations/*.yml -> message.chat.types & command.chatsetting.menu.chat.types
            Map<String, Localization> updatedLocalizations = new LinkedHashMap<>();
            for (Map.Entry<String, Localization> entry : pack.localizations().entrySet()) {
                String localeKey = entry.getKey();
                boolean russian = localeKey != null && localeKey.toLowerCase(Locale.ROOT).startsWith("ru");
                Localization loc = entry.getValue();

                Map<String, String> locChatTypes = new LinkedHashMap<>(loc.message().chat().types());
                for (ChatSpec spec : specs) {
                    if (spec.enabled() && !locChatTypes.containsKey(spec.key())) {
                        locChatTypes.put(spec.key(), russian ? spec.ruFormat() : spec.enFormat());
                        dirty.set(true);
                    }
                }
                Localization withChatLoc = loc.withMessage(
                        loc.message().withChat(loc.message().chat().withTypes(locChatTypes))
                );

                Localization.Command.Chatsetting.Menu.SubMenu locMenuChat = withChatLoc.command().chatsetting().menu().chat();
                Map<String, String> menuLocTypes = new LinkedHashMap<>(locMenuChat.types());
                for (ChatSpec spec : specs) {
                    if (spec.enabled() && !menuLocTypes.containsKey(spec.key())) {
                        menuLocTypes.put(spec.key(), russian ? spec.ruMenu() : spec.enMenu());
                        dirty.set(true);
                    }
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
            for (ChatSpec spec : specs) {
                if (spec.enabled()) {
                    registerChatPerm(permissionRegistry, activePerms.getOrDefault(spec.key(), spec.defaultPerm()));
                }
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
