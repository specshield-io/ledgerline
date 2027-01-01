package com.specshield.ledgerline.application;

import com.specshield.ledgerline.application.ProcessorSettlementSource.GeneratedSettlement;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.EntrySource;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.PostingRules;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import com.specshield.ledgerline.domain.recon.MockPaySettlementCsv;
import com.specshield.ledgerline.domain.recon.PayoutStatus;
import com.specshield.ledgerline.domain.recon.SettlementFile;
import com.specshield.ledgerline.domain.recon.SettlementFormatException;
import com.specshield.ledgerline.domain.recon.SettlementPayout;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ingests MockPay's settlement files (ADR 0007, D6 and D7): stores them as received, once per content digest, and books
 * each PAID payout (Dr 1010 / Cr 1100) unless a PAYOUT entry for it exists, for example from a payout notification.
 */
@Service
public class SettlementIngestService {

    public static final String SOURCE_SETTLEMENT_PAYOUT = "SETTLEMENT_PAYOUT";

    private final SettlementStore store;
    private final JournalStore journal;
    private final LedgerService ledger;
    private final ReconAudit audit;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final Clock clock;

    public SettlementIngestService(
            SettlementStore store,
            JournalStore journal,
            LedgerService ledger,
            ReconAudit audit,
            BusinessCalendar calendar,
            ReconProperties properties,
            Clock clock) {
        this.store = store;
        this.journal = journal;
        this.ledger = ledger;
        this.audit = audit;
        this.calendar = calendar;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The same itemized bytes are stored once: a repeat is audited and returns the stored file's id.
     *
     * @throws ReconIngestException when either file cannot be parsed or its balance identity does not hold; nothing
     *     is stored then
     */
    @Transactional
    public IngestResult ingest(String processorAccountId, LocalDate businessDate, GeneratedSettlement files) {
        String sha = ReconAudit.sha256(files.itemizedCsv());
        Optional<UUID> existing = store.findFileIdBySha(sha);
        if (existing.isPresent()) {
            audit.append(ReconAudit.FILE_DUPLICATE_IGNORED, detail(files.itemizedFileName(), sha));
            return IngestResult.duplicate(existing.get());
        }
        SettlementFile parsed;
        List<SettlementPayout> payouts;
        try {
            parsed = MockPaySettlementCsv.parse(
                    processorAccountId,
                    businessDate,
                    files.itemizedFileName(),
                    files.itemizedCsv(),
                    files.balanceCsv());
            payouts = SettlementPayout.derive(parsed.lines(), calendar, properties.bankCutoffUtc());
        } catch (SettlementFormatException | IllegalArgumentException e) {
            throw new ReconIngestException(e.getMessage(), e);
        }
        UUID fileId = store.insertFile(parsed, payouts, files.itemizedCsv(), files.balanceCsv(), sha, clock.instant());

        int posted = 0;
        for (SettlementPayout payout : payouts) {
            if (payout.status() == PayoutStatus.PAID && !journal.existsByPayout(payout.payoutId(), EntryType.PAYOUT)) {
                EntrySource source = new EntrySource(
                        ledger.newEntryId(),
                        SOURCE_SETTLEMENT_PAYOUT,
                        payout.payoutId(),
                        processorAccountId,
                        payout.effectiveAt());
                ledger.post(
                        PostingRules.payout(source, payout.payoutId(), Money.usd(payout.amountMinor())),
                        ReconAudit.ACTOR);
                posted++;
            }
        }

        Map<String, Object> detail = detail(files.itemizedFileName(), sha);
        detail.put("rows", parsed.lines().size());
        detail.put("payouts", payouts.size());
        audit.append(ReconAudit.FILE_INGESTED, detail);
        return new IngestResult(
                IngestResult.Outcome.INGESTED, fileId, parsed.lines().size(), posted, null);
    }

    static Map<String, Object> detail(String fileName, String sha) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("fileName", fileName);
        detail.put("sha256", sha);
        return detail;
    }
}
