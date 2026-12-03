package br.com.gabinetedigital.expense;

import br.com.gabinetedigital.finance.ExpenseMetricsService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Prepares immutable previews and applies approved domain changes with a transactional sync outbox. */
@Service
public class ExpenseMutationService {
    public static final String SYNC_JOB_TYPE="FINANCE.EXPENSE_MUTATION_SYNC";
    private final JdbcTemplate jdbc;
    private final ExpenseCategoryService categories;
    private final ObjectMapper mapper;

    public ExpenseMutationService(JdbcTemplate jdbc,ExpenseCategoryService categories,ObjectMapper mapper){
        this.jdbc=jdbc;this.categories=categories;this.mapper=mapper;
    }

    public record UpdateInput(BigDecimal amount,LocalDate occurredOn,String category,String description,String payer,
                              UUID businessId,boolean clearBusiness) {}
    public record ExpenseState(UUID id,long version,UUID businessId,BigDecimal amount,String currency,LocalDate occurredOn,
            String category,UUID categoryId,String categoryInputKey,String description,String payer,Instant createdAt,
            Instant deletedAt,Instant sheetSyncedAt,String sheetTabName,String businessName,String financialContext) {
        public ExpenseMetricsService.ExpenseSheetRow sheetRow(){return new ExpenseMetricsService.ExpenseSheetRow(id,occurredOn,
            businessName,financialContext,amount,currency,category,description,payer);}
    }
    public record MutationApproval(String kind,UUID expenseId,long expectedVersion,String spreadsheetId,
                                  ExpenseState before,ExpenseState after) {}
    public record Proposal(String parametersJson,ExpenseState before,ExpenseState after,String kind) {}
    public record ApplyResult(String status,String message,UUID actionId) {}
    public record SyncTask(UUID actionId,long userId,String payloadJson,UUID claimToken,int attemptCount) {}

    @Transactional(readOnly=true)
    public Proposal prepareUpdate(UUID expenseId,UpdateInput input){
        Objects.requireNonNull(input);if(input.clearBusiness()&&input.businessId()!=null)throw new IllegalArgumentException("Não informe negócio e remoção do negócio ao mesmo tempo.");
        ExpenseState before=required(expenseId,false);
        if(before.deletedAt()!=null)throw new NoSuchElementException("A despesa não está ativa.");
        boolean changed=input.amount()!=null||input.occurredOn()!=null||input.category()!=null&&!input.category().isBlank()
            ||input.description()!=null||input.payer()!=null||input.businessId()!=null||input.clearBusiness();
        if(!changed)throw new IllegalArgumentException("Informe ao menos um campo para alterar.");
        BigDecimal amount=before.amount();
        if(input.amount()!=null){if(input.amount().signum()<=0||input.amount().precision()>19||input.amount().scale()>2)
            throw new IllegalArgumentException("O valor deve ser positivo e ter no máximo duas casas decimais.");amount=input.amount().setScale(2,RoundingMode.UNNECESSARY);}
        LocalDate occurred=input.occurredOn()==null?before.occurredOn():input.occurredOn();
        String categoryName=before.category(),categoryKey=before.categoryInputKey();UUID categoryId=before.categoryId();
        if(input.category()!=null&&!input.category().isBlank()){var resolved=categories.resolve(input.category());categoryName=resolved.name();categoryId=resolved.id();categoryKey=ExpenseCategoryService.normalize(input.category());}
        String description=input.description()==null?before.description():validatedText(input.description(),500,"descrição");
        String payer=input.payer()==null?before.payer():validatedText(input.payer(),120,"pagador");
        UUID businessId=before.businessId();String businessName=before.businessName(),context=before.financialContext();
        if(input.clearBusiness()){businessId=null;businessName="Sem negócio";context="UNASSIGNED";}
        else if(input.businessId()!=null){var rows=jdbc.query("select name,financial_context from businesses where id=?",
            (rs,row)->new String[]{rs.getString(1),rs.getString(2)},input.businessId());
            if(rows.isEmpty())throw new NoSuchElementException("Negócio não encontrado.");businessId=input.businessId();businessName=rows.getFirst()[0];context=rows.getFirst()[1];}
        ExpenseState after=new ExpenseState(before.id(),before.version()+1,businessId,amount,before.currency(),occurred,
            categoryName,categoryId,categoryKey,description,payer,before.createdAt(),before.deletedAt(),before.sheetSyncedAt(),before.sheetTabName(),businessName,context);
        return proposal("UPDATE",before,after);
    }

    @Transactional(readOnly=true)
    public Proposal prepareDelete(UUID expenseId){var state=required(expenseId,false);if(state.deletedAt()!=null)throw new NoSuchElementException("A despesa não está ativa.");return proposal("DELETE",state,null);}

    private Proposal proposal(String kind,ExpenseState before,ExpenseState after){
        String spreadsheet=spreadsheetForExpense(before.id());
        try{return new Proposal(mapper.writeValueAsString(new MutationApproval(kind,before.id(),before.version(),spreadsheet,before,after)),before,after,kind);}
        catch(Exception failure){throw new IllegalStateException("Não consegui preparar a proposta da despesa.");}
    }

    @Transactional
    public ApplyResult applyApproved(UUID actionId,long userId,String actionName,String parametersJson){
        MutationApproval proposal;
        try{proposal=mapper.readValue(parametersJson,MutationApproval.class);}catch(Exception invalid){cancel(actionId);return new ApplyResult("STALE","A proposta estava inválida e foi cancelada sem alterar a despesa.",actionId);}
        if(!Objects.equals(proposal.kind(),"updateExpense".equals(actionName)?"UPDATE":"DELETE")){
            cancel(actionId);return new ApplyResult("STALE","O tipo da proposta não corresponde à ação; cancelei sem alterar a despesa.",actionId);
        }
        var existing=jdbc.query("select sync_status from expense_mutation_operations where action_id=? for update",
            (rs,row)->rs.getString(1),actionId);
        if(!existing.isEmpty())return result(actionId,existing.getFirst());
        ExpenseState current;
        try{current=required(proposal.expenseId(),true);}catch(NoSuchElementException missing){cancel(actionId);return new ApplyResult("STALE","A despesa não está mais disponível; a proposta foi cancelada.",actionId);}
        if(current.deletedAt()!=null||!same(current,proposal.before())
            ||!Objects.equals(spreadsheetForExpense(current.id()),proposal.spreadsheetId())){
            cancel(actionId);return new ApplyResult("STALE","A despesa mudou desde a proposta; cancelei sem aplicar. Faça uma nova busca e proposta.",actionId);}
        boolean sync=requiresSync(current);
        // PENDING in the Sheets journal means no append started. A later export
        // can reserve a new snapshot after this approved change commits.
        if (!sync) jdbc.update(
            "delete from finance_spreadsheet_sync_operations where expense_id=? and status='PENDING'", current.id());

        Instant now=Instant.now();String status=sync?"PENDING":"NOT_REQUIRED";
        try{jdbc.update("""
            insert into expense_mutation_operations(action_id,expense_id,user_id,operation_kind,expected_version,payload_json,
                spreadsheet_id,sync_status,available_at,attempt_count,created_at,updated_at)
            values(?,?,?,?,?,?,?,?,?,0,?,?)
            """,actionId,proposal.expenseId(),userId,proposal.kind(),proposal.expectedVersion(),parametersJson,
            proposal.spreadsheetId(),status,Timestamp.from(now),Timestamp.from(now),Timestamp.from(now));}
        catch(RuntimeException failure){throw failure;}
        int changed;
        if("DELETE".equals(proposal.kind())){
            changed=jdbc.update("update expenses set deleted_at=?,deleted_by_action_id=?,sheet_synced_at=null,version=version+1 where id=? and version=? and deleted_at is null",
                Timestamp.from(now),actionId,proposal.expenseId(),proposal.expectedVersion());
        }else{
            ExpenseState after=proposal.after();
            changed=jdbc.update("""
                update expenses set business_id=?,amount=?,currency=?,occurred_on=?,category=?,category_id=?,category_input_key=?,
                    description=?,payer=?,sheet_synced_at=null,version=version+1 where id=? and version=? and deleted_at is null
                """,after.businessId(),after.amount(),after.currency(),after.occurredOn(),after.category(),after.categoryId(),
                after.categoryInputKey(),after.description(),after.payer(),proposal.expenseId(),proposal.expectedVersion());
        }
        if(changed!=1)throw new IllegalStateException("A versão da despesa mudou durante a aprovação.");
        int resolved=jdbc.update("update pending_actions set status='EXECUTED',resolved_at=? where id=? and status='APPROVED'",
            Timestamp.from(now),actionId);
        if(resolved!=1)throw new IllegalStateException("Não consegui concluir a aprovação da despesa.");
        return new ApplyResult(status,sync?"Despesa alterada no aplicativo; sincronização com a planilha pendente.":"Despesa alterada no aplicativo.",actionId);
    }

    private boolean requiresSync(ExpenseState current){
        if(current.sheetSyncedAt()!=null)return true;
        String id=spreadsheetForExpense(current.id());if(id==null)return false;
        Integer count=jdbc.queryForObject("select count(*) from finance_spreadsheet_sync_operations where spreadsheet_id=? and expense_id=? and status in ('APPLYING','VERIFIED','APPLIED_UNVERIFIED','UNKNOWN','CONFLICT')",Integer.class,id,current.id());
        return count!=null&&count>0;
    }

    @Transactional
    public Optional<SyncTask> reserveSync(){
        Instant now=Instant.now();
        var candidates=jdbc.query("""
            select o.action_id from expense_mutation_operations o where
              ((o.sync_status='PENDING' and o.available_at<=?) or (o.sync_status='APPLYING' and o.locked_until<=?))
              and not exists(select 1 from expense_mutation_operations earlier where earlier.expense_id=o.expense_id
                and earlier.action_id<>o.action_id and earlier.sync_status not in ('SYNCED','NOT_REQUIRED')
                and (earlier.created_at<o.created_at or (earlier.created_at=o.created_at and earlier.action_id<o.action_id)))
            order by o.available_at,o.created_at,o.action_id limit 1 for update of o skip locked
            """,(rs,row)->rs.getObject(1,UUID.class),Timestamp.from(now),Timestamp.from(now));
        if(candidates.isEmpty())return Optional.empty();UUID id=candidates.getFirst(),token=UUID.randomUUID();
        int count=jdbc.update("update expense_mutation_operations set sync_status='APPLYING',claim_token=?,locked_until=?,attempt_count=attempt_count+1,updated_at=? where action_id=? and (sync_status='PENDING' or locked_until<=?)",
            token,Timestamp.from(now.plusSeconds(600)),Timestamp.from(now),id,Timestamp.from(now));if(count!=1)return Optional.empty();
        return jdbc.query("select user_id,payload_json,attempt_count from expense_mutation_operations where action_id=?",
            (rs,row)->new SyncTask(id,rs.getLong(1),rs.getString(2),token,rs.getInt(3)),id).stream().findFirst();
    }

    @Transactional
    public void recordSheetSynced(SyncTask task,String tabName){
        Instant now=Instant.now();
        int changed=jdbc.update("update expenses set sheet_synced_at=?,sheet_tab_name=? where id=(select expense_id from expense_mutation_operations where action_id=? and sync_status='APPLYING' and claim_token=?)",
            Timestamp.from(now),tabName,task.actionId(),task.claimToken());
        if(changed!=1)throw new IllegalStateException("A reserva da mutação expirou antes de atualizar a aba local.");
    }
    @Transactional
    public void finishSync(SyncTask task){
        int changed=jdbc.update("update expense_mutation_operations set sync_status='SYNCED',claim_token=null,locked_until=null,last_error=null,updated_at=? where action_id=? and sync_status='APPLYING' and claim_token=?",
            Timestamp.from(Instant.now()),task.actionId(),task.claimToken());if(changed!=1)throw new IllegalStateException("A reserva de sincronização expirou.");
    }
    @Transactional
    public void retrySync(SyncTask task,RuntimeException failure){
        long seconds=Math.min(3600,30L*(1L<<Math.min(task.attemptCount(),7)));Instant now=Instant.now();
        jdbc.update("update expense_mutation_operations set sync_status='PENDING',available_at=?,claim_token=null,locked_until=null,last_error=?,updated_at=? where action_id=? and sync_status='APPLYING' and claim_token=?",
            Timestamp.from(now.plusSeconds(seconds)),truncate(failure),Timestamp.from(now),task.actionId(),task.claimToken());
    }
    @Transactional
    public void conflictSync(SyncTask task,RuntimeException failure){
        int changed=jdbc.update("update expense_mutation_operations set sync_status='CONFLICT',claim_token=null,locked_until=null,last_error=?,updated_at=? where action_id=? and sync_status='APPLYING' and claim_token=?",
            truncate(failure),Timestamp.from(Instant.now()),task.actionId(),task.claimToken());
        if(changed!=1)throw new IllegalStateException("A reserva de sincronização expirou.");
    }
    @Transactional(readOnly=true)
    public MutationApproval syncPayload(SyncTask task){try{return mapper.readValue(task.payloadJson(),MutationApproval.class);}catch(Exception invalid){throw new IllegalStateException("Dados de sincronização inválidos.");}}
    public boolean isSynced(UUID actionId){return jdbc.queryForObject("select sync_status='SYNCED' from expense_mutation_operations where action_id=?",Boolean.class,actionId);}
    public boolean isSyncPending(UUID actionId){return jdbc.queryForObject("select sync_status='PENDING' from expense_mutation_operations where action_id=?",Boolean.class,actionId);}
    private ApplyResult result(UUID actionId,String status){return switch(status){case "SYNCED"->new ApplyResult(status,"Despesa já alterada e sincronizada.",actionId);case "CONFLICT"->new ApplyResult(status,"A alteração foi aplicada localmente, mas a planilha exige conferência manual.",actionId);case "PENDING","APPLYING"->new ApplyResult(status,"Despesa já alterada no aplicativo; sincronização com a planilha continua pendente.",actionId);default->new ApplyResult(status,"Despesa já alterada no aplicativo.",actionId);};}
    private void cancel(UUID id){jdbc.update("update pending_actions set status='CANCELLED',resolved_at=? where id=? and status='APPROVED'",Timestamp.from(Instant.now()),id);}
    private ExpenseState required(UUID id,boolean lock){
        String sql="""
            select e.id,e.version,e.business_id,e.amount,e.currency,e.occurred_on,e.category,e.category_id,e.category_input_key,
                   e.description,e.payer,e.created_at,e.sheet_synced_at,e.sheet_tab_name,e.deleted_at,
                   coalesce(b.name,'Sem negócio') business_name,coalesce(b.financial_context,'UNASSIGNED') financial_context
            from expenses e left join businesses b on b.id=e.business_id where e.id=?
            """+(lock?" for update of e":"");
        return jdbc.query(sql,this::map,id).stream().findFirst().orElseThrow(()->new NoSuchElementException("Despesa não encontrada."));
    }
    private ExpenseState map(ResultSet rs,int row)throws SQLException{
        return new ExpenseState(rs.getObject("id",UUID.class),rs.getLong("version"),rs.getObject("business_id",UUID.class),rs.getBigDecimal("amount"),rs.getString("currency"),rs.getDate("occurred_on").toLocalDate(),rs.getString("category"),rs.getObject("category_id",UUID.class),rs.getString("category_input_key"),rs.getString("description"),rs.getString("payer"),instant(rs,"created_at"),instant(rs,"deleted_at"),instant(rs,"sheet_synced_at"),rs.getString("sheet_tab_name"),rs.getString("business_name"),rs.getString("financial_context"));
    }
    private static Instant instant(ResultSet rs,String name)throws SQLException{Timestamp value=rs.getTimestamp(name);return value==null?null:value.toInstant();}
    private boolean same(ExpenseState a,ExpenseState b){return a.version()==b.version()&&Objects.equals(a.businessId(),b.businessId())&&a.amount().compareTo(b.amount())==0&&Objects.equals(a.currency(),b.currency())&&Objects.equals(a.occurredOn(),b.occurredOn())&&Objects.equals(a.category(),b.category())&&Objects.equals(a.categoryId(),b.categoryId())&&Objects.equals(a.categoryInputKey(),b.categoryInputKey())&&Objects.equals(a.description(),b.description())&&Objects.equals(a.payer(),b.payer())&&Objects.equals(a.createdAt(),b.createdAt())&&Objects.equals(a.deletedAt(),b.deletedAt())&&Objects.equals(a.sheetSyncedAt(),b.sheetSyncedAt())&&Objects.equals(a.sheetTabName(),b.sheetTabName())&&Objects.equals(a.businessName(),b.businessName())&&Objects.equals(a.financialContext(),b.financialContext());}
    private String currentSpreadsheetId(){var rows=jdbc.query("select spreadsheet_id from finance_spreadsheet_config where id=1 and status='READY'",(rs,row)->rs.getString(1));return rows.isEmpty()?null:rows.getFirst();}
    private String spreadsheetForExpense(UUID expenseId){
        String current=currentSpreadsheetId();if(current!=null)return current;
        var old=jdbc.query("select spreadsheet_id from finance_spreadsheet_sync_operations where expense_id=? and status in ('APPLYING','VERIFIED','APPLIED_UNVERIFIED','UNKNOWN','CONFLICT') order by updated_at desc limit 1",
            (rs,row)->rs.getString(1),expenseId);return old.isEmpty()?null:old.getFirst();
    }
    private static String validatedText(String value,int max,String label){if(value.strip().isBlank()||value.strip().length()>max||value.matches(".*[\\p{Cntrl}].*"))throw new IllegalArgumentException("Informe uma "+label+" válida de até "+max+" caracteres.");return value.strip();}
    private static String truncate(RuntimeException ex){String text=ex.getClass().getSimpleName();return text.substring(0,Math.min(2000,text.length()));}
}
