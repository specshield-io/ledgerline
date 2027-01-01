package com.specshield.ledgerline.persistence;

import com.specshield.ledgerline.application.BankStatementStore;
import com.specshield.ledgerline.domain.OrderIds;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import com.specshield.ledgerline.domain.recon.Direction;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The bank statement tables of V8 with plain SQL. Rows are inserted, never updated, except {@code superseded_by} when a
 * correction replaces a statement.
 */
@Repository
public class JdbcBankStatementStore implements BankStatementStore {

    /** The account's statements that no correction has replaced, latest first. */
    private static final String LATEST_CURRENT = """
            FROM bank_statements WHERE processor_account_id = :account AND superseded_by IS NULL
            ORDER BY as_of_date DESC, received_at DESC, id DESC LIMIT 1""";

    private final JdbcClient jdbc;
    private final OrderIds ids;

    JdbcBankStatementStore(JdbcClient jdbc, OrderIds ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    @Override
    public Optional<StoredBankStatement> findStatement(UUID statementId) {
        return jdbc.sql("""
                        SELECT id, processor_account_id, account_ref, as_of_date, received_at, closing_ledger_minor,
                            superseded_by
                        FROM bank_statements WHERE id = :id
                        """)
                .param("id", statementId)
                .query((rs, n) -> new StoredBankStatement(
                        rs.getObject("id", UUID.class),
                        rs.getString("processor_account_id"),
                        rs.getString("account_ref"),
                        rs.getObject("as_of_date", LocalDate.class),
                        rs.getTimestamp("received_at").toInstant(),
                        rs.getLong("closing_ledger_minor"),
                        rs.getObject("superseded_by", UUID.class)))
                .optional();
    }

    @Override
    public Optional<UUID> findBySha(String sha256) {
        return jdbc.sql("SELECT id FROM bank_statements WHERE raw_sha256 = :sha")
                .param("sha", sha256)
                .query(UUID.class)
                .optional();
    }

    @Override
    public Optional<UUID> findCurrent(String processorAccountId, String accountRef, LocalDate asOfDate) {
        return jdbc.sql("""
                        SELECT id FROM bank_statements
                        WHERE processor_account_id = :account AND account_ref = :ref AND as_of_date = :asOf
                          AND superseded_by IS NULL
                        ORDER BY received_at DESC, id DESC LIMIT 1
                        """)
                .param("account", processorAccountId)
                .param("ref", accountRef)
                .param("asOf", asOfDate)
                .query(UUID.class)
                .optional();
    }

    @Override
    public UUID insert(
            BankStatement statement,
            String raw,
            String sha256,
            String fileName,
            String processorAccountId,
            Instant receivedAt) {
        UUID id = ids.next();
        jdbc.sql("""
                        INSERT INTO bank_statements (id, processor_account_id, format, file_name, account_ref,
                            as_of_date, group_status, as_of_modifier, opening_ledger_minor, closing_ledger_minor,
                            raw_sha256, raw_content, received_at)
                        VALUES (:id, :account, :format, :fileName, :ref, :asOf, :groupStatus, :modifier, :opening,
                            :closing, :sha, :raw, :receivedAt)
                        """)
                .param("id", id)
                .param("account", processorAccountId)
                .param("format", statement.format().name())
                .param("fileName", fileName)
                .param("ref", statement.accountRef())
                .param("asOf", statement.asOfDate())
                .param("groupStatus", statement.groupStatus())
                .param("modifier", statement.asOfModifier())
                .param("opening", statement.openingLedgerMinor())
                .param("closing", statement.closingLedgerMinor())
                .param("sha", sha256)
                .param("raw", raw)
                .param("receivedAt", Timestamp.from(receivedAt))
                .update();
        for (BankStatementLine l : statement.lines()) {
            jdbc.sql("""
                            INSERT INTO bank_statement_lines (statement_id, line_no, type_code, direction,
                                amount_minor, value_date, bank_ref, customer_ref, text)
                            VALUES (:id, :lineNo, :type, :direction, :amount, :valueDate, :bankRef, :customerRef,
                                :text)
                            """)
                    .param("id", id)
                    .param("lineNo", l.lineNo())
                    .param("type", l.typeCode())
                    .param("direction", l.direction().code())
                    .param("amount", l.amountMinor())
                    .param("valueDate", l.valueDate())
                    .param("bankRef", l.bankRef())
                    .param("customerRef", l.customerRef())
                    .param("text", l.fullText())
                    .update();
        }
        return id;
    }

    /** @throws IllegalStateException if {@code oldId} does not exist or was already superseded */
    @Override
    public void markSuperseded(UUID oldId, UUID newId) {
        int updated = jdbc.sql(
                        "UPDATE bank_statements SET superseded_by = :newId WHERE id = :oldId AND superseded_by IS NULL")
                .param("newId", newId)
                .param("oldId", oldId)
                .update();
        if (updated != 1) {
            throw new IllegalStateException("bank statement " + oldId + " is missing or already superseded");
        }
    }

    @Override
    public Optional<StatementHeader> statementHeader(UUID statementId) {
        return jdbc.sql("""
                        SELECT file_name, format, account_ref, as_of_date, as_of_modifier, raw_sha256, received_at
                        FROM bank_statements WHERE id = :id
                        """)
                .param("id", statementId)
                .query((rs, n) -> {
                    int modifier = rs.getInt("as_of_modifier");
                    return new StatementHeader(
                            rs.getString("file_name"),
                            BankFormat.valueOf(rs.getString("format")),
                            rs.getString("account_ref"),
                            rs.getObject("as_of_date", LocalDate.class),
                            rs.wasNull() ? null : modifier,
                            rs.getString("raw_sha256"),
                            rs.getTimestamp("received_at").toInstant());
                })
                .optional();
    }

    @Override
    public Optional<RawStatement> rawStatement(UUID statementId) {
        return jdbc.sql("SELECT file_name, format, raw_content FROM bank_statements WHERE id = :id")
                .param("id", statementId)
                .query((rs, n) -> new RawStatement(
                        rs.getString("file_name"),
                        BankFormat.valueOf(rs.getString("format")),
                        rs.getString("raw_content")))
                .optional();
    }

    @Override
    public Optional<BankStatementLine> findLine(long lineId) {
        return jdbc.sql("""
                        SELECT id, line_no, type_code, direction, amount_minor, value_date, bank_ref, customer_ref,
                            text
                        FROM bank_statement_lines WHERE id = :id
                        """)
                .param("id", lineId)
                .query(JdbcBankStatementStore::mapLine)
                .optional();
    }

    @Override
    public List<BankStatementLine> lines(UUID statementId) {
        return jdbc.sql("""
                        SELECT id, line_no, type_code, direction, amount_minor, value_date, bank_ref, customer_ref,
                            text
                        FROM bank_statement_lines WHERE statement_id = :id ORDER BY line_no
                        """)
                .param("id", statementId)
                .query(JdbcBankStatementStore::mapLine)
                .list();
    }

    @Override
    public Optional<Long> latestClosingLedger(String processorAccountId) {
        return jdbc.sql("SELECT closing_ledger_minor " + LATEST_CURRENT)
                .param("account", processorAccountId)
                .query(Long.class)
                .optional();
    }

    @Override
    public Optional<LocalDate> latestAsOfDate(String processorAccountId) {
        return jdbc.sql("SELECT as_of_date " + LATEST_CURRENT)
                .param("account", processorAccountId)
                .query(LocalDate.class)
                .optional();
    }

    private static BankStatementLine mapLine(ResultSet rs, int rowNum) throws SQLException {
        return new BankStatementLine(
                rs.getLong("id"),
                rs.getInt("line_no"),
                rs.getString("type_code"),
                Direction.fromCode(rs.getString("direction")),
                rs.getLong("amount_minor"),
                rs.getObject("value_date", LocalDate.class),
                rs.getString("bank_ref"),
                rs.getString("customer_ref"),
                rs.getString("text"),
                List.of());
    }
}
