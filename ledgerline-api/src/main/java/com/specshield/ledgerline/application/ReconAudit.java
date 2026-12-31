package com.specshield.ledgerline.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The audit rows and file digests shared by the settlement and bank statement ingests. */
@Component
class ReconAudit {

    static final String ACTOR = "recon";
    static final String FILE_INGESTED = "RECON_FILE_INGESTED";
    static final String FILE_DUPLICATE_IGNORED = "RECON_FILE_DUPLICATE_IGNORED";

    private final AuditTrail audit;
    private final Clock clock;
    private final JsonMapper json;

    ReconAudit(AuditTrail audit, Clock clock, JsonMapper json) {
        this.audit = audit;
        this.clock = clock;
        this.json = json;
    }

    /** The lowercase hex SHA-256 of the UTF-8 bytes. */
    static String sha256(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java platform", e);
        }
    }

    void append(String kind, Map<String, Object> detail) {
        append(kind, ACTOR, detail);
    }

    void append(String kind, String actor, Map<String, Object> detail) {
        audit.append(new AuditRecord(
                null,
                null,
                kind,
                json.writeValueAsString(detail),
                actor,
                MDC.get(OrderService.CORRELATION_ID_MDC_KEY),
                clock.instant()));
    }
}
