package com.specshield.ledgerline.domain.recon;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Synthetic ids for a scenario dataset, derived from SHA-256 of {@code processorAccountId:kind:n}, so the same account
 * always gets the same ids and two accounts never share one.
 */
public final class DeterministicIds {

    private static final long SEVEN_DIGITS = 10_000_000L;

    private DeterministicIds() {}

    static byte[] digest(String processorAccountId, String kind, int n) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest((processorAccountId + ":" + kind + ":" + n).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java platform", e);
        }
    }

    private static String hex24(String acct, String kind, int n) {
        return HexFormat.of().formatHex(digest(acct, kind, n)).substring(0, 24);
    }

    /** Seven decimal digits from the digest's first eight bytes. */
    private static String digits7(String acct, String kind, int n) {
        byte[] d = digest(acct, kind, n);
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (d[i] & 0xff);
        }
        return String.format("%07d", Math.floorMod(value, SEVEN_DIGITS));
    }

    public static UUID orderId(String acct, int n) {
        return UUID.nameUUIDFromBytes((acct + ":order:" + n).getBytes(StandardCharsets.UTF_8));
    }

    public static String paymentId(String acct, int n) {
        return "mp_" + hex24(acct, "payment", n);
    }

    /** {@code kind} tells the balance transactions of one order apart: charge, refund, dispute, reversal. */
    public static String balanceTransactionId(String acct, String kind, int n) {
        return "txn_" + hex24(acct, "txn-" + kind, n);
    }

    public static String payoutId(String acct, int n) {
        return "po_" + hex24(acct, "payout", n);
    }

    /** 15 digits: {@code 00000001} and seven more. */
    public static String traceId(String acct, int n) {
        return "00000001" + digits7(acct, "trace", n);
    }

    /** {@code P} and seven digits. */
    public static String bankRef(String acct, int n) {
        return "P" + digits7(acct, "bankref", n);
    }
}
