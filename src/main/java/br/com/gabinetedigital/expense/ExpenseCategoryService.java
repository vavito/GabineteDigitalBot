package br.com.gabinetedigital.expense;

import java.text.Normalizer;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ExpenseCategoryService {
    private final JdbcTemplate jdbc;
    public ExpenseCategoryService(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Category(UUID id,String name,boolean active,List<String> aliases,boolean aliasesTruncated) {}
    public record CategoryPage(List<Category> categories,boolean hasMore,String nextCursor,int limit) {}

    public static String normalize(String value) {
        if(value==null)return "";
        return Normalizer.normalize(value,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
            .replaceAll("(?U)\\s+"," ").strip().toLowerCase(Locale.ROOT);
    }
    @Transactional(readOnly=true)
    public Category resolve(String input) {
        if(input!=null && input.strip().matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            return resolveId(UUID.fromString(input.strip()));
        String key=normalize(input);
        if(key.isBlank() || key.length()>160)throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"Informe uma categoria do catálogo ativo.");
        var matches=jdbc.query("""
            select c.id,c.canonical_name,c.active from expense_categories c
            join expense_category_aliases a on a.category_id=c.id
            where a.normalized_alias=? and c.active=true order by c.canonical_name,c.id limit 6
            """,(rs,row)->new Category(rs.getObject("id",UUID.class),rs.getString("canonical_name"),rs.getBoolean("active"),List.of(),false),key);
        if(matches.size()>1)throw new CategoryResolutionException(CategoryResolutionException.Reason.AMBIGUOUS,
            "Encontrei mais de uma categoria compatível: "+String.join(", ",matches.stream().limit(5).map(Category::name).toList())+". Qual delas você quer usar?");
        if(matches.isEmpty()) {
            Integer inactive=jdbc.queryForObject("select count(*) from expense_category_aliases a join expense_categories c on c.id=a.category_id where a.normalized_alias=? and c.active=false",Integer.class,key);
            if(inactive!=null && inactive>0)throw new CategoryResolutionException(CategoryResolutionException.Reason.INACTIVE,"Esta categoria está inativa. Escolha uma categoria ativa do catálogo.");
            throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"Categoria desconhecida. Escolha uma das categorias ativas do catálogo; nenhuma categoria foi criada.");
        }
        return matches.getFirst();
    }
    /** Search accepts aliases for filtering historical records, including inactive categories. */
    @Transactional(readOnly=true)
    public Category resolveForFilter(String input) {
        if(input!=null && input.strip().matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            UUID id=UUID.fromString(input.strip());
            var byId=jdbc.query("select id,canonical_name,active from expense_categories where id=?",
                (rs,row)->new Category(rs.getObject("id",UUID.class),rs.getString("canonical_name"),rs.getBoolean("active"),List.of(),false),id);
            if(byId.isEmpty())throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"A categoria informada não foi encontrada no catálogo.");
            return byId.getFirst();
        }
        String key=normalize(input);
        if(key.isBlank() || key.length()>160)throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"Informe uma categoria do catálogo para filtrar.");
        var matches=jdbc.query("""
            select distinct c.id,c.canonical_name,c.active from expense_categories c
            join expense_category_aliases a on a.category_id=c.id
            where a.normalized_alias=? order by c.canonical_name,c.id limit 6
            """,(rs,row)->new Category(rs.getObject("id",UUID.class),rs.getString("canonical_name"),rs.getBoolean("active"),List.of(),false),key);
        if(matches.size()>1)throw new CategoryResolutionException(CategoryResolutionException.Reason.AMBIGUOUS,
            "A categoria corresponde a mais de uma opção: "+String.join(", ",matches.stream().limit(5).map(Category::name).toList())+". Informe o ID da categoria desejada.");
        if(matches.isEmpty())throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"A categoria não foi encontrada no catálogo.");
        return matches.getFirst();
    }
    @Transactional(readOnly=true)
    public Category resolveId(UUID id) {
        var rows=jdbc.query("select id,canonical_name,active from expense_categories where id=? and active=true",
            (rs,row)->new Category(rs.getObject("id",UUID.class),rs.getString("canonical_name"),rs.getBoolean("active"),List.of(),false),id);
        if(rows.isEmpty())throw new CategoryResolutionException(CategoryResolutionException.Reason.UNKNOWN,"O ID não corresponde a uma categoria ativa.");
        return rows.getFirst();
    }
    @Transactional(readOnly=true)
    public CategoryPage listActive(String cursor,Integer requestedLimit) {
        int limit=requestedLimit==null?20:requestedLimit;
        if(limit<1 || limit>50)throw new IllegalArgumentException("O catálogo aceita de 1 a 50 categorias por página.");
        UUID after=null;
        if(cursor!=null) {try {after=UUID.fromString(cursor);}catch(IllegalArgumentException invalid){throw new IllegalArgumentException("Cursor de categorias inválido.");}}
        var rows=after==null?jdbc.query("select id,canonical_name,active from expense_categories where active=true order by id limit ?",this::map,limit+1)
            :jdbc.query("select id,canonical_name,active from expense_categories where active=true and id>? order by id limit ?",this::map,after,limit+1);
        boolean hasMore=rows.size()>limit;
        var selected=rows.stream().limit(limit).toList();
        var categories=new ArrayList<Category>();
        for(var category:selected) {
            var aliases=jdbc.query("select alias from expense_category_aliases where category_id=? order by normalized_alias limit 6",(rs,row)->rs.getString(1),category.id());
            categories.add(new Category(category.id(),category.name(),true,aliases.stream().limit(5).toList(),aliases.size()>5));
        }
        return new CategoryPage(List.copyOf(categories),hasMore,hasMore?categories.getLast().id().toString():null,limit);
    }
    private Category map(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        return new Category(rs.getObject("id",UUID.class),rs.getString("canonical_name"),rs.getBoolean("active"),List.of(),false);
    }
    public record Creation(Category category, boolean created) {}

    @Transactional
    public Creation createOrResolve(String name) {
        String canonical = validatedLabel(name).replaceAll("(?U)\\s+", " ").strip();
        if (canonical.matches("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("Informe um nome de categoria em vez de um UUID.");
        String key = normalize(canonical);
        if (key.isBlank()) throw new IllegalArgumentException("Informe um nome de categoria.");
        // Serialize the lookup and insert per name across backend instances.
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))",
            rs -> {}, "expense-category:" + key);
        Category existing;
        try {
            existing = resolveForFilter(canonical);
        } catch (CategoryResolutionException ex) {
            if (ex.reason() != CategoryResolutionException.Reason.UNKNOWN) throw ex;
            return new Creation(create(UUID.randomUUID(), canonical, List.of()), true);
        }
        if (!existing.active())
            throw new CategoryResolutionException(CategoryResolutionException.Reason.INACTIVE,
                "A categoria " + existing.name() + " está inativa. Qual outro nome ou categoria ativa você quer usar?");
        return new Creation(existing, false);
    }

    /** Creates a catalog entry with explicitly supplied aliases for operator configuration. */
    @Transactional
    public Category create(UUID id,String name,List<String> aliases) {
        String canonical=validatedLabel(name);
        if(id==null || aliases==null || aliases.size()>20)throw new IllegalArgumentException("Identidade e até 20 aliases são obrigatórios.");
        jdbc.update("insert into expense_categories(id,canonical_name,active,created_at,updated_at) values(?,?,true,current_timestamp,current_timestamp)",id,canonical);
        addAlias(id,canonical);
        for(String alias:aliases)addAlias(id,alias);
        return resolveId(id);
    }
    @Transactional
    public void addAlias(UUID id,String alias) {
        String display=validatedLabel(alias);
        jdbc.update("insert into expense_category_aliases(category_id,alias,normalized_alias) values(?,?,?) on conflict(category_id,normalized_alias) do nothing",id,display,normalize(display));
    }
    @Transactional
    public void setActive(UUID id,boolean active) {
        if(jdbc.update("update expense_categories set active=?,updated_at=current_timestamp where id=?",active,id)!=1)
            throw new NoSuchElementException("Categoria não encontrada.");
    }
    private static String validatedLabel(String input) {
        if(input==null || input.strip().isBlank() || input.strip().length()>80 || input.matches(".*[\\p{Cntrl}].*"))
            throw new IllegalArgumentException("Informe um nome de categoria de até 80 caracteres, sem controles.");
        return input.strip();
    }
}
