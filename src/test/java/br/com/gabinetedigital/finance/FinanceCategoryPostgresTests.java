package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.expense.*;
import br.com.gabinetedigital.business.BusinessRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="FINANCE_TEST_DB_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:15434/gabinete_finance_tests")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FinanceCategoryPostgresTests {
    AnnotationConfigApplicationContext context;JdbcTemplate jdbc;ExpenseCategoryService categories;
    UUID transport,food;
    @BeforeAll void initialize() {
        var ds=new DriverManagerDataSource(System.getenv("FINANCE_TEST_DB_URL"),"postgres","");
        Flyway.configure().dataSource(ds).callbacks(new br.com.gabinetedigital.config.FlywayHistoryRlsBootstrap()).load().migrate();
        context=new AnnotationConfigApplicationContext();context.registerBean(DataSource.class,()->ds);
        context.register(FinanceIntegrityPostgresTests.Services.class);context.refresh();
        jdbc=context.getBean(JdbcTemplate.class);categories=context.getBean(ExpenseCategoryService.class);
    }
    @AfterAll void close(){if(context!=null)context.close();}
    @BeforeEach void prepare() {
        jdbc.execute("truncate expenses,expense_categories,expense_category_aliases cascade");
        transport=UUID.randomUUID();food=UUID.randomUUID();
        categories.create(transport,"Transporte",List.of("Condução","Transporte público"));
        categories.create(food,"Alimentação",List.of("Comida"));
    }
    @Test void aliasesNormalizeCaseAccentsAndUnicodeWhitespace() {
        assertThat(categories.resolve("\u00a0  CONDUÇÃO \u00a0").id()).isEqualTo(transport);
        assertThat(categories.resolve("transporte   PÚBLICO").name()).isEqualTo("Transporte");
        assertThat(categories.resolve("alimentacao").id()).isEqualTo(food);
    }
    @Test void creationReusesNormalizedNameAndActiveAlias() {
        var created = categories.createOrResolve("  Estacionamento   Centro  ");
        var repeated = categories.createOrResolve("estacionamento centro");
        assertThat(created.created()).isTrue();
        assertThat(repeated.created()).isFalse();
        assertThat(repeated.category().id()).isEqualTo(created.category().id());
        assertThat(categories.createOrResolve("CONDUÇÃO").category().id()).isEqualTo(transport);
        assertThat(categories.listActive(null, 50).categories()).hasSize(3);
    }

    @Test void simultaneousCreationUsesOneCatalogEntry() throws Exception {
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var start = new java.util.concurrent.CyclicBarrier(2);
            var first = pool.submit(() -> { start.await(); return categories.createOrResolve("Estacionamento"); });
            var second = pool.submit(() -> { start.await(); return categories.createOrResolve(" estacionamento "); });
            var a = first.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var b = second.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(a.category().id()).isEqualTo(b.category().id());
            assertThat(a.created()).isNotEqualTo(b.created());
            assertThat(categories.listActive(null, 50).categories()).hasSize(3);
        }
    }

    @Test void creationRequestsClarificationForInactiveOrAmbiguousAlias() {
        categories.setActive(transport, false);
        assertThatThrownBy(() -> categories.createOrResolve("Condução")).isInstanceOfSatisfying(
            CategoryResolutionException.class, error -> assertThat(error.reason()).isEqualTo(CategoryResolutionException.Reason.INACTIVE));
        categories.addAlias(food, "Condução");
        assertThatThrownBy(() -> categories.createOrResolve("Condução")).isInstanceOfSatisfying(
            CategoryResolutionException.class, error -> assertThat(error.reason()).isEqualTo(CategoryResolutionException.Reason.AMBIGUOUS));
    }

    @Test void consentUsesStoredExpenseAndNoCancelsWithoutWrites() {
        UUID conversation = UUID.randomUUID();
        jdbc.update("insert into conversations(id, version, created_at, next_turn) values (?, 0, now(), 1)", conversation);
        var expenses = mock(ExpenseService.class);
        var confirmations = new ExpenseCategoryConfirmationService(jdbc, new tools.jackson.databind.ObjectMapper(), categories, expenses);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
            context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        var draft = request(UUID.randomUUID(), "Estacionamento");
        confirmations.propose(conversation, 1, draft);
        var otherUser = transaction.execute(status -> confirmations.respond(conversation, 2, UUID.randomUUID(), "sim"));
        assertThat(otherUser).isEmpty();
        var cancelled = transaction.execute(status -> confirmations.respond(conversation, 1, UUID.randomUUID(), "não"));
        assertThat(cancelled.orElseThrow().expense()).isNull();
        verifyNoInteractions(expenses);
        assertThatThrownBy(() -> categories.resolve("Estacionamento")).isInstanceOf(CategoryResolutionException.class);

        confirmations.propose(conversation, 1, draft);
        when(expenses.create(any())).thenAnswer(invocation -> {
            // Capture the call while leaving JPA writes to the standard service integration tests.
            var repo = mock(ExpenseRepository.class);
            when(repo.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
            return new ExpenseService(repo, mock(BusinessRepository.class), categories).create(invocation.getArgument(0));
        });
        var confirmed = transaction.execute(status -> confirmations.respond(conversation, 1, UUID.randomUUID(), "sim"));
        assertThat(confirmed.orElseThrow().expense().amount).isEqualByComparingTo(draft.amount());
        assertThat(confirmed.orElseThrow().expense().description).isEqualTo(draft.description());
        assertThat(confirmed.orElseThrow().expense().id).isEqualTo(draft.requestId());
        var secondConfirmation = transaction.execute(status -> confirmations.respond(conversation, 1, UUID.randomUUID(), "sim"));
        assertThat(secondConfirmation).isEmpty();
        verify(expenses, times(1)).create(any());
    }

    @Test void unknownCategoryDoesNotCreateCatalogOrExpense() {
        var repository=mock(ExpenseRepository.class);var domain=new ExpenseService(repository,mock(BusinessRepository.class),categories);
        when(repository.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(()->domain.create(request(UUID.randomUUID(),"Inexistente"))).isInstanceOf(CategoryResolutionException.class);
        verify(repository,never()).saveAndFlush(any());assertThat(categories.listActive(null,50).categories()).hasSize(2);
    }
    @Test void ambiguousAliasRequiresChoiceAndExplicitIdResolvesIt() {
        categories.addAlias(transport,"custo");categories.addAlias(food,"CÚSTO");
        assertThatThrownBy(()->categories.resolve("custo")).isInstanceOfSatisfying(CategoryResolutionException.class,
            e->assertThat(e.reason()).isEqualTo(CategoryResolutionException.Reason.AMBIGUOUS));
        assertThat(categories.resolve(food.toString()).id()).isEqualTo(food);
    }
    @Test void inactiveCategoryRejectsAliasAndIdAndDisappearsFromCatalog() {
        categories.setActive(transport,false);
        assertThatThrownBy(()->categories.resolve("Condução")).isInstanceOf(CategoryResolutionException.class);
        assertThatThrownBy(()->categories.resolve(transport.toString())).isInstanceOf(CategoryResolutionException.class);
        assertThat(categories.listActive(null,50).categories()).extracting(ExpenseCategoryService.Category::id).containsExactly(food);
    }
    @Test void domainStoresCanonicalIdentityInsteadOfCreatingTabsForAliases() {
        var repository=mock(ExpenseRepository.class);when(repository.findById(any())).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any())).thenAnswer(a->a.getArgument(0));
        var domain=new ExpenseService(repository,mock(BusinessRepository.class),categories);
        var saved=domain.create(request(UUID.randomUUID(),"Condução"));
        assertThat(saved.categoryId).isEqualTo(transport);assertThat(saved.category).isEqualTo("Transporte");
        assertThat(saved.categoryInputKey).isEqualTo("conducao");
        categories.setActive(transport,false);when(repository.findById(saved.id)).thenReturn(Optional.of(saved));
        assertThat(domain.create(request(saved.id,"CONDUÇÃO"))).isSameAs(saved);
        assertThatThrownBy(()->domain.create(request(saved.id,"Comida"))).isInstanceOf(IllegalStateException.class);
        verify(repository,times(1)).saveAndFlush(any());
    }
    @Test void catalogPaginationHasNoDuplicatesAndAliasPayloadIsBounded() {
        for(int i=0;i<9;i++)categories.create(UUID.randomUUID(),"Categoria "+i,List.of());
        for(int i=0;i<12;i++)categories.addAlias(transport,"Alias "+i);
        Set<UUID> seen=new HashSet<>();String cursor=null;
        do {var page=categories.listActive(cursor,3);for(var item:page.categories())assertThat(seen.add(item.id())).isTrue();cursor=page.nextCursor();}
        while(cursor!=null);
        assertThat(seen).hasSize(11);
        var category=categories.listActive(null,50).categories().stream().filter(c->c.id().equals(transport)).findFirst().orElseThrow();
        assertThat(category.aliases()).hasSize(5);assertThat(category.aliasesTruncated()).isTrue();
        assertThatThrownBy(()->categories.listActive("sql-like-cursor",3)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void newTablesKeepBackendOnlyRlsPolicies() {
        assertThat(jdbc.queryForObject("select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='public' and c.relname in ('expense_categories','expense_category_aliases','finance_spreadsheet_sync_operations') and c.relrowsecurity and c.relforcerowsecurity",Integer.class)).isEqualTo(3);
    }
    static CreateExpense request(UUID id,String category) {return new CreateExpense(id,null,new BigDecimal("20.00"),"BRL",LocalDate.of(2026,11,13),category,"Viagem","Usuário");}
}
