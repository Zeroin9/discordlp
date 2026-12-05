# AGENTS.md

This file contains instructions, conventions, and context for AI agents working with this repository.

## Обзор проекта

`discord-points` — Discord-бот на Java (Spring Boot + JDA), который управляет системой
баллов лояльности (LP) на сервере Discord. Помимо бота приложение поднимает веб-дашборд
(Spring MVC + Thymeleaf) с балансами участников, временем в голосовых каналах и датой
последнего начисления баллов (`/dashboard`).
Дашборд показывает только участников с голосовой активностью за последние три месяца
(фильтр по `guild_members.last_voice_check_at`).

Подробная документация лежит в `docs/`:

- `docs/architecture.md` — слои, связывание с Discord, планировщики, работа с деньгами;
- `docs/commands.md` — все slash-команды и дашборд;
- `docs/pari.md` — механика пари (тотализатор);
- `docs/database.md` — схема БД и миграции;
- `docs/testing.md` — как запускать тесты и что чем покрыто;
- `docs/jda/` — справочник по JDA.

## Стек технологий

- **Язык**: Java 21
- **Фреймворк**: Spring Boot 4.1.0 (WebMVC, Data JPA, Thymeleaf)
- **Discord API**: JDA 6.4.2
- **База данных**: PostgreSQL
- **Миграции БД**: Flyway (конфигурируется вручную, см. `FlywayConfig`)
- **Сборка**: Gradle
- **Утилиты**: Lombok
- **Тесты**: JUnit 5, Mockito, AssertJ, Testcontainers (PostgreSQL), JaCoCo

## Команды сборки и запуска

Для работы Gradle **обязательно** задавать путь к JDK 21 через `JAVA_HOME`,
так как в системе по умолчанию может стоять старая версия (например, JDK 8).

- **Проверка компиляции**: `set "JAVA_HOME=C:\Users\zeroing\.jdks\temurin-21.0.7" && .\gradlew.bat compileJava`
- **Сборка проекта**: `set "JAVA_HOME=C:\Users\zeroing\.jdks\temurin-21.0.7" && .\gradlew.bat build`
- **Запуск тестов**: `set "JAVA_HOME=C:\Users\zeroing\.jdks\temurin-21.0.7" && .\gradlew.bat test`
  (интеграционным тестам нужен доступный Docker — см. `docs/testing.md`)
- **Запуск приложения**: `set "JAVA_HOME=C:\Users\zeroing\.jdks\temurin-21.0.7" && .\gradlew.bat bootRun` *(запускается только вручную по просьбе пользователя)*

## Архитектура и интеграция с JDA

1. **Инициализация JDA**: клиент JDA создается как Spring `@Bean` в
   `ru.z3r0ing.discordlp.config.DiscordBotConfig`. Токен берется из `application.yaml`
   (`discord.bot.token`).
2. **Регистрация слушателей**: все бины-наследники `ListenerAdapter` автоматически
   подписываются на события JDA на `ApplicationReadyEvent` в
   `ru.z3r0ing.discordlp.config.DiscordBotInitializer`.
3. **Регистрация команд**: slash-команды публикуются в Discord глобально через
   `ru.z3r0ing.discordlp.config.SlashCommandRegistrar`, также на `ApplicationReadyEvent`.
   Добавление команды — два шага: класс-реализация `SlashCommandHandler` (бин Spring)
   и строка в `SlashCommandRegistrar`.
4. **Маршрутизация команд**: `ru.z3r0ing.discordlp.listener.LoyaltyPointsCommandListener`
   принимает `SlashCommandInteractionEvent`, находит обработчик по имени команды,
   проверяет права (если `handler.requiresAdmin()` — требуется `Permission.ADMINISTRATOR`)
   и делегирует выполнение. Проверка прав в самих командах не дублируется.
5. **Интерактивные компоненты пари**: кнопки и модальные окна (`customId` вида
   `pari:<действие>:<id>[:yes|no]`) обрабатывает
   `ru.z3r0ing.discordlp.listener.PariInteractionListener`.
6. **Планировщики**: в главном классе стоит `@EnableScheduling`. В любом `@Scheduled`
   методе, обращающемся к JDA, **обязательна** первая проверка
   `if (jda.getStatus() != JDA.Status.CONNECTED) return;` — иначе обращение к кэшу
   может заблокироваться до полной инициализации.

## Управление БД (Flyway)

- **Миграции**: схема управляется скриптами в `src/main/resources/db/migration/`
  (актуальные версии — V1…V6, см. `docs/database.md`).
- **Валидация**: в `application.yaml` параметр `spring.jpa.hibernate.ddl-auto`
  установлен в `validate`. Любое изменение модели требует новой миграции.
- **Порядок инициализации**: в используемой версии Spring Boot нет встроенной
  `FlywayAutoConfiguration`, поэтому `FlywayConfig` конфигурирует Flyway вручную
  и через `BeanFactoryPostProcessor` принудительно добавляет `entityManagerFactory`
  зависимость от бина `flyway` — миграции гарантированно выполняются до старта Hibernate.

## Бизнес-логика: баллы лояльности (LP)

Бот автоматически начисляет LP участникам голосовых каналов. Проверка идет каждые
5 минут (`@Scheduled` в `ru.z3r0ing.discordlp.service.LoyaltyPointsService`,
ставки вынесены в `ru.z3r0ing.discordlp.service.VoiceTime`):

- **AFK-канал**: пропускается целиком.
- **Заглушенный или замьюченный** (`isDeafened()` или `isMuted()`): 0 LP, пропускается.
- **AFK-перенос**: если участник **сам** выключил и микрофон, и звук (`isSelfMuted()` и
  `isSelfDeafened()`; серверный мут/деафен не считается) два цикла подряд, он
  переносится в AFK-канал гильдии (`guild.moveVoiceMember`). Счетчики хранятся в
  памяти (`afkMutedCycleCounters`) и сбрасываются, как только участник включает
  звук/микрофон или выходит из канала; если AFK-канал не настроен, переноса нет.
- **Обычный участник**: 100 LP (`TransactionReason.VOICE_STANDARD`).
- **Стример**: 200 LP (`VOICE_STREAMER`), но только если в канале есть другие участники;
  одинокий стример получает 0.
- **Зритель** (в канале есть стример, сам не стримит): 150 LP (`VOICE_VIEWER`).

Тем же пятиминутным проходом снимаются истекшие мьюты (записи `muted_members`
старше 5 минут).

**Slash-команды** (полный список с правами и стоимостью — `docs/commands.md`):

| Команда | Права | Назначение |
|---|---|---|
| `/lp` | все | свой баланс |
| `/lpuser <user>` | ADMINISTRATOR | баланс участника |
| `/lpadd <user> <amount>` | ADMINISTRATOR | начислить LP (`ADMIN_MANUAL`) |
| `/lpremove <user> <amount>` | ADMINISTRATOR | списать LP (`ADMIN_REMOVE`) |
| `/lpkick <user>` | все, 10 000 LP | отключить участника от голосового канала (`USER_KICK`) |
| `/lpmute <user>` | все, 50 000 LP | замьютить участника (~5–10 мин, `USER_MUTE`) |
| `/lp-pari <title>` | все | создать пари с опросом и кнопками |
| `/lptable [sort] [order]` | все | таблица участников текстовым отчетом в канал |
| `/lpweek` | все | сводка за неделю: кто был в голосовых каналах и сколько |

Отчеты `/lptable` и `/lpweek`, в отличие от остальных команд, уходят обычным (не
эфемерным) сообщением — их видит весь канал. Длинные отчеты режутся на несколько
сообщений, которые отправляются строго по очереди (`MemberReportService`).

Помимо пятиминутного начисления LP есть еженедельный планировщик
`WeeklyActivityService.publishWeeklySummary` (cron `WEEKLY_SUMMARY_CRON`, по умолчанию
понедельник 12:00): публикует сводку голосовой активности в канал
`WEEKLY_SUMMARY_CHANNEL_ID` (без него выключен). Подробности — `docs/commands.md`.

Время в голосовых каналах отдельно не хранится: оно восстанавливается из журнала
`points_transactions` (ставки в `VoiceTime`) и раскладывается на «со стримом»
(`VOICE_STREAMER` + `VOICE_VIEWER`) и «без стрима» (`VOICE_STANDARD`) —
см. `VoiceTimeBreakdown`.

**Технические детали**:

1. Сервис перебирает гильдии и голосовые каналы через `jda.getGuilds()`.
2. Статус стрима проверяется через `member.getVoiceState().isStream()`.
3. Перед обработкой участника проверяется, что `voiceState.getChannel() != null`.
4. Интервал с последнего начисления контролируется полем `lastVoiceCheckAt`
   сущности `GuildMember` (начисление, если прошло >= 5 минут или поле `null`).
5. При начислении обновляются `balance` и `lastVoiceCheckAt`, создается запись
   `PointsTransaction`.
6. Обработка каждой гильдии обернута в `try-catch`, чтобы ошибка в одной гильдии
   не прерывала проход по остальным.
7. **Автосоздание**: если участник не найден в БД, он создается с `balance = 0L`
   (паттерн `orElseGet`, общий код — в `GuildMemberService`).

## Бизнес-логика: пари (тотализатор)

`/lp-pari` создает событие, участники ставят LP на «Да»/«Нет» через кнопки и модальное
окно. Призовой фонд (общий пул минус комиссия, настройка `PARI_COMMISSION_RATE`)
делится между победителями пропорционально ставкам. Расчет идемпотентен: итоги
фиксируются в `paris` при объявлении исхода, каждая ставка рассчитывается в своей
транзакции с флагом `settled`, прерванный расчет доводит планировщик
`PariSettlementService.recoverPendingSettlements` (раз в 60 с). Зависшие пари отменяет
`cancelTimedOutParis` (по `PARI_TIMEOUT_HOURS`, по умолчанию 24 ч) с полным возвратом.

Полное описание механики, экономики и конкурентного доступа — `docs/pari.md`.

## Соглашения по коду

- **Lombok**: активно используем (`@RequiredArgsConstructor`, `@Slf4j`, `@Getter/@Setter`
  и т.д.) для сокращения шаблонного кода.
- **Безопасность**: никогда не хардкодить и не логировать токены — только из конфигурации.
- **Защита от циклов**: в любом слушателе сообщений (`onMessageReceived`) первая
  проверка — `if (event.getAuthor().isBot()) return;`.
- **Ephemeral-ответы**: все ответы на slash-команды (баланс, ошибки прав, результаты)
  отправляются с `.setEphemeral(true)`. Исключения — публичное сообщение-опрос пари,
  сводка его выплат и текстовые отчеты `/lptable` и `/lpweek` (их видит весь канал).
- **Асинхронность**: все операции Discord API возвращают `RestAction`; всегда
  завершать вызовом `.queue()`.
- **Деньги**: изменение баланса и запись транзакции — в одной транзакции БД; при
  конкурентном доступе строки берутся под `SELECT ... FOR UPDATE`
  (`@Lock(PESSIMISTIC_WRITE)` в репозиториях); на уровне БД стоит `CHECK (balance >= 0)`.
- **Логирование**: SLF4J (`@Slf4j`) для важных событий инициализации и ошибок.

## Структура пакетов

- `config` — конфигурация Spring и инициализация JDA (`DiscordBotConfig`,
  `DiscordBotInitializer`, `SlashCommandRegistrar`, `FlywayConfig`).
- `listener` — обработчики событий Discord (наследники `ListenerAdapter`).
- `command` — slash-команды (реализации `SlashCommandHandler`).
- `service` — бизнес-логика и планировщики.
- `repository` — интерфейсы Spring Data JPA.
- `entity` — JPA-сущности.
- `controller` — Spring MVC контроллеры (дашборд); шаблоны — в
  `src/main/resources/templates/`.

## Важные правила для агента

1. Перед изменением кода всегда проверяй существующие файлы на соответствие
   текущим соглашениям.
2. Новая slash-команда — это класс, реализующий `SlashCommandHandler` и помеченный
   `@Component`, плюс строка в `SlashCommandRegistrar`. Регистрация в мапе слушателя
   происходит автоматически. Новый слушатель событий — `@Component`, наследующий
   `ListenerAdapter` (подпишется автоматически).
3. При работе с JDA сверяйся с документацией в `docs/jda/`.
4. Держи в актуальном состоянии этот файл и документацию в `docs/`, если меняешь
   описанное в них поведение.
