package com.specshield.ledgerline.application;

import static com.specshield.ledgerline.ReconSamples.ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.BANK_ACCOUNT;
import static com.specshield.ledgerline.ReconSamples.DAY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.specshield.ledgerline.ReconSamples;
import com.specshield.ledgerline.application.BankStatementSource.GeneratedBankStatement;
import com.specshield.ledgerline.bank.SyntheticBankStatementGenerator;
import com.specshield.ledgerline.domain.recon.BankFormat;
import com.specshield.ledgerline.domain.recon.BankStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class BankStatementIngestServiceTest {

    static final Instant NOW = Instant.parse("2026-12-28T06:20:00Z");
    static final UUID OLD = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000a1");
    static final UUID NEW = UUID.fromString("0194a1b2-c3d4-7e5f-8a6b-0000000000a2");

    final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    final InMemory.Audit auditRows = new InMemory.Audit();
    final BankStatementStore store = mock(BankStatementStore.class);
    final BankStatementIngestService service = new BankStatementIngestService(
            store, new ReconAudit(auditRows, clock, JsonMapper.builder().build()), clock);
    final SyntheticBankStatementGenerator generator = new SyntheticBankStatementGenerator(ReconSamples.calendar());

    GeneratedBankStatement statement(BankFormat format, Integer groupStatus) {
        return generator.generate(ReconSamples.exampleStatement(ACCOUNT, format, groupStatus, true));
    }

    private void insertReturnsNew() {
        when(store.insert(any(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(NEW);
    }

    private BankStatement inserted(GeneratedBankStatement file) {
        ArgumentCaptor<BankStatement> captor = ArgumentCaptor.captor();
        verify(store)
                .insert(
                        captor.capture(),
                        eq(file.content()),
                        eq(ReconAudit.sha256(file.content())),
                        eq(file.fileName()),
                        eq(ACCOUNT),
                        eq(NOW));
        return captor.getValue();
    }

    @Test
    @DisplayName("a BAI2 update is validated, stored and audited; it supersedes nothing")
    void bai2() {
        GeneratedBankStatement file = statement(BankFormat.BAI2, null);
        insertReturnsNew();

        IngestResult result = service.ingest(ACCOUNT, file);

        assertThat(result).isEqualTo(new IngestResult(IngestResult.Outcome.INGESTED, NEW, 3, 0, null));
        BankStatement s = inserted(file);
        assertThat(s.format()).isEqualTo(BankFormat.BAI2);
        assertThat(s.closingLedgerMinor()).isEqualTo(1_739_937);
        verify(store, never()).findCurrent(anyString(), anyString(), any());
        verify(store, never()).markSuperseded(any(), any());
        assertThat(auditRows.records).singleElement().satisfies(a -> {
            assertThat(a.kind()).isEqualTo("RECON_FILE_INGESTED");
            assertThat(a.actor()).isEqualTo("recon");
            assertThat(a.detailJson())
                    .isEqualTo("{\"fileName\":\"synthetic_bank_000123456789_20261224.bai2\",\"sha256\":\""
                            + ReconAudit.sha256(file.content()) + "\",\"rows\":3}");
        });
    }

    @Test
    @DisplayName("a correction (group status 3) supersedes the current statement for the same account and day")
    void correctionSupersedes() {
        GeneratedBankStatement file = statement(BankFormat.BAI2, 3);
        when(store.findCurrent(ACCOUNT, BANK_ACCOUNT, DAY)).thenReturn(Optional.of(OLD));
        insertReturnsNew();

        IngestResult result = service.ingest(ACCOUNT, file);

        assertThat(result.supersededId()).isEqualTo(OLD);
        assertThat(result.id()).isEqualTo(NEW);
        verify(store).markSuperseded(OLD, NEW);
        assertThat(auditRows.records.getFirst().detailJson()).endsWith(",\"rows\":3,\"supersedes\":\"" + OLD + "\"}");
    }

    @Test
    @DisplayName("a correction with no current statement is stored on its own")
    void correctionAlone() {
        GeneratedBankStatement file = statement(BankFormat.BAI2, 3);
        insertReturnsNew();

        IngestResult result = service.ingest(ACCOUNT, file);

        assertThat(result.supersededId()).isNull();
        verify(store).findCurrent(ACCOUNT, BANK_ACCOUNT, DAY);
        verify(store, never()).markSuperseded(any(), any());
    }

    @Test
    @DisplayName("the same bytes again are not stored: the duplicate is audited and the first statement returned")
    void duplicate() {
        GeneratedBankStatement file = statement(BankFormat.BAI2, null);
        when(store.findBySha(ReconAudit.sha256(file.content()))).thenReturn(Optional.of(OLD));

        IngestResult result = service.ingest(ACCOUNT, file);

        assertThat(result).isEqualTo(new IngestResult(IngestResult.Outcome.DUPLICATE, OLD, 0, 0, null));
        verify(store, never()).insert(any(), anyString(), anyString(), anyString(), anyString(), any());
        assertThat(auditRows.records)
                .singleElement()
                .extracting(AuditRecord::kind)
                .isEqualTo("RECON_FILE_DUPLICATE_IGNORED");
    }

    @Test
    @DisplayName("a BAI2 file whose 49 total is off by 1 is rejected and nothing is stored")
    void tamperedBai2() {
        GeneratedBankStatement good = statement(BankFormat.BAI2, null);
        GeneratedBankStatement file = new GeneratedBankStatement(
                good.fileName(), BankFormat.BAI2, good.content().replace("49,3733811,6/", "49,3733812,6/"));

        assertThatThrownBy(() -> service.ingest(ACCOUNT, file))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageStartingWith("synthetic_bank_000123456789_20261224.bai2: ")
                .hasMessageContaining("49");
        verify(store, never()).insert(any(), anyString(), anyString(), anyString(), anyString(), any());
        assertThat(auditRows.records).isEmpty();
    }

    @Test
    @DisplayName("a CSV statement takes its account and as-of date from its file name")
    void csv() {
        GeneratedBankStatement file = statement(BankFormat.CSV, null);
        insertReturnsNew();

        IngestResult result = service.ingest(ACCOUNT, file);

        assertThat(result.rows()).isEqualTo(3);
        BankStatement s = inserted(file);
        assertThat(s.format()).isEqualTo(BankFormat.CSV);
        assertThat(s.accountRef()).isEqualTo(BANK_ACCOUNT);
        assertThat(s.asOfDate()).isEqualTo(DAY);
        assertThat(s.openingLedgerMinor()).isEqualTo(1_500_000);
        assertThat(s.groupStatus()).isNull();
    }

    @Test
    @DisplayName("a CSV statement with a bad name, a bad date or a bad row is rejected")
    void csvRejected() {
        GeneratedBankStatement good = statement(BankFormat.CSV, null);

        assertThatThrownBy(() -> service.ingest(
                        ACCOUNT, new GeneratedBankStatement("statement.csv", BankFormat.CSV, good.content())))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageContaining("is not named synthetic_bank_<account>_<yyyyMMdd>.csv");
        assertThatThrownBy(() -> service.ingest(
                        ACCOUNT,
                        new GeneratedBankStatement(
                                "synthetic_bank_000123456789_20261341.csv", BankFormat.CSV, good.content())))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageStartingWith("synthetic_bank_000123456789_20261341.csv: ");
        assertThatThrownBy(() -> service.ingest(
                        ACCOUNT,
                        new GeneratedBankStatement(
                                good.fileName(), BankFormat.CSV, good.content().replace("17184.37", "17184.38"))))
                .isInstanceOf(ReconIngestException.class)
                .hasMessageContaining("running balance discontinuity");
        verify(store, never()).insert(any(), anyString(), anyString(), anyString(), anyString(), any());
    }
}
