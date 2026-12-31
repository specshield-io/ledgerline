package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.MatchResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Port: reconciliation runs and their matches (ADR 0007, D7). Writes join the caller's transaction. */
public interface ReconRunStore {

    enum RunStatus {
        RUNNING,
        COMPLETED,
        FAILED
    }

    /**
     * One run.
     *
     * @param stats the {@link ReconStats} keys, empty until the run completes
     */
    record ReconRun(
            UUID id,
            String scenario,
            String processorAccountId,
            LocalDate businessDate,
            RunStatus status,
            Instant startedAt,
            Instant finishedAt,
            String triggeredBy,
            UUID settlementFileId,
            UUID bankStatementId,
            Map<String, Long> stats,
            String failureDetail) {

        public ReconRun {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(processorAccountId, "processorAccountId");
            Objects.requireNonNull(businessDate, "businessDate");
            Objects.requireNonNull(status, "status");
            stats = stats == null ? Map.of() : Map.copyOf(stats);
        }
    }

    void createRun(ReconRun run);

    /** Who prepared and reviewed the run's report (ADR 0007, D10); all null until then. */
    record Signoff(String preparedBy, Instant preparedAt, String reviewedBy, Instant reviewedAt, String reportSha256) {}

    Optional<Signoff> findSignoff(UUID runId);

    /** Adds or replaces these keys of the run's stats and keeps the others. */
    void mergeStats(UUID runId, Map<String, Long> stats);

    /**
     * Marks the run COMPLETED with the files it reconciled, merging {@code stats} into its stats (keys not given are
     * kept). A bank re-run completes it again.
     */
    void complete(UUID runId, Map<String, Long> stats, UUID settlementFileId, UUID bankStatementId, Instant finishedAt);

    void fail(UUID runId, String detail, Instant finishedAt);

    Optional<ReconRun> findRun(UUID runId);

    /** The latest runs, newest first. */
    List<ReconRun> listRecent(int limit);

    void insertMatches(UUID runId, List<MatchResult> matches, String matchedBy, Instant matchedAt);

    /** The run's matches in the order they were stored. */
    List<MatchResult> findMatches(UUID runId);
}
