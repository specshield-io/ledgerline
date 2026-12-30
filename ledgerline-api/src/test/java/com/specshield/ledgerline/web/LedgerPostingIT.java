package com.specshield.ledgerline.web;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.specshield.ledgerline.application.JournalStore;
import com.specshield.ledgerline.demo.DemoReset;
import com.specshield.ledgerline.domain.Money;
import com.specshield.ledgerline.domain.ledger.AccountCode;
import com.specshield.ledgerline.domain.ledger.EntryType;
import com.specshield.ledgerline.domain.ledger.JournalEntry;
import com.specshield.ledgerline.domain.ledger.JournalLine;
import com.specshield.ledgerline.domain.ledger.Side;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * Journal entries posted by the real payment flow: MockPay's signed webhooks through the inbox, chaos scenarios and the
 * demo reset (ADR 0007, D1). Synthetic data only.
 */
@TestPropertySource(properties = "ledgerline.mockpay.enabled=true")
class LedgerPostingIT extends ApiTestSupport {

    @Autowired
    JournalStore journal;

    @Autowired
    DemoReset demoReset;

    private List<JournalEntry> entries(String orderId, EntryType type) {
        return journal.findByOrderId(UUID.fromString(orderId)).stream()
                .filter(e -> e.type() == type)
                .toList();
    }

    /** Starts a chaos scenario and waits until its run has completed; returns the order id. */
    private static String runScenario(String name) {
        Response started = post("/api/v1/chaos/scenarios/" + name, "key-ledger-" + UUID.randomUUID());
        assertThat(started.statusCode()).as(started.asString()).isEqualTo(202);
        String runId = started.path("scenarioRunId");
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !"RUNNING"
                        .equals(given().get("/api/v1/chaos/runs/" + runId).path("status")));
        assertThat(given().get("/api/v1/chaos/runs/" + runId).<String>path("status"))
                .isEqualTo("COMPLETED");
        return started.path("orderId");
    }

    @Test
    @DisplayName("paying through MockPay books exactly one capture: Dr 1100 net, Dr 6000 fee, Cr 4000 gross")
    void happyPathCapture() {
        String orderId = createOrder("key-ledger-happy-01");
        post("/api/v1/orders/" + orderId + "/pay", "key-ledger-pay-01").then().statusCode(202);

        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> !entries(orderId, EntryType.CAPTURE).isEmpty());

        assertThat(entries(orderId, EntryType.CAPTURE)).singleElement().satisfies(capture -> {
            assertThat(capture.sourceType()).isEqualTo("PAYMENT_EVENT");
            assertThat(capture.processorAccountId()).isEqualTo("mp_acct_live");
            // The pay endpoint's webhooks carry data.paymentId: the same id MockPay recorded in its own ledger.
            assertThat(capture.paymentId())
                    .matches("mp_[0-9a-f]{24}")
                    .isEqualTo(jdbc.queryForObject(
                            "select payment_id from mockpay_ledger where order_id = ?::uuid", String.class, orderId));
            // 2599 cents at 290 bps + 30 cents: fee 105, net 2494.
            assertThat(capture.lines())
                    .containsExactly(
                            new JournalLine(AccountCode.PROCESSOR_RECEIVABLE, Side.DEBIT, Money.usd(2494)),
                            new JournalLine(AccountCode.PROCESSOR_FEES, Side.DEBIT, Money.usd(105)),
                            new JournalLine(AccountCode.SALES_REVENUE, Side.CREDIT, Money.usd(2599)));
        });
        assertThat(jdbc.queryForObject("select status from orders where id = ?::uuid", String.class, orderId))
                .isEqualTo("PAID");
        assertThat(jdbc.queryForObject(
                        "select created_by from journal_entries where order_id = ?::uuid", String.class, orderId))
                .isEqualTo("provider:mockpay");
    }

    @Test
    @DisplayName("five concurrent deliveries of the success event leave exactly one capture")
    void duplicateStormBooksOneCapture() {
        String orderId = runScenario("duplicate-storm");

        assertThat(entries(orderId, EntryType.CAPTURE)).singleElement().satisfies(capture -> {
            assertThat(capture.paymentId())
                    .as("chaos webhooks carry data.paymentId")
                    .startsWith("mp_");
            assertThat(capture.total()).isEqualTo(Money.usd(4999)); // chaos orders are 4999 cents
        });
    }

    @Test
    @DisplayName("refund-flow books one capture and refunds that add up to the order amount")
    void refundFlow() {
        String orderId = runScenario("refund-flow");

        assertThat(entries(orderId, EntryType.CAPTURE)).hasSize(1);
        List<JournalEntry> refunds = entries(orderId, EntryType.REFUND);
        // The scenario refunds part of the order, then the rest: one REFUND entry per refund event.
        assertThat(refunds).hasSize(2);
        assertThat(refunds.stream().mapToLong(e -> e.total().amountMinor()).sum())
                .isEqualTo(
                        jdbc.queryForObject("select amount_minor from orders where id = ?::uuid", Long.class, orderId));
        assertThat(refunds)
                .allSatisfy(r -> assertThat(r.lines())
                        .extracting(JournalLine::account)
                        .containsExactly(AccountCode.REFUNDS_AND_CHARGEBACKS, AccountCode.PROCESSOR_RECEIVABLE));
    }

    @Test
    @DisplayName("a demo reset posts one DEMO_SEED capture per paid order and a refund per refunded order")
    void demoResetPostsSeedEntries() {
        assertThat(demoReset.reset("test:ledger")).isEqualTo(DemoReset.Outcome.DONE);

        long paidOrders = jdbc.queryForObject(
                "select count(*) from orders where status in ('PAID', 'PARTIALLY_REFUNDED', 'REFUNDED')", Long.class);
        long refundedOrders = jdbc.queryForObject("select count(*) from orders where refunded_minor > 0", Long.class);
        assertThat(paidOrders).isPositive();
        assertThat(jdbc.queryForObject(
                        "select count(*) from journal_entries where source_type = 'DEMO_SEED' and entry_type = 'CAPTURE'",
                        Long.class))
                .isEqualTo(paidOrders);
        assertThat(jdbc.queryForObject(
                        "select count(*) from journal_entries where source_type = 'DEMO_SEED' and entry_type = 'REFUND'",
                        Long.class))
                .isEqualTo(refundedOrders);
        assertThat(jdbc.queryForObject("""
                        select count(*) from orders o
                         where o.status in ('PAID', 'PARTIALLY_REFUNDED', 'REFUNDED')
                           and (select count(*) from journal_entries e
                                 where e.order_id = o.id and e.entry_type = 'CAPTURE') <> 1
                        """, Long.class))
                .as("every paid order has exactly one capture")
                .isZero();
        assertThat(jdbc.queryForObject(
                        "select count(distinct created_by) from journal_entries where created_by = 'system:demo-seeder'",
                        Long.class))
                .isEqualTo(1);

        // A second reset starts from an empty journal: TRUNCATE bypasses the append-only triggers.
        assertThat(demoReset.reset("test:ledger-again")).isEqualTo(DemoReset.Outcome.DONE);
        assertThat(jdbc.queryForObject("select count(*) from journal_entries where entry_type = 'CAPTURE'", Long.class))
                .isEqualTo(paidOrders);
    }
}
