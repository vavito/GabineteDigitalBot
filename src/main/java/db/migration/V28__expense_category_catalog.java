package db.migration;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import org.flywaydb.core.api.migration.*;

/** Exact legacy labels keep separate identities, even when their normalized aliases collide. */
public class V28__expense_category_catalog extends BaseJavaMigration {
    @Override public Integer getChecksum() {return 2026111301;}
    @Override public void migrate(Context context) throws Exception {
        var connection=context.getConnection();
        try(var statement=connection.createStatement()) {
            statement.execute("""
                create table expense_categories (
                    id uuid primary key, canonical_name varchar(80) not null unique,
                    active boolean not null, created_at timestamp with time zone not null,
                    updated_at timestamp with time zone not null)
                """);
            statement.execute("""
                create table expense_category_aliases (
                    category_id uuid not null references expense_categories(id), alias varchar(80) not null,
                    normalized_alias varchar(160) not null, primary key(category_id,normalized_alias))
                """);
            statement.execute("create index expense_category_alias_lookup on expense_category_aliases(normalized_alias)");
            statement.execute("alter table expenses add column category_id uuid references expense_categories(id)");
            statement.execute("alter table expenses add column category_input_key varchar(160)");
        }
        List<String> labels=new ArrayList<>();
        try(var statement=connection.createStatement();var rows=statement.executeQuery("select distinct category from expenses order by category")) {
            while(rows.next())labels.add(rows.getString(1));
        }
        if(labels.isEmpty()) labels.addAll(List.of("Alimentação","Transporte","Moradia","Saúde","Educação","Lazer","Trabalho","Serviços","Impostos","Outros"));
        for(String label:labels) {
            UUID id=UUID.nameUUIDFromBytes(("expense-category-v1:"+label).getBytes(StandardCharsets.UTF_8));
            String key=Normalizer.normalize(label,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
                .replaceAll("(?U)\\s+"," ").strip().toLowerCase(Locale.ROOT);
            try(var insert=connection.prepareStatement("insert into expense_categories(id,canonical_name,active,created_at,updated_at) values(?,?,?,current_timestamp,current_timestamp)")) {
                insert.setObject(1,id);insert.setString(2,label);insert.setBoolean(3,!key.isBlank());insert.executeUpdate();
            }
            if(!key.isBlank())try(var alias=connection.prepareStatement("insert into expense_category_aliases(category_id,alias,normalized_alias) values(?,?,?)")) {
                alias.setObject(1,id);alias.setString(2,label);alias.setString(3,key);alias.executeUpdate();
            }
            try(var update=connection.prepareStatement("update expenses set category_id=?, category_input_key=? where category=?")) {
                update.setObject(1,id);update.setString(2,key);update.setString(3,label);update.executeUpdate();
            }
        }
    }
}
