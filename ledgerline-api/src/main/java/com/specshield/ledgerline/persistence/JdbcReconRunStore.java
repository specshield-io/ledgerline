package com.specshield.ledgerline.persistence;

import com.specshield.ledgerline.application.BreakStore;
import com.specshield.ledgerline.application.ReconRunStore;
import com.specshield.ledgerline.domain.recon.BreakDraft;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.MatchCandidate;
import com.specshield.ledgerline.domain.recon.MatchResult;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.RuleAttempt;
import com.specshield.ledgerline.domain.recon.Severity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reconciliation runs, matches, breaks and break events (V9) with plain SQL. JSON columns are written with the
 * application's {@link JsonMapper} and cast to jsonb.
 */
@Repository
public class JdbcReconRunStore implements ReconRunStore, BreakStore {

    private static final TypeReference<Map<String, Long>> LONG_MAP = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<>() {};
    private static final TypeReference<List<MatchCandidate>> CANDIDATES = new TypeReference<>() {};
    private static final TypeReference<List<RuleAttempt>> ATTEMPTS = new TypeReference<>() {};

    private static final String OPEN_STATUSES = Arrays.stream(BreakStatus.values())
            .filter(BreakStatus::isOpen)
            .map(s -> "'" + s.name() + "'")
            .collect(Collectors.joining(", "));
    private static final String CLAIM_CODES = Arrays.stream(ResolutionCode.values())
            .filter(ResolutionCode::isClaim)
            .map(c -> "'" + c.name() + "'")
            .collect(Collectors.joining(", "));

    private static final String RUN_COLUMNS = """
            id, scenario, processor_account_id, business_date, status, started_at, finished_at, triggered_by,
            settlement_file_id, bank_statement_id, stats, failure_detail""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcReconRunStore(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    // ---- runs -------------------------------------------------------------------------------------------------

    @Override
    public void createRun(ReconRun run) {
        jdbc.sql("""
                        INSERT INTO recon_runs (id, scenario, processor_account_id, business_date, status, started_at,
                            triggered_by, stats)
                        VALUES (:id, :scenario, :account, :businessDate, :status, :startedAt, :triggeredBy,
                            CAST(:stats AS jsonb))
                        """)
                .param("id", run.id())
                .param("scenario", run.scenario())
                .param("account", run.processorAccountId())
                .param("businessDate", run.businessDate())
                .param("status", run.status().name())
                .param("startedAt", Timestamp.from(run.startedAt()))
                .param("triggeredBy", run.triggeredBy())
                .param("stats", json.writeValueAsString(run.stats()))
                .update();
    }

    @Override
    public void complete(
            UUID runId, Map<String, Long> stats, UUID settlementFileId, UUID bankStatementId, Instant finishedAt) {
        jdbc.sql("""
                        UPDATE recon_runs SET status = 'COMPLETED', stats = stats || CAST(:stats AS jsonb),
                            settlement_file_id = :fileId, bank_statement_id = :statementId, finished_at = :at,
                            failure_detail = NULL
                        WHERE id = :id
                        """)
                .param("stats", json.writeValueAsString(stats))
                .param("fileId", settlementFileId)
                .param("statementId", bankStatementId)
                .param("at", Timestamp.from(finishedAt))
                .param("id", runId)
                .update();
    }

    @Override
    public Optional<Signoff> findSignoff(UUID runId) {
        return jdbc.sql("""
                        SELECT prepared_by, prepared_at, reviewed_by, reviewed_at, report_sha256
                        FROM recon_runs WHERE id = :id
                        """)
                .param("id", runId)
                .query((rs, n) -> new Signoff(
                        rs.getString("prepared_by"),
                        instant(rs, "prepared_at"),
                        rs.getString("reviewed_by"),
                        instant(rs, "reviewed_at"),
                        rs.getString("report_sha256")))
                .optional();
    }

    @Override
    public Optional<String> reportMarkdown(UUID runId) {
        return jdbc.sql("SELECT report_markdown FROM recon_runs WHERE id = :id AND report_markdown IS NOT NULL")
                .param("id", runId)
                .query(String.class)
                .optional();
    }

    @Override
    public boolean prepare(UUID runId, String preparedBy, Instant at) {
        return jdbc.sql("""
                        UPDATE recon_runs SET prepared_by = :by, prepared_at = :at
                        WHERE id = :id AND status = 'COMPLETED' AND prepared_by IS NULL
                        """)
                        .param("by", preparedBy)
                        .param("at", Timestamp.from(at))
                        .param("id", runId)
                        .update()
                == 1;
    }

    @Override
    public boolean review(UUID runId, String reviewedBy, Instant at, String markdown, String sha256) {
        return jdbc.sql("""
                        UPDATE recon_runs SET reviewed_by = :by, reviewed_at = :at, report_markdown = :markdown,
                            report_sha256 = :sha
                        WHERE id = :id AND prepared_by IS NOT NULL AND reviewed_by IS NULL AND prepared_by <> :by
                        """)
                        .param("by", reviewedBy)
                        .param("at", Timestamp.from(at))
                        .param("markdown", markdown)
                        .param("sha", sha256)
                        .param("id", runId)
                        .update()
                == 1;
    }

    @Override
    public void mergeStats(UUID runId, Map<String, Long> stats) {
        jdbc.sql("UPDATE recon_runs SET stats = stats || CAST(:stats AS jsonb) WHERE id = :id")
                .param("stats", json.writeValueAsString(stats))
                .param("id", runId)
                .update();
    }

    @Override
    public void fail(UUID runId, String detail, Instant finishedAt) {
        jdbc.sql("UPDATE recon_runs SET status = 'FAILED', failure_detail = :detail, finished_at = :at WHERE id = :id")
                .param("detail", detail)
                .param("at", Timestamp.from(finishedAt))
                .param("id", runId)
                .update();
    }

    @Override
    public Optional<ReconRun> findRun(UUID runId) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM recon_runs WHERE id = :id")
                .param("id", runId)
                .query(this::mapRun)
                .optional();
    }

    @Override
    public List<ReconRun> listRecent(int limit) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM recon_runs ORDER BY started_at DESC, id DESC LIMIT :limit")
                .param("limit", limit)
                .query(this::mapRun)
                .list();
    }

    @Override
    public void insertMatches(UUID runId, List<MatchResult> matches, String matchedBy, Instant matchedAt) {
        for (MatchResult m : matches) {
            jdbc.sql("""
                            INSERT INTO recon_matches (run_id, layer, rule_id, journal_entry_id, settlement_line_id,
                                settlement_payout_id, bank_line_id, amount_minor, score, explanation, matched_at,
                                matched_by)
                            VALUES (:runId, :layer, :rule, :entryId, :lineId, :payoutId, :bankLineId, :amount, :score,
                                CAST(:explanation AS jsonb), :at, :by)
                            """)
                    .param("runId", runId)
                    .param("layer", m.layer().name())
                    .param("rule", m.rule().name())
                    .param("entryId", m.journalEntryId())
                    .param("lineId", m.settlementLineId())
                    .param("payoutId", m.payoutId())
                    .param("bankLineId", m.bankLineId())
                    .param("amount", m.amountMinor())
                    .param("score", m.score())
                    .param("explanation", json.writeValueAsString(m.explanation()))
                    .param("at", Timestamp.from(matchedAt))
                    .param("by", matchedBy)
                    .update();
        }
    }

    @Override
    public List<MatchResult> findMatches(UUID runId) {
        return jdbc.sql("""
                        SELECT layer, rule_id, journal_entry_id, settlement_line_id, settlement_payout_id,
                            bank_line_id, amount_minor, score, explanation
                        FROM recon_matches WHERE run_id = :runId ORDER BY id
                        """)
                .param("runId", runId)
                .query((rs, n) -> new MatchResult(
                        BreakLayer.valueOf(rs.getString("layer")),
                        MatchRule.valueOf(rs.getString("rule_id")),
                        rs.getObject("journal_entry_id", UUID.class),
                        nullableLong(rs, "settlement_line_id"),
                        rs.getString("settlement_payout_id"),
                        nullableLong(rs, "bank_line_id"),
                        rs.getLong("amount_minor"),
                        rs.getInt("score"),
                        json.readValue(rs.getString("explanation"), OBJECT_MAP)))
                .list();
    }

    // ---- breaks -----------------------------------------------------------------------------------------------

    @Override
    public List<Long> insertBreaks(UUID runId, List<NewBreak> breaks, String actor, Instant openedAt) {
        List<Long> ids = new ArrayList<>();
        for (NewBreak nb : breaks) {
            BreakDraft d = nb.draft();
            long id = jdbc.sql("""
                            INSERT INTO recon_breaks (run_id, layer, break_type, severity, status, owner_team, order_id,
                                payment_id, payout_id, journal_entry_id, settlement_line_id, bank_line_id,
                                expected_minor, actual_minor, ledger_effects, opened_at, expected_by, sla_due_at,
                                suggested_action, candidates, rules_tried)
                            VALUES (:runId, :layer, :type, :severity, :status, :owner, :orderId, :paymentId, :payoutId,
                                :entryId, :lineId, :bankLineId, :expected, :actual, CAST(:effects AS jsonb), :openedAt,
                                :expectedBy, :slaDueAt, :action, CAST(:candidates AS jsonb), CAST(:rules AS jsonb))
                            RETURNING id
                            """)
                    .param("runId", runId)
                    .param("layer", d.layer().name())
                    .param("type", d.type().name())
                    .param("severity", d.severity().name())
                    .param("status", d.initialStatus().name())
                    .param("owner", d.type().owner().name())
                    .param("orderId", d.orderId())
                    .param("paymentId", d.paymentId())
                    .param("payoutId", d.payoutId())
                    .param("entryId", d.journalEntryId())
                    .param("lineId", d.settlementLineId())
                    .param("bankLineId", d.bankLineId())
                    .param("expected", d.expectedMinor())
                    .param("actual", d.actualMinor())
                    .param("effects", json.writeValueAsString(new TreeMap<>(d.ledgerEffects())))
                    .param("openedAt", Timestamp.from(openedAt))
                    .param("expectedBy", d.expectedBy())
                    .param("slaDueAt", Timestamp.from(nb.slaDueAt()))
                    .param("action", d.suggestedAction())
                    .param("candidates", json.writeValueAsString(d.candidates()))
                    .param("rules", json.writeValueAsString(d.rulesTried()))
                    .query(Long.class)
                    .single();
            event(id, "OPENED", null, d.initialStatus(), actor, null, openedAt);
            ids.add(id);
        }
        return ids;
    }

    @Override
    public List<StoredBreak> findByRun(UUID runId, BreakFilter filter) {
        return jdbc.sql("""
                        SELECT * FROM recon_breaks
                        WHERE run_id = :runId
                          AND (CAST(:status AS varchar) IS NULL OR status = :status)
                          AND (CAST(:type AS varchar) IS NULL OR break_type = :type)
                          AND (CAST(:layer AS varchar) IS NULL OR layer = :layer)
                        ORDER BY id
                        """)
                .param("runId", runId)
                .param(
                        "status",
                        filter.status() == null ? null : filter.status().name())
                .param("type", filter.type() == null ? null : filter.type().name())
                .param("layer", filter.layer() == null ? null : filter.layer().name())
                .query(this::mapBreak)
                .list();
    }

    @Override
    public Optional<Proposal> findProposal(long breakId) {
        return jdbc.sql("""
                        SELECT resolution_code, resolution_note, proposed_by, proposed_at, proposed_candidate_ref,
                            approved_by, approved_at, adjustment_entry_id
                        FROM recon_breaks WHERE id = :id
                        """)
                .param("id", breakId)
                .query((rs, n) -> {
                    String code = rs.getString("resolution_code");
                    return new Proposal(
                            code == null ? null : ResolutionCode.valueOf(code),
                            rs.getString("resolution_note"),
                            rs.getString("proposed_by"),
                            instant(rs, "proposed_at"),
                            rs.getString("proposed_candidate_ref"),
                            rs.getString("approved_by"),
                            instant(rs, "approved_at"),
                            rs.getObject("adjustment_entry_id", UUID.class));
                })
                .optional();
    }

    @Override
    public boolean assign(
            long breakId,
            long version,
            BreakStatus from,
            BreakStatus to,
            OwnerTeam team,
            String actor,
            String note,
            Instant at) {
        int updated = jdbc.sql("""
                        UPDATE recon_breaks SET owner_team = :team, status = :to, version = version + 1
                        WHERE id = :id AND version = :version AND status = :from
                        """)
                .param("team", team.name())
                .param("to", to.name())
                .param("id", breakId)
                .param("version", version)
                .param("from", from.name())
                .update();
        return recorded(updated, breakId, "ASSIGNED", from, to, actor, note, at);
    }

    @Override
    public boolean propose(
            long breakId,
            long version,
            BreakStatus from,
            BreakStatus to,
            ResolutionCode code,
            String note,
            String candidateRef,
            String actor,
            Instant at,
            UUID adjustmentEntryId) {
        boolean resolved = !to.isOpen();
        int updated = jdbc.sql("""
                        UPDATE recon_breaks SET status = :to, resolution_code = :code, resolution_note = :note,
                            proposed_candidate_ref = :candidate, proposed_by = :actor, proposed_at = :at,
                            resolved_at = :resolvedAt, adjustment_entry_id = :entry, version = version + 1
                        WHERE id = :id AND version = :version AND status = :from
                        """)
                .param("to", to.name())
                .param("code", code.name())
                .param("note", note)
                .param("candidate", candidateRef)
                .param("actor", actor)
                .param("at", Timestamp.from(at))
                .param("resolvedAt", resolved ? Timestamp.from(at) : null)
                .param("entry", adjustmentEntryId)
                .param("id", breakId)
                .param("version", version)
                .param("from", from.name())
                .update();
        return recorded(updated, breakId, "PROPOSED", from, to, actor, note, at);
    }

    @Override
    public boolean approve(
            long breakId, long version, BreakStatus to, String actor, String note, Instant at, UUID adjustmentEntryId) {
        int updated = jdbc.sql("""
                        UPDATE recon_breaks SET status = :to, approved_by = :actor, approved_at = :at,
                            resolved_at = :at, adjustment_entry_id = :entry, version = version + 1
                        WHERE id = :id AND version = :version AND status = 'PENDING_APPROVAL'
                        """)
                .param("to", to.name())
                .param("actor", actor)
                .param("at", Timestamp.from(at))
                .param("entry", adjustmentEntryId)
                .param("id", breakId)
                .param("version", version)
                .update();
        return recorded(updated, breakId, "APPROVED", BreakStatus.PENDING_APPROVAL, to, actor, note, at);
    }

    @Override
    public boolean reject(long breakId, long version, String actor, String note, Instant at) {
        int updated =
                jdbc.sql("""
                        UPDATE recon_breaks SET status = 'INVESTIGATING', resolution_code = NULL, resolution_note = NULL,
                            proposed_candidate_ref = NULL, proposed_by = NULL, proposed_at = NULL,
                            version = version + 1
                        WHERE id = :id AND version = :version AND status = 'PENDING_APPROVAL'
                        """).param("id", breakId).param("version", version).update();
        return recorded(
                updated, breakId, "REJECTED", BreakStatus.PENDING_APPROVAL, BreakStatus.INVESTIGATING, actor, note, at);
    }

    @Override
    public void replaceCandidates(long breakId, List<MatchCandidate> candidates, String suggestedAction) {
        jdbc.sql("""
                        UPDATE recon_breaks SET candidates = CAST(:candidates AS jsonb), suggested_action = :action,
                            version = version + 1
                        WHERE id = :id
                        """)
                .param("candidates", json.writeValueAsString(candidates))
                .param("action", suggestedAction)
                .param("id", breakId)
                .update();
    }

    private boolean recorded(
            int updated,
            long breakId,
            String event,
            BreakStatus from,
            BreakStatus to,
            String actor,
            String note,
            Instant at) {
        if (updated != 1) {
            return false;
        }
        event(breakId, event, from, to, actor, note, at);
        return true;
    }

    @Override
    public List<BreakEvent> events(long breakId) {
        return jdbc.sql("""
                        SELECT event, from_status, to_status, actor, note, created_at
                        FROM recon_break_events WHERE break_id = :id ORDER BY created_at, id
                        """)
                .param("id", breakId)
                .query((rs, n) -> new BreakEvent(
                        rs.getString("event"),
                        rs.getString("from_status"),
                        rs.getString("to_status"),
                        rs.getString("actor"),
                        rs.getString("note"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @Override
    public Optional<StoredBreak> findById(long id) {
        return jdbc.sql("SELECT * FROM recon_breaks WHERE id = :id")
                .param("id", id)
                .query(this::mapBreak)
                .optional();
    }

    @Override
    public Map<String, Long> openEffectsByAccount(String processorAccountId) {
        Map<String, Long> effects = new TreeMap<>();
        jdbc.sql("SELECT e.key AS account, SUM(e.value::bigint) AS total"
                        + " FROM recon_breaks b JOIN recon_runs r ON r.id = b.run_id"
                        + " CROSS JOIN LATERAL jsonb_each_text(b.ledger_effects) e"
                        + " WHERE r.processor_account_id = :account"
                        + " AND (b.status IN (" + OPEN_STATUSES + ")"
                        + " OR (b.status = 'RESOLVED' AND b.resolution_code IN (" + CLAIM_CODES + ")))"
                        + " GROUP BY e.key")
                .param("account", processorAccountId)
                .query((rs, n) -> effects.put(rs.getString("account"), rs.getLong("total")))
                .list();
        return effects;
    }

    @Override
    public List<StoredBreak> findOpenL2ByPayout(String payoutId) {
        return jdbc.sql("SELECT * FROM recon_breaks WHERE payout_id = :payoutId AND layer = 'L2' AND status IN ("
                        + OPEN_STATUSES + ") ORDER BY opened_at, id")
                .param("payoutId", payoutId)
                .query(this::mapBreak)
                .list();
    }

    @Override
    public void autoClear(long breakId, ResolutionCode code, String actor, String note, Instant at) {
        BreakStatus from = statusForUpdate(breakId);
        if (!from.isOpen()) {
            throw new IllegalStateException("break " + breakId + " is " + from + ", not open");
        }
        jdbc.sql("""
                        UPDATE recon_breaks SET status = 'AUTO_CLEARED', resolution_code = :code, resolved_at = :at,
                            version = version + 1
                        WHERE id = :id
                        """)
                .param("code", code == null ? null : code.name())
                .param("at", Timestamp.from(at))
                .param("id", breakId)
                .update();
        event(breakId, "AUTO_CLEARED", from, BreakStatus.AUTO_CLEARED, actor, note, at);
    }

    @Override
    public void escalateToOverdue(long breakId, Instant slaDueAt, String actor, String note, Instant at) {
        BreakStatus from = statusForUpdate(breakId);
        if (from != BreakStatus.IN_TRANSIT) {
            throw new IllegalStateException("break " + breakId + " is " + from + ", not IN_TRANSIT");
        }
        jdbc.sql("""
                        UPDATE recon_breaks SET break_type = 'PAYOUT_OVERDUE', status = 'OPEN', severity = 'SEV2',
                            sla_due_at = :sla, version = version + 1
                        WHERE id = :id
                        """)
                .param("sla", Timestamp.from(slaDueAt))
                .param("id", breakId)
                .update();
        event(breakId, "ESCALATED", from, BreakStatus.OPEN, actor, note, at);
    }

    private BreakStatus statusForUpdate(long breakId) {
        return jdbc.sql("SELECT status FROM recon_breaks WHERE id = :id FOR UPDATE")
                .param("id", breakId)
                .query(String.class)
                .optional()
                .map(BreakStatus::valueOf)
                .orElseThrow(() -> new IllegalStateException("break " + breakId + " not found"));
    }

    private void event(
            long breakId, String event, BreakStatus from, BreakStatus to, String actor, String note, Instant at) {
        jdbc.sql("""
                        INSERT INTO recon_break_events (break_id, event, from_status, to_status, actor, note,
                            created_at)
                        VALUES (:breakId, :event, :from, :to, :actor, :note, :at)
                        """)
                .param("breakId", breakId)
                .param("event", event)
                .param("from", from == null ? null : from.name())
                .param("to", to.name())
                .param("actor", actor)
                .param("note", note)
                .param("at", Timestamp.from(at))
                .update();
    }

    // ---- mapping ----------------------------------------------------------------------------------------------

    private ReconRun mapRun(ResultSet rs, int rowNum) throws SQLException {
        Timestamp finished = rs.getTimestamp("finished_at");
        return new ReconRun(
                rs.getObject("id", UUID.class),
                rs.getString("scenario"),
                rs.getString("processor_account_id"),
                rs.getObject("business_date", LocalDate.class),
                RunStatus.valueOf(rs.getString("status")),
                rs.getTimestamp("started_at").toInstant(),
                finished == null ? null : finished.toInstant(),
                rs.getString("triggered_by"),
                rs.getObject("settlement_file_id", UUID.class),
                rs.getObject("bank_statement_id", UUID.class),
                json.readValue(rs.getString("stats"), LONG_MAP),
                rs.getString("failure_detail"));
    }

    private StoredBreak mapBreak(ResultSet rs, int rowNum) throws SQLException {
        String resolution = rs.getString("resolution_code");
        Timestamp resolved = rs.getTimestamp("resolved_at");
        return new StoredBreak(
                rs.getLong("id"),
                rs.getObject("run_id", UUID.class),
                BreakLayer.valueOf(rs.getString("layer")),
                BreakType.valueOf(rs.getString("break_type")),
                Severity.valueOf(rs.getString("severity")),
                BreakStatus.valueOf(rs.getString("status")),
                OwnerTeam.valueOf(rs.getString("owner_team")),
                rs.getObject("order_id", UUID.class),
                rs.getString("payment_id"),
                rs.getString("payout_id"),
                rs.getObject("journal_entry_id", UUID.class),
                nullableLong(rs, "settlement_line_id"),
                nullableLong(rs, "bank_line_id"),
                nullableLong(rs, "expected_minor"),
                nullableLong(rs, "actual_minor"),
                json.readValue(rs.getString("ledger_effects"), LONG_MAP),
                rs.getTimestamp("opened_at").toInstant(),
                rs.getObject("expected_by", LocalDate.class),
                rs.getTimestamp("sla_due_at").toInstant(),
                rs.getString("suggested_action"),
                json.readValue(rs.getString("candidates"), CANDIDATES),
                json.readValue(rs.getString("rules_tried"), ATTEMPTS),
                resolution == null ? null : ResolutionCode.valueOf(resolution),
                resolved == null ? null : resolved.toInstant(),
                rs.getLong("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }
}
