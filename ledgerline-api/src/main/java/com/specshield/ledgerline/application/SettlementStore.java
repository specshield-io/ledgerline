package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.recon.SettlementBalanceSummary;
import com.specshield.ledgerline.domain.recon.SettlementFile;
import com.specshield.ledgerline.domain.recon.SettlementLine;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port: MockPay settlement files as received (ADR 0007, D7). Writes join the caller's transaction. */
public interface SettlementStore {

    /** A stored file's header: whose it is, for which day, when it arrived and MockPay's ending balance. */
    record StoredSettlementFile(
            UUID id, String processorAccountId, LocalDate businessDate, Instant receivedAt, long endingBalanceMinor) {}

    Optional<StoredSettlementFile> findFile(UUID fileId);

    /** What the report shows about a file: its name, digest, arrival and MockPay's balance summary. */
    record FileHeader(String fileName, String sha256, Instant receivedAt, SettlementBalanceSummary summary) {}

    Optional<FileHeader> fileHeader(UUID fileId);

    /** A stored file as received. */
    record RawFile(String fileName, String content) {}

    /** The itemized CSV of the file, as received. */
    Optional<RawFile> rawFile(UUID fileId);

    /** One stored settlement line, with its payout's effective time. */
    Optional<SettlementLine> findLine(long lineId);

    Optional<UUID> findFileIdBySha(String sha256);

    /**
     * Stores the file, its lines and its payouts in one call. A payout id that an earlier file already reported keeps
     * its first row.
     *
     * @return the new file id
     */
    UUID insertFile(
            SettlementFile parsed,
            List<SettlementPayout> payouts,
            String itemizedRaw,
            String balanceRaw,
            String sha256,
            Instant receivedAt);

    /** The file's lines in line order. */
    List<SettlementLine> linesForFile(UUID fileId);

    List<SettlementPayout> payoutsForAccount(String processorAccountId);

    Optional<SettlementPayout> findPayoutByReferenceToken(String referenceToken);

    /** MockPay's ending balance in the account's latest file (by business date, then arrival), if any. */
    Optional<Long> latestEndingBalance(String processorAccountId);

    /** The sum of the account's PAID payouts that no BANK_DEPOSIT journal entry names; 0 when there are none. */
    long unmatchedPaidPayoutsMinor(String processorAccountId);
}
