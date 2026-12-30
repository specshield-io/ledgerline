package com.specshield.ledgerline.domain.ledger;

import java.util.List;
import java.util.Objects;

/**
 * The result of one invariant check.
 *
 * @param expectedMinor what the check expects, in cents or as a count (null when not applicable)
 * @param actualMinor what the ledger shows, in the same unit (null when not applicable)
 * @param offendingRefs entry, order or break ids that break the rule, at most {@value #MAX_REFS}
 */
public record InvariantResult(
        InvariantCode code,
        InvariantStatus status,
        Long expectedMinor,
        Long actualMinor,
        String detail,
        List<String> offendingRefs) {

    public static final int MAX_REFS = 20;

    public InvariantResult {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(detail, "detail");
        offendingRefs = offendingRefs == null
                ? List.of()
                : List.copyOf(offendingRefs.subList(0, Math.min(offendingRefs.size(), MAX_REFS)));
    }
}
