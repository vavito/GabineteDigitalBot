package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.expense.ExpenseMutationService;
import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Manages the app-owned finance workbook through the client's Google OAuth connection. */
@Service
public class GoogleFinanceSpreadsheetGateway {
    private static final String API = "https://sheets.googleapis.com/v4/spreadsheets";
    private static final String SCOPE = GoogleOAuthService.DRIVE_FILE_SCOPE;
    private static final String SUMMARY_TAB = "Resumo";
    private static final String CATEGORIES_TAB = "Categorias";
    private static final int MAX_CATEGORY_MAP_ROWS = 2_000;
    private static final int MAX_EXPENSE_ROWS = 20_000;
    private static final int MAX_CUSTOM_TAB_ROWS = 2_000;
    private static final int MAX_CUSTOM_TAB_COLUMNS = 26;
    private static final int MAX_CUSTOM_TAB_CELLS = 40;
    private static final int MAX_PRECONDITION_LENGTH = 2_000_000;
    private static final Pattern CELL_ADDRESS = Pattern.compile("(?i)^([A-Z]{1,2})([1-9][0-9]{0,3})$");
    private static final Pattern RANGE_ADDRESS = Pattern.compile("(?i)^([A-Z]{1,2}[1-9][0-9]{0,3})(?::([A-Z]{1,2}[1-9][0-9]{0,3}))?$");
    private static final Pattern FORMULA_FUNCTION = Pattern.compile("(?i)(?<![A-Z0-9_.])([A-Z][A-Z0-9_.]*)\\s*\\(");
    private static final Set<String> ALLOWED_FORMULA_FUNCTIONS = Set.of(
        "SUM", "SOMA", "AVERAGE", "MEDIA", "AVERAGEIF", "MEDIASE", "AVERAGEIFS", "MEDIASES",
        "COUNT", "CONTAR", "COUNTA", "CONT.VALORES", "COUNTUNIQUE", "COUNTUNIQUEIFS",
        "IF", "SE", "IFS", "SES", "IFERROR", "SEERRO", "IFNA", "SE.ND", "AND", "E", "OR", "OU", "NOT", "NAO",
        "SUMIF", "SOMASE", "SUMIFS", "SOMASES", "SUMPRODUCT", "SOMARPRODUTO",
        "COUNTIF", "CONT.SE", "COUNTIFS", "CONT.SES", "QUERY", "FILTER", "FILTRO", "SORT", "ORDENAR",
        "UNIQUE", "UNICO", "ARRAYFORMULA", "MIN", "MINIMO", "MAX", "MAXIMO", "MINIFS", "MAXIFS",
        "ROUND", "ARRED", "ROUNDUP", "ARREDONDAR.PARA.CIMA", "ROUNDDOWN", "ARREDONDAR.PARA.BAIXO", "ABS",
        "INDEX", "INDICE", "MATCH", "CORRESP", "VLOOKUP", "PROCV", "HLOOKUP", "PROCH", "XLOOKUP", "PROCX",
        "SUBTOTAL", "SMALL", "MENOR", "LARGE", "MAIOR", "TEXT", "TEXTO", "VALUE", "VALOR",
        "DATE", "DATA", "TODAY", "HOJE", "YEAR", "ANO", "MONTH", "MES", "DAY", "DIA",
        "EOMONTH", "FIMMES", "CONCAT", "CONCATENATE", "CONCATENAR", "TEXTJOIN", "JOIN", "SPLIT",
        "TRIM", "ARRUMAR", "UPPER", "MAIUSCULA", "LOWER", "MINUSCULA", "PROPER", "PRI.MAIUSCULA",
        "ROW", "LIN", "ROWS", "LINHAS", "COLUMN", "COL", "COLUMNS", "COLUNAS");
    static final List<Object> EXPENSE_HEADERS = List.of("ID do lançamento", "Data", "Negócio", "Contexto",
        "Valor", "Moeda", "Categoria", "Descrição", "Pagador");
    static final List<Object> CATEGORY_HEADERS = List.of("Chave", "Categoria", "Aba", "ID da aba");

    private final GoogleOAuthService oauth;
    private final FinanceSpreadsheetConfigService config;
    private final RestClient rest;
    @org.springframework.beans.factory.annotation.Value("${app.google.spreadsheets.single-summary:false}")
    private boolean singleSummary;


    public GoogleFinanceSpreadsheetGateway(GoogleOAuthService oauth, FinanceSpreadsheetConfigService config,
                                          RestClient.Builder builder) {
        this.oauth = oauth;
        this.config = config;
        this.rest = builder.build();
    }

    public String spreadsheetUrl() {
        FinanceSpreadsheetConfigService.Config current = config.get();
        if (!"READY".equals(current.status()))
            throw new IllegalStateException("A planilha financeira ainda não foi criada.");
        return current.spreadsheetUrl();
    }

    /** Creates the workbook on explicit request, or returns its existing URL without making a duplicate. */
    public String createFinancialSpreadsheet() {
        ensureSpreadsheet();
        return spreadsheetUrl();
    }

    /** Creates a new, app-owned tab with headers and optional typed values or local formulas. */
    public SpreadsheetTab createSpreadsheetTab(String title, List<String> headers, List<SpreadsheetCell> cells) {
        String safeTitle = validateTabTitle(title);
        requireUnreservedTitle(safeTitle);
        if (headers == null || headers.isEmpty() || headers.size() > MAX_CUSTOM_TAB_COLUMNS
            || headers.stream().anyMatch(header -> header == null || header.isBlank() || header.length() > 100))
            throw new IllegalArgumentException("Informe de 1 a 26 cabeçalhos curtos para a nova aba.");
        if (cells == null || cells.size() > MAX_CUSTOM_TAB_CELLS)
            throw new IllegalArgumentException("A nova aba aceita até 40 células adicionais.");

        Map<CellAddress, Map<String, Object>> values = new HashMap<>();
        for (int column = 0; column < headers.size(); column++)
            values.put(new CellAddress(0, column), Map.of("stringValue", headers.get(column).strip()));

        int rowCount = 1;
        int columnCount = headers.size();
        int formulaCount = 0;
        for (SpreadsheetCell cell : cells) {
            if (cell == null) throw new IllegalArgumentException("Uma célula da aba está vazia.");
            boolean hasValue = cell.value() != null;
            boolean hasFormula = cell.formula() != null;
            if (hasValue == hasFormula)
                throw new IllegalArgumentException("Cada célula deve conter um texto ou uma fórmula, nunca ambos.");
            if (hasValue && cell.value().length() > 500)
                throw new IllegalArgumentException("O valor de cada célula está limitado a 500 caracteres.");
            if (hasFormula) {
                validateLocalFormula(cell.formula());
                if (cell.valueType() != null)
                    throw new IllegalArgumentException("Uma fórmula não deve ter tipo de valor.");
            }

            CellAddress address = parseCellAddress(cell.cell());
            if (address.row() == 0 && address.column() < headers.size())
                throw new IllegalArgumentException("Uma célula adicional não pode substituir os cabeçalhos.");
            Map<String, Object> enteredValue = hasFormula
                ? Map.of("formulaValue", cell.formula().strip())
                : spreadsheetValue(cell.value(), cell.valueType());
            if (values.putIfAbsent(address, enteredValue) != null)
                throw new IllegalArgumentException("Há duas informações para a mesma célula.");
            rowCount = Math.max(rowCount, address.row() + 1);
            columnCount = Math.max(columnCount, address.column() + 1);
            if (hasFormula) formulaCount++;
        }
        if (rowCount > MAX_CUSTOM_TAB_ROWS || columnCount > MAX_CUSTOM_TAB_COLUMNS)
            throw new IllegalArgumentException("A aba de teste fica limitada às linhas 1–2000 e colunas A–Z.");

        String spreadsheetId = ensureSpreadsheet();
        String token = oauth.accessToken(SCOPE);
        List<JsonNode> existingSheets = sheetProperties(getSpreadsheet(spreadsheetId, token));
        boolean titleExists = existingSheets.stream().anyMatch(sheet ->
            safeTitle.equalsIgnoreCase(sheet.path("title").asString("")));
        if (titleExists)
            throw new IllegalArgumentException("Já existe uma aba com esse nome. Não alterei a aba existente; escolha outro nome.");
        if (existingSheets.size() >= 200)
            throw new IllegalStateException("A planilha atingiu o limite operacional de abas.");

        int newSheetId = nextSheetId(existingSheets);
        List<Map<String, Object>> requests = new ArrayList<>(List.of(
            addSheetRequest(safeTitle, existingSheets.size(), newSheetId, rowCount, columnCount),
            updateCellsRequest(newSheetId, rowCount, columnCount, values),
            headerStyleRequest(newSheetId, headers.size())));
        requests.addAll(layoutRequests(newSheetId, new RangeAddress(0, 0, Math.max(2, rowCount), columnCount,
            (long)Math.max(2, rowCount) * columnCount), "TABLE"));
        requests.addAll(typedDateFormats(newSheetId, cells));
        batchUpdate(spreadsheetId, token, requests);
        config.registerUserDefinedTab(spreadsheetId, newSheetId, safeTitle);
        return new SpreadsheetTab(safeTitle, spreadsheetUrl(), formulaCount, verifyWrittenFormulas(spreadsheetId, safeTitle, cells));
    }

    /** Lists only tabs in the app-owned finance workbook. */
    public SpreadsheetReadResult listSpreadsheetTabs() {
        FinanceSpreadsheetConfigService.Config current = config.get();
        if (!"READY".equals(current.status()))
            throw new IllegalStateException("A planilha financeira ainda não foi criada.");
        List<String> titles = sheetProperties(getSpreadsheet(current.spreadsheetId(), oauth.accessToken(SCOPE)))
            .stream().map(sheet -> sheet.path("title").asString("")).filter(title -> !title.isBlank()).toList();
        return new SpreadsheetReadResult(current.spreadsheetUrl(), null, null, titles, List.of(), false, null, null, List.of());
    }

    /** Reads a small, explicitly named range from a tab in the app-owned finance workbook. */
    public SpreadsheetReadResult readSpreadsheetRange(String tab, String range) {
        String safeTab = validateExistingTab(tab);
        RangeAddress parsed = parseRangeAddress(range);
        if (parsed.cells() > 200)
            throw new IllegalArgumentException("A consulta está limitada a 200 células por vez.");
        FinanceSpreadsheetConfigService.Config current = readyConfig();
        requireExistingTab(current.spreadsheetId(), safeTab);
        URI uri = UriComponentsBuilder.fromUriString(API + "/{id}")
            .queryParam("ranges", quote(safeTab) + "!" + range.strip())
            .queryParam("fields", "properties(locale,timeZone),sheets(properties(title),data(startRow,startColumn,rowData(values(userEnteredValue,effectiveValue,formattedValue,effectiveFormat(numberFormat)))))")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", current.spreadsheetId())).toUri();
        JsonNode response;
        try {
            response = rest.get().uri(uri).headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao consultar fórmulas e resultados da planilha financeira.");
        }
        if (response == null || !response.path("sheets").isArray() || response.path("sheets").isEmpty())
            throw new IllegalStateException("A consulta não retornou os dados da aba solicitada.");
        List<List<Object>> values = new ArrayList<>();
        for (int row = parsed.startRow(); row < parsed.endRow(); row++) {
            List<Object> cells = new ArrayList<>();
            for (int col = parsed.startColumn(); col < parsed.endColumn(); col++) cells.add("");
            values.add(cells);
        }
        List<SpreadsheetCellDiagnostic> diagnostics = new ArrayList<>();
        boolean truncated = false;
        for (JsonNode sheet : response.path("sheets")) {
            if (!safeTab.equals(sheet.path("properties").path("title").asString(""))) continue;
            for (JsonNode grid : sheet.path("data")) {
                int row = grid.path("startRow").asInt(0);
                int startColumn = grid.path("startColumn").asInt(0);
                for (JsonNode rowData : grid.path("rowData")) {
                    int col = startColumn;
                    for (JsonNode cell : rowData.path("values")) {
                        if (row >= parsed.startRow() && row < parsed.endRow()
                            && col >= parsed.startColumn() && col < parsed.endColumn()) {
                            JsonNode entered = cell.path("userEnteredValue");
                            JsonNode effective = cell.path("effectiveValue");
                            String formula = entered.path("formulaValue").asString(null);
                            String displayed = cell.path("formattedValue").asString("");
                            String errorType = effective.path("errorValue").path("type").asString(null);
                            String errorMessage = effective.path("errorValue").path("message").asString(null);
                            Object calculated = effective.has("numberValue") ? effective.path("numberValue").numberValue()
                                : effective.has("boolValue") ? effective.path("boolValue").asBoolean()
                                : boundedCellText(effective.path("stringValue").asString(""), 500);
                            boolean cellTruncated = displayed.length() > 500
                                || (formula != null && formula.length() > 2000)
                                || (errorMessage != null && errorMessage.length() > 1000)
                                || effective.path("stringValue").asString("").length() > 500;
                            truncated |= cellTruncated;
                            values.get(row - parsed.startRow()).set(col - parsed.startColumn(), boundedCellText(displayed, 500));
                            if (!entered.isMissingNode() || !effective.isMissingNode() || !displayed.isEmpty())
                                diagnostics.add(new SpreadsheetCellDiagnostic(column(col + 1) + (row + 1),
                                    boundedCellText(formula, 2000), calculated, boundedCellText(displayed, 500),
                                    errorType, boundedCellText(errorMessage, 1000), cellTruncated,
                                    cell.path("effectiveFormat").path("numberFormat").path("type").asString(null),
                                    boundedCellText(cell.path("effectiveFormat").path("numberFormat").path("pattern").asString(null), 200)));
                        }
                        col++;
                    }
                    row++;
                }
            }
        }
        return new SpreadsheetReadResult(current.spreadsheetUrl(), safeTab, range.strip(), List.of(),
            values.stream().map(List::copyOf).toList(), truncated,
            response.path("properties").path("locale").asString(null),
            response.path("properties").path("timeZone").asString(null), List.copyOf(diagnostics));
    }

    private String verifyWrittenFormulas(String id, String tab, List<SpreadsheetCell> cells) {
        List<SpreadsheetCell> formulas = cells.stream().filter(cell -> cell.formula() != null).toList();
        if (formulas.isEmpty()) return "";
        try {
            var builder = UriComponentsBuilder.fromUriString(API + "/{id}");
            for (SpreadsheetCell cell : formulas) builder.queryParam("ranges", quote(tab) + "!" + cell.cell());
            URI uri = builder.queryParam("fields", "sheets(data(startRow,startColumn,rowData(values(userEnteredValue,effectiveValue))))")
                .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id)).toUri();
            JsonNode result = rest.get().uri(uri).headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .retrieve().body(JsonNode.class);
            if (result == null) return " A gravação foi aplicada, mas não consegui conferir o cálculo das fórmulas.";
            List<String> errors = new ArrayList<>();
            int checked = 0;
            for (JsonNode sheet : result.path("sheets")) for (JsonNode grid : sheet.path("data")) {
                int row = grid.path("startRow").asInt(0);
                for (JsonNode rowData : grid.path("rowData")) {
                    int col = grid.path("startColumn").asInt(0);
                    for (JsonNode cell : rowData.path("values")) {
                        if (cell.path("userEnteredValue").has("formulaValue")) {
                            if (!cell.path("effectiveValue").isMissingNode()) checked++;
                            JsonNode error = cell.path("effectiveValue").path("errorValue");
                            if (!error.isMissingNode()) errors.add(column(col + 1) + (row + 1) + " ("
                                + error.path("type").asString("ERROR") + ")");
                        }
                        col++;
                    }
                    row++;
                }
            }
            if (!errors.isEmpty()) return " A conferência encontrou erros em " + String.join(", ", errors)
                + ". Peça para analisar novamente essas células.";
            if (checked != formulas.size()) return " A gravação foi aplicada; o resultado das fórmulas ainda precisa ser conferido.";
            return " As fórmulas gravadas foram conferidas e não apresentam erros nesta consulta.";
        } catch (RuntimeException failure) {
            // The write already succeeded. A failed verification must never report it as an unapplied edit.
            return " A gravação foi aplicada, mas a conferência do cálculo ficou indisponível. Consulte as células novamente.";
        }
    }

    private static String boundedCellText(String value, int limit) {
        return value == null || value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }

    /** Performs local validation before an edit is presented for approval. */
    public void validateSpreadsheetEdit(SpreadsheetEdit edit) {
        if (singleSummary) throw new IllegalArgumentException(
            "A planilha usa uma única aba gerenciada. Altere os lançamentos pelo módulo financeiro.");
        if (edit == null || edit.operation() == null)
            throw new IllegalArgumentException("Operação da planilha ausente.");
        switch (edit.operation().strip().toLowerCase(Locale.ROOT)) {
            case "create_tab" -> {
                requireUnreservedTitle(validateTabTitle(edit.title()));
                if (edit.headers() == null || edit.headers().isEmpty() || edit.headers().size() > MAX_CUSTOM_TAB_COLUMNS
                    || edit.headers().stream().anyMatch(header -> header == null || header.isBlank() || header.length() > 100))
                    throw new IllegalArgumentException("Informe de 1 a 26 cabeçalhos curtos para a nova aba.");
                Map<CellAddress, Map<String, Object>> cells = validateCells(edit.cells(), edit.headers().size());
                int maxRow = cells.keySet().stream().mapToInt(CellAddress::row).max().orElse(0) + 1;
                int maxColumn = Math.max(edit.headers().size(), cells.keySet().stream()
                    .mapToInt(CellAddress::column).max().orElse(-1) + 1);
                if (maxRow > MAX_CUSTOM_TAB_ROWS || maxColumn > MAX_CUSTOM_TAB_COLUMNS)
                    throw new IllegalArgumentException("A nova aba fica limitada às linhas 1–2000 e colunas A–Z.");
            }
            case "write_cells" -> {
                String tab = validateExistingTab(edit.tab());
                requireUserDefinedTabByTitle(tab);
                if (edit.cells() == null || edit.cells().isEmpty() || edit.cells().size() > MAX_CUSTOM_TAB_CELLS)
                    throw new IllegalArgumentException("Informe de 1 a 40 células para atualizar por vez.");
                validateCells(edit.cells(), 0);
            }
            case "clear_range" -> {
                String tab = validateExistingTab(edit.tab());
                requireUserDefinedTabByTitle(tab);
                if (parseRangeAddress(edit.range()).cells() > 500)
                    throw new IllegalArgumentException("A limpeza está limitada a 500 células por vez.");
            }
            case "rename_tab" -> {
                String tab = validateExistingTab(edit.tab());
                requireUnreservedTitle(validateTabTitle(edit.title()));
                requireUserDefinedTabByTitle(tab);
            }
            case "delete_tab" -> {
                String tab = validateExistingTab(edit.tab());
                requireUserDefinedTabByTitle(tab);
            }
            case "format_range" -> {
                String tab = validateExistingTab(edit.tab());
                requireFormatAllowed(tab);
                if (parseRangeAddress(edit.range()).cells() > 5_000)
                    throw new IllegalArgumentException("A formatação está limitada a 5.000 células por vez.");
                formatFor(edit.format());
            }
            default -> throw new IllegalArgumentException("Operação de planilha não reconhecida.");
        }
    }

    /** Applies one fully specified edit to the app-owned workbook after Telegram approval. */
    public String executeSpreadsheetEdit(SpreadsheetEdit edit) {
        return executeSpreadsheetEdit(edit, null);
    }

    public String executeSpreadsheetEdit(SpreadsheetEdit edit, SpreadsheetEditPrecondition precondition) {
        validateSpreadsheetEdit(edit);
        String operation = edit.operation().strip().toLowerCase(Locale.ROOT);
        String spreadsheetId = ensureSpreadsheet();
        if (precondition != null) verifySpreadsheetEditPrecondition(edit, precondition);
        String token = oauth.accessToken(SCOPE);
        List<JsonNode> sheets = sheetProperties(getSpreadsheet(spreadsheetId, token));
        switch (operation) {
            case "create_tab" -> {
                SpreadsheetTab created = createSpreadsheetTab(edit.title(), edit.headers(), edit.cells());
                return "Aba “" + created.title() + "” criada" + (created.formulaCount() == 0 ? "." : " com "
                    + created.formulaCount() + " fórmula(s).") + created.formulaVerification();
            }
            case "write_cells" -> {
                String tab = validateExistingTab(edit.tab());
                Integer sheetId = findSheetId(sheets, tab);
                if (sheetId == null) throw new IllegalArgumentException("Não encontrei essa aba na planilha.");
                requireUserDefinedTab(spreadsheetId, tab, sheetId, sheets);
                if (edit.cells() == null || edit.cells().isEmpty() || edit.cells().size() > MAX_CUSTOM_TAB_CELLS)
                    throw new IllegalArgumentException("Informe de 1 a 40 células para atualizar por vez.");
                Map<CellAddress, Map<String, Object>> values = new HashMap<>();
                for (SpreadsheetCell cell : edit.cells()) {
                    if (cell == null) throw new IllegalArgumentException("Uma célula está vazia.");
                    boolean hasValue = cell.value() != null;
                    boolean hasFormula = cell.formula() != null;
                    if (hasValue == hasFormula)
                        throw new IllegalArgumentException("Cada célula deve conter um valor ou fórmula.");
                    if (hasValue && cell.value().length() > 500)
                        throw new IllegalArgumentException("O texto de cada célula está limitado a 500 caracteres.");
                    if (hasFormula) {
                        validateLocalFormula(cell.formula());
                        if (cell.valueType() != null)
                            throw new IllegalArgumentException("Uma fórmula não deve ter tipo de valor.");
                    }
                    CellAddress address = parseCellAddress(cell.cell());
                    Map<String, Object> value = hasFormula
                        ? Map.of("formulaValue", cell.formula().strip())
                        : spreadsheetValue(cell.value(), cell.valueType());
                    if (values.putIfAbsent(address, value) != null)
                        throw new IllegalArgumentException("Há duas informações para a mesma célula.");
                }
                int maxRow = values.keySet().stream().mapToInt(CellAddress::row).max().orElse(0) + 1;
                int maxColumn = values.keySet().stream().mapToInt(CellAddress::column).max().orElse(0) + 1;
                ensureGridSize(spreadsheetId, token, sheetId, maxRow, maxColumn, sheets);
                List<Map<String, Object>> requests = new ArrayList<>();
                values.forEach((address, value) -> requests.add(cellUpdateRequest(sheetId,
                    address.row(), address.column(), value)));
                requests.addAll(typedDateFormats(sheetId, edit.cells()));
                batchUpdate(spreadsheetId, token, requests);
                return values.size() + " célula(s) atualizada(s) na aba “" + tab + "”."
                    + verifyWrittenFormulas(spreadsheetId, tab, edit.cells());
            }
            case "clear_range" -> {
                String tab = validateExistingTab(edit.tab());
                Integer sheetId = findSheetId(sheets, tab);
                if (sheetId == null) throw new IllegalArgumentException("Não encontrei essa aba na planilha.");
                requireUserDefinedTab(spreadsheetId, tab, sheetId, sheets);
                RangeAddress parsed = parseRangeAddress(edit.range());
                if (parsed.cells() > 500) throw new IllegalArgumentException("A limpeza está limitada a 500 células por vez.");
                clearBySheetId(spreadsheetId, token, sheetId, parsed);
                return "O intervalo " + edit.range().strip() + " da aba “" + tab + "” foi limpo.";
            }
            case "rename_tab" -> {
                String tab = validateExistingTab(edit.tab());
                String newTitle = validateTabTitle(edit.title());
                requireUnreservedTitle(newTitle);
                if (sheets.stream().anyMatch(sheet -> newTitle.equalsIgnoreCase(sheet.path("title").asString(""))))
                    throw new IllegalArgumentException("Já existe uma aba com esse nome.");
                Integer sheetId = findSheetId(sheets, tab);
                if (sheetId == null) throw new IllegalArgumentException("Não encontrei essa aba na planilha.");
                requireUserDefinedTab(spreadsheetId, tab, sheetId, sheets);
                batchUpdate(spreadsheetId, token, List.of(Map.of("updateSheetProperties", Map.of(
                    "properties", Map.of("sheetId", sheetId, "title", newTitle), "fields", "title"))));
                config.confirmUserDefinedTabRename(spreadsheetId, sheetId, tab, newTitle);
                return "Aba renomeada de “" + tab + "” para “" + newTitle + "”.";
            }
            case "delete_tab" -> {
                String tab = validateExistingTab(edit.tab());
                Integer sheetId = findSheetId(sheets, tab);
                if (sheetId == null) throw new IllegalArgumentException("Não encontrei essa aba na planilha.");
                requireUserDefinedTab(spreadsheetId, tab, sheetId, sheets);
                if (sheets.size() <= 1) throw new IllegalStateException("O Google Sheets exige pelo menos uma aba.");
                batchUpdate(spreadsheetId, token, List.of(Map.of("deleteSheet", Map.of("sheetId", sheetId))));
                config.removeUserDefinedTab(spreadsheetId, sheetId);
                return "Aba “" + tab + "” excluída.";
            }
            case "format_range" -> {
                String tab = validateExistingTab(edit.tab());
                requireFormatAllowed(tab);
                RangeAddress parsed = parseRangeAddress(edit.range());
                if (parsed.cells() > 5_000) throw new IllegalArgumentException("A formatação está limitada a 5.000 células por vez.");
                Integer sheetId = findSheetId(sheets, tab);
                if (sheetId == null) throw new IllegalArgumentException("Não encontrei essa aba na planilha.");
                ensureGridSize(spreadsheetId, token, sheetId, parsed.endRow(), parsed.endColumn(), sheets);
                batchUpdate(spreadsheetId, token, layoutRequests(sheetId, parsed, edit.format()));
                return "Formatação aplicada ao intervalo " + edit.range().strip() + " da aba “" + tab + "”.";
            }
            default -> throw new IllegalArgumentException("Operação de planilha não reconhecida.");
        }
    }

    public record SpreadsheetCell(String cell, String value, String formula, String valueType) {}
    public record SpreadsheetTab(String title, String url, int formulaCount, String formulaVerification) {}
    public record SpreadsheetReadResult(String url, String tab, String range, List<String> tabs,
                                        List<List<Object>> values, boolean truncated, String locale, String timeZone,
                                        List<SpreadsheetCellDiagnostic> cells) {}
    public record SpreadsheetCellDiagnostic(String cell, String formula, Object calculatedValue,
                                            String formattedValue, String errorType, String errorMessage,
                                            boolean truncated, String numberFormatType, String numberFormatPattern) {}
    public record SpreadsheetEdit(String operation, String tab, String title, String range,
                                  List<String> headers, List<SpreadsheetCell> cells, String format) {}
    public record SpreadsheetEditPrecondition(String spreadsheetId, String operation, String tab,
                                              Integer sheetId, String snapshot, String snapshotSha256) {}

    /** Captures the exact target identity and the relevant previous state before asking for approval. */
    public SpreadsheetEditPrecondition prepareSpreadsheetEdit(SpreadsheetEdit edit) {
        validateSpreadsheetEdit(edit);
        FinanceSpreadsheetConfigService.Config current = readyConfig();
        String operation = edit.operation().strip().toLowerCase(Locale.ROOT);
        List<JsonNode> sheets = sheetProperties(getSpreadsheet(current.spreadsheetId(), oauth.accessToken(SCOPE)));
        String snapshot;
        Integer sheetId = null;
        String tab = "create_tab".equals(operation) ? validateTabTitle(edit.title()) : validateExistingTab(edit.tab());

        if ("create_tab".equals(operation)) {
            if (sheets.stream().anyMatch(sheet -> tab.equalsIgnoreCase(sheet.path("title").asString(""))))
                throw new SpreadsheetEditStaleException("Já existe uma aba com esse nome; revise as abas e faça um novo pedido.");
            snapshot = "CREATE|" + current.spreadsheetId() + "|" + tab + "|ABSENT";
        } else {
            JsonNode target = sheets.stream().filter(sheet -> tab.equals(sheet.path("title").asString("")))
                .findFirst().orElse(null);
            if (target == null) {
                if (config.userDefinedTabByTitle(current.spreadsheetId(), tab).isPresent())
                    throw new SpreadsheetEditStaleException("A aba “" + tab + "” foi excluída externamente; confira a planilha e faça um novo pedido.");
                throw new IllegalArgumentException("Não encontrei a aba “" + tab + "” na planilha financeira.");
            }
            sheetId = target.path("sheetId").asInt(-1);
            if (sheetId < 0) throw new IllegalStateException("A API não informou o ID da aba.");
            JsonNode grid = target.path("gridProperties");
            int rowCount = grid.path("rowCount").asInt(1_000);
            int columnCount = grid.path("columnCount").asInt(26);
            String targetIdentity = current.spreadsheetId() + "|" + sheetId + "|" + tab + "|"
                + rowCount + "x" + columnCount + "|" + target;
            snapshot = switch (operation) {
                case "write_cells" -> targetIdentity + "|CELLS|" + readRawRanges(current.spreadsheetId(),
                    java.util.stream.Stream.concat(edit.cells().stream().map(cell -> quote(tab) + "!" + cell.cell().strip()),
                        java.util.stream.Stream.of(quote(tab)+"!A1:"+column(Math.min(26,columnCount))+"1")).toList());
                case "clear_range" -> targetIdentity + "|RANGE|" + edit.range().strip() + "|"
                    + readRawRanges(current.spreadsheetId(), List.of(quote(tab) + "!" + edit.range().strip(),
                        quote(tab)+"!A1:"+column(Math.min(26,columnCount))+"1"));
                case "rename_tab", "delete_tab" -> {
                    if (rowCount > MAX_CUSTOM_TAB_ROWS || columnCount > MAX_CUSTOM_TAB_COLUMNS)
                        throw new IllegalArgumentException("A aba excede o limite de 2.000 linhas e 26 colunas para revisar seu conteúdo com segurança.");
                    yield targetIdentity + "|FULL|" + readRawRanges(current.spreadsheetId(),
                        List.of(quote(tab) + "!A1:Z" + MAX_CUSTOM_TAB_ROWS));
                }
                case "format_range" -> targetIdentity + "|FORMAT|" + edit.range().strip();
                default -> throw new IllegalArgumentException("Operação de planilha não reconhecida.");
            };
        }
        if (snapshot.length() > MAX_PRECONDITION_LENGTH)
            throw new IllegalArgumentException("O conteúdo é grande demais para guardar uma conferência segura nesta proposta.");
        return new SpreadsheetEditPrecondition(current.spreadsheetId(), operation, tab, sheetId,
            snapshot, sha256(snapshot));
    }

    private void verifySpreadsheetEditPrecondition(SpreadsheetEdit edit, SpreadsheetEditPrecondition expected) {
        if (expected == null || expected.snapshot() == null || expected.snapshotSha256() == null
            || !MessageDigest.isEqual(sha256(expected.snapshot()).getBytes(StandardCharsets.US_ASCII),
                expected.snapshotSha256().getBytes(StandardCharsets.US_ASCII)))
            throw new SpreadsheetEditStaleException("A conferência salva para esta aprovação está ausente ou foi alterada.");
        SpreadsheetEditPrecondition current = prepareSpreadsheetEdit(edit);
        if (!expected.spreadsheetId().equals(current.spreadsheetId())
            || !expected.operation().equals(current.operation())
            || !Objects.equals(expected.tab(), current.tab())
            || !Objects.equals(expected.sheetId(), current.sheetId())
            || !expected.snapshotSha256().equals(current.snapshotSha256())
            || !expected.snapshot().equals(current.snapshot()))
            throw new SpreadsheetEditStaleException("A planilha mudou depois da proposta. Não apliquei a alteração; confira o conteúdo atual e faça um novo pedido.");
    }

    @org.springframework.transaction.annotation.Transactional(
        propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public String syncExpense(ExpenseMetricsService.ExpenseSheetRow expense) {
        String spreadsheetId = ensureSpreadsheet();
        String expenseId = expense.id().toString();
        List<Object> expected = List.of(expenseId, expense.occurredOn().toString(), safeCell(expense.businessName()),
            safeCell(expense.financialContext()), expense.amount(), expense.currency(), expense.category(),
            safeCell(expense.description()), safeCell(expense.payer()));
        String payloadHash = sha256(expected.toString());
        FinanceSpreadsheetConfigService.SyncReservation reservation = config.reserveExpenseSync(spreadsheetId,
            expense.id(), categoryKey(singleSummary ? SUMMARY_TAB : expense.category()), payloadHash);
        if (reservation.disposition() == FinanceSpreadsheetConfigService.SyncDisposition.BUSY)
            throw new IllegalStateException("Outra instância está sincronizando este lançamento; a fila tentará novamente.");
        if (reservation.disposition() == FinanceSpreadsheetConfigService.SyncDisposition.CONFLICT)
            throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,
                "O mesmo lançamento foi apresentado com dados diferentes enquanto a sincronização estava registrada.");

        String tabName = reservation.tabName();
        boolean appendStarted = false;
        boolean appendAcknowledged = false;
        try {
            tabName = ensureCategoryTab(spreadsheetId, expense.category());
            ExistingExpense existing = findExpense(spreadsheetId, tabName, expenseId);
            if (existing != null) {
                verifyExpenseMatches(existing, expected, expenseId, tabName);
                config.finishExpenseSync(reservation.operationId(), reservation.claimToken(), "VERIFIED", tabName, null);
                return tabName;
            }
            if (reservation.disposition() == FinanceSpreadsheetConfigService.SyncDisposition.RECONCILE_ONLY) {
                config.finishExpenseSync(reservation.operationId(), reservation.claimToken(), "UNKNOWN", tabName,
                    "A operação anterior não pode ser repetida automaticamente e o ID não foi localizado.");
                throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.UNKNOWN,
                    "A tentativa anterior ficou inconclusiva e o ID ainda não foi localizado. Não repeti a gravação; é necessária conferência manual.");
            }

            if (singleSummary) {
                String target = nextSummaryLedgerRange(spreadsheetId);
                appendStarted = true;
                update(spreadsheetId, target, List.of(expected));
                appendAcknowledged = true;
            } else {
            appendStarted = true;
            JsonNode appendResult = append(spreadsheetId, ledgerRange(tabName, "", ""), List.of(expected));
            appendAcknowledged = appendResult != null
                && appendResult.path("updates").path("updatedRows").asInt(0) == 1
                && !appendResult.path("updates").path("updatedRange").asString("").isBlank();
            }
            ExistingExpense written = findExpense(spreadsheetId, tabName, expenseId);
            if (written == null) {
                String outcome = appendAcknowledged ? "APPLIED_UNVERIFIED" : "UNKNOWN";
                config.finishExpenseSync(reservation.operationId(), reservation.claimToken(), outcome, tabName,
                    appendAcknowledged ? "O append foi confirmado, mas o UUID não apareceu na releitura."
                        : "A API e a releitura não permitiram confirmar se a gravação ocorreu.");
                throw new SpreadsheetSyncException(appendAcknowledged
                    ? SpreadsheetSyncException.Outcome.APPLIED_UNVERIFIED : SpreadsheetSyncException.Outcome.UNKNOWN,
                    appendAcknowledged ? "O Google confirmou a escrita, mas a releitura não encontrou o lançamento."
                        : "A API não confirmou a escrita e a releitura não encontrou o lançamento.");
            }
            verifyExpenseMatches(written, expected, expenseId, tabName);
            config.finishExpenseSync(reservation.operationId(), reservation.claimToken(), "VERIFIED", tabName, null);
        } catch (GoogleAuthorizationRequiredException authorizationRequired) {
            if (!appendStarted) releaseBeforeAppendFailure(reservation, tabName, authorizationRequired);
            else {
                recordUnknownAfterAppend(reservation, tabName, authorizationRequired);
                throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.UNKNOWN,
                    "A autorização falhou depois de iniciar o append; o resultado ficou inconclusivo e exige conferência.",
                    authorizationRequired);
            }
            throw authorizationRequired;
        } catch (SpreadsheetSyncException knownOutcome) {
            if (knownOutcome.outcome() == SpreadsheetSyncException.Outcome.CONFLICT)
                recordOutcomeIfApplying(reservation, "CONFLICT", tabName, knownOutcome);
            throw knownOutcome;
        } catch (RuntimeException writeOrReadFailure) {
            if (!appendStarted) {
                releaseBeforeAppendFailure(reservation, tabName, writeOrReadFailure);
                throw writeOrReadFailure;
            }
            // A timeout can happen after Sheets applied the append. Reconcile by stable UUID before surfacing it.
            try {
                ExistingExpense recovered = findExpense(spreadsheetId, tabName, expenseId);
                if (recovered != null) {
                    verifyExpenseMatches(recovered, expected, expenseId, tabName);
                    recordOutcomeIfApplying(reservation, "VERIFIED", tabName, null);
                    return tabName;
                }
            } catch (GoogleAuthorizationRequiredException authorizationRequired) {
                writeOrReadFailure.addSuppressed(authorizationRequired);
            } catch (SpreadsheetSyncException conflict) {
                recordOutcomeIfApplying(reservation, "CONFLICT", tabName, conflict);
                throw conflict;
            } catch (RuntimeException reconciliationFailure) {
                writeOrReadFailure.addSuppressed(reconciliationFailure);
            }
            String outcome = appendAcknowledged ? "APPLIED_UNVERIFIED" : "UNKNOWN";
            recordOutcomeIfApplying(reservation, outcome, tabName, writeOrReadFailure);
            throw new SpreadsheetSyncException(appendAcknowledged
                ? SpreadsheetSyncException.Outcome.APPLIED_UNVERIFIED : SpreadsheetSyncException.Outcome.UNKNOWN,
                appendAcknowledged
                    ? "A planilha confirmou a gravação, mas não foi possível conferir o conteúdo; a exportação foi pausada para conferência."
                    : "Não foi possível confirmar se a planilha recebeu o lançamento; a exportação foi pausada para conferência.",
                writeOrReadFailure);
        }
        return tabName;
    }

    /** Reconciles an approved local mutation by stable expense UUID; row numbers are re-read on each attempt. */
    public String syncMutation(ExpenseMutationService.MutationApproval mutation) {
        if(mutation==null||mutation.before()==null||mutation.expenseId()==null||mutation.spreadsheetId()==null
            ||!Set.of("UPDATE","DELETE").contains(mutation.kind()))
            throw new IllegalArgumentException("Proposta de sincronização financeira inválida.");
        FinanceSpreadsheetConfigService.Config current=config.get();
        if(!"READY".equals(current.status())||!mutation.spreadsheetId().equals(current.spreadsheetId()))
            throw new IllegalStateException("A planilha configurada mudou depois da aprovação; a sincronização aguarda conferência.");
        String spreadsheetId=mutation.spreadsheetId();
        if (singleSummary) return syncSummaryMutation(spreadsheetId, mutation);
        UUID lease=UUID.randomUUID();
        var categoryLocks=new ArrayList<String>();categoryLocks.add(categoryKey(mutation.before().category()));
        if("UPDATE".equals(mutation.kind()))categoryLocks.add(categoryKey(mutation.after().category()));
        if(!config.claimMutationLease(spreadsheetId,mutation.expenseId(),categoryLocks,lease))
            throw new IllegalStateException("Outra sincronização está alterando esta despesa ou aba; tentarei novamente.");
        try {
            String source=ensureCategoryTab(spreadsheetId,mutation.before().category());
            String destination="DELETE".equals(mutation.kind())?source:ensureCategoryTab(spreadsheetId,mutation.after().category());
            String token=oauth.accessToken(SCOPE);
            requireExpenseHeader(spreadsheetId,source);
            Integer sourceSheetId=findSheetId(sheetProperties(getSpreadsheet(spreadsheetId,token)),source);
            if(sourceSheetId==null)throw new IllegalStateException("A aba original da despesa não está disponível.");
            Map<String,ExistingExpense> locations=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString());
            // During a recoverable move both approved snapshots may coexist until origin removal.
            if(locations.keySet().stream().anyMatch(tab->!tab.equals(source)&&!tab.equals(destination)))
                throw mutationConflict("O lançamento está fora da origem e destino aprovados.");
            if(("DELETE".equals(mutation.kind())||source.equals(destination))&&locations.size()>1)
                throw mutationConflict("O identificador aparece em mais de uma aba financeira.");
            ExistingExpense old=locations.get(source);
            if("DELETE".equals(mutation.kind())) {
                if(locations.isEmpty())return source; // A repeated delete was already confirmed by UUID lookup.
                if(old==null)throw mutationConflict("O lançamento está em outra aba financeira; não excluí uma linha fora da categoria aprovada.");
                Map<String,ExistingExpense> latest=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString());
                if(latest.isEmpty())return source;
                ExistingExpense currentRow=latest.get(source);
                if(latest.size()!=1||currentRow==null)throw mutationConflict("A localização do lançamento mudou antes da exclusão.");
                verifyExpenseMatches(currentRow,expectedSheetRow(mutation.before()),mutation.expenseId().toString(),source);
                deleteExpenseRow(spreadsheetId,token,sourceSheetId,currentRow.row());
                if(!findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString()).isEmpty())
                    throw new IllegalStateException("A linha excluída ainda aparece na planilha; a conferência será repetida.");
                return source;
            }
            requireExpenseHeader(spreadsheetId,destination);
            Integer destinationSheetId=findSheetId(sheetProperties(getSpreadsheet(spreadsheetId,token)),destination);
            if(destinationSheetId==null)throw new IllegalStateException("A aba de destino da categoria não está disponível.");
            List<Object> expectedBefore=expectedSheetRow(mutation.before());
            List<Object> expectedAfter=expectedSheetRow(mutation.after());
            if(source.equals(destination)) {
                if(old==null)throw mutationConflict("O lançamento original não foi encontrado na aba esperada.");
                if(matchesExpense(old,expectedAfter))return destination;
                Map<String,ExistingExpense> latest=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString());
                ExistingExpense currentRow=latest.get(source);
                if(latest.size()!=1||currentRow==null)throw mutationConflict("A localização do lançamento mudou antes da atualização.");
                if(matchesExpense(currentRow,expectedAfter))return destination;
                verifyExpenseMatches(currentRow,expectedBefore,mutation.expenseId().toString(),source);
                update(spreadsheetId,quote(source)+"!A"+currentRow.row()+":I"+currentRow.row(),List.of(expectedAfter));
                ExistingExpense updated=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString()).get(source);
                if(updated==null)throw new IllegalStateException("A linha atualizada não apareceu na releitura.");
                verifyExpenseMatches(updated,expectedAfter,mutation.expenseId().toString(),source);
                return destination;
            }

            if(locations.keySet().stream().anyMatch(tab->!tab.equals(source)&&!tab.equals(destination)))
                throw mutationConflict("O lançamento está em uma terceira aba financeira; não movi uma linha fora da origem ou destino aprovados.");
            ExistingExpense inDestination=locations.get(destination);
            if(inDestination!=null)verifyExpenseMatches(inDestination,expectedAfter,mutation.expenseId().toString(),destination);
            if(old!=null)verifyExpenseMatches(old,expectedBefore,mutation.expenseId().toString(),source);
            if(inDestination==null) {
                if(old==null)throw mutationConflict("O lançamento não foi encontrado na origem nem no destino; não alterei a planilha.");
                append(spreadsheetId,quote(destination)+"!A:I",List.of(expectedAfter));
                inDestination=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString()).get(destination);
                if(inDestination==null)throw new IllegalStateException("O lançamento movido não apareceu no destino.");
                verifyExpenseMatches(inDestination,expectedAfter,mutation.expenseId().toString(),destination);
            }
            if(old!=null) {
                Map<String,ExistingExpense> latest=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString());
                ExistingExpense currentSource=latest.get(source);
                if(currentSource!=null) {
                    if(latest.size()!=2||!latest.containsKey(destination))
                        throw mutationConflict("A localização do lançamento mudou durante a movimentação.");
                    verifyExpenseMatches(currentSource,expectedBefore,mutation.expenseId().toString(),source);
                    deleteExpenseRow(spreadsheetId,token,sourceSheetId,currentSource.row());
                }
                if(findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString()).containsKey(source))
                    throw new IllegalStateException("A origem continua presente após confirmar o destino; retomarei a movimentação.");
            }
            ExistingExpense verified=findExpenseAcrossManagedTabs(spreadsheetId,mutation.expenseId().toString()).get(destination);
            if(verified==null)throw new IllegalStateException("O destino deixou de aparecer durante a conferência.");
            verifyExpenseMatches(verified,expectedAfter,mutation.expenseId().toString(),destination);
            return destination;
        } finally { config.releaseMutationLease(lease); }
    }

    private String syncSummaryMutation(String spreadsheetId, ExpenseMutationService.MutationApproval mutation) {
        UUID lease = UUID.randomUUID();
        if (!config.claimMutationLease(spreadsheetId, mutation.expenseId(), List.of(categoryKey(SUMMARY_TAB)), lease))
            throw new IllegalStateException("A despesa está sendo sincronizada.");
        try {
            requireExpenseHeader(spreadsheetId, SUMMARY_TAB);
            String id = mutation.expenseId().toString();
            ExistingExpense row = findExpense(spreadsheetId, SUMMARY_TAB, id);
            boolean delete = "DELETE".equals(mutation.kind());
            if (row == null) {
                if (delete) return SUMMARY_TAB;
                throw mutationConflict("A linha original não foi encontrada no Resumo.");
            }
            var after = delete ? null : expectedSheetRow(mutation.after());
            if (!delete && matchesExpense(row, after)) return SUMMARY_TAB;
            verifyExpenseMatches(row, expectedSheetRow(mutation.before()), id, SUMMARY_TAB);
            String range = ledgerRange(SUMMARY_TAB, Integer.toString(row.row()), Integer.toString(row.row()));
            if (delete) clear(spreadsheetId, range);
            else update(spreadsheetId, range, List.of(after));
            var confirmed = findExpense(spreadsheetId, SUMMARY_TAB, id);
            if (delete && confirmed != null || !delete && confirmed == null)
                throw new IllegalStateException("A mudança ainda não foi confirmada no Resumo.");
            if (!delete) verifyExpenseMatches(confirmed, after, id, SUMMARY_TAB);
            return SUMMARY_TAB;
        } finally {
            config.releaseMutationLease(lease);
        }
    }

    private void requireExpenseHeader(String spreadsheetId,String tabName) {
        List<List<Object>> header=read(spreadsheetId,ledgerRange(tabName, "1", "1"));
        if(header.isEmpty()||header.getFirst().size()<EXPENSE_HEADERS.size())
            throw mutationConflict("O cabeçalho da aba financeira mudou; nenhuma linha foi alterada.");
        for(int i=0;i<EXPENSE_HEADERS.size();i++)if(!String.valueOf(EXPENSE_HEADERS.get(i)).equals(String.valueOf(header.getFirst().get(i))))
            throw mutationConflict("O cabeçalho da aba financeira mudou; nenhuma linha foi alterada.");
    }

    /** Locates an expense across managed tabs; the caller validates allowed move locations and snapshots. */
    private Map<String,ExistingExpense> findExpenseAcrossManagedTabs(String spreadsheetId,String expenseId) {
        String token=oauth.accessToken(SCOPE);
        List<JsonNode> sheets=sheetProperties(getSpreadsheet(spreadsheetId,token));
        Map<String,ExistingExpense> found=new LinkedHashMap<>();
        List<String> expected=EXPENSE_HEADERS.stream().map(String::valueOf).toList();
        for(JsonNode sheet:sheets) {
            String title=sheet.path("title").asString("");
            List<List<Object>> header=read(spreadsheetId,quote(title)+"!A1:I1");
            if(header.isEmpty()||header.getFirst().size()<expected.size())continue;
            List<String> actual=header.getFirst().stream().map(String::valueOf).toList();
            if(!actual.subList(0,expected.size()).equals(expected))continue;
            ExistingExpense match=findExpense(spreadsheetId,title,expenseId);
            if(match!=null)found.put(title,match);
        }
        return found;
    }

    private void deleteExpenseRow(String spreadsheetId,String token,int sheetId,int row) {
        batchUpdate(spreadsheetId,token,List.of(Map.of("deleteDimension",Map.of("range",Map.of("sheetId",sheetId,
            "dimension","ROWS","startIndex",row-1,"endIndex",row)))));
    }

    private static List<Object> expectedSheetRow(ExpenseMutationService.ExpenseState state) {
        var row=state.sheetRow();return List.of(state.id().toString(),row.occurredOn().toString(),safeCell(row.businessName()),
            safeCell(row.financialContext()),row.amount(),row.currency(),row.category(),safeCell(row.description()),safeCell(row.payer()));
    }

    private static boolean matchesExpense(ExistingExpense existing,List<Object> expected) {
        try {verifyExpenseMatches(existing,expected,String.valueOf(expected.getFirst()),"aba");return true;}
        catch(SpreadsheetSyncException conflict){return false;}
    }

    private static SpreadsheetSyncException mutationConflict(String message) {
        return new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,message);
    }

    private void recordUnknownAfterAppend(FinanceSpreadsheetConfigService.SyncReservation reservation,
                                          String tabName, RuntimeException failure) {
        recordOutcomeIfApplying(reservation, "UNKNOWN", tabName, failure);
    }

    private void releaseBeforeAppendFailure(FinanceSpreadsheetConfigService.SyncReservation reservation,
                                            String tabName, RuntimeException failure) {
        if (reservation.disposition() == FinanceSpreadsheetConfigService.SyncDisposition.RECONCILE_ONLY)
            recordOutcomeIfApplying(reservation, "UNKNOWN", tabName, failure);
        else config.releaseExpenseSyncForRetry(reservation.operationId(), reservation.claimToken(),
            failure.getClass().getSimpleName());
    }

    private void recordOutcomeIfApplying(FinanceSpreadsheetConfigService.SyncReservation reservation,
                                         String status, String tabName, RuntimeException failure) {
        if (reservation.claimToken() != null)
            config.finishExpenseSync(reservation.operationId(), reservation.claimToken(), status, tabName,
                failure == null ? null : failure.getClass().getSimpleName());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 indisponível.");
        }
    }

    public synchronized void refreshSummary(java.util.function.Supplier<FinancialDashboard.Data> snapshot) {
        String spreadsheetId = ensureSpreadsheet();
        String token = oauth.accessToken(SCOPE);
        if (singleSummary) {
            refreshSingleSummary(spreadsheetId, token, snapshot.get());
            return;
        }
        JsonNode workbook = rest.get().uri(API + "/{id}?fields=properties(locale),sheets(properties,"
                + "charts(chartId,spec(altText)),developerMetadata(metadataId,metadataKey,metadataValue))", spreadsheetId)
            .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
        if (workbook == null) throw new IllegalStateException("Não consegui consultar o Resumo.");
        JsonNode summary = null;
        JsonNode helper = null;
        String helperVersion = null;
        int helperMetadataId = 0;
        for (JsonNode sheet : workbook.path("sheets")) {
            if (SUMMARY_TAB.equals(sheet.path("properties").path("title").asString())) summary = sheet;
            for (JsonNode metadata : sheet.path("developerMetadata")) {
                if (FinancialDashboard.LAYOUT_KEY.equals(metadata.path("metadataKey").asString())) {
                    helper = sheet.path("properties");
                    helperVersion = metadata.path("metadataValue").asString();
                    helperMetadataId = metadata.path("metadataId").asInt();
                }
            }
        }
        if (summary == null) throw new IllegalStateException("A aba Resumo não foi encontrada.");
        int id = summary.path("properties").path("sheetId").asInt();
        // Read after acquiring the lock so overlapping export and mutation jobs publish the latest snapshot.
        FinancialDashboard.Data data = snapshot.get();
        int rowCount = FinancialDashboard.dataRows(data);
        boolean install = helper == null;
        boolean upgrade = !install && !FinancialDashboard.LAYOUT_VERSION.equals(helperVersion);
        List<Map<String, Object>> requests = new ArrayList<>();
        int sourceId;
        if (install) {
            var sheets = sheetProperties(workbook);
            sourceId = nextSheetId(sheets);
            Set<String> titles = new HashSet<>();
            sheets.forEach(sheet -> titles.add(sheet.path("title").asString().toLowerCase(Locale.ROOT)));
            String title = FinancialDashboard.DATA_TAB;
            for (int suffix = 2; titles.contains(title.toLowerCase(Locale.ROOT)); suffix++) {
                title = FinancialDashboard.DATA_TAB + " (" + suffix + ")";
            }
            requests.add(Map.of("addSheet", Map.of("properties", Map.of("sheetId", sourceId, "title", title,
                "hidden", true, "gridProperties", Map.of("rowCount", rowCount, "columnCount", FinancialDashboard.DATA_COLUMNS)))));
            requests.add(Map.of("createDeveloperMetadata", Map.of("developerMetadata", Map.of(
                "metadataKey", FinancialDashboard.LAYOUT_KEY, "metadataValue", FinancialDashboard.LAYOUT_VERSION,
                "visibility", "DOCUMENT", "location", Map.of("sheetId", sourceId)))));
            JsonNode grid = summary.path("properties").path("gridProperties");
            requests.addAll(FinancialDashboard.layout(id, sourceId, title,
                workbook.path("properties").path("locale").asString("pt_BR"),
                grid.path("rowCount").asInt(1000), grid.path("columnCount").asInt(26)));
        } else {
            sourceId = helper.path("sheetId").asInt();
            int existingRows = helper.path("gridProperties").path("rowCount").asInt(rowCount);
            if (rowCount > existingRows || !helper.path("hidden").asBoolean()) {
                requests.add(Map.of("updateSheetProperties", Map.of("properties", Map.of("sheetId", sourceId,
                    "hidden", true, "gridProperties", Map.of("rowCount", Math.max(rowCount, existingRows))),
                    "fields", "hidden,gridProperties.rowCount")));
            }
            rowCount = Math.max(rowCount, existingRows);
        }
        Map<String, Integer> charts = new HashMap<>();
        for (JsonNode chart : summary.path("charts")) {
            charts.put(chart.path("spec").path("altText").asString(), chart.path("chartId").asInt());
        }
        if (upgrade) {
            String locale = workbook.path("properties").path("locale").asString("pt_BR");
            char separator = java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(locale.replace('_', '-')))
                .getDecimalSeparator() == ',' ? ';' : ',';
            requests.addAll(FinancialDashboard.upgradeRequests(id, sourceId,
                helper.path("title").asString(FinancialDashboard.DATA_TAB), separator, charts));
            requests.add(Map.of("updateDeveloperMetadata", Map.of(
                "dataFilters", List.of(Map.of("developerMetadataLookup", Map.of("metadataId", helperMetadataId))),
                "developerMetadata", Map.of("metadataValue", FinancialDashboard.LAYOUT_VERSION),
                "fields", "metadataValue")));
        }
        requests.addAll(FinancialDashboard.dataUpdates(id, sourceId, rowCount, data));
        requests.addAll(FinancialDashboard.charts(id, sourceId, charts, install));
        batchUpdate(spreadsheetId, token, requests);
    }

    private String ledgerRange(String title, String firstRow, String lastRow) {
        int start = singleSummary ? SingleSheetDashboard.LEDGER_COLUMN + 1 : 1;
        return quote(title) + "!" + column(start) + firstRow + ":" + column(start + 8) + lastRow;
    }

    String nextSummaryLedgerRange(String spreadsheetId) {
        // Sheets append infers a table even on hidden columns. Address the ledger row explicitly.
        String idColumn = column(SingleSheetDashboard.LEDGER_COLUMN + 1);
        var ids = read(spreadsheetId, quote(SUMMARY_TAB) + "!" + idColumn + "2:" + idColumn);
        int row = ids.size() + 2;
        for (int i = 0; i < ids.size(); i++) {
            if (ids.get(i).isEmpty() || String.valueOf(ids.get(i).getFirst()).isBlank()) {
                row = i + 2;
                break;
            }
        }
        if (row > MAX_EXPENSE_ROWS + 1) throw new IllegalStateException("O Resumo atingiu o limite de lançamentos.");
        String token = oauth.accessToken(SCOPE);
        var sheets = sheetProperties(getSpreadsheet(spreadsheetId, token));
        ensureGridSize(spreadsheetId, token, findSheetId(sheets, SUMMARY_TAB), row, SingleSheetDashboard.LEDGER_END, sheets);
        String target = ledgerRange(SUMMARY_TAB, Integer.toString(row), Integer.toString(row));
        if (!read(spreadsheetId, target).isEmpty()) throw new IllegalStateException("A linha de destino do Resumo está ocupada.");
        return target;
    }

    boolean singleSummaryEnabled() {
        return singleSummary;
    }

    private JsonNode summaryMetadata(String spreadsheetId, String token) {
        return rest.get().uri(API + "/{id}?fields=properties(locale),sheets(properties,"
                + "charts(chartId,spec),developerMetadata(metadataId,metadataKey,metadataValue))", spreadsheetId)
            .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
    }

    private void refreshSingleSummary(String spreadsheetId, String token, FinancialDashboard.Data data) {
        var workbook = summaryMetadata(spreadsheetId, token);
        if (workbook.path("sheets").size() != 1)
            throw new IllegalStateException("A planilha precisa ser consolidada antes da atualização.");
        var sheet = workbook.path("sheets").get(0);
        int id = sheet.path("properties").path("sheetId").asInt();
        int rows = Math.max(FinancialDashboard.dataRows(data), sheet.path("properties").path("gridProperties").path("rowCount").asInt());
        var requests = new ArrayList<Map<String,Object>>();
        if (!isSingleSummaryInstalled(sheet))
            throw new IllegalStateException("Consolide o Resumo antes de atualizar a planilha.");
        int existingRows = sheet.path("properties").path("gridProperties").path("rowCount").asInt();
        if (rows > existingRows) requests.add(Map.of("updateSheetProperties", Map.of("properties", Map.of("sheetId", id,
            "gridProperties", Map.of("rowCount", rows)), "fields", "gridProperties.rowCount")));
        for (var marker : sheet.path("developerMetadata")) {
            String version = marker.path("metadataValue").asString();
            if (!SingleSheetDashboard.KEY.equals(marker.path("metadataKey").asString())
                || !Set.of("5", "6", "7").contains(version)) continue;
            var charts = new HashMap<String, Integer>();
            for (var chart : sheet.path("charts")) {
                charts.put(chart.path("spec").path("altText").asString(), chart.path("chartId").asInt());
            }
            String locale = workbook.path("properties").path("locale").asString("pt_BR");
            char separator = java.text.DecimalFormatSymbols.getInstance(Locale.forLanguageTag(locale.replace('_', '-')))
                .getDecimalSeparator() == ',' ? ';' : ',';
            if ("5".equals(version)) requests.addAll(FinancialDashboard.visualLayout(id, separator));
            requests.addAll(SingleSheetDashboard.visualCharts(id, charts));
            requests.add(Map.of("updateDeveloperMetadata", Map.of(
                "dataFilters", List.of(Map.of("developerMetadataLookup", Map.of("metadataId", marker.path("metadataId").asInt()))),
                "developerMetadata", Map.of("metadataValue", FinancialDashboard.LAYOUT_VERSION),
                "fields", "metadataValue")));
            break;
        }
        requests.addAll(SingleSheetDashboard.update(id, rows, data));
        batchUpdate(spreadsheetId, token, requests);
    }

    private static boolean isSingleSummaryInstalled(JsonNode sheet) {
        for (var metadata : sheet.path("developerMetadata"))
            if (SingleSheetDashboard.KEY.equals(metadata.path("metadataKey").asString())) return true;
        return false;
    }

    private List<Map<String,Object>> singleSummarySetup(JsonNode workbook, JsonNode sheet,
            FinancialDashboard.Data data, boolean existing, int rows) {
        var props = sheet.path("properties");
        var grid = props.path("gridProperties");
        int id = props.path("sheetId").asInt();
        int columns = SingleSheetDashboard.LEDGER_END;
        var requests = new ArrayList<Map<String,Object>>();
        Integer oldSource = null;
        for (var tab : workbook.path("sheets")) for (var marker : tab.path("developerMetadata")) {
            if (FinancialDashboard.LAYOUT_KEY.equals(marker.path("metadataKey").asString()))
                oldSource = tab.path("properties").path("sheetId").asInt();
        }
        requests.add(Map.of("updateSheetProperties", Map.of("properties", Map.of("sheetId", id,
            "gridProperties", Map.of("columnCount", Math.max(grid.path("columnCount").asInt(), columns),
                "rowCount", rows)), "fields", "gridProperties.columnCount,gridProperties.rowCount")));
        requests.addAll(SingleSheetDashboard.setup(id, workbook.path("properties").path("locale").asString("pt_BR"),
            rows, columns, existing));
        if (oldSource == null) {
            if (existing || !sheet.path("charts").isEmpty())
                throw new IllegalStateException("A origem dos gráficos existentes não foi localizada.");
            requests.addAll(SingleSheetDashboard.installCharts(id));
        } else {
            var json = new tools.jackson.databind.ObjectMapper();
            for (var chart : sheet.path("charts"))
                requests.add(SingleSheetDashboard.chartSource(id, oldSource, json.convertValue(chart, Map.class)));
        }
        requests.add(Map.of("updateDimensionProperties", Map.of("range", Map.of("sheetId", id, "dimension", "COLUMNS",
            "startIndex", SingleSheetDashboard.HELPER_COLUMN, "endIndex", columns),
            "properties", Map.of("hiddenByUser", true), "fields", "hiddenByUser")));
        requests.add(Map.of("createDeveloperMetadata", Map.of("developerMetadata", Map.of("metadataKey",
            SingleSheetDashboard.KEY, "metadataValue", FinancialDashboard.LAYOUT_VERSION, "visibility", "DOCUMENT",
            "location", Map.of("sheetId", id)))));
        requests.addAll(SingleSheetDashboard.update(id, rows, data));
        return requests;
    }

    private boolean isUninitializedSummary(String spreadsheetId, JsonNode summary) {
        if (!summary.path("charts").isEmpty()) return false;
        var values = readFormulas(spreadsheetId, quote(SUMMARY_TAB) + "!A1:BQ1000");
        for (int row = 0; row < values.size(); row++) {
            List<Object> cells = values.get(row);
            for (int column = 0; column < cells.size(); column++) {
                Object value = cells.get(column);
                if (value == null || String.valueOf(value).isBlank()) continue;
                boolean title = row == 0 && ((column == 0 && "Gabinete Digital".equals(value))
                    || (column == 1 && "Resumo de despesas".equals(value)));
                if (!title) return false;
            }
        }
        return true;
    }

    private List<List<Object>> readFormulas(String spreadsheetId, String range) {
        JsonNode values = fetchValueRanges(spreadsheetId, List.of(range), "FORMULA").get(0).path("values");
        if (!values.isArray()) return List.of();
        List<List<Object>> result = new ArrayList<>();
        for (JsonNode row : values) {
            List<Object> cells = new ArrayList<>();
            row.forEach(cell -> cells.add(cell.isNumber() ? cell.numberValue() : cell.asString("")));
            result.add(List.copyOf(cells));
        }
        return List.copyOf(result);
    }

    /** Explicit maintenance operation. Call after saving a backup and pausing the workers. */
    public void consolidateIntoSummary(FinancialDashboard.Data data, Set<UUID> expectedIds) {
        if (!singleSummary) throw new IllegalStateException("O modo Resumo único está desligado.");
        String spreadsheetId = ensureSpreadsheet();
        String token = oauth.accessToken(SCOPE);
        var workbook = summaryMetadata(spreadsheetId, token);
        var sheets = workbook.path("sheets");
        if (sheets.size() == 1 && isSingleSummaryInstalled(sheets.get(0))) return;
        JsonNode summary = null;
        boolean oldDashboardSource = false;
        var obsolete = new ArrayList<Map<String,Object>>();
        var ledger = new ArrayList<List<Object>>();
        Set<UUID> ids = new HashSet<>();
        for (var sheet : sheets) {
            var properties = sheet.path("properties");
            String title = properties.path("title").asString();
            int id = properties.path("sheetId").asInt();
            for (var marker : sheet.path("developerMetadata"))
                if (FinancialDashboard.LAYOUT_KEY.equals(marker.path("metadataKey").asString()))
                    oldDashboardSource = true;
            if (SUMMARY_TAB.equals(title)) { summary = sheet; continue; }
            obsolete.add(Map.of("deleteSheet", Map.of("sheetId", id)));
            var header = read(spreadsheetId, quote(title) + "!A1:I1");
            if (header.isEmpty() || !header.getFirst().equals(EXPENSE_HEADERS)
                || config.userDefinedTab(spreadsheetId, id).isPresent()) continue;
            var content = read(spreadsheetId, quote(title) + "!A2:I" + (MAX_EXPENSE_ROWS + 2));
            if (content.size() > MAX_EXPENSE_ROWS) throw new IllegalStateException("A aba excedeu o limite de leitura.");
            for (var row : content) {
                if (row.isEmpty() || row.getFirst().toString().isBlank()) continue;
                UUID uuid = UUID.fromString(row.getFirst().toString());
                if (!ids.add(uuid)) throw mutationConflict("Há um UUID duplicado nas abas a consolidar.");
                ledger.add(row);
            }
        }
        if (summary == null) throw new IllegalStateException("Aba Resumo ausente.");
        boolean freshInstall = !oldDashboardSource && !isSingleSummaryInstalled(summary);
        if (freshInstall && !isUninitializedSummary(spreadsheetId, summary))
            throw new IllegalStateException("O Resumo contém layout ou dados sem origem conhecida; a instalação foi interrompida.");
        if (!ids.containsAll(expectedIds)) throw new IllegalStateException("Nem todos os UUIDs sincronizados foram localizados.");
        var baseline = readSpreadsheetRange(SUMMARY_TAB, "B8:F8");
        if (ledger.size() > MAX_EXPENSE_ROWS) throw new IllegalStateException("A consolidação excede o limite do Resumo.");
        int id = summary.path("properties").path("sheetId").asInt();
        int rows = Math.max(ledger.size() + 2,
            Math.max(summary.path("properties").path("gridProperties").path("rowCount").asInt(), FinancialDashboard.dataRows(data)));
        var requests = new ArrayList<>(singleSummarySetup(workbook, summary, data, !freshInstall, rows));
        var withHeader = new ArrayList<List<Object>>();
        withHeader.add(EXPENSE_HEADERS);
        withHeader.addAll(ledger);
        requests.add(FinancialDashboard.write(id, 0, withHeader.size(), SingleSheetDashboard.LEDGER_COLUMN,
            SingleSheetDashboard.LEDGER_END, withHeader, ','));
        batchUpdate(spreadsheetId, token, requests);
        var verified = read(spreadsheetId, ledgerRange(SUMMARY_TAB, "1", Integer.toString(withHeader.size())));
        if (verified.size() != withHeader.size() || !verified.getFirst().equals(EXPENSE_HEADERS))
            throw new IllegalStateException("O cabeçalho ou a contagem do Resumo não foi confirmada.");
        for (int i = 1; i < verified.size(); i++) {
            var expected = new ArrayList<>(withHeader.get(i));
            while (expected.size() < EXPENSE_HEADERS.size()) expected.add("");
            verifyExpenseMatches(new ExistingExpense(i+1, verified.get(i)), expected, expected.getFirst().toString(), SUMMARY_TAB);
        }
        var metrics = readSpreadsheetRange(SUMMARY_TAB, "B8:F8");
        if ((!freshInstall && !metrics.values().equals(baseline.values()))
            || metrics.cells().stream().anyMatch(cell -> cell.errorType() != null))
            throw new IllegalStateException("O painel precisa de conferência antes de excluir as abas antigas.");
        if (!obsolete.isEmpty()) batchUpdate(spreadsheetId, token, obsolete);
    }

    private String ensureSpreadsheet() {
        FinanceSpreadsheetConfigService.Config current = config.get();
        if ("READY".equals(current.status())) return current.spreadsheetId();
        if (singleSummary) throw new IllegalStateException("A planilha existente precisa estar configurada.");
        if ("CONFIGURING".equals(current.status())) return finishConfiguration(current);
        String accessToken = oauth.accessToken(SCOPE);
        FinanceSpreadsheetConfigService.Config started = config.beginCreate();
        if ("READY".equals(started.status())) return started.spreadsheetId();
        if ("CONFIGURING".equals(started.status())) return finishConfiguration(started);

        try {
            JsonNode created = rest.post().uri(API)
                .headers(headers -> headers.setBearerAuth(accessToken))
                .body(Map.of("properties", Map.of("title", "Gabinete Digital — Financeiro",
                    "locale", "pt_BR", "timeZone", "America/Sao_Paulo")))
                .retrieve().body(JsonNode.class);
            String id = created == null ? null : created.path("spreadsheetId").asString(null);
            String url = created == null ? null : created.path("spreadsheetUrl").asString(null);
            if (id == null || id.isBlank() || url == null || url.isBlank())
                throw new IllegalStateException("O Google não retornou a identificação da planilha.");
            config.recordCreated(id, url);
            return finishConfiguration(new FinanceSpreadsheetConfigService.Config("CONFIGURING", id, url));
        } catch (GoogleAuthorizationRequiredException | GoogleOAuthNotConfiguredException | GoogleScopeRequiredException known)
            { config.markUnknown(); throw known; }
        catch (RuntimeException uncertain) {
            // A create request may have succeeded even when its response was lost; never create a duplicate blindly.
            config.markUnknown();
            throw new IllegalStateException("Não foi possível confirmar a criação da planilha; requer conferência administrativa.");
        }
    }

    private String finishConfiguration(FinanceSpreadsheetConfigService.Config current) {
        if (current.spreadsheetId() == null || current.spreadsheetUrl() == null)
            throw new IllegalStateException("A criação da planilha ficou inconclusiva; requer conferência administrativa.");
        String id = current.spreadsheetId();
        String token = oauth.accessToken(SCOPE);
        JsonNode metadata = getSpreadsheet(id, token);
        List<JsonNode> sheets = sheetProperties(metadata);
        JsonNode first = sheets.isEmpty() ? null : sheets.getFirst();
        String summary = findSheetId(sheets, SUMMARY_TAB) == null && first != null
            && !first.path("title").asString("").equalsIgnoreCase(CATEGORIES_TAB)
                ? first.path("title").asString("") : null;
        List<Map<String, Object>> requests = new ArrayList<>();
        if (findSheetId(sheets, SUMMARY_TAB) == null) {
            if (summary != null && !summary.isBlank()) {
                requests.add(Map.of("updateSheetProperties", Map.of("properties", Map.of(
                    "sheetId", first.path("sheetId").asInt(), "title", SUMMARY_TAB,
                    "gridProperties", Map.of("hideGridlines", true, "frozenRowCount", 2)),
                    "fields", "title,gridProperties.hideGridlines,gridProperties.frozenRowCount")));
            } else {
                requests.add(addSheetRequest(SUMMARY_TAB, 0));
            }
        }
        if (!singleSummary && findSheetId(sheets, CATEGORIES_TAB) == null) requests.add(addSheetRequest(CATEGORIES_TAB, 1));
        if (!requests.isEmpty()) batchUpdate(id, token, requests);

        metadata = getSpreadsheet(id, token);
        sheets = sheetProperties(metadata);
        Integer summaryId = findSheetId(sheets, SUMMARY_TAB);
        Integer categoriesId = findSheetId(sheets, CATEGORIES_TAB);
        if (summaryId == null || !singleSummary && categoriesId == null)
            throw new IllegalStateException("As abas iniciais da planilha não foram confirmadas.");
        ensureHeader(id, token, SUMMARY_TAB, List.of("Gabinete Digital", "Resumo de despesas"));
        if (!singleSummary) {
            ensureHeader(id, token, CATEGORIES_TAB, List.of("Chave", "Categoria", "Aba"));
            ensureCategoryHeader(id);
            styleHeader(id, token, categoriesId, 4);
        }
        styleHeader(id, token, summaryId, 2);
        config.markReady(id);
        return id;
    }

    private String ensureCategoryTab(String spreadsheetId, String category) {
        if (singleSummary) {
            var metadata = getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE));
            if (metadata.path("sheets").size() != 1)
                throw new IllegalStateException("A planilha precisa ser consolidada antes da sincronização.");
            requireExpenseHeader(spreadsheetId, SUMMARY_TAB);
            return SUMMARY_TAB;
        }
        if (category == null || category.isBlank()) throw new IllegalArgumentException("Categoria da despesa ausente.");
        String key = categoryKey(category);
        String token = oauth.accessToken(SCOPE);
        ensureCategoryHeader(spreadsheetId);
        String mappingRange = quote(CATEGORIES_TAB) + "!A2:D" + (MAX_CATEGORY_MAP_ROWS + 1);
        List<List<Object>> mappings = read(spreadsheetId, mappingRange);
        for (int index = 0; index < mappings.size(); index++) {
            List<Object> mapping = mappings.get(index);
            if (mapping.size() < 3 || !key.equals(String.valueOf(mapping.get(0)))) continue;
            String mappedTitle = String.valueOf(mapping.get(2));
            List<JsonNode> currentSheets = sheetProperties(getSpreadsheet(spreadsheetId, token));
            Integer storedId = mapping.size() >= 4 ? parseSheetId(mapping.get(3)) : null;
            JsonNode managedSheet = storedId == null ? null : currentSheets.stream()
                .filter(candidate -> candidate.path("sheetId").asInt(-1) == storedId).findFirst().orElse(null);
            if (storedId != null && managedSheet == null)
                throw new IllegalStateException("A aba financeira foi removida; a exportação requer reconciliação.");
            if (managedSheet == null) managedSheet = currentSheets.stream()
                .filter(candidate -> mappedTitle.equals(candidate.path("title").asString(""))).findFirst().orElse(null);
            if (managedSheet == null)
                throw new IllegalStateException("A aba registrada em Categorias foi removida; requer reconciliação.");
            int sheetId = managedSheet.path("sheetId").asInt(-1);
            if (sheetId < 0) throw new IllegalStateException("O identificador da aba financeira está inválido.");
            String currentTitle = managedSheet.path("title").asString(mappedTitle);
            ensureHeader(spreadsheetId, token, currentTitle, EXPENSE_HEADERS);
            if (storedId == null || !currentTitle.equals(mappedTitle))
                update(spreadsheetId, quote(CATEGORIES_TAB) + "!C" + (index + 2) + ":D" + (index + 2),
                    List.of(List.of(currentTitle, sheetId)));
            return currentTitle;
        }

        JsonNode metadata = getSpreadsheet(spreadsheetId, token);
        List<JsonNode> sheets = sheetProperties(metadata);
        String tabName = uniqueCategoryTitle(category, sheets);
        Integer sheetId = findSheetId(sheets, tabName);
        if (sheetId == null) {
            try {
                batchUpdate(spreadsheetId, token, List.of(addSheetRequest(tabName, sheets.size())));
            } catch (RuntimeException possiblyApplied) {
                // The request may have created the tab even if its response was lost; check before retrying.
                metadata = getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE));
                sheets = sheetProperties(metadata);
                sheetId = findSheetId(sheets, tabName);
                if (sheetId == null) throw possiblyApplied;
            }
            if (sheetId == null) {
                metadata = getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE));
                sheets = sheetProperties(metadata);
                sheetId = findSheetId(sheets, tabName);
                if (sheetId == null) throw new IllegalStateException("A aba da categoria não foi criada.");
            }
        }
        ensureHeader(spreadsheetId, token, tabName, EXPENSE_HEADERS);
        styleHeader(spreadsheetId, token, sheetId, EXPENSE_HEADERS.size());
        int emptyMappingRow = -1;
        for (int index = 0; index < mappings.size(); index++) {
            List<Object> mapping = mappings.get(index);
            if (mapping.stream().allMatch(value -> value == null || String.valueOf(value).isBlank())) {
                emptyMappingRow = index + 2;
                break;
            }
        }
        if (emptyMappingRow < 0) emptyMappingRow = mappings.size() + 2;
        if (emptyMappingRow > MAX_CATEGORY_MAP_ROWS + 1)
            throw new IllegalStateException("A planilha atingiu o limite de categorias; requer reconciliação.");
        update(spreadsheetId, quote(CATEGORIES_TAB) + "!A" + emptyMappingRow + ":D" + emptyMappingRow,
            List.of(List.of(key, category.strip(), tabName, sheetId)));
        return tabName;
    }

    private ExistingExpense findExpense(String spreadsheetId, String tabName, String expenseId) {
        int firstRow = 2;
        int col = singleSummary ? SingleSheetDashboard.LEDGER_COLUMN + 1 : 1;
        String column = column(col);
        List<List<Object>> ids = read(spreadsheetId, quote(tabName) + "!" + column + firstRow + ":" + column + (MAX_EXPENSE_ROWS + 1));
        List<Integer> matches = new ArrayList<>();
        for (int index = 0; index < ids.size(); index++) {
            List<Object> row = ids.get(index);
            if (!row.isEmpty() && expenseId.equals(String.valueOf(row.getFirst()))) matches.add(index + firstRow);
        }
        if (matches.isEmpty()) {
            if (ids.size() >= MAX_EXPENSE_ROWS)
                throw new IllegalStateException("A aba da categoria atingiu o limite de conferência de lançamentos.");
            return null;
        }
        if (matches.size() > 1)
            throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,
                "O identificador " + expenseId + " aparece mais de uma vez na aba “" + tabName + ".");
        int row = matches.getFirst();
        return new ExistingExpense(row, read(spreadsheetId, ledgerRange(tabName, Integer.toString(row), Integer.toString(row)))
            .stream().findFirst().orElse(List.of()));
    }

    private static void verifyExpenseMatches(ExistingExpense existing, List<Object> expected, String expenseId, String tabName) {
        List<Object> actual = new ArrayList<>(existing.values());
        while (actual.size() < expected.size()) actual.add("");
        if (actual.size() != expected.size())
            throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,
                "O lançamento " + expenseId + " tem campos divergentes na aba “" + tabName + ".");
        for (int index = 0; index < expected.size(); index++) {
            Object wanted = expected.get(index);
            Object found = actual.get(index);
            boolean equal;
            if (wanted instanceof BigDecimal decimal) {
                try { equal = new BigDecimal(String.valueOf(found)).compareTo(decimal) == 0; }
                catch (NumberFormatException invalid) { equal = false; }
            } else equal = String.valueOf(wanted).equals(String.valueOf(found));
            if (!equal)
                throw new SpreadsheetSyncException(SpreadsheetSyncException.Outcome.CONFLICT,
                    "O lançamento " + expenseId + " já existe, mas seus dados divergem na aba “" + tabName + ".");
        }
    }

    private record ExistingExpense(int row, List<Object> values) {}

    private void ensureHeader(String spreadsheetId, String accessToken, String tab, List<?> header) {
        List<List<Object>> values = read(spreadsheetId, quote(tab) + "!A1:" + column(header.size()) + "1");
        if (values.isEmpty() || values.getFirst().isEmpty()) {
            update(spreadsheetId, quote(tab) + "!A1", List.of(new ArrayList<>(header)));
            return;
        }
        List<?> existing = values.getFirst();
        if (existing.size() < header.size()) throw new IllegalStateException("Cabeçalho inesperado na aba " + tab + ".");
        for (int i = 0; i < header.size(); i++)
            if (!String.valueOf(header.get(i)).equals(String.valueOf(existing.get(i))))
                throw new IllegalStateException("Cabeçalho inesperado na aba " + tab + ".");
    }

    private String readRawRanges(String spreadsheetId, List<String> ranges) {
        if (ranges == null || ranges.isEmpty()) return "[]";
        return fetchValueRanges(spreadsheetId,ranges,"FORMULA").toString();
    }

    JsonNode schemaMetadata() {
        var current=readyConfig();
        return getSpreadsheet(current.spreadsheetId(),oauth.accessToken(SCOPE));
    }

    JsonNode schemaValues(List<String> ranges) {
        return fetchValueRanges(readyConfig().spreadsheetId(),ranges,"UNFORMATTED_VALUE");
    }

    private JsonNode fetchValueRanges(String spreadsheetId,List<String> ranges,String renderOption) {
        var builder = UriComponentsBuilder.fromUriString(API + "/{id}/values:batchGet");
        ranges.forEach(range -> builder.queryParam("ranges", range));
        URI uri = builder.queryParam("valueRenderOption", renderOption)
            .queryParam("dateTimeRenderOption", "SERIAL_NUMBER")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", spreadsheetId)).toUri();
        try {
            JsonNode response = rest.get().uri(uri).headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .retrieve().body(JsonNode.class);
            JsonNode values = response == null ? null : response.path("valueRanges");
            if (values == null || !values.isArray() || values.size() != ranges.size())
                throw new IllegalStateException("Não foi possível capturar todo o conteúdo para a aprovação.");
            return values;
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao capturar o estado anterior da planilha.");
        }
    }

    private List<List<Object>> read(String spreadsheetId, String range) {
        try {
            JsonNode response = rest.get().uri(valuesUri(spreadsheetId, range))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .retrieve().body(JsonNode.class);
            if (response == null || !response.path("values").isArray()) return List.of();
            List<List<Object>> result = new ArrayList<>();
            for (JsonNode row : response.path("values")) {
                List<Object> cells = new ArrayList<>();
                row.forEach(cell -> cells.add(cell.isNumber() ? cell.numberValue() : cell.asString("")));
                result.add(List.copyOf(cells));
            }
            return List.copyOf(result);
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao consultar a planilha financeira.");
        }
    }

    private JsonNode append(String spreadsheetId, String range, List<List<Object>> values) {
        try {
            return rest.post().uri(appendUri(spreadsheetId, range))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .body(Map.of("majorDimension", "ROWS", "values", values))
                .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao gravar dados na planilha financeira.");
        }
    }

    void update(String spreadsheetId, String range, List<? extends List<?>> values) {
        try {
            rest.put().uri(updateUri(spreadsheetId, range))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .body(Map.of("majorDimension", "ROWS", "values", values))
                .retrieve().toBodilessEntity();
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao atualizar a planilha financeira.");
        }
    }

    private void clear(String spreadsheetId, String range) {
        try {
            rest.post().uri(clearUri(spreadsheetId, range))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .body(Map.of())
                .retrieve().toBodilessEntity();
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao atualizar o resumo da planilha financeira.");
        }
    }

    private void clearBySheetId(String spreadsheetId, String token, int sheetId, RangeAddress range) {
        List<Map<String, Object>> rows = new ArrayList<>();
        int columns = range.endColumn() - range.startColumn();
        for (int row = range.startRow(); row < range.endRow(); row++) {
            List<Map<String, Object>> cells = new ArrayList<>();
            for (int column = 0; column < columns; column++) cells.add(Map.of());
            rows.add(Map.of("values", cells));
        }
        batchUpdate(spreadsheetId, token, List.of(Map.of("updateCells", Map.of(
            "range", gridRange(sheetId, range), "rows", rows, "fields", "userEnteredValue"))));
    }

    private FinanceSpreadsheetConfigService.Config readyConfig() {
        FinanceSpreadsheetConfigService.Config current = config.get();
        if (!"READY".equals(current.status()) || current.spreadsheetId() == null)
            throw new IllegalStateException("A planilha financeira ainda não foi criada.");
        return current;
    }

    private String validateExistingTab(String tab) {
        if (tab == null || tab.isBlank() || tab.length() > 100 || tab.matches(".*[\\p{Cntrl}].*"))
            throw new IllegalArgumentException("Informe o nome exato da aba.");
        return tab.strip();
    }

    private void requireExistingTab(String spreadsheetId, String tab) {
        if (findSheetId(sheetProperties(getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE))), tab) == null)
            throw new IllegalArgumentException("Não encontrei a aba “" + tab + "” na planilha financeira.");
    }

    private void requireUserDefinedTabByTitle(String tab) {
        FinanceSpreadsheetConfigService.Config current = readyConfig();
        List<JsonNode> sheets = sheetProperties(getSpreadsheet(current.spreadsheetId(), oauth.accessToken(SCOPE)));
        Integer sheetId = findSheetId(sheets, tab);
        if (sheetId == null) {
            if (config.userDefinedTabByTitle(current.spreadsheetId(), tab).isPresent())
                throw new SpreadsheetEditStaleException("A aba “" + tab + "” foi excluída externamente. Confira as abas atuais e faça um novo pedido.");
            throw new IllegalArgumentException("Não encontrei a aba “" + tab + "” na planilha financeira.");
        }
        requireUserDefinedTab(current.spreadsheetId(), tab, sheetId, sheets);
    }

    private void requireUserDefinedTab(String spreadsheetId, String tab, int sheetId, List<JsonNode> sheets) {
        if (CATEGORIES_TAB.equalsIgnoreCase(tab) || SUMMARY_TAB.equalsIgnoreCase(tab)
            || protectedManagedSheetIds(spreadsheetId, sheets).contains(sheetId))
            throw new IllegalArgumentException("A aba “" + tab + "” é gerenciada pelo aplicativo e não pode ser alterada por uma edição genérica.");
        FinanceSpreadsheetConfigService.UserDefinedTab registered = config.userDefinedTab(spreadsheetId, sheetId)
            .orElseThrow(() -> new IllegalArgumentException("Não consegui confirmar que a aba “" + tab
                + "” é livre. Crie uma nova aba pelo bot antes de editar seu conteúdo."));
        if (!registered.title().equals(tab)) {
            config.observeUserDefinedTabRename(spreadsheetId, sheetId, tab);
            throw new SpreadsheetEditStaleException("A aba foi renomeada fora do bot. Já registrei o nome atual; envie novamente o pedido para gerar uma aprovação nova.");
        }
    }

    private void requireFormatAllowed(String tab) {
        FinanceSpreadsheetConfigService.Config current = readyConfig();
        List<JsonNode> sheets = sheetProperties(getSpreadsheet(current.spreadsheetId(), oauth.accessToken(SCOPE)));
        Integer sheetId = findSheetId(sheets, tab);
        if (sheetId == null) throw new IllegalArgumentException("Não encontrei a aba na planilha financeira.");
        if (CATEGORIES_TAB.equalsIgnoreCase(tab))
            throw new IllegalArgumentException("A aba Categorias é estrutural e não aceita formatação genérica.");
        if (SUMMARY_TAB.equalsIgnoreCase(tab) || protectedManagedSheetIds(current.spreadsheetId(), sheets).contains(sheetId))
            return;
        FinanceSpreadsheetConfigService.UserDefinedTab registered = config.userDefinedTab(current.spreadsheetId(), sheetId)
            .orElseThrow(() -> new IllegalArgumentException("Não consegui confirmar que a aba “" + tab + "” é livre."));
        if (!registered.title().equals(tab)) {
            config.observeUserDefinedTabRename(current.spreadsheetId(), sheetId, tab);
            throw new SpreadsheetEditStaleException("A aba foi renomeada fora do bot. Envie novamente o pedido para gerar uma aprovação nova.");
        }
    }

    private Set<Integer> protectedManagedSheetIds(String spreadsheetId, List<JsonNode> sheets) {
        return protectedManagedSheetIds(spreadsheetId, sheets, true);
    }

    private Set<Integer> protectedManagedSheetIds(String spreadsheetId, List<JsonNode> sheets, boolean persistLegacyIds) {
        Set<Integer> result = new HashSet<>();
        Map<String, Integer> idsByTitle = new HashMap<>();
        sheets.forEach(sheet -> idsByTitle.put(sheet.path("title").asString(""), sheet.path("sheetId").asInt(-1)));
        List<List<Object>> mappings = read(spreadsheetId,
            quote(CATEGORIES_TAB) + "!A2:D" + (MAX_CATEGORY_MAP_ROWS + 1));
        for (int index = 0; index < mappings.size(); index++) {
            List<Object> mapping = mappings.get(index);
            if (mapping.size() < 3) continue;
            String title = String.valueOf(mapping.get(2));
            Integer sheetId = mapping.size() >= 4 ? parseSheetId(mapping.get(3)) : null;
            if (sheetId == null) sheetId = idsByTitle.get(title);
            if (sheetId != null && sheetId >= 0) {
                result.add(sheetId);
                if (persistLegacyIds && (mapping.size() < 4 || mapping.get(3) == null || String.valueOf(mapping.get(3)).isBlank())) {
                    ensureCategoryHeader(spreadsheetId);
                    update(spreadsheetId, quote(CATEGORIES_TAB) + "!D" + (index + 2), List.of(List.of(sheetId)));
                }
            }
        }
        // Header recognition protects legacy managed tabs, including ones renamed before this ID mapping existed.
        result.addAll(sheetsWithManagedHeaders(spreadsheetId, sheets));
        return result;
    }

    private Set<Integer> sheetsWithManagedHeaders(String spreadsheetId, List<JsonNode> sheets) {
        Set<Integer> result = new HashSet<>();
        if (sheets.isEmpty()) return result;
        try {
            for (int start = 0; start < sheets.size(); start += 40) {
                int end = Math.min(start + 40, sheets.size());
                var builder = UriComponentsBuilder.fromUriString(API + "/{id}/values:batchGet");
                for (int index = start; index < end; index++)
                    builder.queryParam("ranges", quote(sheets.get(index).path("title").asString("")) + "!A1:I1");
                URI uri = builder.queryParam("valueRenderOption", "UNFORMATTED_VALUE")
                    .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", spreadsheetId)).toUri();
                JsonNode response = rest.get().uri(uri).headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                    .retrieve().body(JsonNode.class);
                JsonNode ranges = response == null ? null : response.path("valueRanges");
                if (ranges == null || !ranges.isArray() || ranges.size() != end - start)
                    throw new IllegalStateException("Não foi possível identificar todas as abas financeiras gerenciadas.");
                for (int localIndex = 0; localIndex < ranges.size(); localIndex++) {
                    JsonNode values = ranges.get(localIndex).path("values");
                    if (!values.isArray() || values.isEmpty() || !values.get(0).isArray()) continue;
                    List<String> header = new ArrayList<>();
                    values.get(0).forEach(value -> header.add(value.isNumber()
                        ? value.numberValue().toString() : value.asString("")));
                    boolean expenseTab = header.size() >= EXPENSE_HEADERS.size()
                        && EXPENSE_HEADERS.stream().map(String::valueOf).toList()
                            .equals(header.subList(0, EXPENSE_HEADERS.size()));
                    boolean summaryTab = header.size() >= 2
                        && "Gabinete Digital".equals(header.get(0)) && "Resumo de despesas".equals(header.get(1));
                    boolean categoriesTab = header.size() >= 3
                        && List.of("Chave", "Categoria", "Aba").equals(header.subList(0, 3));
                    if (expenseTab || summaryTab || categoriesTab) {
                        int id = sheets.get(start + localIndex).path("sheetId").asInt(-1);
                        if (id >= 0) result.add(id);
                    }
                }
            }
            return result;
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao identificar as abas financeiras gerenciadas.");
        }
    }

    private void ensureCategoryHeader(String spreadsheetId) {
        List<List<Object>> rows = read(spreadsheetId, quote(CATEGORIES_TAB) + "!A1:D1");
        if (rows.isEmpty() || rows.getFirst().size() < 3
            || !rows.getFirst().subList(0, 3).equals(List.of("Chave", "Categoria", "Aba")))
            throw new IllegalStateException("O cabeçalho interno da aba Categorias foi alterado; requer reconciliação.");
        List<Object> header = rows.getFirst();
        if (header.size() < 4 || String.valueOf(header.get(3)).isBlank())
            update(spreadsheetId, quote(CATEGORIES_TAB) + "!D1", List.of(List.of(CATEGORY_HEADERS.get(3))));
        else if (!CATEGORY_HEADERS.get(3).equals(String.valueOf(header.get(3))))
            throw new IllegalStateException("A coluna D da aba Categorias está em uso; requer reconciliação.");
    }

    private static Integer parseSheetId(Object value) {
        if (value == null) return null;
        try { return new BigDecimal(String.valueOf(value)).intValueExact(); }
        catch (ArithmeticException | NumberFormatException invalid) { return null; }
    }

    private static void requireUnreservedTitle(String title) {
        if (SUMMARY_TAB.equalsIgnoreCase(title) || CATEGORIES_TAB.equalsIgnoreCase(title))
            throw new IllegalArgumentException("Esse nome é reservado para uma aba interna da planilha.");
    }

    private void ensureGridSize(String spreadsheetId, String token, int sheetId, int requiredRows,
                                int requiredColumns, List<JsonNode> sheets) {
        JsonNode target = sheets.stream().filter(sheet -> sheet.path("sheetId").asInt(-1) == sheetId)
            .findFirst().orElseThrow(() -> new IllegalArgumentException("Não encontrei a aba na planilha."));
        int currentRows = target.path("gridProperties").path("rowCount").asInt(1_000);
        int currentColumns = target.path("gridProperties").path("columnCount").asInt(26);
        int rows = Math.max(currentRows, requiredRows);
        int columns = Math.max(currentColumns, requiredColumns);
        if (rows == currentRows && columns == currentColumns) return;
        batchUpdate(spreadsheetId, token, List.of(Map.of("updateSheetProperties", Map.of(
            "properties", Map.of("sheetId", sheetId,
                "gridProperties", Map.of("rowCount", rows, "columnCount", columns)),
            "fields", "gridProperties.rowCount,gridProperties.columnCount"))));
    }

    private static Map<String, Object> gridRange(int sheetId, RangeAddress range) {
        return Map.of("sheetId", sheetId, "startRowIndex", range.startRow(), "endRowIndex", range.endRow(),
            "startColumnIndex", range.startColumn(), "endColumnIndex", range.endColumn());
    }

    private static Map<String, Object> repeatFormat(int sheetId, RangeAddress range, Map<String, Object> format) {
        return Map.of("repeatCell", Map.of("range", gridRange(sheetId, range),
            "cell", Map.of("userEnteredFormat", format),
            "fields", format.entrySet().stream().flatMap(entry -> {
                if ("textFormat".equals(entry.getKey()) && entry.getValue() instanceof Map<?, ?> text)
                    return text.keySet().stream().map(key -> "userEnteredFormat.textFormat." + key);
                return java.util.stream.Stream.of("userEnteredFormat." + entry.getKey());
            }).collect(java.util.stream.Collectors.joining(","))));
    }

    private static List<Map<String, Object>> typedDateFormats(int sheetId, List<SpreadsheetCell> cells) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (SpreadsheetCell cell : cells) if ("DATE".equalsIgnoreCase(cell.valueType())) {
            CellAddress address = parseCellAddress(cell.cell());
            result.add(repeatFormat(sheetId, new RangeAddress(address.row(), address.column(), address.row() + 1,
                address.column() + 1, 1), formatFor("DATE")));
        }
        return result;
    }

    private static List<Map<String, Object>> layoutRequests(int sheetId, RangeAddress range, String requestedFormat) {
        String name = requestedFormat.strip().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> requests = new ArrayList<>();
        if (!"AUTO_FIT".equals(name)) requests.add(repeatFormat(sheetId, range, formatFor(name)));
        if (Set.of("TABLE", "REPORT").contains(name)) {
            requests.add(repeatFormat(sheetId, range, Map.of("backgroundColor", Map.of("red", 0.96, "green", 0.97, "blue", 0.99))));
            requests.add(repeatFormat(sheetId, new RangeAddress(range.startRow(), range.startColumn(),
                range.startRow() + 1, range.endColumn(), range.endColumn() - range.startColumn()), formatFor("HEADER")));
            Map<String, Object> border = Map.of("style", "SOLID", "color", Map.of("red", 0.85, "green", 0.89, "blue", 0.93));
            requests.add(Map.of("updateBorders", Map.of("range", gridRange(sheetId, range), "bottom", border,
                "top", border, "left", border, "right", border, "innerHorizontal", border, "innerVertical", border)));
            for (int col = range.startColumn(); col < range.endColumn(); col++)
                requests.add(Map.of("updateDimensionProperties", Map.of("range", Map.of("sheetId", sheetId,
                    "dimension", "COLUMNS", "startIndex", col, "endIndex", col + 1),
                    "properties", Map.of("pixelSize", "REPORT".equals(name) && col == range.startColumn() ? 290 : 180),
                    "fields", "pixelSize")));
            if ("REPORT".equals(name) && range.endColumn() > range.startColumn() + 1 && range.endRow() > range.startRow() + 1)
                requests.add(repeatFormat(sheetId, new RangeAddress(range.startRow() + 1, range.startColumn() + 1,
                    range.endRow(), range.endColumn(), (long)(range.endRow() - range.startRow() - 1) * (range.endColumn() - range.startColumn() - 1)),
                    Map.of("horizontalAlignment", "RIGHT")));
        }
        if ("AUTO_FIT".equals(name)) requests.add(Map.of("autoResizeDimensions", Map.of("dimensions", Map.of(
            "sheetId", sheetId, "dimension", "COLUMNS", "startIndex", range.startColumn(), "endIndex", range.endColumn()))));
        if (Set.of("TABLE", "REPORT", "AUTO_FIT", "WRAP", "HEADER").contains(name))
            requests.add(Map.of("autoResizeDimensions", Map.of("dimensions", Map.of("sheetId", sheetId,
                "dimension", "ROWS", "startIndex", range.startRow(), "endIndex", range.endRow()))));
        return requests;
    }

    private static Map<String, Object> formatFor(String format) {
        if (format == null) throw new IllegalArgumentException("Informe a formatação desejada.");
        return switch (format.strip().toUpperCase(Locale.ROOT)) {
            case "HEADER" -> Map.of("backgroundColor", Map.of("red", 0.09, "green", 0.20, "blue", 0.36),
                "textFormat", Map.of("foregroundColor", Map.of("red", 1.0, "green", 1.0, "blue", 1.0), "bold", true, "fontFamily", "Arial", "fontSize", 12),
                "wrapStrategy", "WRAP", "verticalAlignment", "MIDDLE");
            case "WRAP" -> Map.of("wrapStrategy", "WRAP");
            case "TABLE", "REPORT", "AUTO_FIT" -> Map.of("textFormat", Map.of("fontFamily", "Arial", "fontSize", 12),
                "wrapStrategy", "WRAP", "verticalAlignment", "MIDDLE");
            case "INTEGER" -> Map.of("numberFormat", Map.of("type", "NUMBER", "pattern", "0"));
            case "PERCENT" -> Map.of("numberFormat", Map.of("type", "PERCENT", "pattern", "0.00%"));
            case "BOLD" -> Map.of("textFormat", Map.of("bold", true));
            case "CURRENCY_BRL" -> Map.of("numberFormat", Map.of("type", "CURRENCY", "pattern", "R$ #,##0.00"));
            case "DATE" -> Map.of("numberFormat", Map.of("type", "DATE", "pattern", "dd/MM/yyyy"));
            case "NUMBER" -> Map.of("numberFormat", Map.of("type", "NUMBER", "pattern", "#,##0.00"));
            default -> throw new IllegalArgumentException("Formatação não reconhecida. Use HEADER, BOLD, CURRENCY_BRL, DATE ou NUMBER.");
        };
    }

    private static BigDecimal parseCellNumber(String raw) {
        String value=raw.strip().replaceFirst("(?i)^R\\$\\s*", "");
        if(value.matches("[+-]?\\d+"))return new BigDecimal(value);
        if(value.matches("[+-]?\\d{1,3}(?:\\.\\d{3})+,\\d{1,2}"))
            return new BigDecimal(value.replace(".","").replace(',', '.'));
        if(value.matches("[+-]?\\d{1,3}(?:,\\d{3})+\\.\\d{1,2}"))
            return new BigDecimal(value.replace(",",""));
        if(value.matches("[+-]?\\d+,[0-9]{1,2}"))return new BigDecimal(value.replace(',', '.'));
        if(value.matches("[+-]?\\d+\\.[0-9]{1,2}"))return new BigDecimal(value);
        if(value.matches("[+-]?\\d{1,3}(?:[.,]\\d{3}){2,}"))
            return new BigDecimal(value.replace(",", "").replace(".",""));
        if(value.matches("[+-]?\\d{4,}\\.[0-9]{3,}"))return new BigDecimal(value);
        if(value.matches("[+-]?\\d{4,},[0-9]{3,}"))return new BigDecimal(value.replace(',', '.'));
        throw new IllegalArgumentException("Número ambíguo ou inválido. Use inteiro sem separador, decimal com até duas casas (1250,50 ou 1250.50), ou milhar inequívoco (1.250,50 ou 1,250.50).");
    }

    private static Map<String, Object> spreadsheetValue(String value, String valueType) {
        if (value == null) throw new IllegalArgumentException("Informe o valor da célula.");
        String type = valueType == null || valueType.isBlank() ? "TEXT" : valueType.strip().toUpperCase(Locale.ROOT);
        return switch (type) {
            case "TEXT" -> Map.of("stringValue", value);
            case "NUMBER" -> {
                yield Map.of("numberValue", parseCellNumber(value));
            }
            case "DATE" -> {
                try {
                    long serial = java.time.LocalDate.parse(value.strip()).toEpochDay() + 25_569L;
                    yield Map.of("numberValue", serial);
                } catch (java.time.format.DateTimeParseException invalid) {
                    throw new IllegalArgumentException("A data deve usar o formato AAAA-MM-DD.");
                }
            }
            case "BOOLEAN" -> {
                if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value))
                    throw new IllegalArgumentException("O valor booleano deve ser true ou false.");
                yield Map.of("boolValue", Boolean.parseBoolean(value));
            }
            default -> throw new IllegalArgumentException("Tipo de célula não reconhecido. Use TEXT, NUMBER, DATE ou BOOLEAN.");
        };
    }

    private static Map<CellAddress, Map<String, Object>> validateCells(List<SpreadsheetCell> cells, int headerColumns) {
        if (cells == null || cells.size() > MAX_CUSTOM_TAB_CELLS)
            throw new IllegalArgumentException("A operação aceita até 40 células adicionais.");
        Map<CellAddress, Map<String, Object>> values = new HashMap<>();
        for (SpreadsheetCell cell : cells) {
            if (cell == null) throw new IllegalArgumentException("Uma célula está vazia.");
            boolean hasValue = cell.value() != null;
            boolean hasFormula = cell.formula() != null;
            if (hasValue == hasFormula)
                throw new IllegalArgumentException("Cada célula deve conter um valor ou fórmula.");
            if (hasValue && cell.value().length() > 500)
                throw new IllegalArgumentException("O texto de cada célula está limitado a 500 caracteres.");
            if (hasFormula) {
                validateLocalFormula(cell.formula());
                if (cell.valueType() != null)
                    throw new IllegalArgumentException("Uma fórmula não deve ter tipo de valor.");
            }
            CellAddress address = parseCellAddress(cell.cell());
            if (address.row() == 0 && address.column() < headerColumns)
                throw new IllegalArgumentException("Uma célula adicional não pode substituir os cabeçalhos.");
            Map<String, Object> enteredValue = hasFormula
                ? Map.of("formulaValue", cell.formula().strip())
                : spreadsheetValue(cell.value(), cell.valueType());
            if (values.putIfAbsent(address, enteredValue) != null)
                throw new IllegalArgumentException("Há duas informações para a mesma célula.");
        }
        return values;
    }

    private static RangeAddress parseRangeAddress(String range) {
        if (range == null) throw new IllegalArgumentException("Informe um intervalo como A1:D20.");
        Matcher matcher = RANGE_ADDRESS.matcher(range.strip());
        if (!matcher.matches()) throw new IllegalArgumentException("O intervalo deve usar notação A1, como A1:D20.");
        CellAddress start = parseCellAddress(matcher.group(1));
        CellAddress end = matcher.group(2) == null ? start : parseCellAddress(matcher.group(2));
        if (end.row() < start.row() || end.column() < start.column())
            throw new IllegalArgumentException("O final do intervalo deve vir depois do início.");
        long cells = (long)(end.row() - start.row() + 1) * (end.column() - start.column() + 1);
        return new RangeAddress(start.row(), start.column(), end.row() + 1, end.column() + 1, cells);
    }

    private record RangeAddress(int startRow, int startColumn, int endRow, int endColumn, long cells) {}

    private JsonNode getSpreadsheet(String id, String token) {
        try {
            return rest.get().uri(API + "/{id}?fields=spreadsheetId,spreadsheetUrl,properties(locale,timeZone),sheets.properties", id)
                .headers(headers -> headers.setBearerAuth(token)).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao consultar a estrutura da planilha financeira.");
        }
    }

    private void batchUpdate(String id, String token, List<Map<String, Object>> requests) {
        try {
            rest.post().uri(API + "/{id}:batchUpdate", id)
                .headers(headers -> headers.setBearerAuth(token))
                .body(Map.of("requests", requests)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao preparar abas da planilha financeira.");
        }
    }

    private void styleHeader(String id, String token, int sheetId, int columns) {
        batchUpdate(id, token, List.of(headerStyleRequest(sheetId, columns)));
    }

    private static Map<String, Object> headerStyleRequest(int sheetId, int columns) {
        Map<String, Object> color = Map.of("red", 0.09, "green", 0.20, "blue", 0.36);
        Map<String, Object> white = Map.of("red", 1.0, "green", 1.0, "blue", 1.0);
        Map<String, Object> cell = Map.of("userEnteredFormat", Map.of(
            "backgroundColor", color,
            "textFormat", Map.of("foregroundColor", white, "bold", true),
            "verticalAlignment", "MIDDLE"));
        return Map.of("repeatCell", Map.of(
            "range", Map.of("sheetId", sheetId, "startRowIndex", 0, "endRowIndex", 1,
                "startColumnIndex", 0, "endColumnIndex", columns),
            "cell", cell,
            "fields", "userEnteredFormat(backgroundColor,textFormat,verticalAlignment)"));
    }

    private static Map<String, Object> addSheetRequest(String title, int index) {
        return Map.of("addSheet", Map.of("properties", Map.of("title", title, "index", index,
            "gridProperties", Map.of("hideGridlines", true, "frozenRowCount", 1,
                "rowCount", 2000, "columnCount", Math.max(12, EXPENSE_HEADERS.size())))));
    }

    private static Map<String, Object> addSheetRequest(String title, int index, int sheetId,
                                                        int rowCount, int columnCount) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("title", title);
        properties.put("index", index);
        properties.put("sheetId", sheetId);
        properties.put("gridProperties", Map.of("hideGridlines", true, "frozenRowCount", 1,
            "rowCount", Math.max(2_000, rowCount), "columnCount", Math.max(12, columnCount)));
        return Map.of("addSheet", Map.of("properties", properties));
    }

    private static Map<String, Object> updateCellsRequest(int sheetId, int rowCount, int columnCount,
                                                          Map<CellAddress, Map<String, Object>> values) {
        return updateCellsRequest(sheetId, 0, 0, rowCount, columnCount, values);
    }

    private static Map<String, Object> updateCellsRequest(int sheetId, int startRow, int startColumn,
                                                          int endRow, int endColumn,
                                                          Map<CellAddress, Map<String, Object>> values) {
        int rowCount = endRow - startRow;
        int columnCount = endColumn - startColumn;
        List<Map<String, Object>> rows = new ArrayList<>(rowCount);
        for (int row = startRow; row < endRow; row++) {
            List<Map<String, Object>> cells = new ArrayList<>(columnCount);
            for (int column = startColumn; column < endColumn; column++) {
                Map<String, Object> enteredValue = values.get(new CellAddress(row, column));
                cells.add(enteredValue == null ? Map.of() : Map.of("userEnteredValue", enteredValue));
            }
            rows.add(Map.of("values", cells));
        }
        return Map.of("updateCells", Map.of(
            "start", Map.of("sheetId", sheetId, "rowIndex", startRow, "columnIndex", startColumn),
            "rows", rows,
            "fields", "userEnteredValue"));
    }

    private static Map<String, Object> cellUpdateRequest(int sheetId, int row, int column,
                                                          Map<String, Object> value) {
        return Map.of("updateCells", Map.of(
            "start", Map.of("sheetId", sheetId, "rowIndex", row, "columnIndex", column),
            "rows", List.of(Map.of("values", List.of(Map.of("userEnteredValue", value)))),
            "fields", "userEnteredValue"));
    }

    private static String validateTabTitle(String title) {
        if (title == null) throw new IllegalArgumentException("Informe o nome da nova aba.");
        String cleaned = title.strip();
        if (cleaned.isBlank() || cleaned.length() > 100 || cleaned.matches(".*[\\[\\]:*?/\\\\].*"))
            throw new IllegalArgumentException("O nome da aba está vazio, excede 100 caracteres ou contém símbolos inválidos.");
        return cleaned;
    }

    private static CellAddress parseCellAddress(String cell) {
        if (cell == null) throw new IllegalArgumentException("Informe a célula no formato A1.");
        Matcher matcher = CELL_ADDRESS.matcher(cell.strip());
        if (!matcher.matches()) throw new IllegalArgumentException("A célula deve usar o formato A1, como J7.");
        int column = 0;
        for (char letter : matcher.group(1).toUpperCase(Locale.ROOT).toCharArray())
            column = column * 26 + (letter - 'A' + 1);
        int row = Integer.parseInt(matcher.group(2));
        if (column > MAX_CUSTOM_TAB_COLUMNS || row > MAX_CUSTOM_TAB_ROWS)
            throw new IllegalArgumentException("A célula deve ficar entre A1 e Z2000.");
        return new CellAddress(row - 1, column - 1);
    }

    private static int nextSheetId(List<JsonNode> sheets) {
        int max = -1;
        for (JsonNode sheet : sheets) max = Math.max(max, sheet.path("sheetId").asInt(-1));
        if (max == Integer.MAX_VALUE) throw new IllegalStateException("Não foi possível reservar o identificador da nova aba.");
        return max + 1;
    }

    private static void validateLocalFormula(String formula) {
        if (formula == null || !formula.startsWith("=") || formula.length() > 500)
            throw new IllegalArgumentException("Use uma fórmula local de até 500 caracteres, sem referências a outras abas ou arquivos.");
        // QUERY text and labels are string literals, not formula functions or references.
        StringBuilder expression = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < formula.length(); i++) {
            char ch = formula.charAt(i);
            if (ch == '"') {
                if (quoted && i + 1 < formula.length() && formula.charAt(i + 1) == '"') { i++; continue; }
                quoted = !quoted;
                expression.append(' ');
            } else expression.append(quoted ? ' ' : ch);
        }
        if (quoted) throw new IllegalArgumentException("A fórmula contém um texto com aspas não fechadas.");
        String code = Normalizer.normalize(expression.toString(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        if (code.contains("!") || code.contains("[") || code.contains("]"))
            throw new IllegalArgumentException("Use fórmulas locais, sem referências a outras abas ou arquivos.");
        Matcher matcher = FORMULA_FUNCTION.matcher(code);
        while (matcher.find()) {
            String function = Normalizer.normalize(matcher.group(1).toUpperCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
            if (!ALLOWED_FORMULA_FUNCTIONS.contains(function))
                throw new IllegalArgumentException("A fórmula usa uma função não permitida: " + matcher.group(1) + ".");
        }
    }

    private record CellAddress(int row, int column) {}

    private static List<JsonNode> sheetProperties(JsonNode metadata) {
        List<JsonNode> result = new ArrayList<>();
        if (metadata != null && metadata.path("sheets").isArray())
            metadata.path("sheets").forEach(sheet -> result.add(sheet.path("properties")));
        return result;
    }

    private static Integer findSheetId(List<JsonNode> sheets, String title) {
        return sheets.stream().filter(sheet -> title.equals(sheet.path("title").asString("")))
            .map(sheet -> sheet.path("sheetId").asInt()).findFirst().orElse(null);
    }

    private static String uniqueCategoryTitle(String category, List<JsonNode> sheets) {
        String base = category.strip().replaceAll("[\\[\\]:*?/\\\\]", "-")
            .replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").strip();
        if (base.isBlank()) base = "Sem categoria";
        if (base.equalsIgnoreCase(SUMMARY_TAB) || base.equalsIgnoreCase(CATEGORIES_TAB)
            || base.equalsIgnoreCase(FinancialDashboard.DATA_TAB))
            base = "Categoria - " + base;
        if (base.length() > 85) base = base.substring(0, 85).strip();
        Set<String> names = new HashSet<>();
        sheets.forEach(sheet -> names.add(sheet.path("title").asString("").toLowerCase(Locale.ROOT)));
        String candidate = base;
        int suffix = 2;
        while (names.contains(candidate.toLowerCase(Locale.ROOT))) {
            String ending = " (" + suffix++ + ")";
            candidate = base.substring(0, Math.min(base.length(), 100 - ending.length())).strip() + ending;
        }
        return candidate;
    }

    static String categoryKey(String category) {
        String normalized = Normalizer.normalize(category.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
        return java.util.UUID.nameUUIDFromBytes(normalized.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static String quote(String sheet) {
        return "'" + sheet.replace("'", "''") + "'";
    }

    private static String column(int number) {
        StringBuilder result = new StringBuilder();
        while (number > 0) {
            int remainder = (number - 1) % 26;
            result.insert(0, (char) ('A' + remainder));
            number = (number - 1) / 26;
        }
        return result.toString();
    }

    private static String safeCell(String value) {
        return value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ").strip();
    }

    private static URI valuesUri(String id, String range) {
        return UriComponentsBuilder.fromUriString(API + "/{id}/values/{range}")
            .queryParam("valueRenderOption", "UNFORMATTED_VALUE")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id, "range", range)).toUri();
    }

    private URI appendUri(String id, String range) {
        return UriComponentsBuilder.fromUriString(API + "/{id}/values/{range}:append")
            .queryParam("valueInputOption", "RAW").queryParam("insertDataOption", singleSummary ? "OVERWRITE" : "INSERT_ROWS")
            .queryParam("includeValuesInResponse", "true")
            .queryParam("responseValueRenderOption", "UNFORMATTED_VALUE")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id, "range", range)).toUri();
    }

    private static URI updateUri(String id, String range) {
        return UriComponentsBuilder.fromUriString(API + "/{id}/values/{range}")
            .queryParam("valueInputOption", "RAW")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id, "range", range)).toUri();
    }

    private static URI clearUri(String id, String range) {
        return UriComponentsBuilder.fromUriString(API + "/{id}/values/{range}:clear")
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id, "range", range)).toUri();
    }

    private RuntimeException handleApiFailure(RestClientResponseException failure, String message) {
        if (failure.getStatusCode().value() == 401) {
            oauth.markAuthorizationRequired();
            return new GoogleAuthorizationRequiredException();
        }
        return new IllegalStateException(message);
    }
}
