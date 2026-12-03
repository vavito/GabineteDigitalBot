package br.com.gabinetedigital.summary;

import br.com.gabinetedigital.telegram.ProjurisDevQuery;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "PROJURIS_SUMMARY_ENABLED", havingValue = "true")
public class ProjurisSummarySource implements SummarySource {
    private final ObjectMapper mapper;

    public ProjurisSummarySource(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public SummarySourceId sourceId() {
        return SummarySourceId.LEGAL_DEADLINES;
    }

    @Override
    public SummarySourceResult read(SummaryRequest request) {
        var day = request.date().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        var items = new LinkedHashMap<String, SummaryItem>();
        for (var task : ProjurisDevQuery.readDaily(mapper, request.date())) {
            var id = task.path("id").asString("");
            if (!id.matches("[0-9]{1,18}")) continue;
            var dates = new ArrayList<String>();
            var planned = task.path("prevista").asString("");
            var fatal = task.path("fatal").asString("");
            if (planned.startsWith(day)) dates.add("Prevista: " + planned);
            if (fatal.startsWith(day)) dates.add("Fatal: " + fatal);
            String detail = "Status: " + task.path("situacao").asString("Pendente")
                + (dates.isEmpty() ? "" : " | " + String.join(" | ", dates))
                + " | Processo: " + task.path("vinculo").asString("Não informado")
                + " | Cliente: " + task.path("cliente").asString("Não informado");
            items.putIfAbsent(id, new SummaryItem(id, task.path("tipo").asString("Tarefa"), detail, null));
        }
        return SummarySourceResult.available(sourceId(), new ArrayList<>(items.values()), "", false);
    }
}
