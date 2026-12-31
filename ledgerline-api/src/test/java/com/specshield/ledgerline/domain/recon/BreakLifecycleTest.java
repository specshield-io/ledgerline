package com.specshield.ledgerline.domain.recon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class BreakLifecycleTest {

    static final long THRESHOLD = 100_000;
    static final Map<String, Long> ONE = Map.of("1100", -499L);

    static LifecycleDecision propose(BreakType type, BreakStatus status, ResolutionCode code, long amount) {
        return BreakLifecycle.propose(type, status, code, amount, THRESHOLD, ONE, null);
    }

    @Test
    @DisplayName("assign takes an OPEN break to INVESTIGATING, and nothing else")
    void assign() {
        assertThat(BreakLifecycle.assign(BreakStatus.OPEN))
                .isEqualTo(new LifecycleDecision(BreakStatus.INVESTIGATING, false));
        for (BreakStatus s :
                new BreakStatus[] {BreakStatus.INVESTIGATING, BreakStatus.IN_TRANSIT, BreakStatus.PENDING_APPROVAL}) {
            assertThatThrownBy(() -> BreakLifecycle.assign(s))
                    .isInstanceOf(BreakTransitionException.class)
                    .hasMessage("only an OPEN break can be assigned; this one is " + s);
        }
    }

    @Test
    @DisplayName("a proposal resolves at once unless it is an adjustment, a write-off or at the threshold")
    void propose() {
        assertThat(propose(BreakType.FEE_MISMATCH, BreakStatus.OPEN, ResolutionCode.PSP_ERROR_CLAIMED, 49))
                .isEqualTo(new LifecycleDecision(BreakStatus.RESOLVED, false));
        assertThat(propose(BreakType.FEE_MISMATCH, BreakStatus.INVESTIGATING, ResolutionCode.PSP_ERROR_CLAIMED, 99_999))
                .isEqualTo(new LifecycleDecision(BreakStatus.RESOLVED, false));
        assertThat(propose(BreakType.FEE_MISMATCH, BreakStatus.OPEN, ResolutionCode.PSP_ERROR_CLAIMED, 100_000))
                .isEqualTo(new LifecycleDecision(BreakStatus.PENDING_APPROVAL, true));
        assertThat(propose(BreakType.FEE_MISMATCH, BreakStatus.OPEN, ResolutionCode.BOOKED_ADJUSTMENT, 1))
                .isEqualTo(new LifecycleDecision(BreakStatus.PENDING_APPROVAL, true));
        assertThat(propose(BreakType.AMOUNT_MISMATCH, BreakStatus.OPEN, ResolutionCode.WRITE_OFF, 1))
                .isEqualTo(new LifecycleDecision(BreakStatus.PENDING_APPROVAL, true));
        assertThat(BreakLifecycle.propose(
                        BreakType.AMBIGUOUS_MATCH,
                        BreakStatus.OPEN,
                        ResolutionCode.MATCHED_MANUALLY,
                        23_000,
                        THRESHOLD,
                        Map.of("1000", 23_000L),
                        "101"))
                .isEqualTo(new LifecycleDecision(BreakStatus.RESOLVED, false));
    }

    @Test
    @DisplayName("a proposal is refused for a code the type does not allow, from a wrong status, or incomplete")
    void proposeRefused() {
        assertThatThrownBy(() -> propose(BreakType.FEE_MISMATCH, BreakStatus.OPEN, ResolutionCode.WRITE_OFF, 1))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage(
                        "WRITE_OFF is not allowed for FEE_MISMATCH; allowed: [BOOKED_ADJUSTMENT, PSP_ERROR_CLAIMED]");
        assertThatThrownBy(() ->
                        propose(BreakType.PAYOUT_IN_TRANSIT, BreakStatus.OPEN, ResolutionCode.PSP_ERROR_CLAIMED, 1))
                .isInstanceOf(BreakTransitionException.class);
        for (BreakStatus s : new BreakStatus[] {BreakStatus.IN_TRANSIT, BreakStatus.PENDING_APPROVAL}) {
            assertThatThrownBy(() -> propose(BreakType.FEE_MISMATCH, s, ResolutionCode.PSP_ERROR_CLAIMED, 1))
                    .isInstanceOf(BreakTransitionException.class)
                    .hasMessage("only an OPEN or INVESTIGATING break takes a proposal; this one is " + s);
        }
        for (String ref : new String[] {null, " "}) {
            assertThatThrownBy(() -> BreakLifecycle.propose(
                            BreakType.AMBIGUOUS_MATCH,
                            BreakStatus.OPEN,
                            ResolutionCode.MATCHED_MANUALLY,
                            1,
                            THRESHOLD,
                            Map.of(),
                            ref))
                    .isInstanceOf(BreakTransitionException.class)
                    .hasMessage("MATCHED_MANUALLY needs the candidate it picks (candidateRef)");
        }
        assertThatThrownBy(() -> BreakLifecycle.propose(
                        BreakType.AMOUNT_MISMATCH,
                        BreakStatus.OPEN,
                        ResolutionCode.WRITE_OFF,
                        1,
                        THRESHOLD,
                        Map.of("1100", 1L, "1010", -1L),
                        null))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("a write-off needs exactly one account in the ledger effects, found 2");
        assertThatThrownBy(() -> BreakLifecycle.propose(
                        BreakType.AMOUNT_MISMATCH,
                        BreakStatus.OPEN,
                        ResolutionCode.WRITE_OFF,
                        1,
                        THRESHOLD,
                        Map.of(),
                        null))
                .hasMessage("a write-off needs exactly one account in the ledger effects, found 0");
    }

    @Test
    @DisplayName("approval needs a pending proposal and a different person; a write-off ends WRITTEN_OFF")
    void approve() {
        assertThat(BreakLifecycle.approve(
                        BreakStatus.PENDING_APPROVAL, ResolutionCode.WRITE_OFF, "operator:a", "operator:b"))
                .isEqualTo(new LifecycleDecision(BreakStatus.WRITTEN_OFF, false));
        assertThat(BreakLifecycle.approve(
                        BreakStatus.PENDING_APPROVAL, ResolutionCode.BOOKED_ADJUSTMENT, "operator:a", "operator:b"))
                .isEqualTo(new LifecycleDecision(BreakStatus.RESOLVED, false));
        assertThatThrownBy(() -> BreakLifecycle.approve(
                        BreakStatus.PENDING_APPROVAL, ResolutionCode.WRITE_OFF, "operator:a", "operator:a"))
                .isInstanceOf(FourEyesViolationException.class)
                .hasMessage("approver must differ from proposer");
        assertThatThrownBy(() -> BreakLifecycle.approve(
                        BreakStatus.INVESTIGATING, ResolutionCode.WRITE_OFF, "operator:a", "operator:b"))
                .isInstanceOf(BreakTransitionException.class)
                .hasMessage("only a PENDING_APPROVAL break can be approved; this one is INVESTIGATING");
    }

    @Test
    @DisplayName("rejection returns a pending break to INVESTIGATING and needs a note")
    void reject() {
        assertThat(BreakLifecycle.reject(BreakStatus.PENDING_APPROVAL, "check the contract"))
                .isEqualTo(new LifecycleDecision(BreakStatus.INVESTIGATING, false));
        for (String note : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> BreakLifecycle.reject(BreakStatus.PENDING_APPROVAL, note))
                    .isInstanceOf(BreakTransitionException.class)
                    .hasMessage("a rejection needs a note saying why");
        }
        assertThatThrownBy(() -> BreakLifecycle.reject(BreakStatus.OPEN, "x"))
                .hasMessage("only a PENDING_APPROVAL break can be rejected; this one is OPEN");
    }

    @ParameterizedTest
    @EnumSource(
            value = BreakStatus.class,
            names = {"RESOLVED", "WRITTEN_OFF", "AUTO_CLEARED"})
    @DisplayName("a final break accepts no transition")
    void terminal(BreakStatus status) {
        String message = "the break is " + status + ", which is final";
        assertThatThrownBy(() -> BreakLifecycle.assign(status)).hasMessage(message);
        assertThatThrownBy(() -> propose(BreakType.FEE_MISMATCH, status, ResolutionCode.PSP_ERROR_CLAIMED, 1))
                .hasMessage(message);
        assertThatThrownBy(() -> BreakLifecycle.approve(status, ResolutionCode.WRITE_OFF, "a", "b"))
                .hasMessage(message);
        assertThatThrownBy(() -> BreakLifecycle.reject(status, "x")).hasMessage(message);
    }
}
