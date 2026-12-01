package ru.z3r0ing.discordlp.repository;

import java.time.Instant;

/**
 * Проекция агрегата: когда участнику последний раз начисляли баллы.
 *
 * @param memberId      идентификатор записи {@code guild_members}
 * @param lastAccrualAt время последней транзакции с положительной суммой
 */
public record LastAccrual(Long memberId, Instant lastAccrualAt) {
}
