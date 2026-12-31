package com.specshield.ledgerline.application;

import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.LedgerFigures;
import com.specshield.ledgerline.domain.ledger.LedgerInvariants;
import com.specshield.ledgerline.domain.recon.BusinessCalendar;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Gathers the ledger figures for one processor account and evaluates invariants I1 to I10 (ADR 0007, D11). */
@Service
public class LedgerInvariantService {

    private final LedgerQueries queries;
    private final JournalStore journal;
    private final SettlementStore settlements;
    private final BankStatementStore statements;
    private final BusinessCalendar calendar;
    private final ReconProperties properties;
    private final BreakStore breaks;

    public LedgerInvariantService(
            LedgerQueries queries,
            JournalStore journal,
            SettlementStore settlements,
            BankStatementStore statements,
            BusinessCalendar calendar,
            ReconProperties properties,
            BreakStore breaks) {
        this.breaks = breaks;
        this.queries = queries;
        this.journal = journal;
        this.settlements = settlements;
        this.statements = statements;
        this.calendar = calendar;
        this.properties = properties;
    }

    /**
     * All figures are read in one read-only transaction, so they describe one consistent snapshot. I7 and I8 are not
     * applicable until a settlement file exists for the account, I9 until a bank statement does.
     */
    @Transactional(readOnly = true)
    public List<InvariantResult> evaluate(String processorAccountId) {
        long[] totals = queries.totalDebitsCredits();
        Map<String, Long> balances = queries.accountBalances(processorAccountId);
        Long processorEnding =
                settlements.latestEndingBalance(processorAccountId).orElse(null);
        LedgerFigures figures = new LedgerFigures(
                queries.unbalancedEntryIds(),
                queries.entriesWithBadLines(),
                queries.appendOnlyTriggersPresent(),
                totals[0],
                totals[1],
                queries.paidOrdersWithoutSingleCapture(),
                queries.ordersRefundedBeyondCapture(),
                balances,
                openBreakEffects(processorAccountId),
                processorEnding,
                processorEnding == null ? null : settlements.unmatchedPaidPayoutsMinor(processorAccountId),
                statements.latestClosingLedger(processorAccountId).orElse(null),
                agedSuspenseRefs(processorAccountId, balances));
        return LedgerInvariants.evaluate(figures);
    }

    /** The ledger effects of the account's open breaks and outstanding claims (ADR 0007, D9). */
    private Map<String, Long> openBreakEffects(String processorAccountId) {
        return breaks.openEffectsByAccount(processorAccountId);
    }

    /**
     * While suspense (1900) is not zero: the account's unidentified receipts booked more than the allowed number of
     * business days before the latest bank statement's as-of date.
     */
    private List<String> agedSuspenseRefs(String processorAccountId, Map<String, Long> balances) {
        if (balances.getOrDefault(AccountCode.SUSPENSE.code(), 0L) == 0L) {
            return List.of();
        }
        Optional<LocalDate> asOf = statements.latestAsOfDate(processorAccountId);
        if (asOf.isEmpty()) {
            return List.of();
        }
        return journal.findByProcessorAccount(processorAccountId).stream()
                .filter(e -> e.type() == EntryType.UNIDENTIFIED_RECEIPT)
                .filter(e ->
                        calendar.businessDaysBetween(LocalDate.ofInstant(e.effectiveAt(), ZoneOffset.UTC), asOf.get())
                                > properties.suspenseMaxAgeBusinessDays())
                .map(e -> e.id().toString())
                .toList();
    }
}
