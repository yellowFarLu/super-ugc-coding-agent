package com.dimension.codeassistant.memory.historical;

import java.time.Instant;
import java.util.Optional;

/** 历史事件提炼作业存取（MySQL，表 historical_event_job / Flyway V19）。接口便于单测替换 fake。 */
public interface HistoricalEventJobRepository {

    void insert(HistoricalEventJob job);

    Optional<HistoricalEventJob> find(String jobId);

    /** 领取下一条到期 PENDING 作业并置为 RUNNING（事务内 FOR UPDATE 防并发重复领取）。 */
    Optional<HistoricalEventJob> claimNext(Instant now);

    void markSucceeded(String jobId, int attemptCount);

    void markFailed(String jobId, int attemptCount, String error);

    void markRetry(String jobId, int attemptCount, String error, Instant nextRetryAt);

    /** 重置超时未心跳的 RUNNING 作业为 PENDING，返回受影响行数。 */
    int recoverStale(Instant cutoff);

    void deleteAll();
}
