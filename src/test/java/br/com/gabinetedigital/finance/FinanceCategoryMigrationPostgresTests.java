package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.config.FlywayHistoryRlsBootstrap;
import br.com.gabinetedigital.expense.*;
import db.migration.V33__standard_expense_categories;
import db.migration.V34__deactivate_legacy_expense_defaults;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="FINANCE_TEST_DB_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:15434/gabinete_finance_tests")
class FinanceCategoryMigrationPostgresTests {
    static final String URL="jdbc:postgresql://127.0.0.1:15434/gabinete_finance_legacy_tests";
    static final List<String> STANDARD=V33__standard_expense_categories.STANDARD_CATEGORIES;
    DriverManagerDataSource ds;JdbcTemplate jdbc;
    @BeforeEach void emptyIsolatedDatabase() {
        var admin=new JdbcTemplate(new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:15434/postgres","postgres",""));
        admin.execute("drop database if exists gabinete_finance_legacy_tests with(force)");
        admin.execute("create database gabinete_finance_legacy_tests");
        ds=new DriverManagerDataSource(URL,"postgres","");jdbc=new JdbcTemplate(ds);
    }
    Flyway migration(String target) {
        return Flyway.configure().dataSource(ds).callbacks(new FlywayHistoryRlsBootstrap()).target(target).load();
    }
    @Test void historicalLabelsAndExportsArePreservedWithoutMergingNormalizedCollisions() {
        migration("27").migrate();
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        for(var entry:Map.of(first,"Transporte",second,"transporte").entrySet())
            jdbc.update("insert into expenses(id,amount,currency,occurred_on,category,description,payer,sheet_tab_name,sheet_synced_at) values(?,10,'BRL',date '2026-11-13',?,'histórico','usuário',?,now())",entry.getKey(),entry.getValue(),entry.getValue());
        assertThatThrownBy(()->migration("latest").migrate())
            .hasMessageContaining("Categoria padrão 'Transporte'")
            .hasMessageContaining("conflita com nomes/aliases");
        // The ambiguous alias blocks V33 before it inserts any defaults or merges legacy identities.
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from expense_categories where canonical_name='Mercado'",Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from expenses where category_id is not null and sheet_synced_at is not null and category=sheet_tab_name",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(distinct category_id) from expenses",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForList("select category from expenses order by category",String.class)).containsExactlyInAnyOrder("Transporte","transporte");
        assertThatThrownBy(()->new ExpenseCategoryService(jdbc).resolve("TRANSPORTE")).isInstanceOfSatisfying(CategoryResolutionException.class,e->assertThat(e.reason()).isEqualTo(CategoryResolutionException.Reason.AMBIGUOUS));
        assertThat(migration("32").validateWithResult().validationSuccessful).isTrue();
    }
    @Test void emptyDatabaseReceivesDocumentedInitialCatalogAndAllMigrationsValidate() {
        migration("latest").migrate();
        var catalog=new ExpenseCategoryService(jdbc).listActive(null,50);
        assertThat(catalog.categories()).extracting(ExpenseCategoryService.Category::name).containsAll(STANDARD);
        for(String name:STANDARD) {
            String key=ExpenseCategoryService.normalize(name);
            assertThat(jdbc.queryForObject("select count(*) from expense_category_aliases where normalized_alias=?",Integer.class,key))
                .as("alias único da categoria padrão %s",name).isEqualTo(1);
            assertThat(new ExpenseCategoryService(jdbc).resolve(name).active()).isTrue();
        }
        // V34 keeps the legacy rows for history but removes them from the active user catalog.
        assertThat(catalog.categories()).extracting(ExpenseCategoryService.Category::name)
            .containsExactlyInAnyOrderElementsOf(STANDARD);
        assertThat(jdbc.queryForList("select canonical_name from expense_categories where active=false",String.class))
            .containsExactlyInAnyOrderElementsOf(V34__deactivate_legacy_expense_defaults.LEGACY_DEFAULTS);
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(14);
        assertThat(jdbc.queryForObject("select max(version::int) from flyway_schema_history",Integer.class)).isEqualTo(34);
        assertThat(migration("latest").validateWithResult().validationSuccessful).isTrue();
    }

    @Test void v34PreservesLegacyExpenseHistoryAndUserCreatedCategoriesWhileHidingLegacyDefaults() {
        migration("33").migrate();
        UUID legacyId=jdbc.queryForObject("select id from expense_categories where canonical_name='Outros'",UUID.class);
        UUID expenseId=UUID.randomUUID();
        jdbc.update("""
            insert into expenses(id,amount,currency,occurred_on,category,category_id,category_input_key,description,payer)
            values(?,37.50,'BRL',date '2026-11-28','Outros',?,'outros','Registro histórico','Você')
            """,expenseId,legacyId);
        var categories=new ExpenseCategoryService(jdbc);
        UUID customId=UUID.randomUUID();
        categories.create(customId,"Categoria própria",List.of("Meu apelido"));

        migration("latest").migrate();

        assertThat(new ExpenseCategoryService(jdbc).listActive(null,50).categories())
            .extracting(ExpenseCategoryService.Category::name)
            .containsExactlyInAnyOrderElementsOf(concat(STANDARD,"Categoria própria"));
        assertThat(jdbc.queryForObject("select active from expense_categories where id=?",Boolean.class,legacyId)).isFalse();
        assertThat(jdbc.queryForObject("select category_id from expenses where id=?",UUID.class,expenseId)).isEqualTo(legacyId);
        assertThat(jdbc.queryForObject("select amount from expenses where id=?",java.math.BigDecimal.class,expenseId))
            .isEqualByComparingTo("37.50");
        assertThat(new ExpenseCategoryService(jdbc).resolve("Meu apelido").id()).isEqualTo(customId);
        assertThatThrownBy(()->new ExpenseCategoryService(jdbc).resolve("Outros"))
            .isInstanceOfSatisfying(CategoryResolutionException.class,e->assertThat(e.reason())
                .isEqualTo(CategoryResolutionException.Reason.INACTIVE));
    }

    private static List<String> concat(List<String> names,String extra) {
        var result=new ArrayList<>(names);result.add(extra);return result;
    }

    @Test void standardSeedIsRepeatableReusesIdsAndPreservesUserCategoriesAndExpenseLinks() throws Exception {
        migration("32").migrate();
        UUID foodId=new ExpenseCategoryService(jdbc).resolve("Alimentação").id();
        UUID customId=UUID.randomUUID();
        new ExpenseCategoryService(jdbc).create(customId,"Mercado",List.of("Feira do usuário"));
        UUID expenseId=UUID.randomUUID();
        jdbc.update("""
            insert into expenses(id,amount,currency,occurred_on,category,category_id,category_input_key,description,payer)
            values(?,18,'BRL',date '2026-11-28','Mercado',?,'mercado','Lançamento preservado','Você')
            """,expenseId,customId);

        try(var connection=ds.getConnection()) { V33__standard_expense_categories.seedStandardCategories(connection); }
        int afterFirstRun=jdbc.queryForObject("select count(*) from expense_categories",Integer.class);
        try(var connection=ds.getConnection()) { V33__standard_expense_categories.seedStandardCategories(connection); }

        assertThat(jdbc.queryForObject("select count(*) from expense_categories where canonical_name='Mercado'",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select id from expense_categories where canonical_name='Mercado'",UUID.class)).isEqualTo(customId);
        assertThat(jdbc.queryForObject("select id from expense_categories where canonical_name='Alimentação'",UUID.class)).isEqualTo(foodId);
        assertThat(jdbc.queryForObject("select category_id from expenses where id=?",UUID.class,expenseId)).isEqualTo(customId);
        assertThat(jdbc.queryForObject("select count(*) from expenses where id=?",Integer.class,expenseId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(afterFirstRun);
    }

    @Test void standardSeedStopsBeforeMutationOnInactiveOrAmbiguousNamesAndAliases() throws Exception {
        migration("32").migrate();
        var categories=new ExpenseCategoryService(jdbc);
        UUID inactive=UUID.randomUUID();categories.create(inactive,"Veículo",List.of());categories.setActive(inactive,false);
        int categoryCount=jdbc.queryForObject("select count(*) from expense_categories",Integer.class);
        try(var connection=ds.getConnection()) {
            assertThatThrownBy(()->V33__standard_expense_categories.seedStandardCategories(connection))
                .isInstanceOf(java.sql.SQLException.class).hasMessageContaining("inativa").hasMessageContaining("Veículo");
        }
        assertThat(jdbc.queryForObject("select active from expense_categories where id=?",Boolean.class,inactive)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(categoryCount);

        jdbc.update("delete from expense_category_aliases where category_id=?",inactive);
        jdbc.update("delete from expense_categories where id=?",inactive);
        UUID first=UUID.randomUUID(),second=UUID.randomUUID();
        categories.create(first,"Oficina",List.of("Veículo"));
        categories.create(second,"Auto",List.of("Veículo"));
        categoryCount=jdbc.queryForObject("select count(*) from expense_categories",Integer.class);
        try(var connection=ds.getConnection()) {
            assertThatThrownBy(()->V33__standard_expense_categories.seedStandardCategories(connection))
                .isInstanceOf(java.sql.SQLException.class).hasMessageContaining("Veículo").hasMessageContaining("conflita");
        }
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(categoryCount);
        assertThat(jdbc.queryForObject("select count(*) from expense_categories where canonical_name='Mercado'",Integer.class)).isZero();
    }
    @Test void migrationRevokesUntrustedGrantsAndRlsStillProtectsAgainstLaterMisgrant() throws Exception {
        migration("28").migrate();
        jdbc.execute("do $$ begin if not exists(select 1 from pg_roles where rolname='anon') then create role anon; end if; end $$");
        jdbc.execute("grant usage on schema public to anon");
        jdbc.execute("grant select on expense_categories to anon");
        migration("latest").migrate();
        assertThat(jdbc.queryForObject("select has_table_privilege('anon','expense_categories','select')",Boolean.class)).isFalse();
        jdbc.execute("grant select on expense_categories to anon");
        try(var connection=ds.getConnection();var statement=connection.createStatement()) {
            statement.execute("set role anon");
            try(var rows=statement.executeQuery("select count(*) from expense_categories")){rows.next();assertThat(rows.getInt(1)).isZero();}
        }
        assertThat(jdbc.queryForObject("select count(*) from expense_categories",Integer.class)).isEqualTo(14);
    }
}

