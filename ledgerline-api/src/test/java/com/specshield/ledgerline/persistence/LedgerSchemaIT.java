package com.specshield.ledgerline.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.specshield.ledgerline.PostgresContainerConfig;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The V7 journal schema against real PostgreSQL 17: the deferred balance check and the append-only triggers. Tests
 * commit for real (no test transaction), because the balance trigger only fires at commit. Synthetic data only.
 */
@DataJpaTest
@ActiveProfiles("test")
@Import(PostgresContainerConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LedgerSchemaIT {

    private static final String ACCT = "mp_acct_5c4e0d1a";
    private static final Instant T0 = Instant.parse("2026-12-24T00:00:00Z");

    @Autowired
    DataSource dataSource;

    private JdbcClient jdbc() {
        return JdbcClient.create(dataSource);
    }

    @AfterEach
    void cleanUp() {
        // TRUNCATE fires no row triggers, which is how the demo reset empties an append-only journal.
        jdbc().sql(
                        "TRUNCATE journal_entries, journal_lines, recon_matches, recon_break_events, recon_breaks RESTART IDENTITY")
                .update();
    }

    private record Line(String account, String side, long amountMinor) {}

    /** Inserts one entry and its lines in a single transaction and commits it. */
    private void commitEntry(UUID id, List<Line> lines) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                try (PreparedStatement ps = c.prepareStatement("""
                        INSERT INTO journal_entries (id, entry_type, source_type, source_id, processor_account_id,
                            description, effective_at, created_at, created_by)
                        VALUES (?, 'OPENING_BALANCE', 'OPENING_BALANCE', ?, ?, 'Opening balance', ?, ?, 'recon')
                        """)) {
                    ps.setObject(1, id);
                    ps.setString(2, "opening-" + id);
                    ps.setString(3, ACCT);
                    ps.setTimestamp(4, Timestamp.from(T0));
                    ps.setTimestamp(5, Timestamp.from(T0));
                    ps.executeUpdate();
                }
                short lineNo = 1;
                for (Line line : lines) {
                    try (PreparedStatement ps = c.prepareStatement("""
                            INSERT INTO journal_lines (entry_id, line_no, account_code, side, amount_minor, currency)
                            VALUES (?, ?, ?, ?, ?, 'USD')
                            """)) {
                        ps.setObject(1, id);
                        ps.setShort(2, lineNo++);
                        ps.setString(3, line.account());
                        ps.setString(4, line.side());
                        ps.setLong(5, line.amountMinor());
                        ps.executeUpdate();
                    }
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    private long count(String table) {
        return jdbc().sql("SELECT count(*) FROM " + table).query(Long.class).single();
    }

    @Test
    @DisplayName("a single-line journal entry is rejected at commit and nothing is stored")
    void singleLineFailsAtCommit() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> commitEntry(id, List.of(new Line("1000", "D", 100))))
                .isInstanceOfSatisfying(
                        SQLException.class, e -> assertThat(e.getSQLState()).isEqualTo("P0001"))
                .hasMessageContaining("journal entry " + id + " is unbalanced");
        assertThat(count("journal_entries")).isZero();
        assertThat(count("journal_lines")).isZero();
    }

    @Test
    @DisplayName("an entry whose debits and credits differ is rejected at commit")
    void unbalancedFailsAtCommit() {
        assertThatThrownBy(() ->
                        commitEntry(UUID.randomUUID(), List.of(new Line("1000", "D", 100), new Line("3000", "C", 99))))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("is unbalanced");
        assertThat(count("journal_entries")).isZero();
    }

    @Test
    @DisplayName("an entry committed without any lines is rejected")
    void entryWithoutLinesFails() {
        assertThatThrownBy(() -> commitEntry(UUID.randomUUID(), List.of()))
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("is unbalanced");
        assertThat(count("journal_entries")).isZero();
    }

    @Test
    @DisplayName("a balanced three-line entry commits")
    void balancedThreeLinesCommit() throws SQLException {
        UUID id = UUID.randomUUID();
        commitEntry(id, List.of(new Line("1100", "D", 4824), new Line("6000", "D", 175), new Line("4000", "C", 4999)));

        assertThat(count("journal_entries")).isEqualTo(1);
        assertThat(jdbc().sql(
                                "SELECT sum(CASE side WHEN 'D' THEN amount_minor ELSE -amount_minor END) FROM journal_lines WHERE entry_id = ?")
                        .param(id)
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    @DisplayName("UPDATE and DELETE on journal_entries and journal_lines raise; history is append-only")
    void appendOnly() throws SQLException {
        UUID id = UUID.randomUUID();
        commitEntry(id, List.of(new Line("1000", "D", 500), new Line("3000", "C", 500)));

        List<String> mutations = List.of(
                "UPDATE journal_entries SET description = 'edited'",
                "DELETE FROM journal_entries",
                "UPDATE journal_lines SET amount_minor = 1",
                "DELETE FROM journal_lines");
        for (String sql : mutations) {
            assertThatThrownBy(() -> jdbc().sql(sql).update())
                    .as(sql)
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("journal is append-only; post a REVERSAL");
        }
        assertThat(count("journal_entries")).isEqualTo(1);
        assertThat(count("journal_lines")).isEqualTo(2);
        assertThat(jdbc().sql("SELECT description FROM journal_entries")
                        .query(String.class)
                        .single())
                .isEqualTo("Opening balance");
    }

    @Test
    @DisplayName("the posting idempotency key is unique on (source_type, source_id)")
    void sourceIsUnique() throws SQLException {
        commitEntry(UUID.randomUUID(), List.of(new Line("1000", "D", 1), new Line("3000", "C", 1)));
        String sourceId = jdbc().sql("SELECT source_id FROM journal_entries")
                .query(String.class)
                .single();

        assertThatThrownBy(() -> jdbc().sql("""
                                INSERT INTO journal_entries (id, entry_type, source_type, source_id, processor_account_id,
                                    description, effective_at, created_at, created_by)
                                VALUES (?, 'OPENING_BALANCE', 'OPENING_BALANCE', ?, ?, 'again', now(), now(), 'recon')
                                """)
                        .params(UUID.randomUUID(), sourceId, ACCT)
                        .update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("journal_entries_source_unique");
    }

    @Test
    @DisplayName("V7 seeds the 11 synthetic accounts, matching the domain chart of accounts")
    void accountsSeeded() {
        record Row(String code, String accountType, String normalSide, boolean isClearing) {}
        List<Row> rows = jdbc().sql(
                        "SELECT code, account_type, normal_side, is_clearing FROM ledger_accounts ORDER BY code")
                .query((rs, n) -> new Row(
                        rs.getString("code"),
                        rs.getString("account_type"),
                        rs.getString("normal_side"),
                        rs.getBoolean("is_clearing")))
                .list();

        assertThat(rows).hasSize(11);
        assertThat(rows)
                .extracting(Row::code)
                .containsExactly(
                        "1000", "1010", "1100", "1900", "3000", "4000", "4900", "6000", "6010", "6020", "6900");
        for (Row row : rows) {
            AccountCode account = AccountCode.fromCode(row.code());
            assertThat(row.accountType())
                    .as(row.code())
                    .isEqualTo(account.type().name());
            assertThat(row.normalSide())
                    .as(row.code())
                    .isEqualTo(account.normalSide().code());
        }
        assertThat(rows).filteredOn(Row::isClearing).extracting(Row::code).containsExactly("1010", "1100", "1900");
        assertThat(jdbc().sql("SELECT name FROM ledger_accounts WHERE code = '4900'")
                        .query(String.class)
                        .single())
                .isEqualTo("Refunds and Chargebacks (contra-revenue)");
    }
}
