package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import com.specshield.ledgerline.domain.recon.BankStatementLine;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port: bank statements as received (ADR 0007, D7). Writes join the caller's transaction. */
public interface BankStatementStore {

    /** A stored statement's header. */
    record StoredBankStatement(
            UUID id,
            String processorAccountId,
            String accountRef,
            LocalDate asOfDate,
            Instant receivedAt,
            long closingLedgerMinor,
            UUID supersededBy) {}

    Optional<StoredBankStatement> findStatement(UUID statementId);

    /** What the report shows about a statement. */
    record StatementHeader(
            String fileName,
            BankFormat format,
            String accountRef,
            LocalDate asOfDate,
            Integer asOfModifier,
            String sha256,
            Instant receivedAt) {}

    Optional<StatementHeader> statementHeader(UUID statementId);

    /** A stored statement as received. */
    record RawStatement(String fileName, BankFormat format, String content) {}

    Optional<RawStatement> rawStatement(UUID statementId);

    Optional<BankStatementLine> findLine(long lineId);

    Optional<UUID> findBySha(String sha256);

    /** The statement for this account and day that nothing has superseded, if any. */
    Optional<UUID> findCurrent(String processorAccountId, String accountRef, LocalDate asOfDate);

    /**
     * Stores the statement and its lines. A line's text is stored as its {@link BankStatementLine#fullText()}.
     *
     * @return the new statement id
     */
    UUID insert(
            BankStatement statement,
            String raw,
            String sha256,
            String fileName,
            String processorAccountId,
            Instant receivedAt);

    /** Points {@code oldId} at its correction. The only update ever made to the bank statement tables. */
    void markSuperseded(UUID oldId, UUID newId);

    /** The statement's lines in line order, without continuations (their text is already joined in). */
    List<BankStatementLine> lines(UUID statementId);

    /** The closing ledger balance of the account's latest current statement (by as-of date, then arrival), if any. */
    Optional<Long> latestClosingLedger(String processorAccountId);

    /** The as-of date of the account's latest current statement, if any. */
    Optional<LocalDate> latestAsOfDate(String processorAccountId);
}
