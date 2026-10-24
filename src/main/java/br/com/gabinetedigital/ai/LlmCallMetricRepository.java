package br.com.gabinetedigital.ai;

import java.time.LocalDate;
import java.util.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface LlmCallMetricRepository extends JpaRepository<LlmCallMetric,UUID> {
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from LlmCallMetric m where m.id=:id")
    Optional<LlmCallMetric> findLocked(@Param("id") UUID id);
    List<LlmCallMetric> findTop50ByPeriodStartOrderByStartedAtDesc(LocalDate periodStart);
    long countByPeriodStart(LocalDate periodStart);
    long countByPeriodStartAndStatus(LocalDate periodStart,String status);
    @Query("select coalesce(sum(m.inputTokens),0) from LlmCallMetric m where m.periodStart=:period and m.inputTokens is not null")
    Long sumInputTokens(@Param("period") LocalDate period);
    @Query("select coalesce(sum(m.outputTokens),0) from LlmCallMetric m where m.periodStart=:period and m.outputTokens is not null")
    Long sumOutputTokens(@Param("period") LocalDate period);
}
