package com.specshield.ledgerline.application;

import java.util.UUID;

/**
 * What ingesting one source file did.
 *
 * @param id the stored file or statement: the new one, or for a duplicate the one stored earlier
 * @param rows settlement lines or statement lines in the file (0 for a duplicate)
 * @param entriesPosted journal entries the ingest posted (0 for a duplicate and for bank statements)
 * @param supersededId the statement this correction superseded, or null
 */
public record IngestResult(Outcome outcome, UUID id, int rows, int entriesPosted, UUID supersededId) {

    public enum Outcome {
        INGESTED,
        DUPLICATE
    }

    static IngestResult duplicate(UUID id) {
        return new IngestResult(Outcome.DUPLICATE, id, 0, 0, null);
    }
}
