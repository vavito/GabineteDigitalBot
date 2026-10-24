package br.com.gabinetedigital.delivery;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles({"test", "postgresql-validation"})
@EnabledIfEnvironmentVariable(named = "JOB_QUEUE_TEST_DB_URL", matches = "jdbc:postgresql:.*")
class DeliveryPostgresTests {
    @Autowired DeliveryService deliveries;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach void cleanDeliveries() {
        jdbc.update("delete from deliveries");
    }

    @Test void concurrentDuplicateKeysPersistOneDeliveryOnPostgres() throws Exception {
        int count = 24;
        var request = new DeliverySubmission("summary:postgres-concurrency", "TELEGRAM", "development-user",
            "Conteudo ficticio", Instant.now().minusSeconds(1), 3);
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

    @Test void concurrentDispatchersClaimDifferentDeliveriesOnPostgres() throws Exception {
        int count = 32;
        for (int i = 0; i < count; i++) {
            var request = new DeliverySubmission("delivery:pg-claim:" + i, "TELEGRAM", "development-user",
                "Conteudo ficticio " + i, Instant.now().minusSeconds(1), 2);
            deliveries.create(request);
        }
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Callable<DeliveryRecord>> calls = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                var worker = "postgres-delivery-worker-" + i;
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
        }
    }
}
