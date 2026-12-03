package br.com.gabinetedigital.finance;

import br.com.gabinetedigital.expense.ExpenseMutationService;
import br.com.gabinetedigital.integration.google.GoogleOAuthService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.*;
import org.springframework.test.web.client.*;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ExpenseCategoryMoveTests {
 @Test void movesAndRecoversAfterDestinationWriteWithoutDuplicatingOrLosingUuid() throws Exception {
  run(false,false); run(true,false); run(true,true);
 }
 private void run(boolean destinationExists,boolean divergent) throws Exception {
  var oauth=mock(GoogleOAuthService.class);var config=mock(FinanceSpreadsheetConfigService.class);
  when(oauth.accessToken(anyString())).thenReturn("test");
  when(config.get()).thenReturn(new FinanceSpreadsheetConfigService.Config("READY","test-id","test-url"));
  when(config.claimMutationLease(anyString(),any(),anyList(),any())).thenReturn(true);
  var builder=RestClient.builder();var server=MockRestServiceServer.bindTo(builder).build();
  var gateway=new GoogleFinanceSpreadsheetGateway(oauth,config,builder);var mapper=new ObjectMapper();
  UUID id=UUID.randomUUID(); var before=state(id,"Alimentação");var after=state(id,"Gasolina");
  Map<String,List<Object>> rows=new HashMap<>();rows.put("Alimentação",row(before));
  if(destinationExists)rows.put("Gasolina",divergent?List.of(id.toString(),"divergent"):row(after));
  int[] appends={0},deletes={0};
  String metadata=mapper.writeValueAsString(Map.of("sheets",List.of(Map.of("properties",Map.of("sheetId",1,"title","Alimentação")),Map.of("properties",Map.of("sheetId",2,"title","Gasolina")))));
  server.expect(ExpectedCount.manyTimes(),request->{}).andRespond(request->{
   String uri=URLDecoder.decode(request.getURI().toString(),StandardCharsets.UTF_8);
   Object answer=Map.of();
   if(request.getMethod()==HttpMethod.GET&&uri.contains("/values/")) {
    if(uri.contains("'Categorias'!A1"))answer=Map.of("values",List.of(GoogleFinanceSpreadsheetGateway.CATEGORY_HEADERS));
    else if(uri.contains("'Categorias'!A2"))answer=Map.of("values",List.of(List.of(GoogleFinanceSpreadsheetGateway.categoryKey("Alimentação"),"Alimentação","Alimentação",1),List.of(GoogleFinanceSpreadsheetGateway.categoryKey("Gasolina"),"Gasolina","Gasolina",2)));
    else {String tab=uri.contains("'Alimentação'")?"Alimentação":"Gasolina";
     if(uri.contains("!A1:I1"))answer=Map.of("values",List.of(GoogleFinanceSpreadsheetGateway.EXPENSE_HEADERS));
     else if(uri.contains("!A2:A"))answer=Map.of("values",rows.containsKey(tab)?List.of(List.of(id.toString())):List.of());
     else answer=Map.of("values",rows.containsKey(tab)?List.of(rows.get(tab)):List.of());}
   } else if(request.getMethod()==HttpMethod.GET)return withSuccess(metadata,MediaType.APPLICATION_JSON).createResponse(request);
   else if(uri.contains(":append")){appends[0]++;rows.put("Gasolina",row(after));}
   else if(uri.contains(":batchUpdate")) {
    String body=((org.springframework.mock.http.client.MockClientHttpRequest)request).getBodyAsString();
    if(body.contains("deleteDimension")){deletes[0]++;assertThat(rows.get("Gasolina")).isEqualTo(row(after));rows.remove("Alimentação");}
   }
   return withSuccess(mapper.writeValueAsString(answer),MediaType.APPLICATION_JSON).createResponse(request);
  });
  var mutation=new ExpenseMutationService.MutationApproval("UPDATE",id,0,"test-id",before,after);
  if(divergent){assertThatThrownBy(()->gateway.syncMutation(mutation)).isInstanceOf(SpreadsheetSyncException.class);assertThat(deletes[0]).isZero();return;}
  assertThat(gateway.syncMutation(mutation)).isEqualTo("Gasolina");
  assertThat(gateway.syncMutation(mutation)).isEqualTo("Gasolina");
  assertThat(rows).containsOnlyKeys("Gasolina");assertThat(rows.get("Gasolina")).isEqualTo(row(after));
  assertThat(deletes[0]).isEqualTo(1);assertThat(appends[0]).isEqualTo(destinationExists?0:1);
 }
 private ExpenseMutationService.ExpenseState state(UUID id,String category){return new ExpenseMutationService.ExpenseState(id,0,null,new BigDecimal("45.00"),"BRL",LocalDate.of(2026,11,15),category,null,null,"ValidacaoE4 A","João",null,null,null,null,"Sem negócio","UNASSIGNED");}
 private List<Object> row(ExpenseMutationService.ExpenseState s){return List.of(s.id().toString(),s.occurredOn().toString(),s.businessName(),s.financialContext(),s.amount(),s.currency(),s.category(),s.description(),s.payer());}
}
