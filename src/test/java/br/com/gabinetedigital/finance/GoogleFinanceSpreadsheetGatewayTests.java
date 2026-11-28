package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GoogleFinanceSpreadsheetGatewayTests {
    private final GoogleOAuthService oauth = mock(GoogleOAuthService.class);
    private final FinanceSpreadsheetConfigService config = mock(FinanceSpreadsheetConfigService.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
    private final GoogleFinanceSpreadsheetGateway gateway = new GoogleFinanceSpreadsheetGateway(oauth, config, builder);
    private static final String METADATA = """
        {"sheets":[{"properties":{"sheetId":7,"title":"Teste de fórmulas",
        "gridProperties":{"rowCount":2000,"columnCount":12}}}]}
        """;

    GoogleFinanceSpreadsheetGatewayTests() {
        when(oauth.accessToken(GoogleOAuthService.DRIVE_FILE_SCOPE)).thenReturn("test-token");
        when(config.get()).thenReturn(new FinanceSpreadsheetConfigService.Config("READY", "test-id", "https://test.invalid"));
        when(config.userDefinedTab("test-id",7)).thenReturn(java.util.Optional.of(
            new FinanceSpreadsheetConfigService.UserDefinedTab("test-id",7,"Teste de fórmulas")));
        var optional=org.springframework.test.web.client.ExpectedCount.between(0,1000);
        server.expect(optional, request -> {
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.GET);
            assertThat(request.getURI().getPath()).isEqualTo("/v4/spreadsheets/test-id");
            assertThat(request.getURI().getQuery()).doesNotContain("ranges=");
        }).andRespond(withSuccess(METADATA,MediaType.APPLICATION_JSON));
        server.expect(optional, request -> assertThat(URLDecoder.decode(request.getURI().toString(),StandardCharsets.UTF_8))
            .contains("/values/'Categorias'!A2:D2001"))
            .andRespond(withSuccess("{\"values\":[]}",MediaType.APPLICATION_JSON));
        server.expect(optional, request -> assertThat(URLDecoder.decode(request.getURI().toString(),StandardCharsets.UTF_8))
            .contains("/values:batchGet", "!A1:I1"))
            .andRespond(withSuccess("{\"valueRanges\":[{\"values\":[]}]}",MediaType.APPLICATION_JSON));
    }

    private void metadata() { /* Shared metadata/permission fixtures above serve every validation read. */ }
    private GoogleFinanceSpreadsheetGateway.SpreadsheetCell formula(String text) {
        return new GoogleFinanceSpreadsheetGateway.SpreadsheetCell("J7", null, text, null);
    }
    private GoogleFinanceSpreadsheetGateway.SpreadsheetEdit edit(String operation, String range,
            List<GoogleFinanceSpreadsheetGateway.SpreadsheetCell> cells, String format) {
        return new GoogleFinanceSpreadsheetGateway.SpreadsheetEdit(operation,"Teste de fórmulas",null,range,List.of(),cells,format);
    }

    @Test
    void readsOriginalFormulaErrorLocaleAndSparseCoordinatesInOneGridRequest() {
        metadata();
        server.expect(request -> {
            String query=URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8);
            assertThat(query).contains("ranges='Teste de fórmulas'!J2:K7", "userEnteredValue", "effectiveValue", "locale");
            assertThat(request.getURI().getHost()).isEqualTo("sheets.googleapis.com");
        }).andExpect(header("Authorization", "Bearer test-token")).andRespond(withSuccess("""
            {"properties":{"locale":"pt_BR","timeZone":"America/Sao_Paulo"},"sheets":[{
             "properties":{"title":"Teste de fórmulas"},"data":[{"startRow":4,"startColumn":10,
             "rowData":[{"values":[{"userEnteredValue":{"formulaValue":"=IFERROR(AVERAGE(F2:F),0)"},
             "formattedValue":"#ERROR!","effectiveValue":{"errorValue":{"type":"ERROR","message":"Formula parse error."}}}]},
             {},{"values":[{"userEnteredValue":{"formulaValue":"=SUM(F2:F)"},"formattedValue":"550",
             "effectiveValue":{"numberValue":550},"effectiveFormat":{"numberFormat":{"type":"CURRENCY","pattern":"R$ #,##0.00"}}}]}]}]}]}
            """,MediaType.APPLICATION_JSON));
        var result=gateway.readSpreadsheetRange("Teste de fórmulas","J2:K7");
        assertThat(result.locale()).isEqualTo("pt_BR");
        assertThat(result.timeZone()).isEqualTo("America/Sao_Paulo");
        assertThat(result.values().get(3)).containsExactly("", "#ERROR!");
        assertThat(result.cells()).hasSize(2);
        var error=result.cells().getFirst();
        assertThat(error.cell()).isEqualTo("K5");
        assertThat(error.formula()).isEqualTo("=IFERROR(AVERAGE(F2:F),0)");
        assertThat(error.errorType()).isEqualTo("ERROR");
        assertThat(error.errorMessage()).isEqualTo("Formula parse error.");
        assertThat(result.cells().getLast().cell()).isEqualTo("K7");
        assertThat(result.cells().getLast().numberFormatType()).isEqualTo("CURRENCY");
        assertThat(result.cells().getLast().calculatedValue()).isEqualTo(550);
        server.verify();
    }

    @Test
    void rejectsOversizedReadBeforeCallingGoogle() {
        assertThatIllegalArgumentException().isThrownBy(()->gateway.readSpreadsheetRange("Teste de fórmulas","A1:Z20"));
        server.verify();
    }

    @Test
    void allowsQueryLabelsAndIgnoresFunctionNamesInsideQuotedText() {
        String formula="=QUERY(E2:F;\"select E, sum(F) where E is not null group by E label E 'Categoria', sum(F) 'Total (R$)'\";0)";
        assertThatCode(()->gateway.validateSpreadsheetEdit(edit("write_cells",null,List.of(formula(formula)),null)))
            .doesNotThrowAnyException();
        assertThatCode(()->gateway.validateSpreadsheetEdit(edit("write_cells",null,
            List.of(formula("=IFERROR(MÉDIA(F2:F);0)")),null))).doesNotThrowAnyException();
    }

    @Test
    void stillRejectsExternalReferencesUnsafeFunctionsAndUnclosedLiterals() {
        for(String formula:List.of("=SUM('Outra aba'!F2:F)","=IMPORTXML(\"https://example.com\";\"//a\")",
            "=IFERROR(AVERAGE(F2:F);\"texto)"))
            assertThatIllegalArgumentException().isThrownBy(()->gateway.validateSpreadsheetEdit(
                edit("write_cells",null,List.of(formula(formula)),null)));
    }

    @Test
    void reportFormatsOnlyTargetAreaAndDoesNotWriteValues() {
        metadata();
        server.expect(anything()).andExpect(request -> {
            var body=((org.springframework.mock.http.client.MockClientHttpRequest)request).getBodyAsString();
            assertThat(body).contains("updateBorders", "pixelSize", "290", "startColumnIndex", "9", "RIGHT")
                .doesNotContain("userEnteredValue", "mergeCells");
        }).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        assertThat(gateway.executeSpreadsheetEdit(edit("format_range","J2:K5",List.of(),"REPORT")))
            .contains("Formatação aplicada");
        server.verify();
    }

    @Test
    void dateWriteFormatsDateAndReportsFormulaErrorsAfterSuccessfulWrite() {
        metadata();
        server.expect(anything()).andExpect(request -> {
            String body=((org.springframework.mock.http.client.MockClientHttpRequest)request).getBodyAsString();
            assertThat(body).contains("dd/MM/yyyy", "formulaValue", "numberValue");
        }).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        server.expect(request -> assertThat(URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8))
            .contains("ranges='Teste de fórmulas'!J7")).andRespond(withSuccess("""
            {"sheets":[{"data":[{"startRow":6,"startColumn":9,"rowData":[{"values":[{
             "userEnteredValue":{"formulaValue":"=SUM(F2:F)"},"effectiveValue":{"errorValue":{"type":"REF"}}}]}]}]}]}
            """,MediaType.APPLICATION_JSON));
        String result=gateway.executeSpreadsheetEdit(edit("write_cells",null,List.of(
            formula("=SUM(F2:F)"),new GoogleFinanceSpreadsheetGateway.SpreadsheetCell("A2","2026-10-02",null,"DATE")),null));
        assertThat(result).contains("atualizada", "J7 (REF)").doesNotContain("não apresentam erros");
        server.verify();
    }

    @Test
    void failedPostWriteCheckDoesNotMisreportTheWriteAsFailed() {
        metadata();
        server.expect(anything()).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        server.expect(anything()).andRespond(withServerError());
        String result=gateway.executeSpreadsheetEdit(edit("write_cells",null,List.of(formula("=SUM(F2:F)")),null));
        assertThat(result).contains("atualizada", "gravação foi aplicada", "conferência do cálculo ficou indisponível");
        server.verify();
    }
    @Test
    void autoFitResizesDimensionsWithoutResettingColorsOrNumberFormats() {
        metadata();
        server.expect(anything()).andExpect(request -> {
            String body=((org.springframework.mock.http.client.MockClientHttpRequest)request).getBodyAsString();
            assertThat(body).contains("autoResizeDimensions", "COLUMNS", "ROWS")
                .doesNotContain("repeatCell", "userEnteredFormat", "userEnteredValue");
        }).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        gateway.executeSpreadsheetEdit(edit("format_range","J2:K5",List.of(),"AUTO_FIT"));
        server.verify();
    }

    @Test
    void longOriginalFormulaIsExplicitlyMarkedAsTruncated() {
        metadata();
        String longFormula="="+"x".repeat(2100);
        server.expect(anything()).andRespond(withSuccess("""
            {"properties":{"locale":"pt_BR"},"sheets":[{"properties":{"title":"Teste de fórmulas"},
            "data":[{"startRow":4,"startColumn":10,"rowData":[{"values":[{
            "userEnteredValue":{"formulaValue":"%s"},"formattedValue":"#ERROR!"}]}]}]}]}
            """.formatted(longFormula),MediaType.APPLICATION_JSON));
        var result=gateway.readSpreadsheetRange("Teste de fórmulas","K5");
        assertThat(result.truncated()).isTrue();
        assertThat(result.cells().getFirst().truncated()).isTrue();
        assertThat(result.cells().getFirst().formula()).hasSize(2000).endsWith("…");
        server.verify();
    }

    @Test
    void firstOneSheetExpenseOf190WritesBelowTheHiddenLedgerHeader() {
        assertOneSheetLedgerWrite("{\"values\":[]}", 2);
    }

    @Test
    void oneSheetLedgerReusesTheFirstVacantRowAfterADeletion() {
        assertOneSheetLedgerWrite("{\"values\":[[\"uuid-a\"],[],[\"uuid-c\"]]}", 3);
    }

    @Test
    void consolidatesBlankProductionSummaryAndOnlyThenDeletesOtherTabs() {
        RestClient.Builder freshBuilder = RestClient.builder();
        MockRestServiceServer freshServer = MockRestServiceServer.bindTo(freshBuilder).ignoreExpectOrder(true).build();
        var freshGateway = new GoogleFinanceSpreadsheetGateway(oauth, config, freshBuilder);
        ReflectionTestUtils.setField(freshGateway, "singleSummary", true);

        freshServer.expect(org.springframework.test.web.client.ExpectedCount.between(1, 20), request -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v4/spreadsheets/test-id");
            assertThat(request.getURI().getRawQuery()).doesNotContain("ranges=");
        })
            .andRespond(withSuccess("""
                {"properties":{"locale":"pt_BR","timeZone":"America/Sao_Paulo"},"sheets":[
                  {"properties":{"sheetId":0,"title":"Resumo","gridProperties":{"rowCount":1000,"columnCount":26}}},
                  {"properties":{"sheetId":10,"title":"Categorias","gridProperties":{"rowCount":2000,"columnCount":12}}},
                  {"properties":{"sheetId":11,"title":"Teste financeiro 2","gridProperties":{"rowCount":2000,"columnCount":12}}}]}
                """, MediaType.APPLICATION_JSON));
        freshServer.expect(request -> {
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("/values/'Categorias'!A1:I1");
        }).andRespond(withSuccess("{\"values\":[[\"Chave\",\"Categoria\",\"Aba\",\"ID da aba\"]]}", MediaType.APPLICATION_JSON));
        freshServer.expect(request -> {
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("/values/'Teste financeiro 2'!A1:I1");
        }).andRespond(withSuccess("{\"values\":[[\"Data\",\"Descrição\",\"Contexto\",\"Categoria\",\"Valor\"]]}", MediaType.APPLICATION_JSON));
        freshServer.expect(request -> {
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("/values:batchGet", "'Resumo'!A1:BQ1000", "valueRenderOption=FORMULA");
        }).andRespond(withSuccess("""
            {"valueRanges":[{"range":"'Resumo'!A1:BQ1000","values":[["Gabinete Digital","Resumo de despesas"]]}]}
            """, MediaType.APPLICATION_JSON));
        freshServer.expect(org.springframework.test.web.client.ExpectedCount.times(2), request -> {
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("ranges='Resumo'!B8:F8");
        }).andRespond(withSuccess("""
            {"properties":{"locale":"pt_BR","timeZone":"America/Sao_Paulo"},"sheets":[
              {"properties":{"title":"Resumo"},"data":[{"startRow":7,"startColumn":1,"rowData":[{"values":[{},{},{},{},{}]}]}]}]}
            """, MediaType.APPLICATION_JSON));
        freshServer.expect(request -> {
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("/values/'Resumo'!BI1:BQ1");
        }).andRespond(withSuccess("""
            {"values":[["ID do lançamento","Data","Negócio","Contexto","Valor","Moeda","Categoria","Descrição","Pagador"]]}
            """, MediaType.APPLICATION_JSON));

        var firstBatch = new java.util.concurrent.atomic.AtomicBoolean();
        freshServer.expect(org.springframework.test.web.client.ExpectedCount.once(), request -> {
            String body = ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString();
            assertThat(body).contains("addChart", "GABINETE FINANCEIRO", "createDeveloperMetadata")
                .doesNotContain("deleteSheet", "__GabineteSource__");
            assertThat(body.split("addChart", -1).length - 1).isEqualTo(3);
            firstBatch.set(true);
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        freshServer.expect(org.springframework.test.web.client.ExpectedCount.once(), request -> {
            String body = ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString();
            assertThat(firstBatch.get()).isTrue();
            assertThat(body).contains("deleteSheet", "10", "11");
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        var data = new FinancialDashboard.Data(List.of(), List.of("Alimentação", "Mercado"), java.time.Instant.now());
        freshGateway.consolidateIntoSummary(data, java.util.Set.of());
        freshServer.verify();
    }

    private void assertOneSheetLedgerWrite(String idRowsResponse, int expectedRow) {
        RestClient.Builder oneSheetBuilder = RestClient.builder();
        MockRestServiceServer oneSheetServer = MockRestServiceServer.bindTo(oneSheetBuilder).build();
        var oneSheetGateway = new GoogleFinanceSpreadsheetGateway(oauth, config, oneSheetBuilder);
        ReflectionTestUtils.setField(oneSheetGateway, "singleSummary", true);

        oneSheetServer.expect(request -> {
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.GET);
            assertThat(URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8))
                .contains("/values/'Resumo'!BI2:BI?");
        }).andRespond(withSuccess(idRowsResponse, MediaType.APPLICATION_JSON));
        oneSheetServer.expect(request -> {
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.GET);
            assertThat(request.getURI().getPath()).isEqualTo("/v4/spreadsheets/test-id");
        }).andRespond(withSuccess("""
            {"sheets":[{"properties":{"sheetId":7,"title":"Resumo",
            "gridProperties":{"rowCount":1000,"columnCount":69}}}]}
            """, MediaType.APPLICATION_JSON));
        String target = "'Resumo'!BI" + expectedRow + ":BQ" + expectedRow;
        oneSheetServer.expect(request -> {
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.GET);
            assertThat(URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8))
                .contains("/values/" + target);
        }).andRespond(withSuccess("{\"values\":[]}", MediaType.APPLICATION_JSON));
        oneSheetServer.expect(request -> {
            assertThat(request.getMethod()).isEqualTo(org.springframework.http.HttpMethod.PUT);
            String uri = URLDecoder.decode(request.getURI().toString(), StandardCharsets.UTF_8);
            assertThat(uri).contains("/values/" + target, "valueInputOption=RAW").doesNotContain(":append");
            String body = ((org.springframework.mock.http.client.MockClientHttpRequest) request).getBodyAsString();
            assertThat(body).contains("uuid-r190", "190.00", "Veículo", "pneu");
        }).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        String actual = oneSheetGateway.nextSummaryLedgerRange("test-id");
        assertThat(actual).isEqualTo(target);
        oneSheetGateway.update("test-id", actual, List.of(List.of("uuid-r190", "2026-11-28", "Sem negócio",
            "UNASSIGNED", new BigDecimal("190.00"), "BRL", "Veículo", "pneu", "Você")));
        oneSheetServer.verify();
    }

    @Test
    void creationIncludesLegibleLayoutAndChecksItsFormulas() {
        metadata();
        server.expect(anything()).andExpect(request -> {
            String body=((org.springframework.mock.http.client.MockClientHttpRequest)request).getBodyAsString();
            assertThat(body).contains("addSheet", "updateBorders", "pixelSize", "fontSize", "formulaValue");
        }).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        server.expect(anything()).andRespond(withSuccess("""
            {"sheets":[{"data":[{"startRow":6,"startColumn":9,"rowData":[{"values":[{
             "userEnteredValue":{"formulaValue":"=SUM(F2:F)"},"effectiveValue":{"numberValue":550}}]}]}]}]}
            """,MediaType.APPLICATION_JSON));
        var created=gateway.createSpreadsheetTab("Nova aba",List.of("Descrição","Valor"),List.of(formula("=SUM(F2:F)")));
        assertThat(created.formulaVerification()).contains("conferidas", "não apresentam erros");
        server.verify();
    }

}
