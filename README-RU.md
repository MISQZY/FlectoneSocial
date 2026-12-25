<div align="center">
  <h3>
    <a href="README.md">EN</a> |
    <a href="README-RU.md">RU</a>
  </h3>
</div>

<div align="center">
  <img src="assets/logo.png" alt="Логотип FlectoneSocial" width="160">

  <h1>FlectoneSocial – Друзья, группы и пользовательские каналы для FlectonePulse!</h1>

  <p>
    <img src="https://flectone.net/assets/badges/bukkit.webp" alt="bukkit">
    <img src="https://flectone.net/assets/badges/spigot.webp" alt="spigot">
    <img src="https://flectone.net/assets/badges/paper.webp" alt="paper">
    <img src="https://flectone.net/assets/badges/purpur.webp" alt="purpur">
    <img src="https://flectone.net/assets/badges/folia.webp" alt="folia">
    <img src="https://flectone.net/assets/badges/fabric.webp" alt="fabric">
    <img src="https://flectone.net/assets/badges/neoforge.webp" alt="neoforge">
    <img src="https://flectone.net/assets/badges/sponge.webp" alt="sponge">
    <img src="https://flectone.net/assets/badges/hytale.webp" alt="hytale">
    <img src="https://flectone.net/assets/badges/bungeecord.webp" alt="bungeecord">
    <img src="https://flectone.net/assets/badges/velocity.webp" alt="velocity">
  </p>

  <p>
    Нативный аддон для <strong>FlectonePulse 1.16.0+</strong>, добавляющий динамические социальные группы,
    штатные чаты FlectonePulse (<code>party</code>, <code>friends</code>, <code>channel</code>) с поддержкой <code>/chatsetting</code>,
    списки с пагинацией в стиле FlectonePulse, реляционные плейсхолдеры, динамические лимиты и межсерверную синхронизацию через Proxy &amp; Redis.
  </p>
</div>

## Что такое FlectoneSocial?

**FlectoneSocial** дополняет [FlectonePulse](https://github.com/Flectone/FlectonePulse) социальным слоем, которого нет в ядре: **друзья**, **временные группы** и **создаваемые игроками чат-каналы** (с поддержкой кириллицы и Unicode) — в единой асинхронной модульной архитектуре в стиле FlectonePulse и `FlectoneGrowth`.

Чаты `party`, `friends` и `channel` регистрируются **напрямую в штатные конфиги FlectonePulse** (`message.yml → chat.types`, `permission.yml`, `command.yml → chatsetting`, `localizations/*.yml`) и рендерятся через `MessagePipeline.messageTag` + `<display_name>` — поэтому триггеры, звуки, кулдауны, `<fcolor:N>`, смайлы, `%item%`, `%coords%`, язык клиента (`by_player`), муты, игнор, ваниш и `/spy` работают из коробки.

### Почему FlectoneSocial?

| Возможность | FlectoneSocial | Отдельный социальный плагин |
|---|:---:|:---:|
| Нативный аддон FlectonePulse 1.16.0+ (`@Addon`, `AddonConfigRegistry`, `EnableEvent(INIT)`) | ✅ | ❌ |
| Штатная регистрация чатов `party`, `friends`, `channel` в `message.yml → chat.types` и `/chatsetting` | ✅ | ❌ |
| Полностью асинхронный SQL (H2, MySQL, MariaDB через HikariCP + Libby) | ✅ | ⚠️ |
| Межсерверная синхронизация через Proxy/Redis FlectonePulse (без доп. плагина на прокси, бесшовные переходы!) | ✅ | ❌ |
| Работает на Paper, Spigot, Folia, Fabric, NeoForge, Sponge и Hytale | ✅ | ❌ |
| Из коробки уважает Mute, Ignore, Vanish и `/spy` из FlectonePulse | ✅ | ❌ |
| Опциональная интеграция с **Simple Voice Chat** (войс-группы для пати и каналов) | ✅ | ❌ |
| Локализация под язык игрока (`ru_ru` / `en_us`) и настраиваемые роли | ✅ | ❌ |
| Нативные списки FlectonePulse (`▋`, `← Страница: X/Y →`, `<target>`) и Brigadier Tab-Complete | ✅ | ⚠️ |
| Реляционные теги `<same_party>` / `<same_friend>` (с поддержкой `<fcolor:N>`) и PAPI `%rel_*%` | ✅ | ❌ |
| Динамические лимиты по правам (LuckPerms / Vault / PermissionChecker) | ✅ | ⚠️ |
| Атомарный hot-reload без утечки пулов соединений БД | ✅ | ❌ |

---

## 📦 Какую сборку выбрать? (`Addon` vs `Bukkit`)

> [!IMPORTANT]
> **Устанавливайте только ОДИН из двух JAR-файлов — нельзя ставить оба одновременно!** Обе сборки содержат одинаковое ядро и регистрируют аддон `flectonesocial` в FlectonePulse. Если случайно установлены обе сборки, Bukkit-плагин обнаружит уже зарегистрированный аддон и безопасно отключится с предупреждением в консоли.

| Параметр | `FlectoneSocial-Addon-<ver>.jar` | `FlectoneSocial-Bukkit-<ver>.jar` |
|---|:---:|:---:|
| **Куда класть** | `FlectonePulse/addons/` | `plugins/` (как обычный плагин) |
| **Способ загрузки** | Загружается самим FlectonePulse через `flectonepulse.yml` (`AddonClassLoader`) | Загружается Bukkit через `plugin.yml`, регистрируется рано на `EnableEvent(INIT)` через `AddonRegistry.register()` |
| **Платформы** | **Все** платформы FlectonePulse: Paper, Spigot, Folia, **Fabric, NeoForge, Sponge, Hytale** | **Spigot, Paper, Purpur, Folia** |
| **Где лежат `storage.yml` и БД H2** | `FlectonePulse/addons/flectonesocial/` | `plugins/FlectoneSocial/` |
| **Друзья, группы, каналы, штатные чаты, кросс-сервер, теги `<party_name>` / `<same_party>`** | ✅ Полностью идентично | ✅ Полностью идентично |
| **`PlaceholderAPI` (`%flectonesocial_*%` и `%rel_flectonesocial_*%`)** | ❌ Нет (не зависит от Bukkit) | ✅ Есть |
| **Интеграция с Simple Voice Chat (`/party voice`, `/channel voice`, авто-вход)** | ❌ Нет | ✅ Есть (`softdepend`) |
| **Bukkit Public API (`ServicesManager`) и Bukkit-события** | ❌ Нет | ✅ Есть (для интеграции с другими плагинами) |
| **Динамические лимиты LuckPerms** | По заданным ступеням в `config.yml` + `.unlimited` | **Любое произвольное число** (`flectonesocial.friends.limit.137`) через `Player#getEffectivePermissions()` |
| **Ожидание позднего старта / перезапуска Pulse** | Управляется напрямую FlectonePulse | Надёжный `FlectonePulseLifecycleHook` (Folia-ready, переживает рестарты и релоады) |

**Коротко:**
* Сервер на **Paper / Purpur / Spigot / Folia**? → Ставьте **`FlectoneSocial-Bukkit`** (всё из standalone + PlaceholderAPI с реляционными `%rel_*%` + Bukkit API/Events + любые числовые лимиты LuckPerms).
* Сервер на **Fabric / NeoForge / Sponge / Hytale** (или нужен чистый кроссплатформенный аддон в `addons/`)? → Ставьте **`FlectoneSocial-Addon`**.

---

## ⚙️ Требования

* **Java 21+**
* **FlectonePulse 1.16.0+** (с официальным Addon API)
* *(Опционально для Bukkit-сборки)* **PlaceholderAPI 2.12+**, **LuckPerms** и **Simple Voice Chat 2.6+**

---

## 📁 Конфигурация и хранилище

FlectoneSocial интегрируется в штатную структуру файлов FlectonePulse (с автогенерируемыми YAML-комментариями и нативным логированием через `FLogger`) без дублирования настроек:

| Файл и секция | Назначение |
|---|---|
| `FlectonePulse/config.yml` → `addons.flectonesocial` | Основные переключатели, `proxy_sync`, хуки модерации (`respect_mutes`, `respect_ignores`, `respect_vanish`, `spy_social_chat`), ступени лимитов, лимиты друзей/групп/каналов и настройки `voice` (`enable`, `auto_join_party`, `group_type`, `hidden_groups`) |
| `FlectonePulse/message.yml` → `chat.types.{party, friends, channel}` | **Штатные чаты FlectonePulse**: `enable`, `trigger` (`@p`, `@f`, `#`), `priority`, `range`, `destination`, `cooldown`, `sound`, `null_receiver` |
| `FlectonePulse/message.yml` → `addons.flectonesocial` | Назначение отправки ответов/уведомлений и опциональные реляционные теги (`placeholders.same_party`, `placeholders.same_friend`) |
| `FlectonePulse/command.yml` → `addons.flectonesocial` и `chatsetting.menu.chat.types` | Алиасы команд, размер страниц списков (`per_page`) и пункты чатов в GUI `/chatsetting` (`party`, `friends`, `channel`) |
| `FlectonePulse/permission.yml` → `addons.flectonesocial` и `message.chat.types` | Права команд и штатные права чатов (`cooldown_bypass`, `sound`) |
| `FlectonePulse/localizations/*.yml` → `addons.flectonesocial`, `message.chat.types`, `command.chatsetting.menu.chat.types` | Локализация сообщений, шаблоны списков с пагинацией, настраиваемые роли (`roles.party.*`, `roles.channel.*`), форматы чатов и описания для `/chatsetting` |
| `storage.yml` (в папке данных аддона/плагина) | Тип БД (`H2`, `MYSQL`, `MARIADB`), префикс таблиц, настройки пула HikariCP |

> JDBC-драйверы (`H2`, `MySQL`, `MariaDB`) скачиваются лениво при первом запуске в `libs/` с проверкой SHA-256 в изолированный classloader (через Libby).

---

## 💬 Команды и возможности

Все команды используют нативные парсеры FlectonePulse (`SingleMessageParser` / `MessageParser`) с полноценным **Brigadier Tab-Complete** (онлайн-игроки с учётом ваниша, входящие заявки, друзья, лидеры открытых групп, участники группы, доступные/свои/модерируемые каналы, участники каналов и номера страниц).

### 🤝 Друзья (`/friend`, `/friends`, `/f`)
| Команда / триггер | Описание |
|---|---|
| `/friend add <игрок>` | Отправить заявку в друзья (встречные заявки принимаются автоматически; уважает `/ignore`) |
| `/friend accept <игрок>` / `deny <игрок>` / `cancel <игрок>` | Принять, отклонить входящую или отменить исходящую заявку |
| `/friend remove <игрок>` | Удалить игрока из друзей |
| `/friend [list] [страница]` | Список с пагинацией в стиле FlectonePulse, нативным `<target>` (голова + клик для сообщения), `[+Группа]` и `✕` |
| `/friend requests [страница]` | Входящие (`[Принять]` / `[Отклонить]`) и исходящие (`[Отменить]`) заявки |
| `/friend toggle <requests\|notify\|party\|voice>` | Переключить приём заявок, уведомления о входе/выходе, приглашения в группу или авто-вход в войс пати |
| `/friend chat [текст]` / `@f <текст>` / `/chatsetting` | Написать друзьям или переключить штатный чат `friends` |

### 🎉 Группы (`/party`, `/p`)
| Команда / триггер | Описание |
|---|---|
| `/party create [название]` | Создать группу (поддерживает кириллицу/Unicode и названия из нескольких слов) |
| `/party rename <название>` | Переименовать группу (только лидер; синхронизируется по сети и обновляет войс-группу) |
| `/party invite <игрок>` / `accept [игрок]` | Пригласить игрока или принять приглашение |
| `/party open` / `/party join <лидер>` | Открыть/закрыть свободный вход в группу без приглашения |
| `/party [list] [страница]` | Состав группы (`size/max`) с пагинацией, локализованными ролями и кнопками лидера (`↑`/`↓`, `★`, `✕`) |
| `/party promote <игрок>` / `demote <игрок>` | Назначить или снять модератора группы |
| `/party kick <игрок>` / `transfer <игрок>` | Исключить участника или передать лидерство |
| `/party leave` / `disband` | Покинуть группу (лидер передаётся автоматически) или распустить её |
| `/party chat [текст]` / `@p <текст>` / `/chatsetting` | Написать в чат группы или переключить штатный чат `party` |
| `/party voice` | Подключиться / отключиться от войс-группы пати в Simple Voice Chat (Bukkit-сборка) |

> Активные группы сохраняются в SQL при переходах между серверами прокси (включая пустые бэкенды) и автоматически распускаются спустя `parties.disband_empty_seconds`, когда все участники вышли (проверка каждые 15 сек).

### 🏠 Пользовательские каналы (`/channel`, `/ch`, `/room`)
| Команда / триггер | Описание |
|---|---|
| `/channel create <имя> [тег] [пароль]` | Создать постоянный канал в БД (поддерживает кириллицу и Unicode, опционально пароль PBKDF2-HMAC-SHA256) |
| `/channel rename <имя> <новоеИмя> [новыйТег]` | Переименовать канал и опционально сменить тег (только владелец; активный канал участников обновляется автоматически) |
| `/channel join <имя> [пароль]` / `leave <имя>` | Войти или выйти из канала (приглашение позволяет войти в приватный/запароленный канал) |
| `/channel [list] [страница]` | Список публичных каналов с пагинацией и кнопками `[Войти]` / `[Чат]` / `[Инфо]` |
| `/channel info <имя>` | Показать владельца, тег, доступ и список участников с локализованными ролями |
| `/channel invite <имя> <игрок>` | Пригласить игрока в приватный или запароленный канал |
| `/channel kick <имя> <игрок>` / `mute <имя> <игрок>` | Исключить или замутить/размутить участника внутри канала |
| `/channel promote` / `demote` / `transfer` | Управление модераторами и передача владения каналом |
| `/channel visibility <имя>` / `password <имя> [пароль]` | Переключить публичность или изменить/снять пароль |
| `/channel delete <имя>` | Удалить канал (владелец или `flectonesocial.admin`) |
| `/channel chat <имя> [текст]` / `#<имя> <текст>` / `/chatsetting` | Написать в канал или переключить штатный чат `channel` |
| `/channel voice <имя>` | Подключиться / отключиться от войс-группы канала в Simple Voice Chat (учитывает членство и мут) |

### 🛠️ Администрирование (`/flectonesocial`, `/fsocial`)
| Команда | Описание |
|---|---|
| `/flectonesocial reload` | Перезагрузить `storage.yml` и конфиг (пул БД не рвётся, если настройки не менялись) |
| `/flectonesocial status` | Диагностика: версия, тип и статус БД, состояние Proxy/Redis, число активных групп и каналов |

---

## 🔑 Права и динамические лимиты

| Право | По умолчанию | Описание |
|---|:---:|---|
| `flectonesocial.friend` | `TRUE` | Доступ к `/friend` и чату `friends` |
| `flectonesocial.party` | `TRUE` | Доступ к `/party` и чату `party` |
| `flectonesocial.channel` | `TRUE` | Доступ к `/channel` и чату `channel` |
| `flectonesocial.channel.create` | `TRUE` | Создание собственных каналов |
| `flectonesocial.admin` | `OP` | `/flectonesocial reload\|status`, обход приватности и удаление чужих каналов |

### Динамические лимиты для групп (LuckPerms / Vault / PermissionChecker)
* `flectonesocial.friends.limit.<N>` или `flectonesocial.friends.limit.unlimited`
* `flectonesocial.party.size.<N>` или `flectonesocial.party.size.unlimited`
* `flectonesocial.channels.limit.<N>` или `flectonesocial.channels.limit.unlimited`

Побеждает наибольшее выданное игроку числовое право (или безлимит при `.unlimited`).

---

## 🏷️ Теги, реляционные плейсхолдеры и Developer API

### Встроенные теги MiniMessage (на всех платформах)
Работают в любом модуле FlectonePulse (чат, TAB, sidebar, баблы, nameplates):
* Обычные теги: `<party_name>` · `<party_size>` · `<channel_name>` · `<channel_tag>` · `<friends_online>` · `<voice_in>`
* Опциональные реляционные теги (настраиваются в `message.yml → addons.flectonesocial.placeholders`, разворачиваются до `<fcolor:N>`):
  * `<same_party>` — подставляет настроенный `in_party` (например `"<fcolor:2>"` или `"<fcolor:2>[Группа] "`), если отправитель и получатель в одной группе
  * `<same_friend>` — подставляет настроенный `is_friend`, если игроки являются друзьями

```yaml
# FlectonePulse/message.yml → addons.flectonesocial.placeholders
placeholders:
  same_party:
    enable: true
    include_self: false
    in_party: "<fcolor:2>[Группа] "
    not_in_party: ""
  same_friend:
    enable: true
    is_friend: "<fcolor:1>★ "
    not_friend: ""
```

### PlaceholderAPI (Bukkit-сборка)
* Обычные плейсхолдеры:
  * `%flectonesocial_friends_count%` / `%flectonesocial_friends_online%`
  * `%flectonesocial_party_in%` / `%flectonesocial_party_name%` / `%flectonesocial_party_size%` / `%flectonesocial_party_leader%`
  * `%flectonesocial_channel%` / `%flectonesocial_channel_tag%` / `%flectonesocial_chat_mode%` / `%flectonesocial_voice_in%`
* Реляционные плейсхолдеры:
  * `%rel_flectonesocial_same_party%` / `%rel_flectonesocial_same_party_bool%`
  * `%rel_flectonesocial_same_friend%` / `%rel_flectonesocial_same_friend_bool%`

### Bukkit Public API и события (Bukkit-сборка)
* Сервис в `Bukkit.getServicesManager()`: `org.misqzy.flectonesocial.bukkit.api.FlectoneSocialAPI`
* События: `FriendAddEvent`, `FriendRemoveEvent`, `PartyCreateEvent`, `PartyDisbandEvent`, `PartyMemberJoinEvent`, `PartyMemberLeaveEvent`, `ChannelCreateEvent`, `ChannelDeleteEvent`, `ChannelMessageEvent`

### Интеграция с Simple Voice Chat (Bukkit-сборка, опциональный `softdepend`)
Если на сервере установлен Simple Voice Chat (`voicechat`), участники могут подключаться к управляемым войс-группам своей пати (`/party voice`) или канала (`/channel voice <канал>`). Группы защищены от посторонних (`JoinGroupEvent`), отображают индикатор `♪` в `/party list` и `/channel info`, поддерживают `<voice_in>` / `%flectonesocial_voice_in%` и персональный `/friend toggle voice`, автоматически очищаются при `leave`/`disconnect`/`rename`/`kick`/`mute`/`disband`/`delete` и сохраняют подключение к войсу пати/канала при переходах между серверами прокси (даже при `auto_join_party: false`):

```yaml
# FlectonePulse/config.yml → addons.flectonesocial.voice
voice:
  enable: true
  auto_join_party: false
  group_type: OPEN      # OPEN | NORMAL | ISOLATED
  hidden_groups: true
```

---

## 🏗️ Архитектура и сборка

```text
FlectoneSocial/
├── assets/            # Логотип и графические ассеты аддона (assets/logo.png)
├── core/              # Чистая Java 21 библиотека: домены, сервисы, SQL (H2/MySQL/MariaDB), SyncMessageCodec, SocialCore DI
├── pulse-addon/       # Standalone-аддон FlectonePulse 1.16.0 (@Addon, AddonInitializer, PulseChatRegistrar, Cloud-команды, VoiceBridge, слушатели)
└── minecraft/bukkit/  # Bukkit/Paper/Folia-обёртка (EarlyInitListener, LifecycleHook, PlaceholderAPI, SimpleVoiceChatHook, LuckPerms resolver, Bukkit API/Events)
```

Требуется Java 21 (`net.flectone.pulse:api:1.16.0` автоматически подтягивается из Maven Central):

```bash
./gradlew check assemble
```

Итоговые артефакты:
* `pulse-addon/build/libs/FlectoneSocial-Addon-<version>.jar`
* `minecraft/bukkit/build/libs/FlectoneSocial-Bukkit-<version>.jar`

---

## 🙏 Благодарности

Построен на архитектурных принципах **[FlectonePulse](https://github.com/Flectone/FlectonePulse)** и **[FlectoneGrowth](https://github.com/MISQZY/FlectoneGrowth)** с использованием **HikariCP**, **Libby**, **SnakeYAML**, **Cloud** и **Adventure**.
