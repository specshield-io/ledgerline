package com.specshield.ledgerline.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.domain.ledger.InvariantCode;
import com.specshield.ledgerline.domain.ledger.InvariantResult;
import com.specshield.ledgerline.domain.ledger.InvariantStatus;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LedgerInvariantServiceTest {

    @Test
    @DisplayName("the service feeds every ledger query into the invariants; outside figures are not available yet")
    void evaluate() {
        UUID entry = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000001");
        UUID order = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-000000000002");
        LedgerQueries queries = mock(LedgerQueries.class);
        when(queries.unbalancedEntryIds()).thenReturn(List.of(entry));
        when(queries.entriesWithBadLines()).thenReturn(List.of());
        when(queries.appendOnlyTriggersPresent()).thenReturn(true);
        when(queries.totalDebitsCredits()).thenReturn(new long[] {700, 600});
        when(queries.paidOrdersWithoutSingleCapture()).thenReturn(List.of(order));
        when(queries.ordersRefundedBeyondCapture()).thenReturn(List.of());
        when(queries.accountBalances("mp_acct_live")).thenReturn(Map.of("1100", 100L));

        List<InvariantResult> results = new LedgerInvariantService(queries).evaluate("mp_acct_live");

        assertThat(results)
                .extracting(InvariantResult::status)
                .containsExactly(
                        InvariantStatus.FAIL,
                        InvariantStatus.PASS,
                        InvariantStatus.PASS,
                        InvariantStatus.FAIL,
                        InvariantStatus.FAIL,
                        InvariantStatus.PASS,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.NOT_APPLICABLE,
                        InvariantStatus.PASS);
        assertThat(results.get(0).offendingRefs()).containsExactly(entry.toString());
        assertThat(results.get(3).expectedMinor()).isEqualTo(700);
        assertThat(results.get(3).actualMinor()).isEqualTo(600);
        assertThat(results.get(4).code()).isEqualTo(InvariantCode.ONE_CAPTURE_PER_PAID_ORDER);
        assertThat(results.get(4).offendingRefs()).containsExactly(order.toString());
    }
}
