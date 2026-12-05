package ru.z3r0ing.discordlp.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.GuildVoiceState;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.VoiceChannel;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.z3r0ing.discordlp.entity.GuildMember;
import ru.z3r0ing.discordlp.entity.MutedMember;
import ru.z3r0ing.discordlp.entity.PointsTransaction;
import ru.z3r0ing.discordlp.entity.TransactionReason;
import ru.z3r0ing.discordlp.repository.GuildMemberRepository;
import ru.z3r0ing.discordlp.repository.MutedMemberRepository;
import ru.z3r0ing.discordlp.repository.PointsTransactionRepository;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

@Slf4j
@Service
@RequiredArgsConstructor
public class LoyaltyPointsService {

    private static final long CHECK_INTERVAL_SECONDS = VoiceTime.AWARD_INTERVAL_SECONDS;
    private static final long CHECK_INTERVAL_MS = CHECK_INTERVAL_SECONDS * 1_000L;
    /** Перенос в AFK после второго подряд цикла с самостоятельно выключенными микрофоном и звуком */
    private static final int AFK_MOVE_THRESHOLD_CYCLES = 2;

    private final JDA jda;
    private final GuildMemberRepository guildMemberRepository;
    private final PointsTransactionRepository pointsTransactionRepository;
    private final MutedMemberRepository mutedMemberRepository;

    /** Ключ guildId:userId -> число подряд циклов в состоянии «мут + деафен» */
    private final Map<String, Integer> afkMutedCycleCounters = new ConcurrentHashMap<>();

    @Scheduled(fixedRate = CHECK_INTERVAL_MS)
    public void processLoyaltyPoints() {
        if (jda.getStatus() != net.dv8tion.jda.api.JDA.Status.CONNECTED) {
            log.warn("JDA не в статусе CONNECTED (текущий: {}). Пропуск начисления баллов во избежание блокировок кэша.", jda.getStatus());
            return;
        }
        
        log.debug("Запуск периодической проверки начисления баллов лояльности...");
        try {
            unmuteExpiredMembers();

            List<Guild> guilds = jda.getGuilds();
            Set<String> mutedAndDeafenedMembers = new HashSet<>();
            for (Guild guild : guilds) {
                try {
                    processGuild(guild, mutedAndDeafenedMembers);
                } catch (Exception e) {
                    log.error("Ошибка при обработке гильдии: {}", guild.getName(), e);
                }
            }
            // Сброс счетчиков: участник вышел из голосового канала или включил микрофон/звук
            afkMutedCycleCounters.keySet().retainAll(mutedAndDeafenedMembers);
        } catch (Exception e) {
            log.error("Критическая ошибка в процессе начисления баллов лояльности", e);
        }
    }

    private void unmuteExpiredMembers() {
        Instant now = Instant.now();
        Instant threshold = now.minusSeconds(CHECK_INTERVAL_SECONDS);
        List<MutedMember> expiredMutes = mutedMemberRepository.findByMutedAtBefore(threshold);

        for (MutedMember muted : expiredMutes) {
            try {
                Guild guild = jda.getGuildById(muted.getGuildId());
                if (guild == null) {
                    log.error("Нет гильдии с ID {} для участника с ID {}", muted.getGuildId(), muted.getUserId());
                    continue;
                }

                Member member = guild.getMemberById(muted.getUserId());
                if (member != null && member.getVoiceState() != null && member.getVoiceState().getChannel() != null) {
                    member.mute(false).queue(
                            successMutedCallback(guild, member, muted),
                            failure -> log.error("Не удалось снять мут с пользователя {} в гильдии {}", muted.getUserId(), guild.getName(), failure)
                    );
                }
            } catch (Exception e) {
                log.error("Ошибка при снятии мута с пользователя {} в гильдии {}", muted.getUserId(), muted.getGuildId(), e);
            }
        }
    }

    private void processGuild(Guild guild, Set<String> mutedAndDeafenedMembers) {
        List<VoiceChannel> voiceChannels = guild.getVoiceChannels();
        VoiceChannel afkChannel = guild.getAfkChannel();
        
        for (VoiceChannel channel : voiceChannels) {
            // Исключаем AFK канал
            if (afkChannel != null && channel.getId().equals(afkChannel.getId())) {
                continue;
            }
            
            List<Member> members = channel.getMembers();
            if (members.isEmpty()) {
                continue;
            }

            for (Member member : members) {
                GuildVoiceState voiceState = member.getVoiceState();
                if (voiceState == null || voiceState.getChannel() == null) {
                    continue;
                }

                // Заглушенные участники не получают баллов
                // Также не начисляем баллы, если микрофон выключен
                if (voiceState.isDeafened() || voiceState.isMuted()) {
                    trackAfkCandidate(guild, member, voiceState, afkChannel, mutedAndDeafenedMembers);
                    continue;
                }

                // Определяем количество баллов и причину на основе статуса участника
                PointsInfo pointsInfo = determinePointsAndReason(voiceState, members, member);
                
                // Получаем или создаем участника гильдии
                GuildMember guildMember = getOrCreateGuildMember(guild, member);
                
                // Актуализация имен при изменении
                updateMemberNames(guildMember, guild, member);
                
                // Начисляем баллы, если прошло достаточно времени
                awardPointsToMember(guildMember, pointsInfo);
            }
        }
    }
    
    /**
     * Считает подряд идущие циклы, в которых участник сам выключил и микрофон, и звук,
     * и переносит его в AFK-канал после {@value #AFK_MOVE_THRESHOLD_CYCLES} циклов подряд.
     * Серверный мут/деафен не учитывается.
     */
    private void trackAfkCandidate(Guild guild, Member member, GuildVoiceState voiceState,
                                   VoiceChannel afkChannel, Set<String> mutedAndDeafenedMembers) {
        if (!voiceState.isSelfMuted() || !voiceState.isSelfDeafened()) {
            return;
        }

        String key = guild.getId() + ":" + member.getId();
        mutedAndDeafenedMembers.add(key);

        int cycles = afkMutedCycleCounters.merge(key, 1, Integer::sum);
        log.info("AFK-кандидат {} в гильдии {}: {} цикл(ов) подряд с самостоятельно выключенными микрофоном и звуком",
                member.getEffectiveName(), guild.getName(), cycles);
        if (cycles < AFK_MOVE_THRESHOLD_CYCLES) {
            return;
        }
        if (afkChannel == null) {
            log.warn("Перенос {} в AFK невозможен: в гильдии {} не настроен AFK-канал",
                    member.getEffectiveName(), guild.getName());
            return;
        }

        afkMutedCycleCounters.remove(key);
        try {
            guild.moveVoiceMember(member, afkChannel).queue(
                    v -> log.info("Пользователь {} перенесен в AFK-канал гильдии {} после {} циклов с выключенными микрофоном и звуком",
                            member.getEffectiveName(), guild.getName(), cycles),
                    error -> log.error("Не удалось перенести пользователя {} в AFK-канал гильдии {}",
                            member.getEffectiveName(), guild.getName(), error));
        } catch (RuntimeException e) {
            // JDA проверяет права синхронно, до queue(): InsufficientPermissionException,
            // HierarchyException и т.п. — не даем им оборвать обработку остальных участников
            log.error("Не удалось перенести пользователя {} в AFK-канал гильдии {}: {}. " +
                            "Проверьте, что у бота есть права Connect и Move Members, а у участника — Connect на AFK-канал",
                    member.getEffectiveName(), guild.getName(), e.getMessage());
        }
    }

    /**
     * Определяет количество баллов и причину для участника на основе его состояния
     */
    private PointsInfo determinePointsAndReason(GuildVoiceState voiceState, List<Member> members, Member member) {
        boolean isStreaming = voiceState.isStream();
        int pointsToAdd = 0;
        TransactionReason reason = null;

        if (isStreaming) {
            // Стример получает баллы только если в канале есть другие участники (зрители)
            if (members.size() > 1) {
                pointsToAdd = VoiceTime.POINTS_STREAMER;
                reason = TransactionReason.VOICE_STREAMER;
            }
        } else {
            // Проверяем, есть ли в канале хотя бы один стример
            boolean hasStreamer = members.stream()
                    .anyMatch(m -> {
                        var mvs = m.getVoiceState();
                        return mvs != null && mvs.isStream() && !m.getId().equals(member.getId());
                    });
            
            if (hasStreamer) {
                pointsToAdd = VoiceTime.POINTS_VIEWER;
                reason = TransactionReason.VOICE_VIEWER;
            } else {
                pointsToAdd = VoiceTime.POINTS_STANDARD;
                reason = TransactionReason.VOICE_STANDARD;
            }
        }
        
        return new PointsInfo(pointsToAdd, reason);
    }
    
    /**
     * Получает существующего участника гильдии или создает нового
     */
    private GuildMember getOrCreateGuildMember(Guild guild, Member member) {
        return guildMemberRepository
                .findByGuildIdAndUserId(guild.getId(), member.getId())
                .orElseGet(() -> {
                    GuildMember newMember = new GuildMember();
                    newMember.setGuildId(guild.getId());
                    newMember.setGuildName(guild.getName());
                    newMember.setUserId(member.getId());
                    newMember.setUserName(member.getEffectiveName());
                    newMember.setBalance(0L);
                    return guildMemberRepository.save(newMember);
                });
    }
    
    /**
     * Актуализирует имена участника при изменении
     */
    private void updateMemberNames(GuildMember guildMember, Guild guild, Member member) {
        boolean userNameChanged = guildMember.getUserName() == null || !guildMember.getUserName().equals(member.getEffectiveName());
        boolean guildNameChanged = guildMember.getGuildName() == null || !guildMember.getGuildName().equals(guild.getName());
        
        if (userNameChanged) {
            guildMember.setUserName(member.getEffectiveName());
        }
        if (guildNameChanged) {
            guildMember.setGuildName(guild.getName());
        }
    }
    
    /**
     * Начисляет баллы участнику, если прошло достаточно времени с последнего начисления
     */
    private void awardPointsToMember(GuildMember guildMember, PointsInfo pointsInfo) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant threshold = now.minusSeconds(CHECK_INTERVAL_SECONDS);

        if (guildMember.getLastVoiceCheckAt() == null || guildMember.getLastVoiceCheckAt().isBefore(threshold)) {
            guildMember.setBalance(guildMember.getBalance() + pointsInfo.pointsToAdd);
            guildMember.setLastVoiceCheckAt(now);
            guildMemberRepository.save(guildMember);

            if (pointsInfo.reason != null) {
                PointsTransaction tx = new PointsTransaction();
                tx.setMember(guildMember);
                tx.setAmount((long) pointsInfo.pointsToAdd);
                tx.setReason(pointsInfo.reason);
                tx.setCreatedAt(now);
                pointsTransactionRepository.save(tx);
            }

            log.debug("Начислено {} LP пользователю {} ({}) в гильдии {} по причине {}", 
                    pointsInfo.pointsToAdd, guildMember.getUserName(), guildMember.getUserId(), guildMember.getGuildName(), pointsInfo.reason);
        }
    }

    private Consumer<? super Void> successMutedCallback(Guild guild, Member member, MutedMember muted) {
        return v -> {  // v — это null
            log.debug("Автоматически снят мут с пользователя {} в гильдии {}",
                    member.getEffectiveName(), guild.getName());
            mutedMemberRepository.delete(muted);
        };
    }

    /**
     * Вспомогательный класс для хранения информации о баллах
     */
    private record PointsInfo(int pointsToAdd, TransactionReason reason) {
    }
}