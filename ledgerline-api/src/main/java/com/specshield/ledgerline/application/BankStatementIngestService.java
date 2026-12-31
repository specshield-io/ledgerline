package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.domain.recon.Bai2Parser;
import com.specshield.ledgerline.domain.recon.Bai2ValidationException;
import com.specshield.ledgerline.domain.recon.BankCsvFormatException;
import com.specshield.ledgerline.domain.recon.BankCsvParser;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ingests bank statements (ADR 0007, D6 and D7): validates the control totals, stores each statement once per content
 * digest, and lets a BAI2 correction (group status 3) supersede the current statement for the same account and day.
 * Matching the lines against the ledger is a later step; nothing is posted here.
 */
@Service
public class BankStatementIngestService {

    static final int CORRECTION = 3;
    /** A CSV statement carries neither account nor date, so they come from {@code synthetic_bank_<ref>_<yyyyMMdd>.csv}. */
    static final Pattern CSV_NAME = Pattern.compile("synthetic_bank_([0-9]{6,17})_([0-9]{8})\\.csv");

    private final BankStatementStore store;
    private final ReconAudit audit;
    private final Clock clock;

    public BankStatementIngestService(BankStatementStore store, ReconAudit audit, Clock clock) {
        this.store = store;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * @throws ReconIngestException when the statement cannot be parsed or a control total or balance does not add up;
     *     nothing is stored then
     */
    @Transactional
    public IngestResult ingest(String processorAccountId, GeneratedBankStatement file) {
        String sha = ReconAudit.sha256(file.content());
        Optional<UUID> existing = store.findBySha(sha);
        if (existing.isPresent()) {
            audit.append(ReconAudit.FILE_DUPLICATE_IGNORED, SettlementIngestService.detail(file.fileName(), sha));
            return IngestResult.duplicate(existing.get());
        }
        BankStatement statement = parse(file);
        Optional<UUID> superseded = Integer.valueOf(CORRECTION).equals(statement.groupStatus())
                ? store.findCurrent(processorAccountId, statement.accountRef(), statement.asOfDate())
                : Optional.empty();
        UUID id = store.insert(statement, file.content(), sha, file.fileName(), processorAccountId, clock.instant());
        superseded.ifPresent(old -> store.markSuperseded(old, id));

        Map<String, Object> detail = SettlementIngestService.detail(file.fileName(), sha);
        detail.put("rows", statement.lines().size());
        superseded.ifPresent(old -> detail.put("supersedes", old.toString()));
        audit.append(ReconAudit.FILE_INGESTED, detail);
        return new IngestResult(
                IngestResult.Outcome.INGESTED, id, statement.lines().size(), 0, superseded.orElse(null));
    }

    static BankStatement parse(GeneratedBankStatement file) {
        try {
            if (file.format() == BankFormat.BAI2) {
                return Bai2Parser.parse(file.content());
            }
            Matcher name = CSV_NAME.matcher(file.fileName());
            if (!name.matches()) {
                throw new ReconIngestException(
                        "CSV statement " + file.fileName() + " is not named synthetic_bank_<account>_<yyyyMMdd>.csv");
            }
            LocalDate asOf = LocalDate.parse(name.group(2), DateTimeFormatter.BASIC_ISO_DATE);
            return BankCsvParser.parse(file.content(), name.group(1), asOf);
        } catch (Bai2ValidationException
                | BankCsvFormatException
                | IllegalArgumentException
                | DateTimeParseException e) {
            throw new ReconIngestException(file.fileName() + ": " + e.getMessage(), e);
        }
    }
}
