package com.specshield.ledgerline.domain.recon;

import java.util.Map;
import java.util.Set;

/**
 * The operator transitions of a break (ADR 0007, D10), as pure functions. Each returns the next status or throws
 * {@link BreakTransitionException} with the reason. Terminal statuses (RESOLVED, WRITTEN_OFF, AUTO_CLEARED) accept
 * nothing.
 *
 * <pre>
 * OPEN --assign--> INVESTIGATING
 * OPEN | INVESTIGATING --propose--> RESOLVED, or PENDING_APPROVAL when approval is required
 * PENDING_APPROVAL --approve--> RESOLVED (WRITTEN_OFF for a write-off); --reject--> INVESTIGATING
 * </pre>
 */
public final class BreakLifecycle {

    static final Set<BreakStatus> TERMINAL =
            Set.of(BreakStatus.RESOLVED, BreakStatus.WRITTEN_OFF, BreakStatus.AUTO_CLEARED);

    private BreakLifecycle() {}

    public static LifecycleDecision assign(BreakStatus current) {
        notTerminal(current);
        if (current != BreakStatus.OPEN) {
            throw new BreakTransitionException("only an OPEN break can be assigned; this one is " + current);
        }
        return new LifecycleDecision(BreakStatus.INVESTIGATING, false);
    }

    /**
     * @param amountMinor the break's amount, compared with the approval threshold
     * @param ledgerEffects the break's effects; a write-off needs exactly one account
     * @param candidateRef the picked candidate, required for MATCHED_MANUALLY
     */
    public static LifecycleDecision propose(
            BreakType type,
            BreakStatus current,
            ResolutionCode code,
            long amountMinor,
            long approvalThresholdMinor,
            Map<String, Long> ledgerEffects,
            String candidateRef) {
        notTerminal(current);
        if (current != BreakStatus.OPEN && current != BreakStatus.INVESTIGATING) {
            throw new BreakTransitionException(
                    "only an OPEN or INVESTIGATING break takes a proposal; this one is " + current);
        }
        if (!ResolutionPolicy.allowed(type).contains(code)) {
            throw new BreakTransitionException(
                    code + " is not allowed for " + type + "; allowed: " + ResolutionPolicy.allowed(type));
        }
        if (ResolutionPolicy.requiresCandidate(code) && (candidateRef == null || candidateRef.isBlank())) {
            throw new BreakTransitionException(code + " needs the candidate it picks (candidateRef)");
        }
        if (code == ResolutionCode.WRITE_OFF && ledgerEffects.size() != 1) {
            throw new BreakTransitionException(
                    "a write-off needs exactly one account in the ledger effects, found " + ledgerEffects.size());
        }
        boolean approval = ResolutionPolicy.requiresApproval(code, amountMinor, approvalThresholdMinor);
        return new LifecycleDecision(approval ? BreakStatus.PENDING_APPROVAL : BreakStatus.RESOLVED, approval);
    }

    /** @throws FourEyesViolationException when the approver proposed it */
    public static LifecycleDecision approve(
            BreakStatus current, ResolutionCode code, String proposedBy, String approver) {
        pending(current, "approved");
        if (approver.equals(proposedBy)) {
            throw new FourEyesViolationException();
        }
        return new LifecycleDecision(
                code == ResolutionCode.WRITE_OFF ? BreakStatus.WRITTEN_OFF : BreakStatus.RESOLVED, false);
    }

    public static LifecycleDecision reject(BreakStatus current, String note) {
        pending(current, "rejected");
        if (note == null || note.isBlank()) {
            throw new BreakTransitionException("a rejection needs a note saying why");
        }
        return new LifecycleDecision(BreakStatus.INVESTIGATING, false);
    }

    private static void pending(BreakStatus current, String verb) {
        notTerminal(current);
        if (current != BreakStatus.PENDING_APPROVAL) {
            throw new BreakTransitionException(
                    "only a PENDING_APPROVAL break can be " + verb + "; this one is " + current);
        }
    }

    private static void notTerminal(BreakStatus current) {
        if (TERMINAL.contains(current)) {
            throw new BreakTransitionException("the break is " + current + ", which is final");
        }
    }
}
