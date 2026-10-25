package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class GoogleFinanceSpreadsheetGatewayTests {
    private final GoogleOAuthService oauth = mock(GoogleOAuthService.class);
    private final FinanceSpreadsheetConfigService config = mock(FinanceSpreadsheetConfigService.class);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final GoogleFinanceSpreadsheetGateway gateway = new GoogleFinanceSpreadsheetGateway(oauth, config, builder);
    private static final String METADATA = """
        {"sheets":[{"properties":{"sheetId":7,"title":"Teste de fórmulas",
        "gridProperties":{"rowCount":2000,"columnCount":12}}}]}
        """;

    GoogleFinanceSpreadsheetGatewayTests() {
        when(oauth.accessToken(GoogleOAuthService.DRIVE_FILE_SCOPE)).thenReturn("test-token");
        when(config.get()).thenReturn(new FinanceSpreadsheetConfigService.Config("READY", "test-id", "https://test.invalid"));
    }

    private void metadata() { server.expect(anything()).andRespond(withSuccess(METADATA, MediaType.APPLICATION_JSON)); }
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
