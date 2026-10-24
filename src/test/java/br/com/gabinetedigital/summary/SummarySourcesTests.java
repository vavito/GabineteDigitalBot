package br.com.gabinetedigital.summary;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SummarySourcesTests {
    private static final SummaryRequest REQUEST = new SummaryRequest(
        LocalDate.of(2026, 10, 24), ZoneId.of("America/Sao_Paulo"));

    @Test void localDayUsesTheConfiguredZoneToCalculateItsInstantRange() {
        assertThat(REQUEST.startsAt()).isEqualTo(Instant.parse("2026-10-24T03:00:00Z"));
        assertThat(REQUEST.endsAt()).isEqualTo(Instant.parse("2026-10-25T03:00:00Z"));
    }

    @Test void missingSourcesAreReportedAsDisconnectedRatherThanEmptyAvailableData() {
        var snapshot = new SummarySourcesService(List.of()).collect(REQUEST);

        assertThat(snapshot.sources()).hasSize(SummarySourceId.values().length);
        assertThat(snapshot.sources()).allSatisfy(result -> {
            assertThat(result.status()).isEqualTo(SummarySourceStatus.DISCONNECTED);
            assertThat(result.items()).isEmpty();
            assertThat(result.simulated()).isFalse();
        });
    }

    @Test void availableSimulatedDataIsExplicitlyMarkedAndKeptSeparateFromMissingSources() {
        var item = new SummaryItem("fake-calendar-1", "Reuniao ficticia", "Exemplo de teste", REQUEST.startsAt());
        var simulated = SimulatedSummarySource.withData(SummarySourceId.GOOGLE_CALENDAR, List.of(item));
        var emptyAvailable = SimulatedSummarySource.withData(SummarySourceId.PERSONAL_FINANCES, List.of());
        var snapshot = new SummarySourcesService(List.of(simulated, emptyAvailable)).collect(REQUEST);

        var calendar = snapshot.sources().stream()
            .filter(result -> result.source() == SummarySourceId.GOOGLE_CALENDAR).findFirst().orElseThrow();
        var gmail = snapshot.sources().stream()
            .filter(result -> result.source() == SummarySourceId.GMAIL).findFirst().orElseThrow();
        var personalFinances = snapshot.sources().stream()
            .filter(result -> result.source() == SummarySourceId.PERSONAL_FINANCES).findFirst().orElseThrow();
        assertThat(calendar.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(calendar.simulated()).isTrue();
        assertThat(calendar.items()).containsExactly(item);
        assertThat(calendar.message()).contains("ficticios");
        assertThat(gmail.status()).isEqualTo(SummarySourceStatus.DISCONNECTED);
        assertThat(personalFinances.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(personalFinances.items()).isEmpty();
    }

    @Test void oneSourceFailureDoesNotPreventSuccessfulSourcesFromBeingReported() {
        SummarySource thrownFailure = new SummarySource() {
            @Override public SummarySourceId sourceId() { return SummarySourceId.GMAIL; }
            @Override public SummarySourceResult read(SummaryRequest request) { throw new IllegalStateException("token secret"); }
        };
        SummarySource returnedFailure = new SummarySource() {
            @Override public SummarySourceId sourceId() { return SummarySourceId.LEGAL_DEADLINES; }
            @Override public SummarySourceResult read(SummaryRequest request) {
                return SummarySourceResult.error(sourceId(), "Credential secret");
            }
        };
        var item = new SummaryItem("expense-1", "Despesa ficticia", "R$ 10,00", REQUEST.startsAt());
        var availableSource = SimulatedSummarySource.withData(SummarySourceId.EXPENSES, List.of(item));
        var snapshot = new SummarySourcesService(List.of(thrownFailure, returnedFailure, availableSource)).collect(REQUEST);

        var email = snapshot.sources().stream().filter(result -> result.source() == SummarySourceId.GMAIL)
            .findFirst().orElseThrow();
        var legalDeadlines = snapshot.sources().stream()
            .filter(result -> result.source() == SummarySourceId.LEGAL_DEADLINES).findFirst().orElseThrow();
        var expenses = snapshot.sources().stream().filter(result -> result.source() == SummarySourceId.EXPENSES)
            .findFirst().orElseThrow();
        assertThat(email.status()).isEqualTo(SummarySourceStatus.ERROR);
        assertThat(email.message()).doesNotContain("secret");
        assertThat(legalDeadlines.status()).isEqualTo(SummarySourceStatus.ERROR);
        assertThat(legalDeadlines.message()).doesNotContain("secret");
        assertThat(expenses.status()).isEqualTo(SummarySourceStatus.AVAILABLE);
        assertThat(expenses.items()).containsExactly(item);
    }

    @Test void invalidOrDuplicateAdaptersAreRejected() {
        assertThatThrownBy(() -> new SummaryRequest(null, ZoneId.of("UTC")))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new SummarySourcesService(List.of(
            SimulatedSummarySource.disconnected(SummarySourceId.GMAIL, "Sem acesso"),
            SimulatedSummarySource.disconnected(SummarySourceId.GMAIL, "Sem acesso"))))
            .isInstanceOf(IllegalStateException.class);
    }
}
