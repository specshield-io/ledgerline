package com.specshield.ledgerline.web;

import com.specshield.ledgerline.application.LedgerInvariantService;
import com.specshield.ledgerline.application.LedgerProperties;
import com.specshield.ledgerline.application.LedgerQueries;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
@Tag(
        name = "Ledger",
        description = "Read the double-entry journal: the invariants checklist, the trial balance and journal entries."
                + " Public and read-only. Amounts are cents (USD).")
public class LedgerController {

    private static final String PROBLEM = "application/problem+json";
    private static final String ACCOUNT_PATTERN = "mp_acct_[a-z0-9_]{1,24}";
    private static final String ACCOUNT_DESCRIPTION =
            "Synthetic processor account, for example mp_acct_live (the default for live webhook postings)";

    private final LedgerInvariantService invariants;
    private final LedgerQueries queries;
    private final LedgerProperties properties;
    private final Clock clock;

    public LedgerController(
            LedgerInvariantService invariants, LedgerQueries queries, LedgerProperties properties, Clock clock) {
        this.invariants = invariants;
        this.queries = queries;
        this.properties = properties;
        this.clock = clock;
    }

    // ---- DTOs --------------------------------------------------------------------------------------------------

    @Schema(name = "InvariantResult")
    public record InvariantResultResponse(
            @Schema(example = "I7") String code,
            @Schema(example = "PROCESSOR_RECEIVABLE_TIES") String name,
            String title,
            InvariantStatus status,

            @Schema(nullable = true, description = "What the check expects, in cents or as a count")
            Long expectedMinor,

            @Schema(nullable = true, description = "What the ledger shows, in the same unit")
            Long actualMinor,

            String detail,
            String howChecked,

            @Schema(description = "Entry, order or break ids that break the rule, at most 20")
            List<String> offendingRefs) {

        static InvariantResultResponse from(InvariantResult r) {
            return new InvariantResultResponse(
                    r.code().id(),
                    r.code().name(),
                    r.code().title(),
                    r.status(),
                    r.expectedMinor(),
                    r.actualMinor(),
                    r.detail(),
                    r.code().howChecked(),
                    r.offendingRefs());
        }
    }

    @Schema(name = "InvariantReport")
    public record InvariantReport(
            String processorAccountId,
            Instant evaluatedAt,
            int passed,
            int failed,
            int notApplicable,
            List<InvariantResultResponse> results) {}

    @Schema(name = "TrialBalanceRow")
    public record TrialBalanceRowResponse(
            @Schema(example = "1100") String accountCode,
            String name,
            @Schema(example = "ASSET") String accountType,
            @Schema(example = "D") String normalSide,
            long debitsMinor,
            long creditsMinor,

            @Schema(description = "Debits minus credits (debit-positive)")
            long balanceMinor) {}

    @Schema(name = "TrialBalance")
    public record TrialBalance(
            String processorAccountId,
            List<TrialBalanceRowResponse> rows,
            long totalDebitsMinor,
            long totalCreditsMinor) {}

    @Schema(name = "JournalLine")
    public record JournalLineResponse(
            int lineNo,
            @Schema(example = "1100") String accountCode,

            @Schema(
                    example = "D",
                    allowableValues = {"D", "C"})
            String side,

            @Schema(description = "Always positive; the side gives the direction")
            long amountMinor,

            @Schema(example = "USD") String currency) {}

    @Schema(name = "JournalEntry")
    public record JournalEntryResponse(
            UUID id,
            EntryType entryType,
            @Schema(example = "PAYMENT_EVENT") String sourceType,
            String sourceId,
            String processorAccountId,
            @Schema(nullable = true) UUID orderId,
            @Schema(nullable = true) String paymentId,
            @Schema(nullable = true) String payoutId,
            @Schema(nullable = true) UUID reversesEntryId,
            String description,
            Instant effectiveAt,
            List<JournalLineResponse> lines) {

        static JournalEntryResponse from(JournalEntry e) {
            List<JournalLineResponse> lines = new ArrayList<>();
            for (int i = 0; i < e.lines().size(); i++) {
                JournalLine l = e.lines().get(i);
                lines.add(new JournalLineResponse(
                        i + 1,
                        l.account().code(),
                        l.side().code(),
                        l.amount().amountMinor(),
                        l.amount().currency()));
            }
            return new JournalEntryResponse(
                    e.id(),
                    e.type(),
                    e.sourceType(),
                    e.sourceId(),
                    e.processorAccountId(),
                    e.orderId(),
                    e.paymentId(),
                    e.payoutId(),
                    e.reversesEntryId(),
                    e.description(),
                    e.effectiveAt(),
                    List.copyOf(lines));
        }
    }

    @Schema(name = "JournalEntryList")
    public record JournalEntryList(List<JournalEntryResponse> entries) {}

    // ---- endpoints ---------------------------------------------------------------------------------------------

    @GetMapping("/invariants")
    @Operation(
            summary = "Evaluate the ledger invariants I1 to I10",
            description = "I1 to I6 cover the whole journal; I7 to I9 tie one processor account to MockPay's"
                    + " settlement file and the bank statement and are NOT_APPLICABLE until those exist.")
    @ApiResponse(
            responseCode = "200",
            description = "The checklist",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = InvariantReport.class)))
    @ApiResponse(
            responseCode = "400",
            description = "Invalid processorAccountId",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    InvariantReport invariants(
            @Parameter(description = ACCOUNT_DESCRIPTION)
                    @RequestParam(required = false)
                    @Size(max = 32)
                    @Pattern(regexp = ACCOUNT_PATTERN)
                    String processorAccountId) {
        String account = accountOrDefault(processorAccountId);
        List<InvariantResult> results = invariants.evaluate(account);
        return new InvariantReport(
                account,
                clock.instant(),
                count(results, InvariantStatus.PASS),
                count(results, InvariantStatus.FAIL),
                count(results, InvariantStatus.NOT_APPLICABLE),
                results.stream().map(InvariantResultResponse::from).toList());
    }

    @GetMapping("/trial-balance")
    @Operation(summary = "The trial balance of one processor account: every account with its debits and credits")
    @ApiResponse(
            responseCode = "200",
            description = "The trial balance",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TrialBalance.class)))
    @ApiResponse(
            responseCode = "400",
            description = "Invalid processorAccountId",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    TrialBalance trialBalance(
            @Parameter(description = ACCOUNT_DESCRIPTION)
                    @RequestParam(required = false)
                    @Size(max = 32)
                    @Pattern(regexp = ACCOUNT_PATTERN)
                    String processorAccountId) {
        String account = accountOrDefault(processorAccountId);
        List<LedgerQueries.TrialBalanceRow> rows = queries.trialBalance(account);
        long debits = 0;
        long credits = 0;
        for (LedgerQueries.TrialBalanceRow row : rows) {
            debits = Math.addExact(debits, row.debitsMinor());
            credits = Math.addExact(credits, row.creditsMinor());
        }
        return new TrialBalance(
                account,
                rows.stream()
                        .map(r -> new TrialBalanceRowResponse(
                                r.accountCode(),
                                r.name(),
                                r.accountType(),
                                r.normalSide(),
                                r.debitsMinor(),
                                r.creditsMinor(),
                                r.balanceMinor()))
                        .toList(),
                debits,
                credits);
    }

    @GetMapping("/entries")
    @Operation(
            summary = "Journal entries, newest first",
            description = "Every filter is optional; without processorAccountId, entries of every account are listed.")
    @ApiResponse(
            responseCode = "200",
            description = "Matching entries with their lines",
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = JournalEntryList.class)))
    @ApiResponse(
            responseCode = "400",
            description = "Invalid filter or limit",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    JournalEntryList entries(
            @Parameter(description = "Only entries for this order") @RequestParam(required = false) UUID orderId,
            @Parameter(description = "Only entries for this MockPay payment id")
                    @RequestParam(required = false)
                    @Size(max = 64)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String paymentId,
            @Parameter(description = ACCOUNT_DESCRIPTION)
                    @RequestParam(required = false)
                    @Size(max = 32)
                    @Pattern(regexp = ACCOUNT_PATTERN)
                    String processorAccountId,
            @Parameter(description = "At most this many entries, 1 to 200")
                    @RequestParam(defaultValue = "50")
                    @Min(1)
                    @Max(200)
                    int limit) {
        return new JournalEntryList(queries.entries(orderId, paymentId, processorAccountId, limit).stream()
                .map(JournalEntryResponse::from)
                .toList());
    }

    private String accountOrDefault(String processorAccountId) {
        return processorAccountId == null ? properties.processorAccountId() : processorAccountId;
    }

    private static int count(List<InvariantResult> results, InvariantStatus status) {
        return (int) results.stream().filter(r -> r.status() == status).count();
    }
}
