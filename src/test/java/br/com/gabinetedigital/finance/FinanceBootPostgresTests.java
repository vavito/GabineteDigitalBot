package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.ai.*;
import br.com.gabinetedigital.expense.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="FINANCE_TEST_DB_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:15434/gabinete_finance_tests")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE,properties={
    "spring.config.import=optional:classpath:finance-test-no-env.properties",
    "spring.datasource.url=${FINANCE_TEST_DB_URL}","spring.datasource.username=postgres","spring.datasource.password=",
    "spring.datasource.driver-class-name=org.postgresql.Driver", "app.ai.provider=simulated","app.ai.api-key=",
    "app.attachments.enabled=false","app.attachments.transcription.enabled=false",
    "app.attachments.document-extraction.enabled=false","app.attachments.document-analysis.enabled=false",
    "app.google.oauth.enabled=false","app.google.tasks.enabled=false","app.google.spreadsheets.enabled=true",
    "app.calendar-activities.enabled=false","app.telegram.enabled=false","app.telegram.worker-enabled=false",
    "app.telegram.send-enabled=false","app.telegram.notifications-enabled=false","app.summary.enabled=false",
    "app.reminders.ai-tools-enabled=false"})
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class FinanceBootPostgresTests {
    @Autowired ExpenseService domain;
    @Autowired ExpenseRepository expenses;
    @Autowired ExpenseCategoryService categories;
    @Autowired ToolRegistry tools;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired org.flywaydb.core.Flyway flyway;

    @Test void realJpaDomainPersistsCanonicalCategoryAndKeepsRetriesIdempotent() {
        assertThat(flyway.getConfiguration().getCallbacks()).anyMatch(c->c instanceof br.com.gabinetedigital.config.FlywayHistoryRlsBootstrap);
        UUID category=UUID.randomUUID();String alias="Alias "+category;
        categories.create(category,"Categoria "+category,List.of(alias));
        UUID id=UUID.randomUUID();var request=new CreateExpense(id,null,new BigDecimal("12.34"),"BRL",LocalDate.of(2026,11,13),alias,"Teste isolado","Usuário");
        var saved=domain.create(request);
        assertThat(saved.categoryId).isEqualTo(category);assertThat(saved.category).isEqualTo("Categoria "+category);
        assertThat(expenses.findById(id).orElseThrow().categoryId).isEqualTo(category);
        categories.setActive(category,false);
        assertThat(domain.create(request).id).isEqualTo(id);
        assertThat(jdbc.queryForObject("select count(*) from expenses where id=?",Integer.class,id)).isEqualTo(1);
    }
    @Test void toolsExposeCategoriesAndSchemaAndUnknownCategoryProducesClarification() {
        var definitions=tools.definitions(123);
        assertThat(definitions).anyMatch(d->"listExpenseCategories".equals(d.get("name")));
        var catalog=tools.execute(UUID.randomUUID(),new LlmGateway.ToolCall("categories","listExpenseCategories","{\"cursor\":null,\"limit\":3}"),123);
        assertThat(catalog.success()).isTrue();assertThat(catalog.data()).isInstanceOf(ExpenseCategoryService.CategoryPage.class);
        var args=new LinkedHashMap<String,Object>();args.put("businessId",null);args.put("amount",new BigDecimal("12.00"));
        args.put("currency","BRL");args.put("occurredOn","2026-11-13");args.put("category","Desconhecida "+UUID.randomUUID());args.put("description","teste");args.put("payer","Usuário");
        var rejected=tools.execute(UUID.randomUUID(),new LlmGateway.ToolCall("expense","registerExpense",mapper.writeValueAsString(args)),123);
        assertThat(rejected.success()).isFalse();assertThat(rejected.message()).contains("Categoria desconhecida");
        assertThat(AssistantToolResultFormatter.format(List.of(rejected))).contains("Não registrei a despesa","Categoria desconhecida");
        jdbc.update("update finance_spreadsheet_config set status='NOT_CREATED',spreadsheet_id=null,spreadsheet_url=null,updated_at=now() where id=1");
        var schema=tools.execute(UUID.randomUUID(),new LlmGateway.ToolCall("schema","readFinancialSpreadsheet","{\"operation\":\"schema\",\"tab\":null,\"range\":null,\"cursor\":null,\"limit\":2,\"sampleRows\":0}"),123);
        assertThat(schema.success()).isTrue();assertThat(schema.data()).isInstanceOf(FinanceSpreadsheetSchemaService.Schema.class);
        var response=(FinanceSpreadsheetSchemaService.Schema)schema.data();
        assertThat(response.status()).isEqualTo("NOT_CREATED");assertThat(response.tabs()).isEmpty();
    }
}
