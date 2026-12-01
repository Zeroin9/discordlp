package ru.z3r0ing.discordlp.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.z3r0ing.discordlp.entity.GuildMember;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface GuildMemberRepository extends JpaRepository<GuildMember, Long> {

    Optional<GuildMember> findByGuildIdAndUserId(String guildId, String userId);

    List<GuildMember> findByGuildId(String guildId);

    /**
     * Возвращает страницу участников с голосовой активностью не раньше указанного момента.
     * Участники без lastVoiceCheckAt (null) в выборку не попадают.
     */
    Page<GuildMember> findByLastVoiceCheckAtGreaterThanEqual(Instant since, Pageable pageable);

    /**
     * Все участники с голосовой активностью не раньше указанного момента.
     * Нужен дашборду при сортировке по колонкам времени: страница отрезается
     * в приложении после сортировки всей выборки.
     */
    List<GuildMember> findByLastVoiceCheckAtGreaterThanEqual(Instant since);

    /**
     * Блокирует строку баланса на время транзакции (SELECT ... FOR UPDATE).
     * Защищает от двойных трат при одновременных операциях со ставками.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM GuildMember m WHERE m.id = :id")
    Optional<GuildMember> findByIdForUpdate(@Param("id") Long id);
}