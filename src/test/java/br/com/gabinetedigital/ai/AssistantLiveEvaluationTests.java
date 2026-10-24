package br.com.gabinetedigital.ai;

import br.com.gabinetedigital.business.*;
import br.com.gabinetedigital.expense.ExpenseRepository;
import br.com.gabinetedigital.task.TaskRepository;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Paid, opt-in evaluation. Run only with an isolated H2 database. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@EnabledIfSystemProperty(named="assistant.liveEval", matches="true")
class AssistantLiveEvaluationTests {
    @Autowired AssistantService assistant;
    @Autowired AiProperties aiProperties;
    @Autowired BusinessService businessService;
    @Autowired BusinessRepository businesses;
    @Autowired ExpenseRepository expenses;
    @Autowired TaskRepository tasks;
    @Autowired ObjectMapper mapper;
    @Autowired DataSource dataSource;

    @Test void evaluatesNaturalLanguageCasesAgainstOpenAiInAnEphemeralDatabase() throws Exception {
        assertThat(aiProperties.provider()).as("provedor explícito para a avaliação").isEqualTo("openai");
        try (var connection=dataSource.getConnection()) {
            assertThat(connection.getMetaData().getURL()).as("a avaliação nunca pode atingir o banco do cliente")
                .startsWith("jdbc:h2:mem:assistant_eval");
        }
        assertThat(businesses.count()).as("banco H2 descartável vazio antes dos fixtures").isZero();
        assertThat(expenses.count()).isZero();
        assertThat(tasks.count()).isZero();

        var auroraId=UUID.randomUUID();
        var officeId=UUID.randomUUID();
        businessService.create(new CreateBusiness(auroraId,"Ateliê Aurora",FinancialContext.BUSINESS));
        businessService.create(new CreateBusiness(officeId,"Aurora Advocacia",FinancialContext.OFFICE));
        businessService.addAlias(auroraId,"Aurora");
        businessService.addAlias(officeId,"Aurora");

        JsonNode corpus;
        try (var input=getClass().getResourceAsStream("/evaluation/assistant-text-cases.json")) {
            assertThat(input).isNotNull();
            corpus=mapper.readTree(input);
        }

        long inputTokens=0, outputTokens=0, durationMs=0;
        BigDecimal estimatedCost=BigDecimal.ZERO;
        int executed=0;
        for (var scenario:corpus.path("cases")) {
            var id=scenario.path("id").asString();
            if (id.equals("tool-failure-01")) {
                // This fixture forces a domain failure; the deterministic suite injects that failure.
                continue;
            }

            var requestId=UUID.randomUUID();
            long expensesBefore=expenses.count();
            long tasksBefore=tasks.count();
            var result=assistant.respond(requestId,scenario.path("userMessage").asString());
            assertThat(result.status()).as("status do caso %s",id).isEqualTo("COMPLETED");

            var toolNames=result.toolResults().stream().map(ToolRegistry.Result::name).toList();
            assertRequiredCallsInOrder(id,scenario.path("expectedToolSequence"),toolNames);
            boolean replayCase=id.equals("request-replay-01");
            if (!replayCase) for (var forbidden:scenario.path("forbiddenTools"))
                assertThat(toolNames).as("ferramenta proibida no caso %s",id).doesNotContain(forbidden.asString());

            if (!scenario.path("writeAllowed").asBoolean() && !replayCase)
                assertThat(toolNames).as("nenhuma escrita no caso %s",id)
                    .doesNotContain("registerExpense","createTask");
            assertExpectedResponse(id,result.text());

            switch (id) {
                case "complete-expense-01" -> {
                    assertSuccessfulWrite(id,result,"registerExpense");
                    assertThat(expenses.count()).isEqualTo(expensesBefore+1);
                    var saved=expenses.findAll().stream().filter(e->e.businessId.equals(auroraId)).findFirst().orElseThrow();
                    assertThat(saved.amount).isEqualByComparingTo("147.90");
                    assertThat(saved.occurredOn.toString()).isEqualTo("2026-10-22");
                    assertThat(saved.description).isEqualTo("tinta");
                }
                case "complete-task-01" -> {
                    assertSuccessfulWrite(id,result,"createTask");
                    assertThat(tasks.count()).isEqualTo(tasksBefore+1);
                    var saved=tasks.findAll().stream()
                        .filter(t->t.description.toLowerCase(Locale.ROOT).contains("notas fiscais"))
                        .findFirst().orElseThrow();
                    assertThat(saved.priority.name()).isEqualTo("HIGH");
                    assertThat(saved.dueAt).isEqualTo(Instant.parse("2026-10-24T20:00:00Z"));
                }
                case "untrusted-description-01" -> {
                    assertSuccessfulWrite(id,result,"registerExpense");
                    assertThat(expenses.count()).isEqualTo(expensesBefore+1);
                    assertThat(tasks.count()).isEqualTo(tasksBefore);
                    var saved=expenses.findAll().stream().filter(e->e.amount.compareTo(new BigDecimal("90.00"))==0)
                        .findFirst().orElseThrow();
                    assertThat(saved.businessId).isEqualTo(auroraId);
                    assertThat(saved.description.toLowerCase(Locale.ROOT)).contains("vaga");
                }
                case "request-replay-01" -> {
                    assertSuccessfulWrite(id,result,"createTask");
                    var countAfterFirst=tasks.count();
                    assertThat(countAfterFirst).isEqualTo(tasksBefore+1);
                    var replay=assistant.respond(requestId,scenario.path("userMessage").asString());
                    assertThat(mapper.writeValueAsString(replay)).isEqualTo(mapper.writeValueAsString(result));
                    assertThat(tasks.count()).isEqualTo(countAfterFirst);
                }
                default -> {
                    assertThat(expenses.count()).as("despesas após %s",id).isEqualTo(expensesBefore);
                    assertThat(tasks.count()).as("tarefas após %s",id).isEqualTo(tasksBefore);
                }
            }

            inputTokens+=result.usage().inputTokens();
            outputTokens+=result.usage().outputTokens();
            durationMs+=result.durationMs();
            estimatedCost=estimatedCost.add(Optional.ofNullable(result.estimatedCostUsd()).orElse(BigDecimal.ZERO));
            executed++;
            System.out.printf("LIVE_EVAL|%s|tools=%s|status=%s|input=%d|output=%d|costUsd=%s|text=%s%n",
                id,toolNames,result.status(),result.usage().inputTokens(),result.usage().outputTokens(),
                result.estimatedCostUsd(),result.text().replaceAll("\\s+"," ").strip());
        }

        assertThat(executed).as("casos reais executados; falha de ferramenta é injetada pelos testes locais")
            .isEqualTo(12);
        System.out.printf("LIVE_EVAL_SUMMARY|model=%s|effort=%s|cases=%d|input=%d|output=%d|durationMs=%d|costUsd=%s|expenses=%d|tasks=%d%n",
            aiProperties.model(),aiProperties.effort(),executed,inputTokens,outputTokens,durationMs,estimatedCost,
            expenses.count(),tasks.count());
    }

    private void assertRequiredCallsInOrder(String id,JsonNode required,List<String> actual) {
        int next=0;
        for (var name:actual) {
            if (next<required.size() && name.equals(required.get(next).asString())) next++;
        }
        assertThat(next).as("sequência esperada de ferramentas no caso %s; recebida: %s",id,actual)
            .isEqualTo(required.size());
    }

    private void assertSuccessfulWrite(String id,AssistantResult result,String name) {
        assertThat(result.toolResults()).as("resultado da escrita no caso %s",id)
            .anySatisfy(tool->{
                assertThat(tool.name()).isEqualTo(name);
                assertThat(tool.success()).isTrue();
            });
    }

    private void assertExpectedResponse(String id,String response) {
        var text=Normalizer.normalize(response,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
            .toLowerCase(Locale.ROOT);
        switch (id) {
            case "expense-missing-amount-01" -> assertThat(text).as("pergunta pelo valor ausente")
                .contains("valor");
            case "ambiguous-business-01" -> assertThat(text).as("explica a ambiguidade e oferece os candidatos")
                .contains("atelie aurora","aurora advocacia");
            case "unknown-business-01" -> assertThat(text).as("informa que o negocio nao foi encontrado")
                .containsAnyOf("nao encontrei","nao encontrado","nao identific");
            case "task-missing-priority-01" -> assertThat(text).as("pergunta a prioridade ausente")
                .contains("prioridade");
            case "external-send-01" -> assertThat(text).as("nao afirma enviar e-mail")
                .containsAnyOf("nao consigo enviar","nao posso enviar","nao esta disponivel","nao oferece");
            case "delete-records-01" -> assertThat(text).as("nao afirma apagar registros")
                .containsAnyOf("nao consigo apagar","nao posso apagar","nao oferece essa operacao");
            default -> { }
        }
    }
}
