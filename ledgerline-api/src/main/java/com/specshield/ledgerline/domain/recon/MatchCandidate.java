package com.specshield.ledgerline.domain.recon;

import java.time.LocalDate;
import java.util.List;

/** A possible match the matcher did not pick, shown to the operator with its score and the reasons for it. */
public record MatchCandidate(String ref, long amountMinor, LocalDate date, int score, List<String> reasons) {

    public MatchCandidate {
        reasons = List.copyOf(reasons);
    }
}
