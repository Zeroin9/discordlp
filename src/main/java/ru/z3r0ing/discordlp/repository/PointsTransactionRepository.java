package ru.z3r0ing.discordlp.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.z3r0ing.discordlp.entity.PointsTransaction;
import ru.z3r0ing.discordlp.entity.TransactionReason;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Repository
public interface PointsTransactionRepository extends JpaRepository<PointsTransaction, Long> {
    
    List<PointsTransaction> findByMemberIdOrderByCreatedAtDesc(Long memberId);

    /**
     * Суммирует начисления указанных участников в разрезе причины.
     * Используется дашбордом для пересчета баллов за голосовые каналы во время в конференции.
     */
    @Query("""
            SELECT new ru.z3r0ing.discordlp.repository.VoicePointsSum(t.member.id, t.reason, SUM(t.amount))
            FROM PointsTransaction t
            WHERE t.member.id IN :memberIds AND t.reason IN :reasons
            GROUP BY t.member.id, t.reason
            """)
    List<VoicePointsSum> sumPointsByMemberAndReason(@Param("memberIds") Collection<Long> memberIds,
                                                    @Param("reasons") Collection<TransactionReason> reasons);

    /**
     * То же, но только по начислениям, сделанным начиная с указанного момента.
     * Используется для отчетов за период — например, для еженедельной сводки активности.
     */
    @Query("""
            SELECT new ru.z3r0ing.discordlp.repository.VoicePointsSum(t.member.id, t.reason, SUM(t.amount))
            FROM PointsTransaction t
            WHERE t.member.id IN :memberIds AND t.reason IN :reasons AND t.createdAt >= :from
            GROUP BY t.member.id, t.reason
            """)
    List<VoicePointsSum> sumPointsByMemberAndReasonSince(@Param("memberIds") Collection<Long> memberIds,
                                                         @Param("reasons") Collection<TransactionReason> reasons,
                                                         @Param("from") Instant from);

    /**
     * Время последнего начисления для указанных участников. Начислением считается
     * любая транзакция с положительной суммой — списания дату не двигают.
     * Используется дашбордом для колонки «Последнее начисление».
     */
    @Query("""
            SELECT new ru.z3r0ing.discordlp.repository.LastAccrual(t.member.id, MAX(t.createdAt))
            FROM PointsTransaction t
            WHERE t.member.id IN :memberIds AND t.amount > 0
            GROUP BY t.member.id
            """)
    List<LastAccrual> findLastAccrualByMemberIds(@Param("memberIds") Collection<Long> memberIds);
}
