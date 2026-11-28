package br.com.gabinetedigital.finance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class FinancialDashboardTests {
    private final JsonMapper mapper = JsonMapper.builder().build();

    private FinancialDashboard.Data data() {
        return new FinancialDashboard.Data(List.of(new FinancialDashboard.Entry(LocalDate.of(2026, 11, 15),
            "=texto digitado", "Alimentação", new BigDecimal("30.00"))), List.of("Alimentação", "Gasolina"),
            Instant.parse("2026-11-15T12:00:00Z"));
    }

    @Test
    void snapshotUpdatesOnlyInputValuesAndKeepsDescriptionsLiteral() {
        var requests = mapper.valueToTree(FinancialDashboard.dataUpdates(7, 8, 500, data()));
        assertThat(requests.size()).isEqualTo(2);
        var raw = requests.get(0).path("updateCells");
        assertThat(raw.path("range").path("endRowIndex").asInt()).isEqualTo(500);
        assertThat(raw.path("range").path("endColumnIndex").asInt()).isEqualTo(5);
        assertThat(raw.path("rows").get(1).path("values").get(1).path("userEnteredValue").path("stringValue")
            .asString()).isEqualTo("=texto digitado");
        assertThat(raw.path("rows").get(2).path("values").get(4).path("userEnteredValue").path("stringValue")
            .asString()).isEqualTo("Gasolina");
        assertThat(requests.findValues("formulaValue")).isEmpty();
    }

    @Test
    void layoutUsesNativeFiltersAndLocalizesOnlyFormulaArgumentSeparators() {
        var layout = mapper.valueToTree(FinancialDashboard.layout(7, 8, "_DashboardData", "pt_BR", 1000, 26));
        assertThat(layout.findValues("setDataValidation")).hasSize(4);
        assertThat(layout.findValues("stringValue").stream().map(JsonNode::asString))
            .contains("Gabinete Digital", "Resumo de despesas", "GABINETE FINANCEIRO", "Mês atual");
        assertThat(layout.findValues("formulaValue").stream().map(JsonNode::asString))
            .anyMatch(value -> value.contains("SPARKLINE('_DashboardData'!O2;'_DashboardData'!AC1:AD3)"))
            .anyMatch(value -> value.contains("QUERY(H2:K;\"select Col3,sum(Col4)"))
            .anyMatch(value -> value.contains("FILTER(AE2:AH"));
    }

    @Test
    void movingLegacyChartsPreservesTheirIdsAndUsesHiddenChartData() {
        var requests = mapper.valueToTree(FinancialDashboard.charts(7, 8, Map.of(
            "gabinete.dashboard.categories.v2", 101, "gabinete.dashboard.daily.v2", 102, "personal", 103), true));
        assertThat(requests.findValues("chartId").stream().map(JsonNode::asInt)).containsExactly(101, 102);
        assertThat(requests.findValues("updateEmbeddedObjectPosition")).hasSize(2);
        assertThat(requests.findValues("addChart")).hasSize(1);
        assertThat(requests.findValues("deleteEmbeddedObject")).isEmpty();
        assertThat(requests.findValues("sources").stream()
            .map(sources -> sources.get(0).path("sheetId").asInt())).containsOnly(8);
    }

    @Test
    void gatewayMigratesOnceThenKeepsFiltersAndChartFormatting() {
        var oauth = mock(GoogleOAuthService.class);
        var config = mock(FinanceSpreadsheetConfigService.class);
        when(config.get()).thenReturn(new FinanceSpreadsheetConfigService.Config("READY", "test-id", "https://test.invalid"));
        when(oauth.accessToken(anyString())).thenReturn("test-token");
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new GoogleFinanceSpreadsheetGateway(oauth, config, builder);
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/v4/spreadsheets/test-id"))
            .andRespond(withSuccess("""
                {"sheets":[{"properties":{"sheetId":7,"title":"Resumo"},
                "charts":[{"chartId":5,"spec":{"altText":"personal"}}]}]}
                """, MediaType.APPLICATION_JSON));
        server.expect(request -> {
            var body = ((MockClientHttpRequest) request).getBodyAsString();
            assertThat(body).contains("addChart", "addSheet", "GABINETE FINANCEIRO", "setDataValidation")
                .contains("=texto digitado")
                .doesNotContain("deleteEmbeddedObject");
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(request.getURI().getPath()).isEqualTo("/v4/spreadsheets/test-id"))
            .andRespond(withSuccess("""
                {"sheets":[{"properties":{"sheetId":7,"title":"Resumo"},"charts":[
                  {"chartId":1,"spec":{"altText":"gabinete.dashboard.categories.v1"}},
                  {"chartId":2,"spec":{"altText":"gabinete.dashboard.daily.v2"}},
                  {"chartId":3,"spec":{"altText":"gabinete.dashboard.monthly.v3"}}]},
                  {"properties":{"sheetId":8,"title":"_DashboardData","hidden":true,"gridProperties":{"rowCount":500}},
                    "developerMetadata":[{"metadataKey":"gabinete.finance.dashboard","metadataValue":"%s"}]}]}
                """.formatted(FinancialDashboard.LAYOUT_VERSION), MediaType.APPLICATION_JSON));
        server.expect(request -> {
            var batch = mapper.readTree(((MockClientHttpRequest) request).getBodyAsString()).path("requests");
            assertThat(batch.size()).isEqualTo(2);
            assertThat(batch.findValues("updateCells")).hasSize(2);
            assertThat(batch.findValues("formulaValue")).isEmpty();
            var raw = batch.get(0).path("updateCells");
            assertThat(raw.path("range").path("endRowIndex").asInt()).isEqualTo(500);
            assertThat(raw.path("rows").get(1).path("values").get(1).has("userEnteredValue")).isFalse();
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        gateway.refreshSummary(this::data);
        gateway.refreshSummary(() -> new FinancialDashboard.Data(List.of(), data().categories(), data().updatedAt()));
        server.verify();
    }
}
