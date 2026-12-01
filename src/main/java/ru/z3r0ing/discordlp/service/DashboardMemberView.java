package ru.z3r0ing.discordlp.service;

import ru.z3r0ing.discordlp.entity.GuildMember;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Строка таблицы участников: участник гильдии плюс рассчитанное по баллам время в конференции,
 * разложенное на время со стримом и без него, и дата последнего начисления баллов.
 *
 * @param member             участник гильдии, как он хранится в БД
 * @param voiceTime          время в голосовых каналах, восстановленное по начисленным баллам
 * @param lastAccrualAt      время последнего начисления баллов либо {@code null}, если начислений не было
 * @param totalTimeText      суммарное время в виде текста
 * @param streamTimeText     время со стримом в виде текста
 * @param noStreamTimeText   время без стрима в виде текста
 * @param lastAccrualAtText  дата последнего начисления в виде текста
 */
public record DashboardMemberView(GuildMember member,
                                  VoiceTimeBreakdown voiceTime,
                                  Instant lastAccrualAt,
                                  String totalTimeText,
                                  String streamTimeText,
                                  String noStreamTimeText,
                                  String lastAccrualAtText) {

    /** Даты на дашборде показываются в том же поясе, что и еженедельная сводка. */
    private static final DateTimeFormatter LAST_ACCRUAL_FORMAT =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Moscow"));

    public static DashboardMemberView of(GuildMember member, VoiceTimeBreakdown voiceTime, Instant lastAccrualAt) {
        return new DashboardMemberView(member, voiceTime, lastAccrualAt,
                VoiceTime.format(voiceTime.total()),
                VoiceTime.format(voiceTime.withStream()),
                VoiceTime.format(voiceTime.withoutStream()),
                lastAccrualAt == null ? "" : LAST_ACCRUAL_FORMAT.format(lastAccrualAt));
    }

    public static DashboardMemberView of(GuildMember member, VoiceTimeBreakdown voiceTime) {
        return of(member, voiceTime, null);
    }

    /** Суммарное время в голосовых каналах. */
    public Duration totalTime() {
        return voiceTime.total();
    }

    /** Время в канале, где шел стрим. */
    public Duration streamTime() {
        return voiceTime.withStream();
    }

    /** Время в канале без стрима. */
    public Duration noStreamTime() {
        return voiceTime.withoutStream();
    }

    /**
     * Значение строки в указанной колонке в готовом для вывода виде.
     * Через него и HTML-таблица, и текстовый отчет в Discord строятся по одному набору колонок,
     * так что порядок ячеек не может разойтись с порядком заголовков.
     */
    public String text(DashboardSort column) {
        return switch (column) {
            case USER_NAME -> orEmpty(member.getUserName());
            case GUILD_NAME -> orEmpty(member.getGuildName());
            case BALANCE -> String.valueOf(member.getBalance() == null ? 0L : member.getBalance());
            case TOTAL_TIME -> totalTimeText;
            case STREAM_TIME -> streamTimeText;
            case NO_STREAM_TIME -> noStreamTimeText;
            case LAST_ACCRUAL -> lastAccrualAtText;
        };
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }
}
