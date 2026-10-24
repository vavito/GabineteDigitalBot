package br.com.gabinetedigital.business;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class BusinessTests {
    @Autowired BusinessService service;
    @Autowired BusinessAliasRepository aliases;
    BusinessView create(String name,FinancialContext context) {
        return service.create(new CreateBusiness(UUID.randomUUID(),name+" "+UUID.randomUUID(),context));
    }
    @Test void normalizesAccentsCaseSpacesAndPunctuationWithoutChangingDisplayName() {
        var business=create("Obra São José",FinancialContext.BUSINESS);
        var alias="  Ángélina -- "+UUID.randomUUID()+"  ";
        var result=service.addAlias(business.id(),alias);
        service.addAlias(business.id(),BusinessNames.normalize(alias));
        assertThat(result.name()).startsWith("Obra São José");
        assertThat(result.aliases()).containsExactly(alias.strip());
        assertThat(aliases.countByBusinessId(business.id())).isEqualTo(1);
        var resolved=service.resolve(BusinessNames.normalize(alias).toUpperCase(Locale.ROOT),null);
        assertThat(resolved.status()).isEqualTo(BusinessResolution.Status.RESOLVED);
        assertThat(resolved.candidates().getFirst().id()).isEqualTo(business.id());
        assertThat(service.resolve(BusinessNames.normalize(business.name()),null).status())
            .isEqualTo(BusinessResolution.Status.RESOLVED);
    }
    @Test void overlappingAliasesRequireAChoiceAndContextCanDisambiguate() {
        var shared="Casa "+UUID.randomUUID();
        var personal=create("Casa particular",FinancialContext.PERSONAL);
        var office=create("Casa escritorio",FinancialContext.OFFICE);
        service.addAlias(personal.id(),shared); service.addAlias(office.id(),shared);
        var ambiguous=service.resolve(shared,null);
        assertThat(ambiguous.status()).isEqualTo(BusinessResolution.Status.AMBIGUOUS);
        assertThat(ambiguous.candidates()).extracting(BusinessView::id).containsExactlyInAnyOrder(personal.id(),office.id());
        assertThat(ambiguous.explanation()).contains("mais de um").contains("pessoal").contains("escritorio");
        var resolved=service.resolve(shared,FinancialContext.OFFICE);
        assertThat(resolved.status()).isEqualTo(BusinessResolution.Status.RESOLVED);
        assertThat(resolved.candidates().getFirst().id()).isEqualTo(office.id());
        assertThat(service.resolve(personal.id().toString(),FinancialContext.OFFICE).status())
            .isEqualTo(BusinessResolution.Status.NOT_FOUND);
        assertThat(service.resolve(personal.id().toString(),null).candidates().getFirst().id()).isEqualTo(personal.id());
    }
    @Test void aCanonicalNameAndAnotherBusinessAliasAreStillAmbiguous() {
        var one=create("Obra principal",FinancialContext.BUSINESS);
        var two=create("Outra obra",FinancialContext.BUSINESS);
        service.addAlias(one.id(),one.name()); service.addAlias(two.id(),one.name());
        var result=service.resolve(one.name(),null);
        assertThat(result.status()).isEqualTo(BusinessResolution.Status.AMBIGUOUS);
        assertThat(result.candidates()).hasSize(2);
    }
    @Test void neverUsesFuzzyPartialOrSqlWildcardMatching() {
        var name="Singular "+UUID.randomUUID();
        service.create(new CreateBusiness(UUID.randomUUID(),name,FinancialContext.BUSINESS));
        assertThat(service.resolve(name.substring(0,name.length()-2),null).status())
            .isEqualTo(BusinessResolution.Status.NOT_FOUND);
        assertThat(service.resolve("%"+UUID.randomUUID(),null).status()).isEqualTo(BusinessResolution.Status.NOT_FOUND);
        assertThatThrownBy(()->service.resolve(" %_* ",null)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void validatesInputsAndKeepsCreateIdempotent() {
        var request=new CreateBusiness(UUID.randomUUID(),"Unico "+UUID.randomUUID(),FinancialContext.BUSINESS);
        assertThat(service.create(request)).isEqualTo(service.create(request));
        assertThatThrownBy(()->service.create(new CreateBusiness(request.requestId(),"Outro nome",FinancialContext.PERSONAL)))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->service.create(new CreateBusiness(UUID.randomUUID(),"---",FinancialContext.BUSINESS)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.addAlias(request.requestId()," ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->service.addAlias(UUID.randomUUID(),"Valido")).isInstanceOf(NoSuchElementException.class);
    }
    @Test void limitsAliasesButAllowsReplayAtTheLimit() {
        var business=create("Limite",FinancialContext.BUSINESS);
        for(int i=0;i<20;i++) service.addAlias(business.id(),"apelido-"+i);
        service.addAlias(business.id(),"APELIDO 0");
        assertThat(aliases.countByBusinessId(business.id())).isEqualTo(20);
        assertThatThrownBy(()->service.addAlias(business.id(),"outro apelido")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void concurrentEquivalentAliasesDoNotDuplicate() throws Exception {
        var business=create("Concorrencia",FinancialContext.BUSINESS);
        var start=new CountDownLatch(1);
        try(var executor=Executors.newFixedThreadPool(2)) {
            var one=executor.submit(()->{start.await();return service.addAlias(business.id(),"São José");});
            var two=executor.submit(()->{start.await();return service.addAlias(business.id(),"SAO JOSE");});
            start.countDown();
            assertThat(one.get(10,TimeUnit.SECONDS).aliases()).hasSize(1);
            assertThat(two.get(10,TimeUnit.SECONDS).aliases()).hasSize(1);
        }
        assertThat(aliases.countByBusinessId(business.id())).isEqualTo(1);
    }
    @Test void excessiveCandidatesAreFlaggedAndNeverBecomeAUniqueMatch() {
        var shared="Grupo "+UUID.randomUUID();
        for(int i=0;i<51;i++) {
            var business=create("Candidato "+i,FinancialContext.BUSINESS);
            service.addAlias(business.id(),shared);
        }
        var result=service.resolve(shared,null);
        assertThat(result.status()).isEqualTo(BusinessResolution.Status.AMBIGUOUS);
        assertThat(result.candidates()).hasSize(50);
        assertThat(result.truncated()).isTrue();
    }
}
