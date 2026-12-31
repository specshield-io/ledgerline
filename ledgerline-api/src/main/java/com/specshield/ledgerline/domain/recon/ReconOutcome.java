package com.specshield.ledgerline.domain.recon;

import java.util.List;

/** What the matcher decided, each list in a stable order. */
public record ReconOutcome(
        List<MatchResult> matches,
        List<BreakDraft> breaks,
        List<PostingRequest> postings,
        List<ReconcilingItem> reconcilingItems) {

    public ReconOutcome {
        matches = List.copyOf(matches);
        breaks = List.copyOf(breaks);
        postings = List.copyOf(postings);
        reconcilingItems = List.copyOf(reconcilingItems);
    }
}
