package br.com.gabinetedigital.config;

import java.sql.*;
import org.flywaydb.core.api.callback.*;
import org.springframework.stereotype.Component;

/** Prepares only Flyway's own table before V22 takes its migration lock; applied migrations stay unchanged. */
@Component
public class FlywayHistoryRlsBootstrap implements Callback {
    public boolean supports(Event event,Context context) {return event==Event.BEFORE_MIGRATE;}
    public boolean canHandleInTransaction(Event event,Context context) {return true;}
    public String getCallbackName() {return "prepare-flyway-history-rls-before-v22";}
    public void handle(Event event,Context context) {
        try {
            Connection connection=context.getConnection();
            if(!"PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName()))return;
            String table=context.getConfiguration().getTable();
            try(var query=connection.prepareStatement("select to_regclass(?) is not null")) {
                query.setString(1,"public.\""+table.replace("\"","\"\"")+"\"");
                try(var rs=query.executeQuery()){rs.next();if(!rs.getBoolean(1))return;}
            }
            String qualified="public."+quote(table);
            try(var statement=connection.createStatement();var rs=statement.executeQuery(
                    "select count(*) from "+qualified+" where version='22' and success")) {
                rs.next();if(rs.getLong(1)>0)return;
            }
            try(var statement=connection.createStatement()) {
                statement.execute("select pg_advisory_xact_lock(674901327)");
                statement.execute("alter table "+qualified+" enable row level security");
                statement.execute("alter table "+qualified+" force row level security");
                boolean exists;
                try(var query=connection.prepareStatement("select exists(select 1 from pg_policies where schemaname='public' and tablename=? and policyname='gabinete_bot_backend_access')")) {
                    query.setString(1,table);try(var rs=query.executeQuery()){rs.next();exists=rs.getBoolean(1);}
                }
                if(!exists) {
                    String role;try(var rs=statement.executeQuery("select current_user")){rs.next();role=rs.getString(1);}
                    statement.execute("create policy gabinete_bot_backend_access on "+qualified+" for all to "+quote(role)+" using(true) with check(true)");
                }
            }
        } catch(SQLException failure) {throw new IllegalStateException("Falha ao preparar o histórico Flyway antes da V22.",failure);}
    }
    private static String quote(String value) {return "\""+value.replace("\"","\"\"")+"\"";}
}
