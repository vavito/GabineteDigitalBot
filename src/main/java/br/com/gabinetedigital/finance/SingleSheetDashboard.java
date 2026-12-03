package br.com.gabinetedigital.finance;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SingleSheetDashboard {
    static final String KEY = "gabinete.finance.single-summary";
    static final int HELPER_COLUMN = 26;
    static final int LEDGER_COLUMN = HELPER_COLUMN + FinancialDashboard.DATA_COLUMNS;
    static final int LEDGER_END = LEDGER_COLUMN + 9;
    private static final int VIRTUAL_ID = -2;
    private static final String SOURCE = "__GabineteSource__";
    private static final Pattern SOURCE_REF = Pattern.compile(
        "'"+SOURCE+"'!((?:\\$?[A-Z]{1,3}\\$?[0-9]*)(?::\\$?[A-Z]{1,3}\\$?[0-9]*)?)");
    private static final Pattern REF = Pattern.compile(
        "\"(?:\"\"|[^\"])*\"|(?:Resumo|'Resumo')!\\$?[A-Z]{1,3}\\$?\\d+"
        + "|(?<![A-Za-z0-9_.])(?:\\$?[A-Z]{1,3}\\$?\\d+(?![A-Za-z0-9_(])|\\$?[A-Z]{1,3}(?=:)|(?<=:)\\$?[A-Z]{1,3}(?![A-Za-z0-9_(]))");
    private static final Pattern COLUMN = Pattern.compile("(\\$?)([A-Z]{1,3})(.*)");

    private SingleSheetDashboard() {}

    static List<Map<String,Object>> setup(int id, String locale, int rows, int columns,
            boolean existing) {
        var result = new ArrayList<Map<String,Object>>();
        var layout = FinancialDashboard.layout(id, VIRTUAL_ID, SOURCE, locale, rows, columns);
        for (var request : layout) {
            if (existing && !isFormulaOrValidation(request)) continue;
            result.add(rewrite(request, id, false));
        }
        return result;
    }

    static Map<String,Object> chartSource(int id, int oldSource, Map<?,?> chart) {
        return Map.of("updateChartSpec", Map.of("chartId", chart.get("chartId"),
            "spec", rewrite(markOldSource((Map<?,?>)chart.get("spec"), oldSource), id, false)));
    }

    static List<Map<String,Object>> installCharts(int id) {
        return visualCharts(id, Map.of());
    }

    static List<Map<String,Object>> visualCharts(int id, Map<String,Integer> existing) {
        return FinancialDashboard.charts(id, VIRTUAL_ID, existing, true).stream()
            .map(request -> rewrite(request, id, false)).toList();
    }

    private static Object mark(Object value, int oldSource) {
        if (value instanceof Map<?,?> nested) return markOldSource(nested, oldSource);
        if (value instanceof List<?> list) return list.stream().map(item -> mark(item, oldSource)).toList();
        return value;
    }

    private static Map<String,Object> markOldSource(Map<?,?> object, int oldSource) {
        var result = new LinkedHashMap<String,Object>();
        for (var entry : object.entrySet()) {
            String key = (String)entry.getKey();
            Object value = entry.getValue();
            result.put(key, key.equals("sheetId") && Objects.equals(value, oldSource) ? VIRTUAL_ID : mark(value, oldSource));
        }
        return result;
    }

    static List<Map<String,Object>> update(int id, int rows, FinancialDashboard.Data data) {
        return FinancialDashboard.dataUpdates(id, VIRTUAL_ID, rows, data).stream()
            .map(request -> rewrite(request, id, false)).toList();
    }

    private static boolean isFormulaOrValidation(Map<String,Object> request) {
        if (request.containsKey("updateCells")) {
            var update = (Map<?,?>)request.get("updateCells");
            var range = (Map<?,?>)update.get("range");
            return Objects.equals(range.get("sheetId"), VIRTUAL_ID) || update.toString().contains("formulaValue=");
        }
        if (request.containsKey("repeatCell")) {
            var repeat = (Map<?,?>)request.get("repeatCell");
            return Objects.equals(((Map<?,?>)repeat.get("range")).get("sheetId"), VIRTUAL_ID);
        }
        return request.containsKey("setDataValidation") && request.toString().contains(SOURCE);
    }

    private static Map<String,Object> rewrite(Map<?,?> object, int id, boolean helper) {
        var range = object.get("range");
        if (range instanceof Map<?,?> grid && Objects.equals(grid.get("sheetId"), VIRTUAL_ID)) helper = true;
        boolean virtualGrid = Objects.equals(object.get("sheetId"), VIRTUAL_ID);
        var result = new LinkedHashMap<String,Object>();
        for (var item : object.entrySet()) {
            String key = (String)item.getKey();
            Object value = item.getValue();
            if (virtualGrid && key.equals("sheetId")) value = id;
            else if (virtualGrid && (key.equals("startColumnIndex") || key.equals("endColumnIndex")))
                value = ((Number)value).intValue() + HELPER_COLUMN;
            else if (value instanceof Map<?,?> nested) value = rewrite(nested, id, helper);
            else if (value instanceof List<?> list) value = rewriteList(list, id, helper);
            else if (value instanceof String text && (key.equals("formulaValue") || key.equals("userEnteredValue")))
                value = formula(text, helper);
            result.put(key,value);
        }
        return result;
    }

    private static List<Object> rewriteList(List<?> list, int id, boolean helper) {
        return list.stream().map(value -> value instanceof Map<?,?> map ? rewrite(map,id,helper)
            : value instanceof List<?> nested ? rewriteList(nested,id,helper) : value).toList();
    }

    static String formula(String text, boolean helper) {
        if (!helper) {
            return SOURCE_REF.matcher(text).replaceAll(found -> Matcher.quoteReplacement(
                String.join(":", Arrays.stream(found.group(1).split(":")).map(SingleSheetDashboard::shift).toList())));
        }
        return REF.matcher(text).replaceAll(found -> {
            String ref = found.group();
            return Matcher.quoteReplacement(ref.startsWith("\"") || ref.contains("!") ? ref : shift(ref));
        });
    }

    private static String shift(String ref) {
        var match = COLUMN.matcher(ref);
        if (!match.matches()) throw new IllegalArgumentException("Referência inválida do painel.");
        int col = 0;
        for (char letter : match.group(2).toCharArray()) col = 26 * col + (letter - 'A' + 1);
        col += HELPER_COLUMN;
        var letters = new StringBuilder();
        for (; col > 0; col = (col - 1) / 26) letters.append((char)('A' + (col - 1) % 26));
        return match.group(1) + letters.reverse() + match.group(3);
    }
}
