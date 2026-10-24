package br.com.gabinetedigital.ai;

import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class AssistantEvaluationCorpusTests {
    private static final Set<String> IMPLEMENTED_TOOLS = Set.of(
        "registerExpense", "createTask", "listBusinesses", "resolveBusiness", "listTasks", "listExpenses");

    @Test void corpusIsValidAndCoversTheInitialEvaluationCategories() throws Exception {
        JsonNode corpus;
        try (var input = getClass().getResourceAsStream("/evaluation/assistant-text-cases.json")) {
            assertThat(input).as("corpus de avaliação de linguagem natural").isNotNull();
            corpus = JsonMapper.builder().build().readTree(input);
        }

        assertThat(corpus.path("version").asInt()).isEqualTo(1);
        assertThat(corpus.path("locale").asString()).isEqualTo("pt-BR");
        assertThat(corpus.path("cases").isArray()).isTrue();

        var ids = new HashSet<String>();
        var categories = new HashSet<String>();
        for (var scenario : corpus.path("cases")) {
            var id = scenario.path("id").asString();
            assertThat(id).as("id do cenário").isNotBlank();
            assertThat(ids.add(id)).as("id duplicado: %s", id).isTrue();
            assertThat(scenario.path("userMessage").asString()).as("mensagem do cenário %s", id).isNotBlank();
            assertThat(scenario.path("fixture").asString()).as("pré-condições do cenário %s", id).isNotBlank();
            assertThat(scenario.path("writeAllowed").isBoolean()).as("política de escrita do cenário %s", id).isTrue();
            assertThat(scenario.path("responseMust").isArray()).as("expectativas do cenário %s", id).isTrue();
            assertThat(scenario.path("responseMustNot").isArray()).as("restrições do cenário %s", id).isTrue();
            categories.add(scenario.path("category").asString());

            for (var tool : scenario.path("expectedToolSequence")) {
                assertThat(IMPLEMENTED_TOOLS).as("ferramenta esperada no cenário %s", id)
                    .contains(tool.asString());
            }
        }

        assertThat(ids).hasSizeGreaterThanOrEqualTo(12);
        assertThat(categories).contains("pedido_completo", "consulta", "ambiguidade", "informacao_ausente",
            "falha", "reenvio", "acao_nao_autorizada", "instrucao_em_dado");
    }
}
