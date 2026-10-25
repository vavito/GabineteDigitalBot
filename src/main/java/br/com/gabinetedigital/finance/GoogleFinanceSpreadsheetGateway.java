package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.integration.google.GoogleAuthorizationRequiredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthNotConfiguredException;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import br.com.gabinetedigital.integration.google.GoogleScopeRequiredException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

/** Creates the client's workbook through their OAuth account and writes approved expense exports by category tab. */
@Service
public class GoogleFinanceSpreadsheetGateway {
    private static final String API = "https://sheets.googleapis.com/v4/spreadsheets";
    private static final String SCOPE = GoogleOAuthService.DRIVE_FILE_SCOPE;
    private static final String SUMMARY_TAB = "Resumo";
    private static final String CATEGORIES_TAB = "Categorias";
    private static final int MAX_CATEGORY_MAP_ROWS = 2_000;
    private static final int MAX_EXPENSE_ROWS = 20_000;
    private static final List<Object> EXPENSE_HEADERS = List.of("ID do lançamento", "Data", "Negócio", "Contexto",
        "Valor", "Moeda", "Categoria", "Descrição", "Pagador");

    private final GoogleOAuthService oauth;
    private final FinanceSpreadsheetConfigService config;
    private final RestClient rest;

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

    public String syncExpense(ExpenseMetricsService.ExpenseSheetRow expense) {
        String spreadsheetId = ensureSpreadsheet();
        String tabName = ensureCategoryTab(spreadsheetId, expense.category());
        if (!containsExpense(spreadsheetId, tabName, expense.id().toString())) {
            append(spreadsheetId, quote(tabName) + "!A:I", List.of(List.of(
                expense.id().toString(), expense.occurredOn().toString(), expense.businessName(),
                expense.financialContext(), expense.amount(), expense.currency(), expense.category(),
                safeCell(expense.description()), safeCell(expense.payer()))));
        }
        return tabName;
    }

    public void refreshSummary(ExpenseMetrics metrics) {
        String spreadsheetId = ensureSpreadsheet();
        List<List<Object>> rows = new ArrayList<>();
        rows.add(List.of("Gabinete Digital", "Resumo de despesas"));
        rows.add(List.of("Período", metrics.from().toString(), "até", metrics.through().toString()));
        rows.add(List.of("Negócio filtrado", metrics.businessId() == null ? "Todos" : metrics.businessId().toString()));
        rows.add(List.of("Somente despesas cadastradas no bot e já exportadas; não inclui receitas, saldo bancário, dívidas ou a planilha pessoal."));
        rows.add(List.of(""));
        rows.add(List.of("Indicador", "Valor"));
        rows.add(List.of("Total de despesas (BRL)", metrics.total()));
        rows.add(List.of("Quantidade de lançamentos", metrics.count()));
        rows.add(List.of("Média por lançamento (BRL)", metrics.average()));
        rows.add(List.of(""));
        rows.add(List.of("Despesas por negócio", "Lançamentos", "Total (BRL)"));
        metrics.byBusiness().forEach(group -> rows.add(List.of(group.label(), group.count(), group.total())));
        rows.add(List.of(""));
        rows.add(List.of("Despesas por categoria", "Lançamentos", "Total (BRL)"));
        metrics.byCategory().forEach(group -> rows.add(List.of(group.label(), group.count(), group.total())));
        clear(spreadsheetId, quote(SUMMARY_TAB) + "!A1:C1000");
        update(spreadsheetId, quote(SUMMARY_TAB) + "!A1", rows);
    }

    private String ensureSpreadsheet() {
        FinanceSpreadsheetConfigService.Config current = config.get();
        if ("READY".equals(current.status())) return current.spreadsheetId();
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
        if (findSheetId(sheets, CATEGORIES_TAB) == null) requests.add(addSheetRequest(CATEGORIES_TAB, 1));
        if (!requests.isEmpty()) batchUpdate(id, token, requests);

        metadata = getSpreadsheet(id, token);
        sheets = sheetProperties(metadata);
        Integer summaryId = findSheetId(sheets, SUMMARY_TAB);
        Integer categoriesId = findSheetId(sheets, CATEGORIES_TAB);
        if (summaryId == null || categoriesId == null)
            throw new IllegalStateException("As abas iniciais da planilha não foram confirmadas.");
        ensureHeader(id, token, SUMMARY_TAB, List.of("Gabinete Digital", "Resumo de despesas"));
        ensureHeader(id, token, CATEGORIES_TAB, List.of("Chave", "Categoria", "Aba"));
        styleHeader(id, token, summaryId, 2);
        styleHeader(id, token, categoriesId, 3);
        config.markReady(id);
        return id;
    }

    private String ensureCategoryTab(String spreadsheetId, String category) {
        if (category == null || category.isBlank()) throw new IllegalArgumentException("Categoria da despesa ausente.");
        String key = categoryKey(category);
        String mappingRange = quote(CATEGORIES_TAB) + "!A2:C" + (MAX_CATEGORY_MAP_ROWS + 1);
        List<List<Object>> mappings = read(spreadsheetId, mappingRange);
        for (List<Object> mapping : mappings) {
            if (mapping.size() >= 3 && key.equals(String.valueOf(mapping.get(0)))) {
                String tabName = String.valueOf(mapping.get(2));
                ensureTabExists(spreadsheetId, tabName);
                return tabName;
            }
        }

        JsonNode metadata = getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE));
        List<JsonNode> sheets = sheetProperties(metadata);
        String tabName = uniqueCategoryTitle(category, sheets);
        Integer sheetId = findSheetId(sheets, tabName);
        if (sheetId == null) {
            try {
                batchUpdate(spreadsheetId, oauth.accessToken(SCOPE), List.of(addSheetRequest(tabName, sheets.size())));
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
        ensureHeader(spreadsheetId, oauth.accessToken(SCOPE), tabName, EXPENSE_HEADERS);
        styleHeader(spreadsheetId, oauth.accessToken(SCOPE), sheetId, EXPENSE_HEADERS.size());
        append(spreadsheetId, quote(CATEGORIES_TAB) + "!A:C", List.of(List.of(key, category.strip(), tabName)));
        return tabName;
    }

    private void ensureTabExists(String spreadsheetId, String tabName) {
        if (findSheetId(sheetProperties(getSpreadsheet(spreadsheetId, oauth.accessToken(SCOPE))), tabName) == null)
            throw new IllegalStateException("A aba registrada em Categorias foi removida; requer reconciliação.");
    }

    private boolean containsExpense(String spreadsheetId, String tabName, String expenseId) {
        List<List<Object>> ids = read(spreadsheetId, quote(tabName) + "!A2:A" + (MAX_EXPENSE_ROWS + 1));
        for (List<Object> row : ids)
            if (!row.isEmpty() && expenseId.equals(String.valueOf(row.getFirst()))) return true;
        if (ids.size() >= MAX_EXPENSE_ROWS)
            throw new IllegalStateException("A aba da categoria atingiu o limite de conferência de lançamentos.");
        return false;
    }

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

    private void append(String spreadsheetId, String range, List<List<Object>> values) {
        try {
            rest.post().uri(appendUri(spreadsheetId, range))
                .headers(headers -> headers.setBearerAuth(oauth.accessToken(SCOPE)))
                .body(Map.of("majorDimension", "ROWS", "values", values))
                .retrieve().toBodilessEntity();
        } catch (RestClientResponseException failure) {
            throw handleApiFailure(failure, "Falha ao gravar dados na planilha financeira.");
        }
    }

    private void update(String spreadsheetId, String range, List<? extends List<?>> values) {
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

    private JsonNode getSpreadsheet(String id, String token) {
        try {
            return rest.get().uri(API + "/{id}?fields=spreadsheetId,spreadsheetUrl,sheets.properties", id)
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
        Map<String, Object> color = Map.of("red", 0.09, "green", 0.20, "blue", 0.36);
        Map<String, Object> white = Map.of("red", 1.0, "green", 1.0, "blue", 1.0);
        Map<String, Object> cell = Map.of("userEnteredFormat", Map.of(
            "backgroundColor", color,
            "textFormat", Map.of("foregroundColor", white, "bold", true),
            "verticalAlignment", "MIDDLE"));
        Map<String, Object> request = Map.of("repeatCell", Map.of(
            "range", Map.of("sheetId", sheetId, "startRowIndex", 0, "endRowIndex", 1,
                "startColumnIndex", 0, "endColumnIndex", columns),
            "cell", cell,
            "fields", "userEnteredFormat(backgroundColor,textFormat,verticalAlignment)"));
        batchUpdate(id, token, List.of(request));
    }

    private static Map<String, Object> addSheetRequest(String title, int index) {
        return Map.of("addSheet", Map.of("properties", Map.of("title", title, "index", index,
            "gridProperties", Map.of("hideGridlines", true, "frozenRowCount", 1,
                "rowCount", 2000, "columnCount", Math.max(12, EXPENSE_HEADERS.size())))));
    }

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
        if (base.equalsIgnoreCase(SUMMARY_TAB) || base.equalsIgnoreCase(CATEGORIES_TAB))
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

    private static String categoryKey(String category) {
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
            .encode(StandardCharsets.UTF_8).buildAndExpand(Map.of("id", id, "range", range)).toUri();
    }

    private static URI appendUri(String id, String range) {
        return UriComponentsBuilder.fromUriString(API + "/{id}/values/{range}:append")
            .queryParam("valueInputOption", "RAW").queryParam("insertDataOption", "INSERT_ROWS")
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
