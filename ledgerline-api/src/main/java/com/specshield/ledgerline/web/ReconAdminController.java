package com.specshield.ledgerline.web;

import com.specshield.ledgerline.application.BreakQueueService;
import com.specshield.ledgerline.application.ReconQueryService;
import com.specshield.ledgerline.application.ReconReportService;
import com.specshield.ledgerline.domain.recon.OwnerTeam;
import com.specshield.ledgerline.domain.recon.ResolutionCode;
import com.specshield.ledgerline.web.ReconController.BreakDetailResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/recon")
@Tag(
        name = "Reconciliation admin",
        description =
                "Work a reconciliation break: assign it, propose a resolution, and approve or reject the proposal."
                        + " ADMIN only. Adjustments, write-offs and any resolution at or above the approval threshold need a"
                        + " second ADMIN (four eyes).")
@SecurityRequirement(name = OpenApiSecurity.BASIC)
public class ReconAdminController {

    private static final String PROBLEM = "application/problem+json";
    private static final String ACTOR_PREFIX = "operator:";

    private final BreakQueueService queue;
    private final ReconQueryService queries;
    private final ReconReportService reports;

    public ReconAdminController(BreakQueueService queue, ReconQueryService queries, ReconReportService reports) {
        this.queue = queue;
        this.queries = queries;
        this.reports = reports;
    }

    @Schema(name = "ReconAssignRequest")
    public record AssignRequest(
            @NotNull OwnerTeam ownerTeam,
            @Schema(nullable = true) @Size(max = 500) String note,

            @Schema(description = "The break's current version") @NotNull @PositiveOrZero
            Long version) {}

    @Schema(name = "ReconProposeRequest")
    public record ProposeRequest(
            @NotNull ResolutionCode resolutionCode,
            @NotBlank @Size(min = 1, max = 500) String note,

            @Schema(nullable = true, description = "For MATCHED_MANUALLY: the ref of the picked candidate")
            @Size(max = 32)
            @Pattern(regexp = "[0-9]+")
            String candidateRef,

            @NotNull @PositiveOrZero Long version) {}

    @Schema(name = "ReconApproveRequest")
    public record ApproveRequest(
            @Schema(nullable = true) @Size(max = 500) String note,
            @NotNull @PositiveOrZero Long version) {}

    @Schema(name = "ReconRejectRequest")
    public record RejectRequest(
            @NotBlank @Size(min = 1, max = 500) String note,
            @NotNull @PositiveOrZero Long version) {}

    @PostMapping("/breaks/{id}/assign")
    @Operation(summary = "Assign an OPEN break to a team and start investigating it")
    @ApiResponse(
            responseCode = "200",
            description = "The break after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BreakDetailResponse.class)))
    @StandardErrors
    BreakDetailResponse assign(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable long id,
            @Valid @RequestBody AssignRequest body) {
        queue.assign(id, body.version(), body.ownerTeam(), body.note(), actor(principal));
        return detail(id);
    }

    @PostMapping("/breaks/{id}/propose")
    @Operation(
            summary = "Propose a resolution",
            description = "Resolved at once when it needs no approval; otherwise PENDING_APPROVAL until another ADMIN"
                    + " approves it.")
    @ApiResponse(
            responseCode = "200",
            description = "The break after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BreakDetailResponse.class)))
    @StandardErrors
    BreakDetailResponse propose(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable long id,
            @Valid @RequestBody ProposeRequest body) {
        queue.propose(id, body.version(), body.resolutionCode(), body.note(), body.candidateRef(), actor(principal));
        return detail(id);
    }

    @PostMapping("/breaks/{id}/approve")
    @Operation(
            summary = "Approve a pending resolution (a different ADMIN than the proposer)",
            description = "Books the resolution's journal entry, if any, and closes the break.")
    @ApiResponse(
            responseCode = "200",
            description = "The break after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BreakDetailResponse.class)))
    @StandardErrors
    BreakDetailResponse approve(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable long id,
            @Valid @RequestBody ApproveRequest body) {
        queue.approve(id, body.version(), body.note(), actor(principal));
        return detail(id);
    }

    @PostMapping("/breaks/{id}/reject")
    @Operation(summary = "Reject a pending resolution and send the break back to INVESTIGATING")
    @ApiResponse(
            responseCode = "200",
            description = "The break after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = BreakDetailResponse.class)))
    @StandardErrors
    BreakDetailResponse reject(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable long id,
            @Valid @RequestBody RejectRequest body) {
        queue.reject(id, body.version(), body.note(), actor(principal));
        return detail(id);
    }

    @PostMapping("/runs/{id}/prepare")
    @Operation(
            summary = "Prepare a COMPLETED run's daily report",
            description = "The preparer vouches for the report; a different ADMIN then reviews it.")
    @ApiResponse(
            responseCode = "200",
            description = "The run after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ReconController.RunDetailResponse.class)))
    @RunErrors
    ReconController.RunDetailResponse prepare(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable UUID id) {
        reports.prepare(id, actor(principal));
        return ReconController.RunDetailResponse.from(queries.detail(id));
    }

    @PostMapping("/runs/{id}/review")
    @Operation(
            summary = "Review a prepared report (a different ADMIN than the preparer)",
            description = "Freezes the Markdown report with the sign-off filled in and stores its SHA-256; the report"
                    + " endpoint then serves that text verbatim, with the X-Report-SHA256 header.")
    @ApiResponse(
            responseCode = "200",
            description = "The run after the change (or the replayed response)",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ReconController.RunDetailResponse.class)))
    @RunErrors
    ReconController.RunDetailResponse review(
            @Parameter(in = ParameterIn.HEADER, required = true, description = KEY)
                    @RequestHeader(IdempotencyFilter.HEADER)
                    @Size(min = 8, max = 128)
                    @Pattern(regexp = "[A-Za-z0-9_-]+")
                    String idempotencyKey,
            Principal principal,
            @PathVariable UUID id) {
        reports.review(id, actor(principal));
        return ReconController.RunDetailResponse.from(queries.detail(id));
    }

    private static final String KEY =
            "Unique key for this request (8-128 characters, [A-Za-z0-9_-]); repeating it returns the same answer";

    private static String actor(Principal principal) {
        return ACTOR_PREFIX + principal.getName();
    }

    private BreakDetailResponse detail(long id) {
        return BreakDetailResponse.from(queries.breakDetail(id));
    }

    /** The error answers every break action shares. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
    @ApiResponse(
            responseCode = "400",
            description = "Invalid body or missing Idempotency-Key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "401",
            description = "Not signed in",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "403",
            description = "Not an ADMIN",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown break",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "409",
            description = "Transition not allowed, stale version, or the approver proposed it (four eyes)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @interface StandardErrors {}

    /** The error answers the report sign-off actions share. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
    @ApiResponse(
            responseCode = "400",
            description = "Missing Idempotency-Key",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "401",
            description = "Not signed in",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "403",
            description = "Not an ADMIN",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown run",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @ApiResponse(
            responseCode = "409",
            description = "Not in a state to sign (recon-signoff-invalid), or the reviewer prepared it (four eyes)",
            content = @Content(mediaType = PROBLEM, schema = @Schema(ref = ProblemTypes.SCHEMA_REF)))
    @interface RunErrors {}
}
