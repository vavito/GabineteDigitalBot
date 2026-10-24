package br.com.gabinetedigital.delivery;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class DeliveryTests {
    @Autowired DeliveryService deliveries;
    @Autowired DeliveryDispatcher simulatedDispatcher;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanDeliveries() {
        jdbc.update("delete from deliveries");
    }

    @Test void idempotencyKeyReturnsTheSameDeliveryAndRejectsDifferentContent() {
        var request = submission("summary:single-day", "Resumo do dia", 3);
        var first = deliveries.create(request);
        var repeated = deliveries.create(request);

        assertThat(repeated.id()).isEqualTo(first.id());
        assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> deliveries.create(submission("summary:single-day", "Outro conteudo", 3)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Chave idempotente");
        assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isEqualTo(1);
    }

    @Test void simulatedDispatcherPersistsAReceiptWithoutSendingExternally() {
        var created = deliveries.create(submission("summary:simulated", "Resumo ficticio", 2));

        var sent = simulatedDispatcher.dispatchNext(Duration.ofMinutes(1), Duration.ofSeconds(5)).orElseThrow();

        assertThat(sent.id()).isEqualTo(created.id());
        assertThat(sent.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(sent.attemptCount()).isEqualTo(1);
        assertThat(sent.providerMessageId()).isEqualTo("simulated-" + created.id());
        var repeated = deliveries.create(submission("summary:simulated", "Resumo ficticio", 2));
        assertThat(repeated.id()).isEqualTo(created.id());
        assertThat(repeated.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(simulatedDispatcher.dispatchNext(Duration.ofMinutes(1), Duration.ofSeconds(5))).isEmpty();
    }

    @Test void expirationIsPartOfIdempotencyAndUsesDatabaseTimestampPrecision() {
        Instant expiry = Instant.now().plusSeconds(3600).with(java.time.temporal.ChronoField.NANO_OF_SECOND, 123456789);
        var request = new DeliverySubmission("expiry:idempotent", "TELEGRAM", "development-user", "Aviso",
            Instant.now().minusSeconds(1), 3, null, expiry);
        var first = deliveries.create(request);
        assertThat(deliveries.create(request).id()).isEqualTo(first.id());
        assertThat(first.expiresAt()).isEqualTo(expiry.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        assertThatThrownBy(() -> deliveries.create(new DeliverySubmission("expiry:idempotent", "TELEGRAM",
            "development-user", "Aviso", request.availableAt(), 3, null, expiry.plusSeconds(1))))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test void safeFailuresAreRetriedButStopAtTheAttemptLimit() {
        var created = deliveries.create(submission("retry:one", "Texto de teste", 2));
        var temporaryFailure = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.RETRYABLE, "Falha conhecida antes do envio.");
        });

        var first = temporaryFailure.dispatchNext(Duration.ofMinutes(1), Duration.ofDays(1)).orElseThrow();
        assertThat(first.id()).isEqualTo(created.id());
        assertThat(first.status()).isEqualTo(DeliveryStatus.PENDING);
        assertThat(first.attemptCount()).isEqualTo(1);
        assertThat(first.lastError()).contains("Falha conhecida");
        assertThat(temporaryFailure.dispatchNext(Duration.ofMinutes(1), Duration.ZERO)).isEmpty();

        makeAvailableNow(created.id());
        var second = temporaryFailure.dispatchNext(Duration.ofMinutes(1), Duration.ZERO).orElseThrow();
        assertThat(second.status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(second.attemptCount()).isEqualTo(2);
    }

    @Test void uncertainOutcomeIsNotRetriedUntilReconciled() {
        var created = deliveries.create(submission("summary:uncertain", "Resumo ficticio", 3));
        var uncertainTransport = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN, "Timeout apos iniciar o envio.");
        });

        var unknown = uncertainTransport.dispatchNext(Duration.ofMinutes(1), Duration.ZERO).orElseThrow();
        assertThat(unknown.status()).isEqualTo(DeliveryStatus.UNKNOWN);
        assertThat(deliveries.create(submission("summary:uncertain", "Resumo ficticio", 3)).id()).isEqualTo(created.id());
        assertThat(uncertainTransport.dispatchNext(Duration.ofMinutes(1), Duration.ZERO)).isEmpty();

        var resolved = deliveries.resolveUnknown(created.id(), DeliveryResolution.CONFIRMED_SENT, "provider-42");
        assertThat(resolved.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(resolved.providerMessageId()).isEqualTo("provider-42");
        assertThatThrownBy(() -> deliveries.resolveUnknown(created.id(), DeliveryResolution.CONFIRMED_NOT_SENT, null))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test void anExpiredInFlightSendMovesToUnknownRatherThanRetrying() {
        var created = deliveries.create(submission("summary:expired", "Resumo ficticio", 3));
        var claimed = deliveries.claimNext(Duration.ofMinutes(1)).orElseThrow();
        jdbc.update("update deliveries set locked_until = ? where id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)), created.id());

        assertThat(deliveries.claimNext(Duration.ofMinutes(1))).isEmpty();
        var unknown = deliveries.find(created.id()).orElseThrow();
        assertThat(unknown.status()).isEqualTo(DeliveryStatus.UNKNOWN);
        assertThat(unknown.attemptCount()).isEqualTo(1);
        assertThat(unknown.claimToken()).isNull();
        assertThatThrownBy(() -> deliveries.markSent(created.id(), claimed.claimToken(), "late-provider-id"))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test void confirmedNotSentOutcomeIsClosedAndAResendNeedsANewKey() {
        var created = deliveries.create(submission("summary:confirmed-not-sent", "Resumo ficticio", 2));
        var uncertainTransport = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.UNCERTAIN, "Resposta do provedor ausente.");
        });
        uncertainTransport.dispatchNext(Duration.ofMinutes(1), Duration.ZERO).orElseThrow();

        var resolved = deliveries.resolveUnknown(created.id(), DeliveryResolution.CONFIRMED_NOT_SENT, null);
        assertThat(resolved.status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(resolved.lastError()).contains("nova chave idempotente");
        assertThat(deliveries.create(submission("summary:confirmed-not-sent", "Resumo ficticio", 2)).status())
            .isEqualTo(DeliveryStatus.FAILED);
        assertThat(deliveries.create(submission("summary:confirmed-not-sent:retry-1", "Resumo ficticio", 2)).status())
            .isEqualTo(DeliveryStatus.PENDING);
    }

    @Test void permanentFailureDoesNotScheduleAnotherSend() {
        var created = deliveries.create(submission("summary:permanent", "Resumo ficticio", 3));
        var permanentTransportFailure = new DeliveryDispatcher(deliveries, message -> {
            throw new DeliveryFailure(DeliveryFailure.Certainty.PERMANENT, "Destinatario invalido.");
        });

        var failed = permanentTransportFailure.dispatchNext(Duration.ofMinutes(1), Duration.ZERO).orElseThrow();
        assertThat(failed.id()).isEqualTo(created.id());
        assertThat(failed.status()).isEqualTo(DeliveryStatus.FAILED);
        assertThat(failed.attemptCount()).isEqualTo(1);
        assertThat(permanentTransportFailure.dispatchNext(Duration.ofMinutes(1), Duration.ZERO)).isEmpty();
    }

    @Test void concurrentRequestsWithOneKeyCreateOnlyOneRow() throws Exception {
        int count = 24;
        var request = submission("summary:concurrent", "Mesmo conteudo", 3);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<DeliveryRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) calls.add(() -> deliveries.create(request));
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(records).hasSize(count);
            assertThat(records).extracting(DeliveryRecord::id).containsOnly(records.getFirst().id());
            assertThat(jdbc.queryForObject("select count(*) from deliveries", Integer.class)).isEqualTo(1);
        }
    }

    @Test void concurrentDispatchersClaimDifferentDeliveries() throws Exception {
        int count = 24;
        for (int i = 0; i < count; i++)
            deliveries.create(submission("delivery:claim:" + i, "Conteudo " + i, 2));
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<DeliveryRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                var worker = "delivery-worker-" + i;
                calls.add(() -> {
                    for (int attempt = 0; attempt < 100; attempt++) {
                        var reserved = deliveries.claimNext(Duration.ofMinutes(1));
                        if (reserved.isPresent()) return reserved.get();
                        Thread.sleep(5);
                    }
                    throw new AssertionError("Nenhuma entrega ficou disponivel para " + worker);
                });
            }
            var records = executor.invokeAll(calls).stream().map(future -> {
                try { return future.get(); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }).toList();
            assertThat(records).hasSize(count);
            assertThat(records).extracting(DeliveryRecord::id).doesNotHaveDuplicates();
            assertThat(records).allSatisfy(delivery -> assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENDING));
        }
    }

    @Test void rejectsMissingKeysInvalidDestinationsAndOversizedContent() {
        assertThatThrownBy(() -> deliveries.create(new DeliverySubmission(" ", "TELEGRAM", "fake", "texto", 1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> deliveries.create(new DeliverySubmission("key", "TELEGRAM", " ", "texto", 1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> deliveries.create(new DeliverySubmission("key", "TELEGRAM", "fake", "x".repeat(100_001), 1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private DeliverySubmission submission(String key, String content, int maxAttempts) {
        return new DeliverySubmission(key, "telegram", "development-user", content,
            Instant.now().minusSeconds(1), maxAttempts);
    }

    private void makeAvailableNow(UUID id) {
        jdbc.update("update deliveries set available_at = ? where id = ?",
            Timestamp.from(Instant.now().minusSeconds(1)), id);
    }
}
