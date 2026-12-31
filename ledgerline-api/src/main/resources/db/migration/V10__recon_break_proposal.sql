-- Ledgerline V10: the candidate a MATCHED_MANUALLY proposal picks (ADR 0007, D10). A proposal at or above the approval
-- threshold waits for a second person, so the picked bank line has to be kept until then. NULL for every other code.

ALTER TABLE recon_breaks ADD COLUMN proposed_candidate_ref varchar(32) NULL;
