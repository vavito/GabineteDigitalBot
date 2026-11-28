package br.com.gabinetedigital.finance;

import java.math.BigDecimal;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** Native Sheets layout and formulas; the synchronized database snapshot is written separately. */
public final class FinancialDashboard {
    private FinancialDashboard() {}

    public record Entry(LocalDate date, String description, String category, BigDecimal amount) {}
    public record Data(List<Entry> entries, List<String> categories, Instant updatedAt) {}
    private record Formula(String expression) {}

    static final String DATA_TAB = "_DashboardData";
    static final String LAYOUT_KEY = "gabinete.finance.dashboard";
    static final String LAYOUT_VERSION = "8";
    static final int DATA_COLUMNS = 34;
    static final int MIN_DATA_ROWS = 367;
    static final int VIEW_COLUMNS = 25;
    static final int VIEW_ROWS = 39;
    static final String CHART_CATEGORY = "gabinete.dashboard.categories.v3";
    static final String CHART_DAILY = "gabinete.dashboard.daily.v3";
    static final String CHART_MONTHLY = "gabinete.dashboard.monthly.v3";

    private static final String ALL = "Todas as categorias";
    private static final String[] PERIODS = {"Mês atual", "Mês anterior", "Últimos 7 dias", "Últimos 30 dias", "Personalizado"};
    private static final String BRL = "\"R$\" #,##0.00";
    private static final String DASH = "—";
    private static final String FONT = "Roboto";
    private static final String DATA_HEADER = "Data";
    private static final Map<String, Object> BG = color("101316");
    private static final Map<String, Object> PANEL = color("1B2026");
    private static final Map<String, Object> BORDER = color("303943");
    private static final Map<String, Object> WHITE = color("F1F5F9");
    private static final Map<String, Object> MUTED = color("94A3B8");
    private static final Map<String, Object> ACCENT = color("5EEAD4");
    private static final Map<String, Object> POSITIVE = color("4ADE80");
    private static final Map<String, Object> NEGATIVE = color("F87171");
    private static final Map<String, Object> BADGE = color("173B39");
    private static final int[] HEIGHTS = {
        20, 9, 33, 31, 22, 10, 27, 44, 12, 28,
        26, 26, 26, 26, 26, 26, 24, 12, 28, 25,
        25, 25, 25, 25, 23, 12, 30, 24, 24, 24,
        24, 24, 24, 24, 24, 24, 10, 25, 9
    };

    static int dataRows(Data data) {
        return Math.max(MIN_DATA_ROWS, Math.max(data.entries().size() + 1, categoryOptions(data).size() + 1));
    }

    private static List<String> categoryOptions(Data data) {
        // Historical categories remain selectable while synchronized expenses still refer to them.
        var names = new TreeSet<>(data.categories());
        data.entries().forEach(entry -> names.add(entry.category()));
        return new ArrayList<>(names);
    }

    static List<Map<String, Object>> dataUpdates(int viewId, int sourceId, int rowCount, Data data) {
        var options = categoryOptions(data);
        var rows = new ArrayList<List<?>>();
        rows.add(List.of(DATA_HEADER, "Descrição", "Categoria", "Valor", ALL));
        for (int i = 0; i < Math.max(data.entries().size(), options.size()); i++) {
            var row = new ArrayList<>();
            if (i < data.entries().size()) {
                var entry = data.entries().get(i);
                row.addAll(List.of(serial(entry.date()), entry.description(), entry.category(), entry.amount()));
            } else {
                row.addAll(Arrays.asList(null, null, null, null));
            }
            if (i < options.size()) row.add(option(options.get(i)));
            rows.add(row);
        }
        String timestamp = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
            .withZone(ZoneId.of("America/Sao_Paulo")).format(data.updatedAt());
        // The range clears stale raw rows after edits and deletions without touching the formula columns.
        return List.of(write(sourceId, 0, rowCount, 0, 5, rows, ','),
            write(viewId, 3, 4, 19, 20, List.of(List.of(timestamp)), ','));
    }

    private static String option(String name) {
        // Keep the built-in all-categories option distinct from any identical catalog name.
        return ALL.equalsIgnoreCase(name) || name.startsWith("› ") ? "› " + name : name;
    }

    static List<Map<String, Object>> layout(int id, int sourceId, String sourceTitle, String locale,
                                             int previousRows, int previousColumns) {
        char separator = DecimalFormatSymbols.getInstance(Locale.forLanguageTag(locale.replace('_', '-')))
            .getDecimalSeparator() == ',' ? ';' : ',';
        String source = "'" + sourceTitle + "'!";
        var requests = new ArrayList<Map<String, Object>>();
        int rows = Math.max(previousRows, VIEW_ROWS);
        int columns = Math.max(previousColumns, VIEW_COLUMNS);
        requests.add(Map.of("updateSheetProperties", Map.of("properties", Map.of("sheetId", id,
            "gridProperties", Map.of("rowCount", rows, "columnCount", columns, "hideGridlines", true,
                "frozenRowCount", 0)), "fields", "gridProperties.rowCount,gridProperties.columnCount,"
                    + "gridProperties.hideGridlines,gridProperties.frozenRowCount")));
        // Remove the previous dashboard's generated block, including its chart sources below the fold.
        requests.add(Map.of("unmergeCells", Map.of("range", range(id, 1, Math.min(rows, 44), 0, 12))));
        requests.add(Map.of("updateCells", Map.of("range", range(id, 1, Math.min(rows, 1000), 0, 12),
            "rows", List.of(), "fields", "userEnteredValue,userEnteredFormat")));
        requests.add(write(id, 0, 1, 0, 2, List.of(List.of("Gabinete Digital", "Resumo de despesas")), separator));
        requests.add(Map.of("updateDimensionProperties", Map.of("range", dimension(id, "ROWS", 0, 1),
            "properties", Map.of("hiddenByUser", true), "fields", "hiddenByUser")));

        requests.add(format(id, 1, VIEW_ROWS, 0, VIEW_COLUMNS, Map.of("backgroundColor", BG,
            "textFormat", text(10, false, WHITE), "verticalAlignment", "MIDDLE", "wrapStrategy", "CLIP")));
        for (int row = 1; row < HEIGHTS.length; row++) {
            requests.add(size(id, "ROWS", row, row + 1, HEIGHTS[row]));
        }

        box(requests, id, separator, 2, 1, 9, "GABINETE FINANCEIRO", 22, true, WHITE);
        box(requests, id, separator, 3, 1, 9, "Visão geral de despesas", 15, false, MUTED);
        box(requests, id, separator, 2, 9, 13, "PERÍODO", 10, true, MUTED);
        box(requests, id, separator, 2, 13, 19, "CATEGORIA", 10, true, MUTED);
        box(requests, id, separator, 2, 19, 24, "↻  SINCRONIZADO EM", 10, true, ACCENT);
        box(requests, id, separator, 3, 19, 24, null, 13, true, WHITE);
        input(requests, id, separator, 3, 9, 13, PERIODS[0], "ONE_OF_LIST", List.of(PERIODS));
        input(requests, id, separator, 3, 13, 19, ALL, "ONE_OF_RANGE", List.of("=" + source + "$E$1:$E"));
        box(requests, id, separator, 4, 13, 24, null, 10, false, MUTED);
        box(requests, id, separator, 4, 1, 9, null, 10, false, MUTED);
        customPeriodInputs(requests, id, source, separator);

        String[] labels = {"◈  TOTAL DE DESPESAS", "▤  LANÇAMENTOS", "◇  TICKET MÉDIO",
            "↗  MAIOR DESPESA", "◆  PRINCIPAL CATEGORIA", "▥  VARIAÇÃO MENSAL"};
        String[] values = {"F5", "F6", "F7", "F8", "F9", "F10"};
        for (int i = 0; i < labels.length; i++) {
            int col = 1 + 4 * i;
            softPanel(requests, id, 6, 8, col, col + 3);
            box(requests, id, separator, 6, col, col + 3, labels[i], 10, true, ACCENT);
            box(requests, id, separator, 7, col, col + 3, f(source + values[i]), i == 4 ? 13 : 23, true, WHITE);
            switch (i) {
                case 0, 2, 3 -> requests.add(format(id, 7, 8, col, col + 3, number("CURRENCY", BRL)));
                case 1 -> requests.add(format(id, 7, 8, col, col + 3, number("NUMBER", "00")));
                case 5 -> requests.add(format(id, 7, 8, col, col + 3, number("PERCENT", "+0.0%;-0.0%;0.0%")));
                default -> { }
            }
        }
        variationColor(requests, id, POSITIVE, "LESS", separator);
        variationColor(requests, id, NEGATIVE, "GREATER", separator);

        panel(requests, id, 9, 17, 1, 8);
        panel(requests, id, 9, 17, 9, 24);
        panel(requests, id, 18, 25, 1, 12);
        panel(requests, id, 18, 25, 13, 24);
        box(requests, id, separator, 9, 1, 8, "Gastos por categoria", 14, true, WHITE);
        box(requests, id, separator, 9, 9, 24, "Despesas acumuladas no período", 14, true, WHITE);
        for (int i = 0; i < 6; i++) {
            int dataRow = i + 2;
            box(requests, id, separator, 10 + i, 5, 8, present(source, "R", "S", dataRow), 10, false, WHITE);
        }
        box(requests, id, separator, 16, 1, 8, f("""
            IF(%1$sF6=0,"Sem despesas por aqui. Tente outro filtro.",
            "Total  ·  "&TEXT(%1$sF5,"%2$s"))"""
            .formatted(source, BRL.replace("\"", "\"\""))), 11, true, MUTED);
        box(requests, id, separator, 16, 9, 24, f("IF(" + source + "F6=0,\"Sem despesas neste período. Tente outras datas ou categorias.\",\"\")"), 10, false, MUTED);
        box(requests, id, separator, 18, 1, 12, "Comparativo mensal", 14, true, WHITE);
        box(requests, id, separator, 24, 1, 12, f(source + "F11"), 10, false, MUTED);
        box(requests, id, separator, 18, 13, 24, "Ranking das maiores despesas", 14, true, WHITE);
        for (int i = 0; i < 5; i++) {
            int row = 19 + i;
            int dataRow = 2 + i;
            box(requests, id, separator, row, 13, 14, f("IF(ISNUMBER(" + source + "O" + dataRow
                + ")," + (i + 1) + ",\"\")"), 11, true, ACCENT);
            requests.add(format(id, row, row + 1, 13, 14, Map.of("horizontalAlignment", "CENTER")));
            box(requests, id, separator, row, 14, 17, present(source, "M", "O", dataRow), 11, false, WHITE);
            box(requests, id, separator, row, 17, 21, f("""
                IF(ISNUMBER(%1$sO%2$d),SPARKLINE(%1$sO%2$d,%1$sAC1:AD3),"")"""
                .formatted(source, dataRow)), 10, false, WHITE);
            box(requests, id, separator, row, 21, 24, present(source, "O", "O", dataRow), 11, true, WHITE);
        }
        requests.add(Map.of("addConditionalFormatRule", Map.of("index", 0, "rule", Map.of(
            "ranges", List.of(range(id, 19, 24, 13, 14)), "booleanRule", Map.of(
                "condition", Map.of("type", "CUSTOM_FORMULA", "values", List.of(
                    Map.of("userEnteredValue", "=ISNUMBER($N20)"))),
                "format", Map.of("backgroundColorStyle", rgb(BADGE)))))));
        requests.add(format(id, 19, 24, 21, 24, number("CURRENCY", BRL)));
        requests.add(format(id, 19, 24, 21, 24, Map.of("horizontalAlignment", "RIGHT")));
        box(requests, id, separator, 24, 14, 24, f("IF(" + source + "F6=0,\"Nenhuma despesa para classificar neste período.\",\"\")"),
            10, false, MUTED);

        panel(requests, id, 26, 36, 1, 24);
        box(requests, id, separator, 26, 1, 24, f("IF(" + source + "F6=0,\"☷  ÚLTIMOS LANÇAMENTOS   ·   Nenhuma despesa neste período. Ajuste as datas ou escolha outra categoria.\",\"☷  ÚLTIMOS LANÇAMENTOS\")"), 14, true, WHITE);
        int[] boundaries = {1, 5, 13, 20, 24};
        String[] headers = {"Data", "Descrição", "Categoria", "Valor"};
        for (int row = 27; row < 36; row++) {
            requests.add(format(id, row, row + 1, 1, 24,
                Map.of("backgroundColor", row == 27 ? BORDER : row % 2 == 0 ? BG : PANEL)));
            for (int col = 0; col < 4; col++) {
                Object value = row == 27 ? headers[col] : present(source, String.valueOf((char) ('H' + col)), "H", row - 26);
                box(requests, id, separator, row, boundaries[col], boundaries[col + 1], value,
                    11, row == 27, row == 27 ? MUTED : WHITE);
            }
        }
        requests.add(format(id, 27, 36, 20, 24, Map.of("horizontalAlignment", "RIGHT")));
        requests.add(format(id, 28, 36, 1, 5, number("DATE", "dd/mm/yyyy")));
        requests.add(format(id, 28, 36, 20, 24, number("CURRENCY", BRL)));
        box(requests, id, separator, 37, 1, 24,
            "ⓘ  Somente despesas sincronizadas. Não representa saldo bancário ou receitas.", 10, false, MUTED);

        requests.addAll(visualLayout(id, separator));
        requests.addAll(formulas(sourceId, separator));
        return requests;
    }

    /** Applies the small visual and empty-state migration without rebuilding the user's dashboard. */
    static List<Map<String, Object>> upgradeRequests(int id, int sourceId, String sourceTitle, char separator,
                                                     Map<String, Integer> existingCharts) {
        var requests = new ArrayList<Map<String, Object>>();
        requests.addAll(formulas(sourceId, separator));
        String source = "'" + sourceTitle + "'!";
        requests.add(Map.of("unmergeCells", Map.of("range", range(id, 4, 5, 9, 13))));
        customPeriodInputs(requests, id, source, separator);
        String brlFormat = BRL.replace("\"", "\"\"");
        requests.add(Map.of("unmergeCells", Map.of("range", range(id, 16, 17, 9, 24))));
        requests.add(Map.of("mergeCells", Map.of("range", range(id, 16, 17, 9, 24), "mergeType", "MERGE_ALL")));
        requests.add(write(id, 16, 17, 1, 2, List.of(List.of(f("IF(" + source
            + "F6=0,\"Sem despesas por aqui. Tente outro filtro.\","
            + "\"Total  ·  \"&TEXT(" + source + "F5,\"" + brlFormat + "\"))"))), separator));
        requests.add(write(id, 16, 17, 9, 10, List.of(List.of(f("IF(" + source
            + "F6=0,\"Sem despesas neste período. Tente outras datas ou categorias.\",\"\")"))), separator));
        requests.add(write(id, 24, 25, 1, 2, List.of(List.of(f(source + "F11"))), separator));
        requests.add(write(id, 24, 25, 14, 15, List.of(List.of(f("IF(" + source
            + "F6=0,\"Nenhuma despesa para classificar neste período.\",\"\")"))), separator));
        requests.add(write(id, 26, 27, 1, 2, List.of(List.of(f("IF(" + source
            + "F6=0,\"☷  ÚLTIMOS LANÇAMENTOS   ·   Nenhuma despesa neste período. Ajuste as datas ou escolha outra categoria.\","
            + "\"☷  ÚLTIMOS LANÇAMENTOS\")"))), separator));

        // Sheets cells cannot have rounded corners; remove the sharp card outlines and rely on gutters.
        for (int i = 0; i < 6; i++) {
            int col = 1 + 4 * i;
            var backgroundLine = Map.of("style", "SOLID", "colorStyle", rgb(BG));
            requests.add(Map.of("updateBorders", Map.of("range", range(id, 6, 8, col, col + 3),
                "top", backgroundLine, "bottom", backgroundLine, "left", backgroundLine, "right", backgroundLine)));
        }
        requests.add(format(id, 16, 17, 9, 24, Map.of("backgroundColor", PANEL,
            "textFormat", text(10, false, MUTED), "verticalAlignment", "MIDDLE", "wrapStrategy", "CLIP",
            "padding", Map.of("left", 9, "right", 8, "top", 0, "bottom", 0))));
        var line = Map.of("style", "SOLID", "colorStyle", rgb(BORDER));
        for (int[] panel : new int[][] {{9, 17, 1, 8}, {9, 17, 9, 24}, {18, 25, 1, 12}, {18, 25, 13, 24}}) {
            requests.add(Map.of("updateBorders", Map.of("range", range(id, panel[0], panel[1], panel[2], panel[3]),
                "top", line, "bottom", line, "left", line, "right", line)));
        }
        Integer dailyChart = existingCharts.getOrDefault(CHART_DAILY,
            existingCharts.getOrDefault(CHART_DAILY.replace(".v3", ".v2"), existingCharts.get(CHART_DAILY.replace(".v3", ".v1"))));
        if (dailyChart != null) {
            requests.add(Map.of("updateEmbeddedObjectPosition", Map.of("objectId", dailyChart,
                "newPosition", Map.of("overlayPosition", Map.of("anchorCell", Map.of("sheetId", id,
                    "rowIndex", 10, "columnIndex", 9), "offsetXPixels", 3, "offsetYPixels", 2,
                    "widthPixels", 702, "heightPixels", 150)),
                "fields", "anchorCell,offsetXPixels,offsetYPixels,widthPixels,heightPixels")));
        }
        return requests;
    }

    private static List<Map<String, Object>> formulas(int id, char separator) {
        var requests = new ArrayList<Map<String, Object>>();
        requests.add(column(id, 5, separator,
            f("TODAY()"),
            f("IF(COUNT(A2:A),EOMONTH(MIN(A2:A),-1)+1,0)"),
            null,
            f("OR(Resumo!N4=\"\",Resumo!N4=\"" + ALL + "\")"),
            f("SUM(K2:K)"), f("COUNT(K2:K)"),
            f("IF(F6,ROUND(F5/F6,2),\"" + DASH + "\")"),
            f("IF(F6,MAX(K2:K),\"" + DASH + "\")"),
            f("""
              IF(F5>0,IF(LEN(P2)>21,LEFT(P2,20)&"…",P2)&"  "&TEXT(Q2/F5,"0%"),"—")"""),
            f("""
              IF(OR(NOT(G3),F2=0,G4<F2),"—",LET(previous,IFNA(SUM(FILTER(AH2:AH,AE2:AE>=G4,AE2:AE<=G5)),0),
              IF(previous>0,F5/previous-1,"—")))"""),
            f("""
              IF(NOT(G3),"Escolha um período válido para acompanhar as despesas",IF(OR(F2=0,F2>EOMONTH(G6,-1)),
              "Sem histórico de outros meses para comparar. Novos registros aparecerão aqui.",
              "Os meses sem lançamentos ficam em branco para facilitar a leitura."))""")));
        requests.add(column(id, 6, separator,
            f("""
              SWITCH(Resumo!J4,"Mês anterior",EOMONTH(F1,-2)+1,"Últimos 7 dias",F1-6,
              "Últimos 30 dias",F1-29,"Personalizado",IF(G7,Resumo!J5,EOMONTH(F1,-1)+1),EOMONTH(F1,-1)+1)"""),
            f("SWITCH(Resumo!J4,\"Mês anterior\",EOMONTH(F1,-1),\"Personalizado\",IF(G7,Resumo!L5,F1),F1)"),
            f("AND(ISNUMBER(G1),ISNUMBER(G2),G1>0,G1<=G2)"),
            f("IF(G3,EDATE(G1,-1),0)"),
            f("IF(G3,IF(AND(DAY(G1)=1,G2=EOMONTH(G2,0)),EOMONTH(G2,-1),EDATE(G2,-1)),0)"),
            f("IF(G3,MIN(G2,F1),F1)"),
            f("AND(ISNUMBER(Resumo!J5),ISNUMBER(Resumo!L5),Resumo!J5>0,Resumo!J5<=Resumo!L5)")));
        requests.add(column(id, 7, separator, DATA_HEADER,
            f("IF(G3,IFNA(FILTER(AE2:AH,AE2:AE<>\"\",AE2:AE>=G1,AE2:AE<=G2),\"\"),\"\")")));
        requests.add(column(id, 11, separator, DATA_HEADER,
            f("IF(F6,IFNA(SORTN(FILTER(H2:K,ISNUMBER(K2:K)),5,0,4,FALSE,1,FALSE),\"\"),\"\")")));
        requests.add(column(id, 15, separator, f("""
            IF(F6,QUERY(H2:K,"select Col3,sum(Col4) where Col1 is not null group by Col3 order by sum(Col4) desc, Col3 label Col3 'Categoria',sum(Col4) 'Total'",0),"")""")));
        var donut = new ArrayList<List<?>>();
        for (int row = 2; row <= 7; row++) {
            String amount = row == 7 ? "IF(COUNT(Q8:Q),SUM(Q7:Q),IF(ISNUMBER(Q7),Q7,\"\"))"
                : "IF(ISNUMBER(Q" + row + "),Q" + row + ",\"\")";
            String label = "IF(LEN(P" + row + ")>18,LEFT(P" + row + ",17)&\"…\",P" + row + ")";
            if (row == 7) label = "IF(COUNT(Q8:Q),\"Demais categorias\"," + label + ")";
            if (row == 2) {
                label = "IF(F6=0,\"Ainda sem despesas\"," + label + ")";
                amount = "IF(F6=0,0," + amount + ")";
            }
            String legend = row == 2
                ? "IF(F6=0,\"Ainda sem despesas\",IF(AND(F5>0,ISNUMBER(S" + row + "))," + label
                    + "&\"  \"&TEXT(S" + row + "/F5,\"0%\"),\"\"))"
                : "IF(AND(F5>0,ISNUMBER(S" + row + "))," + label
                    + "&\"  \"&TEXT(S" + row + "/F5,\"0%\"),\"\")";
            donut.add(List.of(f(legend), f(amount)));
        }
        requests.add(write(id, 1, 7, 17, 19, donut, separator));
        requests.add(write(id, 0, 2, 19, 21, List.of(List.of("Dia", "Acumulado"), List.of(
            f("""
              IF(G3,LET(span,G2-G1+1,points,MIN(366,span),MAP(SEQUENCE(points,1,0),LAMBDA(step,
              G1+ROUND(step*(span-1)/MAX(1,points-1),0)))),"")"""),
            f("""
              IF(G3,LET(points,MIN(366,G2-G1+1),MAP(T2:INDEX(T:T,points+1),LAMBDA(day,
              IF(F6,SUMIF(AA2:AA,"<="&day,AB2:AB),0)))),"")"""))), separator));
        requests.add(format(id, 1, MIN_DATA_ROWS, 19, 20, number("DATE", "dd/mm")));
        requests.add(format(id, 1, MIN_DATA_ROWS, 20, 21, number("CURRENCY", BRL)));

        var months = new ArrayList<List<?>>();
        months.add(List.of("Mês", "Histórico", "Mês atual"));
        String hasHistory = "COUNTIFS($AE$2:$AE,\">=\"&EOMONTH($G$6,-6)+1,$AE$2:$AE,\"<\"&EOMONTH($G$6,-1)+1)>0";
        for (int row = 2; row <= 7; row++) {
            String date = "EOMONTH($G$6," + (row - 8) + ")+1";
            String total = "IFNA(SUM(FILTER($AH$2:$AH,$AE$2:$AE>=month,$AE$2:$AE<=EOMONTH(month,0))),0)";
            String covered = "AND($G$3,$F$2>0,month>=$F$2)";
            if (row == 2) {
                months.add(List.of(f("IF($G$3,IF(" + hasHistory + ",TEXT(" + date + ",\"mmm/yy\"),\"Ainda sem histórico\"),\"\")"),
                    f("IF(AND($G$3,NOT(" + hasHistory + ")),0,LET(month," + date
                        + ",IF(AND(" + covered + ",month<EOMONTH($F$1,-1)+1)," + total + ",\"\")))"),
                    f("IF(" + hasHistory + ",LET(month," + date + ",IF(AND(" + covered
                        + ",month=EOMONTH($F$1,-1)+1)," + total + ",\"\")),\"\")")));
            } else {
                months.add(List.of(f("IF(AND($G$3," + hasHistory + "),TEXT(" + date + ",\"mmm/yy\"),\"\")"),
                    f("IF(" + hasHistory + ",LET(month," + date + ",IF(AND(" + covered + ",month<EOMONTH($F$1,-1)+1)," + total + ",\"\")),\"\")"),
                    f("IF(" + hasHistory + ",LET(month," + date + ",IF(AND(" + covered
                        + ",month=EOMONTH($F$1,-1)+1)," + total + ",\"\")),\"\")")));
            }
        }
        requests.add(write(id, 0, 7, 21, 24, months, separator));
        requests.add(format(id, 1, 7, 22, 24, number("CURRENCY", BRL)));
        requests.add(column(id, 26, separator, f("""
            IF(F6,QUERY(H2:K,"select Col1,sum(Col4) where Col1 is not null group by Col1 label Col1 'Dia',sum(Col4) 'Total'",0),"")""")));
        requests.add(write(id, 0, 3, 28, 30,
            List.of(List.of("charttype", "bar"), List.of("max", f("MAX(1,F8)")), List.of("color1", "#5EEAD4")), separator));
        requests.add(column(id, 30, separator, DATA_HEADER, f("""
            IFNA(FILTER(A2:D,A2:A<>"",((F4)+(C2:C=IF(LEFT(Resumo!N4,2)="› ",MID(Resumo!N4,3,999),Resumo!N4)))>0),"")""")));
        return requests;
    }

    static List<Map<String, Object>> visualLayout(int id, char separator) {
        var requests = new ArrayList<Map<String, Object>>();
        for (int col = 0; col < VIEW_COLUMNS; col++) {
            requests.add(size(id, "COLUMNS", col, col + 1, col % 4 == 0 ? 12 : 88));
        }
        requests.add(Map.of("updateBorders", Map.of("range", range(id, 3, 4, 9, 13),
            "right", Map.of("style", "SOLID_MEDIUM", "colorStyle", rgb(BORDER)))));
        var dates = range(id, 4, 5, 9, 12);
        var noBorder = Map.of("style", "NONE");
        requests.add(Map.of("updateBorders", Map.of("range", dates, "top", noBorder, "bottom", noBorder,
            "left", noBorder, "right", noBorder, "innerVertical", noBorder)));
        requests.add(format(id, 4, 5, 9, 12, Map.of("backgroundColorStyle", rgb(BG))));
        requests.add(Map.of("addConditionalFormatRule", Map.of("index", 0, "rule", Map.of(
            "ranges", List.of(dates), "booleanRule", Map.of(
                "condition", Map.of("type", "CUSTOM_FORMULA", "values", List.of(
                    Map.of("userEnteredValue", "=$J$4<>\"Personalizado\""))),
                "format", Map.of("textFormat", Map.of("foregroundColorStyle", rgb(BG))))))));
        requests.add(Map.of("addConditionalFormatRule", Map.of("index", 0, "rule", Map.of(
            "ranges", List.of(dates), "booleanRule", Map.of(
                "condition", Map.of("type", "CUSTOM_FORMULA", "values", List.of(
                    Map.of("userEnteredValue", "=$J$4=\"Personalizado\""))),
                "format", Map.of("backgroundColorStyle", rgb(PANEL)))))));
        requests.add(format(id, 19, 24, 17, 21, Map.of("padding",
            Map.of("top", 4, "bottom", 4, "left", 0, "right", 0))));
        String[] palette = {"5EEAD4", "EA4335", "FBBC04", "34A853", "FF6D01", "AB47BC"};
        for (int i = 0; i < palette.length; i++) {
            int row = 10 + i;
            requests.add(format(id, row, row + 1, 4, 5, Map.of("horizontalAlignment", "RIGHT",
                "textFormat", text(12, true, color(palette[i])))));
            requests.add(write(id, row, row + 1, 4, 5, List.of(List.of(
                f("IF(AND(LEN(F" + (row + 1) + ")>0,F" + (row + 1) + "<>\"Ainda sem despesas\"),\"■\",\"\")"))), separator));
        }
        return requests;
    }

    static List<Map<String, Object>> charts(int id, int source, Map<String, Integer> existing, boolean migrate) {
        var requests = new ArrayList<Map<String, Object>>();
        chart(requests, id, CHART_CATEGORY, 10, 1, 260, 152, existing, migrate,
            "pieChart", Map.of("legendPosition", "NO_LEGEND", "pieHole", 0.68,
                "domain", chartData(source, 1, 7, 17), "series", chartData(source, 1, 7, 18)));
        chart(requests, id, CHART_DAILY, 10, 9, 1092, 150, existing, migrate,
            "basicChart", basic("AREA", source, MIN_DATA_ROWS, 19, List.of(series(source, MIN_DATA_ROWS, 20, ACCENT))));
        chart(requests, id, CHART_MONTHLY, 19, 1, 808, 122, existing, migrate,
            "basicChart", basic("COLUMN", source, 7, 21, List.of(series(source, 7, 23, ACCENT), series(source, 7, 22, MUTED))));
        return requests;
    }

    private static Map<String, Object> chartData(int id, int start, int end, int col) {
        return Map.of("sourceRange", Map.of("sources", List.of(range(id, start, end, col, col + 1))));
    }

    private static Map<String, Object> series(int id, int end, int col, Map<String, Object> color) {
        return Map.of("series", chartData(id, 0, end, col), "targetAxis", "LEFT_AXIS", "color", color,
            "colorStyle", rgb(color));
    }

    private static Map<String, Object> basic(String type, int id, int end, int col, List<Map<String, Object>> series) {
        return Map.of("chartType", type, "legendPosition", "NO_LEGEND", "headerCount", 1,
            "axis", List.of(Map.of("position", "LEFT_AXIS", "viewWindowOptions", Map.of(
                "viewWindowMode", "EXPLICIT", "viewWindowMin", 0))),
            "domains", List.of(Map.of("domain", chartData(id, 0, end, col))), "series", series);
    }

    private static void chart(List<Map<String, Object>> requests, int id, String key,
                              int row, int col, int width, int height, Map<String, Integer> existing,
                              boolean migrate, String type, Map<String, Object> properties) {
        Integer previous = existing.getOrDefault(key, existing.getOrDefault(key.replace(".v3", ".v2"),
            existing.get(key.replace(".v3", ".v1"))));
        // Reused charts can retain their original alt text, even after updating the series and chart type.
        if (!migrate && previous != null) return;
        var position = Map.of("overlayPosition", Map.of("anchorCell", Map.of("sheetId", id, "rowIndex", row,
            "columnIndex", col), "offsetXPixels", 3, "offsetYPixels", 2, "widthPixels", width, "heightPixels", height));
        var spec = Map.of("altText", key, "fontName", FONT, "backgroundColorStyle", rgb(PANEL),
            "hiddenDimensionStrategy", "SHOW_ALL", type, properties);
        if (previous == null) {
            requests.add(Map.of("addChart", Map.of("chart", Map.of("spec", spec, "position", position,
                "border", Map.of("colorStyle", rgb(PANEL))))));
        } else {
            requests.add(Map.of("updateChartSpec", Map.of("chartId", previous, "spec", spec)));
            requests.add(Map.of("updateEmbeddedObjectPosition", Map.of("objectId", previous,
                "newPosition", position, "fields", "anchorCell,offsetXPixels,offsetYPixels,widthPixels,heightPixels")));
        }
    }

    private static Formula present(String source, String column, String numericColumn, int row) {
        return f("IF(ISNUMBER(" + source + numericColumn + row + ")," + source + column + row + ",\"\")");
    }

    private static Map<String, Object> column(int id, int col, char separator, Object... cells) {
        return write(id, 0, cells.length, col, col + 1,
            Arrays.stream(cells).map(value -> Arrays.asList(value)).toList(), separator);
    }

    private static void customPeriodInputs(List<Map<String, Object>> requests, int id, String source, char separator) {
        for (int col : new int[]{9, 11}) {
            var cell = range(id, 4, 5, col, col + 1);
            requests.add(format(id, 4, 5, col, col + 1, Map.of("backgroundColor", PANEL,
                "textFormat", text(10, true, WHITE), "horizontalAlignment", "CENTER",
                "numberFormat", Map.of("type", "DATE", "pattern", "dd/mm/yyyy"))));
            var outline = Map.of("style", "SOLID", "colorStyle", rgb(ACCENT));
            requests.add(Map.of("updateBorders", Map.of("range", cell, "top", outline,
                "bottom", outline, "left", outline, "right", outline)));
            String label = col == 9 ? "Data inicial" : "Data final";
            requests.add(Map.of("setDataValidation", Map.of("range", cell, "rule", Map.of(
                "condition", Map.of("type", "DATE_IS_VALID"), "strict", true, "showCustomUi", true,
                "inputMessage", label + " (dd/mm/aaaa)"))));
        }
        requests.add(write(id, 4, 5, 10, 11, List.of(List.of("até")), separator));
        requests.add(write(id, 4, 5, 1, 2, List.of(List.of(f("""
            IF(J4="Personalizado","Digite a data inicial em J5 e a final em L5","")"""))), separator));
        requests.add(write(id, 4, 5, 13, 14, List.of(List.of(f("""
            IF(AND(J4="Personalizado",NOT(%1$sG7)),
            IF(AND(ISNUMBER(J5),ISNUMBER(L5),J5>L5),"O início deve ser anterior ou igual ao fim. Exibindo o mês atual.",
            "Preencha as duas datas. Exibindo o mês atual."),
            TEXT(%1$sG1,"dd/mm/yyyy")&" a "&TEXT(%1$sG2,"dd/mm/yyyy"))""".formatted(source)))), separator));
    }

    private static void input(List<Map<String, Object>> requests, int id, char separator, int row, int col, int end,
                              Object value, String type, List<String> options) {
        box(requests, id, separator, row, col, end, value, 11, true, WHITE);
        requests.add(format(id, row, row + 1, col, end, Map.of("backgroundColor", PANEL)));
        requests.add(Map.of("setDataValidation", Map.of("range", range(id, row, row + 1, col, col + 1),
            "rule", Map.of("condition", Map.of("type", type,
                "values", options.stream().map(option -> Map.of("userEnteredValue", option)).toList()),
                "strict", true, "showCustomUi", true))));
    }

    private static void variationColor(List<Map<String, Object>> requests, int id, Map<String, Object> color,
                                       String comparison, char separator) {
        String value = localize("=AND(ISNUMBER($V$8),$V$8" + ("LESS".equals(comparison) ? "<" : ">") + "0)", separator);
        requests.add(Map.of("addConditionalFormatRule", Map.of("index", 0, "rule", Map.of(
            "ranges", List.of(range(id, 7, 8, 21, 24)), "booleanRule", Map.of(
                "condition", Map.of("type", "CUSTOM_FORMULA", "values", List.of(Map.of("userEnteredValue", value))),
                "format", Map.of("textFormat", Map.of("foregroundColorStyle", rgb(color))))))));
    }

    private static void box(List<Map<String, Object>> requests, int id, char separator, int row, int col, int end,
                            Object value, int font, boolean bold, Map<String, Object> foreground) {
        if (end > col + 1) {
            requests.add(Map.of("mergeCells", Map.of("range", range(id, row, row + 1, col, end), "mergeType", "MERGE_ALL")));
        }
        requests.add(format(id, row, row + 1, col, end, Map.of("textFormat", text(font, bold, foreground),
            "horizontalAlignment", "LEFT", "padding", Map.of("left", 9, "right", 8, "top", 0, "bottom", 0))));
        if (value != null) requests.add(write(id, row, row + 1, col, col + 1, List.of(List.of(value)), separator));
    }

    private static void panel(List<Map<String, Object>> requests, int id, int row, int endRow, int col, int endCol) {
        requests.add(format(id, row, endRow, col, endCol, Map.of("backgroundColor", PANEL)));
        var line = Map.of("style", "SOLID", "colorStyle", rgb(BORDER));
        requests.add(Map.of("updateBorders", Map.of("range", range(id, row, endRow, col, endCol),
            "top", line, "bottom", line, "left", line, "right", line)));
    }

    private static void softPanel(List<Map<String, Object>> requests, int id, int row, int endRow, int col, int endCol) {
        requests.add(format(id, row, endRow, col, endCol, Map.of("backgroundColor", PANEL)));
    }

    private static long serial(LocalDate date) {
        return date.toEpochDay() + 25569;
    }

    private static Formula f(String expression) {
        return new Formula("=" + expression.strip().replaceAll("\\R\\s*", " "));
    }

    private static String localize(String formula, char separator) {
        if (separator == ',') return formula;
        var localized = new StringBuilder(formula.length());
        boolean inString = false;
        for (char character : formula.toCharArray()) {
            if (character == '"') inString = !inString;
            localized.append(character == ',' && !inString ? separator : character);
        }
        return localized.toString();
    }

    static Map<String, Object> write(int id, int start, int end, int col, int colEnd,
                                             List<? extends List<?>> rows, char separator) {
        return Map.of("updateCells", Map.of("range", range(id, start, end, col, colEnd), "rows", rows.stream()
            .map(row -> Map.of("values", row.stream().map(value -> cell(value, separator)).toList())).toList(),
            "fields", "userEnteredValue"));
    }

    private static Map<String, Object> cell(Object value, char separator) {
        if (value == null) return Map.of();
        if (value instanceof Formula formula) return Map.of("userEnteredValue", Map.of("formulaValue", localize(formula.expression(), separator)));
        if (value instanceof Number) return Map.of("userEnteredValue", Map.of("numberValue", value));
        return Map.of("userEnteredValue", Map.of("stringValue", value.toString()));
    }

    private static Map<String, Object> range(int id, int start, int end, int col, int colEnd) {
        return Map.of("sheetId", id, "startRowIndex", start, "endRowIndex", end, "startColumnIndex", col, "endColumnIndex", colEnd);
    }

    private static Map<String, Object> dimension(int id, String dimension, int start, int end) {
        return Map.of("sheetId", id, "dimension", dimension, "startIndex", start, "endIndex", end);
    }

    private static Map<String, Object> format(int id, int start, int end, int col, int colEnd, Map<String, Object> style) {
        return Map.of("repeatCell", Map.of("range", range(id, start, end, col, colEnd),
            "cell", Map.of("userEnteredFormat", style), "fields", style.keySet().stream()
                .map(key -> "userEnteredFormat." + key).collect(Collectors.joining(","))));
    }

    private static Map<String, Object> size(int id, String dimension, int start, int end, int pixels) {
        return Map.of("updateDimensionProperties", Map.of("range", dimension(id, dimension, start, end),
            "properties", Map.of("pixelSize", pixels), "fields", "pixelSize"));
    }

    private static Map<String, Object> number(String type, String pattern) {
        return Map.of("numberFormat", Map.of("type", type, "pattern", pattern));
    }

    private static Map<String, Object> text(int size, boolean bold, Map<String, Object> color) {
        return Map.of("fontFamily", FONT, "fontSize", size, "bold", bold, "foregroundColorStyle", rgb(color));
    }

    private static Map<String, Object> rgb(Map<String, Object> color) {
        return Map.of("rgbColor", color);
    }

    private static Map<String, Object> color(String hex) {
        return Map.of("red", Integer.parseInt(hex.substring(0, 2), 16) / 255.0,
            "green", Integer.parseInt(hex.substring(2, 4), 16) / 255.0,
            "blue", Integer.parseInt(hex.substring(4, 6), 16) / 255.0);
    }
}
