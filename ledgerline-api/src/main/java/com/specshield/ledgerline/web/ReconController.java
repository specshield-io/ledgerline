package com.specshield.ledgerline.web;

import com.specshield.ledgerline.application.BreakStore.BreakEvent;
import com.specshield.ledgerline.application.BreakStore.BreakFilter;
import com.specshield.ledgerline.application.BreakStore.StoredBreak;
import com.specshield.ledgerline.application.IngestResult;
import com.specshield.ledgerline.application.ReconQueryService;
import com.specshield.ledgerline.application.ReconQueryService.BreakDetail;
import com.specshield.ledgerline.application.ReconQueryService.BreakView;
import com.specshield.ledgerline.application.ReconQueryService.FileContent;
import com.specshield.ledgerline.application.ReconQueryService.RunDetail;
import com.specshield.ledgerline.application.ReconReport;
import com.specshield.ledgerline.application.ReconReportService;
import com.specshield.ledgerline.application.ReconRunStore.ReconRun;
import com.specshield.ledgerline.application.ReconRunStore.RunStatus;
import com.specshield.ledgerline.application.ReconScenarioService;
import com.specshield.ledgerline.application.ReconScenarioService.BankDayDelivered;
import com.specshield.ledgerline.application.ReconScenarioService.RunAccepted;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BreakLayer;
import com.specshield.ledgerline.domain.recon.BreakStatus;
import com.specshield.ledgerline.domain.recon.BreakType;
import com.specshield.ledgerline.domain.recon.Direction;
import com.specshield.ledgerline.domain.recon.MatchRule;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ReconScenario;
import com.specshield.ledgerline.domain.recon.ReconcilingItem;
import com.specshield.ledgerline.domain.recon.ReportDocument;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.domain.recon.Severity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/recon")
@Tag(
        name = "Reconciliation",
        description = "Run a deterministic three-way reconciliation scenario (ledger, MockPay settlement file, bank"
                + " statement) on a fresh synthetic processor account, then read its runs, breaks and files. Public;"
                + " starts and bank-day advances are limited to 10 per minute per client. Amounts are cents (USD).")
public class ReconController {

    private static final String PROBLEM = "application/problem+json";
    private static final String KEY_DESCRIPTION =
            "Unique key for this request (8-128 characters, [A-Za-z0-9_-]); repeating it returns the same answer";

    private final ReconScenarioService scenarios;
    private final ReconQueryService queries;
    private final ReconReportService reports;

    public ReconController(ReconScenarioService scenarios, ReconQueryService queries, ReconReportService reports) {
        this.scenarios = scenarios;
        this.queries = queries;
        this.reports = reports;
    }

    // ---- DTOs --------------------------------------------------------------------------------------------------

    @Schema(name = "ReconScenario")
    public record ScenarioResponse(
            @Schema(example = "fee-drift") String slug, String title, String description, String watchFor) {}

    @Schema(name = "ReconRunAccepted")
    public record RunAcceptedResponse(
            @Schema(description = "Poll GET /api/v1/recon/runs/{runId} until COMPLETED or FAILED")
            UUID runId,

            @Schema(example = "fee-drift") String scenario,
            @Schema(example = "mp_acct_7f3a9c21") String processorAccountId,
            RunStatus status) {}

    @Schema(name = "ReconBankDayAdvanced")
    public record BankDayResponse(
            UUID runId,
            int bankDaysDelivered,

            @Schema(description = "DUPLICATE when the bank resent a file already received")
            IngestResult.Outcome outcome,

            UUID statementId) {}

    @Schema(name = "ReconRunSummary")
    public record RunSummary(
            UUID id,
            @Schema(nullable = true) String scenario,
            String processorAccountId,
            LocalDate businessDate,
            RunStatus status,
            Instant startedAt,
            @Schema(nullable = true) Instant finishedAt,

            @Schema(description = "Run figures, all integers (cents, counts or basis points)")
            Map<String, Long> stats) {

        static RunSummary from(ReconRun r) {
            return new RunSummary(
                    r.id(),
                    r.scenario(),
                    r.processorAccountId(),
                    r.businessDate(),
                    r.status(),
                    r.startedAt(),
                    r.finishedAt(),
                    r.stats());
        }
    }

    @Schema(name = "ReconcilingItem")
    public record ReconcilingItemResponse(
            @Schema(allowableValues = {"CAPTURED_AFTER_CUTOFF", "IN_TRANSIT"})
            String kind,

            String ref,
            long amountMinor,
            @Schema(nullable = true) LocalDate expectedBy) {

        static ReconcilingItemResponse from(ReconcilingItem i) {
            return new ReconcilingItemResponse(i.kind(), i.ref(), i.amountMinor(), i.expectedBy());
        }
    }

    @Schema(name = "ReconRunDetail")
    public record RunDetailResponse(
            UUID id,
            @Schema(nullable = true) String scenario,
            String processorAccountId,
            LocalDate businessDate,
            RunStatus status,
            Instant startedAt,
            @Schema(nullable = true) Instant finishedAt,
            Map<String, Long> stats,
            @Schema(nullable = true) String failureDetail,
            @Schema(nullable = true) String settlementFileName,
            @Schema(nullable = true) String bankFileName,
            @Schema(nullable = true) BankFormat bankFormat,
            @Schema(nullable = true) LocalDate bankStatementAsOf,
            int bankDaysDelivered,
            @Schema(nullable = true) Integer bankDaysTotal,
            List<ReconcilingItemResponse> reconcilingItems,
            @Schema(nullable = true) String preparedBy,
            @Schema(nullable = true) Instant preparedAt,
            @Schema(nullable = true) String reviewedBy,
            @Schema(nullable = true) Instant reviewedAt,
            @Schema(nullable = true) String reportSha256) {

        static RunDetailResponse from(RunDetail d) {
            ReconRun r = d.run();
            return new RunDetailResponse(
                    r.id(),
                    r.scenario(),
                    r.processorAccountId(),
                    r.businessDate(),
                    r.status(),
                    r.startedAt(),
                    r.finishedAt(),
                    r.stats(),
                    r.failureDetail(),
                    d.settlementFileName(),
                    d.bankFileName(),
                    d.bankFormat(),
                    d.bankStatementAsOf(),
                    d.bankDaysDelivered(),
                    d.bankDaysTotal(),
                    d.reconcilingItems().stream()
                            .map(ReconcilingItemResponse::from)
                            .toList(),
                    d.signoff().preparedBy(),
                    d.signoff().preparedAt(),
                    d.signoff().reviewedBy(),
                    d.signoff().reviewedAt(),
                    d.signoff().reportSha256());
        }
    }

    @Schema(name = "ReconBreakRow")
    public record BreakRow(
            long id,
            BreakLayer layer,
            BreakType breakType,
            Severity severity,
            BreakStatus status,
            OwnerTeam ownerTeam,
            @Schema(nullable = true) UUID orderId,
            @Schema(nullable = true) String paymentId,
            @Schema(nullable = true) String payoutId,
            @Schema(nullable = true) Long expectedMinor,
            @Schema(nullable = true) Long actualMinor,

            @Schema(description = "abs(actual - expected), or abs of the side that is known")
            long amountMinor,

            @Schema(description = "Signed, debit-positive cents by clearing account code that booking the fix moves")
            Map<String, Long> ledgerEffects,

            Instant openedAt,
            int ageBusinessDays,

            @Schema(allowableValues = {"0-1", "2-3", "4-7", "8-30", ">30"})
            String agingBucket,

            Instant slaDueAt,
            boolean slaBreached,
            @Schema(nullable = true) LocalDate expectedBy,
            @Schema(nullable = true) String suggestedAction,
            @Schema(nullable = true) Integer topCandidateScore,
            @Schema(nullable = true) ResolutionCode resolutionCode,

            @Schema(description = "Optimistic version; send it with an admin action on the break")
            long version) {

        static BreakRow from(BreakView v) {
            StoredBreak b = v.stored();
            return new BreakRow(
                    b.id(),
                    b.layer(),
                    b.type(),
                    b.severity(),
                    b.status(),
                    b.ownerTeam(),
                    b.orderId(),
                    b.paymentId(),
                    b.payoutId(),
                    b.expectedMinor(),
                    b.actualMinor(),
                    b.amountMinor(),
                    b.ledgerEffects(),
                    b.openedAt(),
                    v.ageBusinessDays(),
                    v.agingBucket(),
                    b.slaDueAt(),
                    v.slaBreached(),
                    b.expectedBy(),
                    b.suggestedAction(),
                    v.topCandidateScore(),
                    b.resolutionCode(),
                    b.version());
        }
    }

    @Schema(name = "ReconLedgerLine")
    public record LedgerLineResponse(
            @Schema(example = "1100") String accountCode,
            @Schema(allowableValues = {"D", "C"}) String side,
            long amountMinor) {}

    @Schema(name = "ReconLedgerSide")
    public record LedgerSide(
            UUID entryId,
            EntryType entryType,

            @Schema(nullable = true, description = "Signed, as MockPay would show it; null for entry types L1 skips")
            Long gross,

            @Schema(nullable = true) Long fee,
            @Schema(nullable = true) Long net,
            Instant effectiveAt,
            List<LedgerLineResponse> lines) {}

    @Schema(name = "ReconProcessorSide")
    public record ProcessorSide(
            long lineId,
            String balanceTransactionId,
            @Schema(example = "charge") String category,
            long gross,
            long fee,
            long net,
            @Schema(nullable = true) String payoutId,
            Instant createdAt) {}

    @Schema(name = "ReconBankSide")
    public record BankSide(
            long lineId,
            @Schema(example = "165") String typeCode,
            Direction direction,

            @Schema(description = "Positive cents; the direction gives the sign")
            long amount,

            LocalDate valueDate,
            String bankRef,
            @Schema(nullable = true) String customerRef,
            String text) {}

    @Schema(name = "ReconMatchCandidate")
    public record CandidateResponse(String ref, long amountMinor, LocalDate date, int score, List<String> reasons) {}

    @Schema(name = "ReconRuleAttempt")
    public record RuleAttemptResponse(
            MatchRule rule, @Schema(example = "FEE_DIFFERS") String result, String detail) {}

    @Schema(name = "ReconBreakEvent")
    public record EventResponse(
            @Schema(example = "OPENED") String event,
            @Schema(nullable = true) String fromStatus,
            String toStatus,
            String actor,
            @Schema(nullable = true) String note,
            Instant createdAt) {}

    @Schema(name = "ReconBreakDetail")
    public record BreakDetailResponse(
            long id,
            BreakLayer layer,
            BreakType breakType,
            Severity severity,
            BreakStatus status,
            OwnerTeam ownerTeam,
            @Schema(nullable = true) UUID orderId,
            @Schema(nullable = true) String paymentId,
            @Schema(nullable = true) String payoutId,
            @Schema(nullable = true) Long expectedMinor,
            @Schema(nullable = true) Long actualMinor,
            long amountMinor,
            Map<String, Long> ledgerEffects,
            Instant openedAt,
            int ageBusinessDays,

            @Schema(allowableValues = {"0-1", "2-3", "4-7", "8-30", ">30"})
            String agingBucket,

            Instant slaDueAt,
            boolean slaBreached,
            @Schema(nullable = true) LocalDate expectedBy,
            @Schema(nullable = true) String suggestedAction,
            @Schema(nullable = true) Integer topCandidateScore,
            @Schema(nullable = true) ResolutionCode resolutionCode,
            @Schema(nullable = true) LedgerSide ledgerSide,
            @Schema(nullable = true) ProcessorSide processorSide,
            @Schema(nullable = true) BankSide bankSide,
            List<CandidateResponse> candidates,
            List<RuleAttemptResponse> rulesTried,
            List<EventResponse> events,

            @Schema(description = "Resolution codes an operator may propose now (empty once proposed or closed)")
            List<ResolutionCode> allowedResolutionCodes,

            @Schema(description = "Of those, the codes that would need a second person's approval at this amount")
            List<ResolutionCode> requiresApprovalFor,

            @Schema(description = "Optimistic version; send it with an admin action on the break")
            long version,

            @Schema(nullable = true) String resolutionNote,
            @Schema(nullable = true) String proposedBy,
            @Schema(nullable = true) Instant proposedAt,

            @Schema(nullable = true, description = "The bank line a MATCHED_MANUALLY proposal picks")
            String proposedCandidateRef,

            @Schema(nullable = true) String approvedBy,
            @Schema(nullable = true) Instant approvedAt,

            @Schema(nullable = true, description = "The journal entry the resolution booked")
            UUID adjustmentEntryId) {

        static BreakDetailResponse from(BreakDetail d) {
            BreakRow row = BreakRow.from(d.view());
            StoredBreak b = d.view().stored();
            LedgerSide ledger = d.entry() == null
                    ? null
                    : new LedgerSide(
                            d.entry().id(),
                            d.entry().type(),
                            d.ledgerItem() == null ? null : d.ledgerItem().grossMinor(),
                            d.ledgerItem() == null ? null : d.ledgerItem().feeMinor(),
                            d.ledgerItem() == null ? null : d.ledgerItem().netMinor(),
                            d.entry().effectiveAt(),
                            d.entry().lines().stream()
                                    .map(BreakDetailResponse::line)
                                    .toList());
            ProcessorSide processor = d.settlementLine() == null
                    ? null
                    : new ProcessorSide(
                            d.settlementLine().id(),
                            d.settlementLine().balanceTransactionId(),
                            d.settlementLine().category().wire(),
                            d.settlementLine().grossMinor(),
                            d.settlementLine().feeMinor(),
                            d.settlementLine().netMinor(),
                            d.settlementLine().payoutId(),
                            d.settlementLine().createdAt());
            BankSide bank = d.bankLine() == null
                    ? null
                    : new BankSide(
                            d.bankLine().id(),
                            d.bankLine().typeCode(),
                            d.bankLine().direction(),
                            d.bankLine().amountMinor(),
                            d.bankLine().valueDate(),
                            d.bankLine().bankRef(),
                            d.bankLine().customerRef(),
                            d.bankLine().text());
            return new BreakDetailResponse(
                    row.id(),
                    row.layer(),
                    row.breakType(),
                    row.severity(),
                    row.status(),
                    row.ownerTeam(),
                    row.orderId(),
                    row.paymentId(),
                    row.payoutId(),
                    row.expectedMinor(),
                    row.actualMinor(),
                    row.amountMinor(),
                    row.ledgerEffects(),
                    row.openedAt(),
                    row.ageBusinessDays(),
                    row.agingBucket(),
                    row.slaDueAt(),
                    row.slaBreached(),
                    row.expectedBy(),
                    row.suggestedAction(),
                    row.topCandidateScore(),
                    row.resolutionCode(),
                    ledger,
                    processor,
                    bank,
                    b.candidates().stream()
                            .map(c -> new CandidateResponse(c.ref(), c.amountMinor(), c.date(), c.score(), c.reasons()))
                            .toList(),
                    b.rulesTried().stream()
                            .map(a -> new RuleAttemptResponse(a.rule(), a.result(), a.detail()))
                            .toList(),
                    d.events().stream().map(BreakDetailResponse::event).toList(),
                    d.allowedResolutionCodes(),
                    d.requiresApprovalFor(),
                    b.version(),
                    d.proposal() == null ? null : d.proposal().note(),
                    d.proposal() == null ? null : d.proposal().proposedBy(),
                    d.proposal() == null ? null : d.proposal().proposedAt(),
                    d.proposal() == null ? null : d.proposal().candidateRef(),
                    d.proposal() == null ? null : d.proposal().approvedBy(),
                    d.proposal() == null ? null : d.proposal().approvedAt(),
                    d.proposal() == null ? null : d.proposal().adjustmentEntryId());
        }

        private static LedgerLineResponse line(JournalLine l) {
            return new LedgerLineResponse(
                    l.account().code(), l.side().code(), l.amount().amountMinor());
        }

        private static EventResponse event(BreakEvent e) {
            return new EventResponse(e.event(), e.fromStatus(), e.toStatus(), e.actor(), e.note(), e.createdAt());
        }
    }

    @Schema(
            name = "ReconReport",
            description = "The daily reconciliation report of a run: three-way proof, MockPay roll-forward, match"
                    + " results, aging, reconciling items, top open breaks, adjustments, invariants and sign-off")
    public record ReportResponse(
            ReportDocument.ReportHeader header,
            List<ReportDocument.ReportProof> proofs,
            @Schema(nullable = true) ReportDocument.ReportRollForward processorRollForward,
            List<ReportDocument.ReportLayerResult> matchResults,
            long autoMatchRateCountBps,
            long autoMatchRateValueBps,
            List<ReportDocument.ReportAgingRow> breaksByTypeAndAge,

            @Schema(description = "CAPTURED_AFTER_CUTOFF, IN_TRANSIT, SUSPENSE and CLAIM_OUTSTANDING items")
            List<ReportDocument.ReportItem> reconcilingItems,

            List<ReportDocument.ReportOpenBreak> topOpenBreaks,
            List<ReportDocument.ReportAdjustment> adjustments,
            List<LedgerController.InvariantResultResponse> invariants,
            ReportDocument.ReportSignOff signOff) {

        static ReportResponse from(ReconReport r) {
            return new ReportResponse(
                    r.header(),
                    r.proofs(),
                    r.processorRollForward(),
                    r.matchResults(),
                    r.autoMatchRateCountBps(),
                    r.autoMatchRateValueBps(),
                    r.breaksByTypeAndAge(),
                    r.reconcilingItems(),
                    r.topOpenBreaks(),
                    r.adjustments(),
                    r.invariants().stream()
                            .map(LedgerController.InvariantResultResponse::from)
                            .toList(),
                    r.signOff());
        }
    }

    // ---- endpoints ---------------------------------------------------------------------------------------------

    @GetMapping("/scenarios")
    @Operation(summary = "List the reconciliation scenarios")
    @ApiResponse(
            responseCode = "200",
            description = "Every scenario",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = ScenarioResponse.class))))
    List<ScenarioResponse> reconScenarios() {
        return Arrays.stream(ReconScenario.values())
                .map(s -> new ScenarioResponse(s.slug(), s.title(), s.description(), s.watchFor()))
                .toList();
    }

    @PostMapping("/scenarios/{slug}")
    @Operation(
            summary = "Start a reconciliation scenario",
            description = "Seeds the scenario's synthetic day on a fresh processor account, generates and ingests its"
                    + " MockPay settlement file and first bank statement, and reconciles them. Returns at once; the"
                    + " run continues in the background.")
    @ApiResponse(
            responseCode = "202",
            description = "Started (or the replayed response)",
            headers = @Header(name = "Location", description = "The run"),
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RunAcceptedResponse.class)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown scenario",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "429",
            description = "Too many starts from this client (Retry-After)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "503",
            description = "The synthetic file generators are off in this deployment",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    ResponseEntity<RunAcceptedResponse> startReconScenario(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY_DESCRIPTION)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            @Parameter(description = "A slug from GET /api/v1/recon/scenarios, for example fee-drift") @PathVariable
                    String slug,
            @Parameter(description = "Bank statement format; the deployment's default when omitted")
                    @RequestParam(required = false)
                    BankFormat bankFormat) {
        RunAccepted run = scenarios.start(slug, bankFormat, "recon:" + slug);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/recon/runs/" + run.runId()))
                .body(new RunAcceptedResponse(run.runId(), run.scenario(), run.processorAccountId(), run.status()));
    }

    @GetMapping("/runs")
    @Operation(summary = "The latest 20 reconciliation runs, newest first")
    @ApiResponse(
            responseCode = "200",
            description = "Runs",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = RunSummary.class))))
    List<RunSummary> reconRuns() {
        return queries.recentRuns().stream().map(RunSummary::from).toList();
    }

    @GetMapping("/runs/{id}")
    @Operation(summary = "One reconciliation run with its files, bank days and reconciling items")
    @ApiResponse(
            responseCode = "200",
            description = "The run",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = RunDetailResponse.class)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    RunDetailResponse reconRun(@PathVariable UUID id) {
        return RunDetailResponse.from(queries.detail(id));
    }

    @PostMapping("/runs/{id}/advance-bank-day")
    @Operation(
            summary = "Deliver the scenario's next bank statement and reconcile the bank layer again",
            description = "A resent file is ignored as a duplicate; a correction supersedes the statement it corrects.")
    @ApiResponse(
            responseCode = "202",
            description = "Delivered (or the replayed response)",
            headers = @Header(name = "Location", description = "The run"),
            content =
                    @Content(mediaType = "application/json", schema = @Schema(implementation = BankDayResponse.class)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "409",
            description = "The run is still running, or has no further bank day",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "429",
            description = "Too many requests from this client (Retry-After)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "503",
            description = "The synthetic bank generator is off in this deployment",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    ResponseEntity<BankDayResponse> advanceBankDay(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY_DESCRIPTION)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            @PathVariable UUID id) {
        BankDayDelivered d = scenarios.advanceBankDay(id);
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/recon/runs/" + id))
                .body(new BankDayResponse(d.runId(), d.bankDaysDelivered(), d.outcome(), d.statementId()));
    }

    @GetMapping("/runs/{id}/breaks")
    @Operation(summary = "The run's breaks, with age, aging bucket and SLA")
    @ApiResponse(
            responseCode = "200",
            description = "Breaks by id",
            content =
                    @Content(
                            mediaType = "application/json",
                            array = @ArraySchema(schema = @Schema(implementation = BreakRow.class))))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    List<BreakRow> reconRunBreaks(
            @PathVariable UUID id,
            @RequestParam(required = false) BreakStatus status,
            @RequestParam(required = false) BreakType type,
            @RequestParam(required = false) BreakLayer layer) {
        return queries.breaks(id, new BreakFilter(status, type, layer)).stream()
                .map(BreakRow::from)
                .toList();
    }

    @GetMapping("/breaks/{id}")
    @Operation(summary = "One break with its ledger, processor and bank records, candidates, rules tried and history")
    @ApiResponse(
            responseCode = "200",
            description = "The break",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BreakDetailResponse.class)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown break",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    BreakDetailResponse reconBreak(@PathVariable long id) {
        return BreakDetailResponse.from(queries.breakDetail(id));
    }

    @GetMapping("/runs/{id}/files/settlement")
    @Operation(summary = "The run's MockPay itemized settlement CSV, as received")
    @ApiResponse(
            responseCode = "200",
            description = "The file",
            content = @Content(mediaType = "text/csv", schema = @Schema(type = "string")))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run, or no settlement file yet",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    ResponseEntity<String> reconSettlementFile(@PathVariable UUID id) {
        return file(queries.settlementFile(id));
    }

    @GetMapping("/runs/{id}/files/bank")
    @Operation(summary = "The run's current bank statement (BAI2 as text/plain, or CSV), as received")
    @ApiResponse(
            responseCode = "200",
            description = "The file",
            content = {
                @Content(mediaType = "text/plain", schema = @Schema(type = "string")),
                @Content(mediaType = "text/csv", schema = @Schema(type = "string"))
            })
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run, or no bank statement yet",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    ResponseEntity<String> reconBankFile(@PathVariable UUID id) {
        return file(queries.bankFile(id));
    }

    @GetMapping("/runs/{id}/report")
    @Operation(
            summary = "The run's daily reconciliation report, as JSON, Markdown or CSV (by Accept)",
            description = "application/json (the default) is the structured report; text/markdown the readable"
                    + " report, frozen verbatim once reviewed; text/csv one row per break. A reviewed report carries"
                    + " the X-Report-SHA256 header: the SHA-256 of its frozen Markdown.")
    @ApiResponse(
            responseCode = "200",
            description = "The report",
            headers =
                    @Header(
                            name = REPORT_SHA_HEADER,
                            description = "SHA-256 of the frozen Markdown; only once the report is reviewed"),
            content = {
                @Content(mediaType = "application/json", schema = @Schema(implementation = ReportResponse.class)),
                @Content(mediaType = "text/markdown", schema = @Schema(type = "string")),
                @Content(mediaType = "text/csv", schema = @Schema(type = "string"))
            })
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "406",
            description = "None of the three media types is acceptable",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    ResponseEntity<?> reconReport(
            @PathVariable UUID id,
            @Parameter(hidden = true) @RequestHeader(value = HttpHeaders.ACCEPT, required = false) String accept)
            throws HttpMediaTypeNotAcceptableException {
        MediaType chosen = chooseReportType(accept);
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        reports.lockedSha256(id).ifPresent(sha -> ok.header(REPORT_SHA_HEADER, sha));
        if (MARKDOWN.equals(chosen)) {
            return ok.contentType(withUtf8(MARKDOWN)).body(reports.markdown(id));
        }
        if (CSV.equals(chosen)) {
            return ok.contentType(withUtf8(CSV)).body(reports.csv(id));
        }
        return ok.contentType(MediaType.APPLICATION_JSON).body(ReportResponse.from(reports.build(id)));
    }

    static final String REPORT_SHA_HEADER = "X-Report-SHA256";
    static final MediaType MARKDOWN = MediaType.parseMediaType("text/markdown");
    static final MediaType CSV = MediaType.parseMediaType("text/csv");
    static final List<MediaType> REPORT_TYPES = List.of(MediaType.APPLICATION_JSON, MARKDOWN, CSV);

    /** The acceptable report type with the highest quality; JSON when the client accepts anything or says nothing. */
    static MediaType chooseReportType(String accept) throws HttpMediaTypeNotAcceptableException {
        if (accept == null || accept.isBlank()) {
            return MediaType.APPLICATION_JSON;
        }
        List<MediaType> requested;
        try {
            requested = new java.util.ArrayList<>(MediaType.parseMediaTypes(accept));
        } catch (org.springframework.http.InvalidMediaTypeException e) {
            return MediaType.APPLICATION_JSON;
        }
        MimeTypeUtils.sortBySpecificity(requested);
        requested.sort(Comparator.comparingDouble(MediaType::getQualityValue).reversed());
        for (MediaType wanted : requested) {
            if (wanted.getQualityValue() <= 0) {
                continue;
            }
            for (MediaType offered : REPORT_TYPES) {
                if (wanted.includes(offered)) {
                    return offered;
                }
            }
        }
        throw new HttpMediaTypeNotAcceptableException(REPORT_TYPES);
    }

    private static MediaType withUtf8(MediaType type) {
        return new MediaType(type, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static ResponseEntity<String> file(FileContent f) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(f.mediaType() + ";charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=" + f.fileName())
                .body(f.content());
    }
}
