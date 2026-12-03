package br.com.gabinetedigital.finance;

import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="FINANCE_TEST_DB_URL",matches="jdbc:postgresql://127\\.0\\.0\\.1:15434/gabinete_finance_tests")
class FinanceSearchPostgresTests {
    JdbcTemplate jdbc; ExpenseSearchService search; ExpenseMetricsService metrics;
    LocalDate day=LocalDate.of(2026,11,13);
    @BeforeEach void setup(){
        var ds=new DriverManagerDataSource(System.getenv("FINANCE_TEST_DB_URL"),"postgres","");
        Flyway.configure().dataSource(ds).callbacks(new br.com.gabinetedigital.config.FlywayHistoryRlsBootstrap()).load().migrate();
        jdbc=new JdbcTemplate(ds);search=new ExpenseSearchService(jdbc);metrics=new ExpenseMetricsService(jdbc);
        jdbc.execute("truncate expenses cascade");
    }
    UUID add(String description,String created,boolean synced){
        UUID id=UUID.randomUUID();
        jdbc.update("insert into expenses(id,amount,currency,occurred_on,category,description,payer,created_at,sheet_synced_at) values(?,10.00,'BRL',?,'Transporte',?,'Teste',?::timestamptz,case when ? then now() else null end)",id,java.sql.Date.valueOf(day),description,created,synced);
        return id;
    }
    ExpenseQueryFilter filter(String description,ExpenseQueryFilter.SyncStatus sync){return new ExpenseQueryFilter(day,day,null,null,description,sync,null);}
    @Test void paginationHandlesTiesLegacyAndConcurrentNewerInsertion(){
        Set<UUID> expected=new HashSet<>();
        expected.add(add("a","2026-11-13T10:00:00Z",false));expected.add(add("b","2026-11-13T10:00:00Z",false));expected.add(add("legacy",null,false));
        var first=search.find(filter(null,null),null,1);var seen=new HashSet<UUID>();seen.add(first.expenses().getFirst().id());
        add("newer","2026-11-13T11:00:00Z",false);
        String cursor=first.nextCursor();while(cursor!=null){var page=search.find(filter(null,null),cursor,1);for(var e:page.expenses())assertThat(seen.add(e.id())).isTrue();cursor=page.nextCursor();}
        assertThat(seen).isEqualTo(expected);
    }
    @Test void literalDescriptionMetricsSyncAndEmptyAgree(){
        add("Gasolina 10%","2026-11-13T10:00:00Z",true);add("GASOLINA 10%","2026-11-13T11:00:00Z",false);add("Taxi",null,false);
        var page=search.find(filter("gasolina 10%",null),null,50);
        var totals=metrics.summarize(day,day,null,null,null,"gasolina 10%");
        assertThat(page.expenses()).hasSize(2);assertThat(totals.count()).isEqualTo(2);assertThat(totals.total()).isEqualByComparingTo("20.00");assertThat(totals.average()).isEqualByComparingTo("10.00");
        assertThat(search.find(filter(null,ExpenseQueryFilter.SyncStatus.SYNCED),null,50).expenses()).hasSize(1);
        assertThat(search.find(filter("missing",null),null,50).expenses()).isEmpty();assertThat(metrics.summarize(day,day,null,null,null,"missing").count()).isZero();
    }
    @Test void categoryBusinessUuidAndInclusiveDatesMatchMetrics(){
        UUID business=UUID.randomUUID(),category=UUID.randomUUID();
        jdbc.update("insert into businesses(id,name,normalized_name,financial_context) values(?,?,?,'BUSINESS')",business,business.toString(),business.toString());
        jdbc.update("insert into expense_categories(id,canonical_name,active,created_at,updated_at) values(?,?,false,now(),now())",category,category.toString());
        UUID id=add("fuel","2026-11-13T10:00:00Z",false);add("other",null,false);
        jdbc.update("update expenses set business_id=?,category_id=? where id=?",business,category,id);
        var filter=new ExpenseQueryFilter(day,day,business,category,"fuel",null,id);
        assertThat(search.find(filter,null,50).expenses()).extracting(ExpenseSearchService.ExpenseRecord::id).containsExactly(id);
        assertThat(metrics.summarize(day,day,business,category,"category","fuel").count()).isEqualTo(1);
        UUID old=add("old fuel",null,false);
        jdbc.update("update expenses set category_id=?, occurred_on=? where id=?",category,java.sql.Date.valueOf(day.minusYears(15)),old);
        var history=metrics.summarize(null,null,null,category,"category",null);
        assertThat(history.count()).isEqualTo(2);
        assertThat(history.total()).isEqualByComparingTo("20.00");
        assertThat(search.find(new ExpenseQueryFilter(day.plusDays(1),day.plusDays(1),null,null,null,null,null),null,50).expenses()).isEmpty();
    }
    @Test void latestUsesCreationNotOccurrenceAndRejectsChangedCursorFilters(){
        add("old",null,false);UUID latest=add("latest","2026-11-13T11:00:00Z",false);
        var page=search.find(filter(null,null),null,1);assertThat(page.expenses().getFirst().id()).isEqualTo(latest);
        assertThatThrownBy(()->search.find(filter("different",null),page.nextCursor(),1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ExpenseQueryFilter(day,day.minusDays(1),null,null,null,null,null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void dashboardIncludesHistoricalActiveSyncedExpensesInDateOrder() {
        add("visible","2026-11-13T10:00:00Z",true);
        add("not exported","2026-11-13T11:00:00Z",false);
        UUID deleted=add("deleted","2026-11-13T12:00:00Z",true);
        jdbc.update("update expenses set deleted_at=now() where id=?",deleted);
        UUID outside=add("outside","2026-11-13T13:00:00Z",true);
        jdbc.update("update expenses set occurred_on=? where id=?",java.sql.Date.valueOf(day.minusDays(1)),outside);
        var dashboard=metrics.dashboard();
        assertThat(dashboard.entries()).extracting(FinancialDashboard.Entry::description).containsExactly("visible", "outside");
        assertThat(dashboard.entries()).extracting(FinancialDashboard.Entry::date).containsExactly(day, day.minusDays(1));
        assertThat(dashboard.entries().getFirst().amount()).isEqualByComparingTo("10.00");
    }
}
