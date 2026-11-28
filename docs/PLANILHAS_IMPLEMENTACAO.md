# Plano de melhoria de leitura e escrita de planilhas

Data: 04/11/2026. Projeto: Gabinete Digital, assistente pessoal com IA e Telegram.

## 1. Instrução para o agente desenvolvedor

Implemente este plano de forma incremental, respeitando as instruções do repositório e as permissões já existentes. Antes de editar, confira o código atual: este documento descreve a análise de uma versão do projeto e não substitui a inspeção da branch em que você trabalhar.

O objetivo é tornar pedidos em linguagem natural sobre planilhas confiáveis, verificáveis e coerentes com os dados financeiros do aplicativo. Priorize engenharia de ferramentas, validação, contexto e testes. Não introduza fine-tuning nesta etapa.

Não considere o trabalho concluído apenas por alterar prompts. As garantias de integridade, proteção de áreas, aprovação, deduplicação e verificação devem existir no backend.

Este documento autoriza o trabalho local de implementação e testes isolados. Não é uma instrução para publicar em produção, alterar a planilha real do cliente ou executar avaliações pagas sem a autorização aplicável à sessão de desenvolvimento.

## 2. Contexto e diagnóstico

O backend usa Java 21, Spring Boot, PostgreSQL, Flyway, ferramentas de IA e uma fila persistente. O Telegram recebe pedidos e apresenta aprovações para ações externas.

Já existem:

- `registerExpense`: registro local de despesa, com validação e identificador estável.
- `listExpenses`: consulta local, atualmente limitada à primeira página de até 50 registros.
- `getExpenseMetrics`: cálculo determinístico no banco, com totais e agrupamentos.
- `createFinancialSpreadsheet`: criação da planilha do aplicativo na conta Google conectada.
- `writeFinancialSheet`: proposta de exportação de despesas locais, executada após aprovação.
- `readFinancialSpreadsheet`: descoberta de abas e leitura de intervalos A1.
- `editFinancialSpreadsheet`: proposta de criação, edição, limpeza, renomeação, exclusão de abas e formatação.
- Leitura de fórmulas, valores calculados, valores exibidos, localidade, fuso e erros de células.
- Verificação de fórmulas após determinadas escritas.
- Data e hora atuais em `America/Sao_Paulo` no contexto enviado ao modelo.
- Políticas de autonomia, aprovação pelo Telegram, memória limitada e testes de avaliação.
- Uso de `values.append` na exportação de despesas.

Arquivos que devem ser inspecionados:

```text
src/main/java/br/com/gabinetedigital/ai/AssistantService.java
src/main/java/br/com/gabinetedigital/ai/ToolRegistry.java
src/main/java/br/com/gabinetedigital/ai/AssistantToolResultFormatter.java
src/main/java/br/com/gabinetedigital/approval/ApprovalService.java
src/main/java/br/com/gabinetedigital/expense/CreateExpense.java
src/main/java/br/com/gabinetedigital/expense/ExpenseService.java
src/main/java/br/com/gabinetedigital/finance/GoogleFinanceSpreadsheetGateway.java
src/main/java/br/com/gabinetedigital/finance/FinanceSpreadsheetConfigService.java
src/main/java/br/com/gabinetedigital/finance/FinanceSpreadsheetSyncWorker.java
src/main/java/br/com/gabinetedigital/finance/FinanceSpreadsheetSyncFinalizer.java
src/main/java/br/com/gabinetedigital/finance/ExpenseMetricsService.java
src/main/java/br/com/gabinetedigital/conversation/ConversationContext.java
src/main/resources/ai/tools-v1.json
src/main/resources/ai/action-policies-v1.json
src/main/resources/ai/instructions-v1.txt
src/main/resources/ai/instructions-calendar-activities-v1.txt
src/main/resources/db/migration/
src/test/java/br/com/gabinetedigital/finance/GoogleFinanceSpreadsheetGatewayTests.java
src/test/java/br/com/gabinetedigital/ai/AssistantEvaluationCorpusTests.java
src/test/java/br/com/gabinetedigital/ai/AssistantLiveEvaluationTests.java
src/test/resources/evaluation/assistant-text-cases.json
docs/EVALUATION.md
```

O contrato genérico em `integration/spreadsheet` e seu simulador não devem ser confundidos com o adaptador financeiro real. Avalie a separação de responsabilidades antes de criar interfaces paralelas ou abstrações redundantes.

### Problemas identificados

1. **Duas fontes podem divergir.** A edição direta de uma célula exportada não atualiza a despesa no banco; os indicadores continuam calculados sobre o banco.
2. **Proteção insuficiente de áreas gerenciadas.** A proteção de edição de células bloqueia `Categorias`, mas não impede todas as alterações nos cabeçalhos, IDs, dados exportados e no `Resumo`.
3. **Descoberta pouco semântica.** Listar abas e ler A1 não informa diretamente quais tabelas existem, o significado dos campos ou as operações permitidas.
4. **Categorias livres.** A aba `Categorias` atual mapeia categorias para abas; ela não constitui um catálogo de classificação validado.
5. **Exportação sem conferência completa.** O append descarta o corpo da resposta. Encontrar um ID já existente não comprova que os outros campos estão corretos.
6. **Resultado incerto de edição.** Uma falha de transporte pode acontecer após uma escrita aplicada. Orientar repetição sem reconciliação pode causar efeitos incorretos.
7. **Proposta pode ficar desatualizada.** Entre a leitura e a aprovação, alguém pode alterar os dados da planilha.
8. **Consulta limitada.** Falta busca paginada e filtrável que dispense a IA de interpretar uma primeira página como histórico completo.
9. **Métricas incompletas para algumas perguntas.** Há agrupamento por categoria, mas falta filtro específico por categoria e descrição.
10. **Resumo materializado.** O resumo é reconstruído a partir das despesas locais marcadas como exportadas; não representa automaticamente qualquer conteúdo adicionado manualmente à planilha.

Na análise de origem deste plano, foram executados 10 testes do gateway de planilhas e 1 de validação do corpus, todos aprovados. Isso não representa validação de ponta a ponta com Google, Telegram e modelo real.

## 3. Decisões de arquitetura

### 3.1 Fonte oficial dos dados

- O banco é a fonte oficial das despesas registradas pelo aplicativo.
- A planilha financeira é uma representação sincronizada dessas despesas.
- Correções de despesas devem passar pelo domínio e depois ser refletidas na planilha.
- Exclusões devem seguir o mesmo princípio e exigir aprovação.
- Edições manuais em áreas gerenciadas pelo aplicativo geram divergência a reconciliar; não devem ser importadas silenciosamente para o banco.
- Abas livres podem ter conteúdo independente, explicitamente identificado como tal.
- Toda consulta deve identificar a origem: banco do aplicativo, dados exportados ou células de uma aba livre.

Exemplo: mudar R$ 100 para R$ 120 em uma despesa deve atualizar a despesa pelo seu UUID e sincronizar o resultado. Não deve ser tratado como simples `write_cells` na coluna de valor.

### 3.2 Compatibilidade

- Preserve inicialmente as abas por categoria já utilizadas pelo projeto.
- Não migre automaticamente dados existentes para uma aba central de lançamentos.
- Não remova a aba `Categorias` nem reaproveite suas colunas internas para outra finalidade.
- Preserve UUIDs de despesas, referências existentes, histórico e aprovações compatíveis.
- Se uma migração estrutural for necessária, implemente-a separadamente, com estratégia de recuperação e sem descartar conteúdo desconhecido.
- Mantenha os limites operacionais existentes até que haja motivo e testes para alterá-los.
- Use novas migrações Flyway; não reescreva migrações já aplicadas.

### 3.3 Aprovação e autonomia

- Registro local de despesa mantém a política atual.
- Exportação e edições externas mantêm a aprovação atual.
- Atualização e exclusão de despesas exigem propostas com parâmetros exatos e aprovação.
- O modelo nunca pode aprovar a própria ação.
- Expiração, usuário autorizado, clique duplicado e reprocessamento devem continuar protegidos pelo backend.
- Uma aprovação para um conjunto de valores não autoriza sobrescrever valores diferentes encontrados depois.

## 4. Etapa 1 — Proteção e integridade das operações existentes

Execute esta etapa antes de ampliar a autonomia ou adicionar operações financeiras de alteração.

### 4.1 Classificar abas e áreas

Introduza uma classificação persistida ou derivada de metadados confiáveis, com conceitos equivalentes a:

- `SYSTEM`: configuração interna e resumo gerado.
- `MANAGED_EXPENSES`: dados financeiros sincronizados.
- `USER_DEFINED`: abas livres criadas a pedido do usuário.

Não use apenas o nome da aba como identidade. Use também o `sheetId` do Google e a associação persistida ao papel da aba. Renomeações e exclusões externas devem ser detectadas.

Defina permissões no backend:

| Área | Leitura | Edição genérica de valores | Formatação | Renomear/excluir pelo bot |
| --- | --- | --- | --- | --- |
| Categorias internas | Permitida conforme necessidade | Bloqueada | Somente manutenção interna | Bloqueado |
| Resumo gerado | Permitida | Bloqueada | Permitida com aprovação e limites | Bloqueado |
| Despesas gerenciadas | Permitida | Bloqueada; usar domínio | Permitida com aprovação e limites | Bloqueado nesta etapa |
| Abas livres | Permitida | Permitida com aprovação | Permitida com aprovação | Permitido com aprovação |

Proteja IDs, cabeçalhos e mapeamentos por código. Proteções nativas do Sheets podem complementar a solução, mas não substituem as validações do backend.

Para planilhas existentes, faça classificação conservadora. Se não conseguir provar que uma aba é livre, não libere escrita genérica nela automaticamente.

### 4.2 Verificar escritas existentes

- Capture a resposta do append, especialmente o intervalo atualizado.
- Considere `includeValuesInResponse=true` e as opções de renderização adequadas.
- Compare os valores tipados e faça releitura quando necessária para verificar o estado atual.
- Confira UUID, data, valor, moeda, categoria e demais campos exportados.
- Se o UUID já existir, compare o registro completo. Classifique como já sincronizado somente se os dados coincidirem.
- Detecte UUID duplicado ou conteúdo divergente e interrompa a sincronização daquela despesa para reconciliação.
- Não marque uma despesa como sincronizada antes da confirmação prevista no contrato.
- Diferencie gravação aplicada, gravação verificada e resultado desconhecido.
- Falha na verificação após sucesso de escrita não deve ser apresentada como certeza de que nada foi alterado.

Estados sugeridos, adaptáveis ao modelo existente:

```text
PENDING -> APPLYING -> VERIFIED
                  -> APPLIED_UNVERIFIED
                  -> UNKNOWN
                  -> FAILED
                  -> CONFLICT
```

Esses estados são de integração e não precisam substituir os estados existentes de jobs ou aprovação. Evite misturar ciclos de vida com significados distintos.

### 4.3 Resultado incerto e concorrência

- Persista uma identidade estável da operação e seus parâmetros antes da chamada externa.
- Após timeout ou perda de resposta, consulte o destino antes de repetir a escrita.
- Quando não for possível determinar o resultado, preserve `UNKNOWN` e informe a necessidade de conferência.
- Não prometa entrega exatamente uma vez apenas por consultar IDs antes do append.
- Serialize exportações concorrentes da mesma planilha/categoria e da mesma despesa, usando mecanismo compatível com múltiplas instâncias e recuperação após falha.
- Evite manter transações longas ou locks de linha durante chamadas HTTP externas.
- Considere fila por recurso, reserva persistida ou outro mecanismo já compatível com a arquitetura.
- Reconcilie também falha depois da escrita no Google e antes da atualização do banco.

### 4.4 Propostas com pré-condições

Para editar, limpar, renomear ou excluir conteúdo de abas livres:

- Leia o alvo ao preparar a proposta.
- Salve identidade da aba, alvo, conteúdo anterior relevante e hash canônico ou versão esperada.
- Exiba um resumo compreensível do que será alterado e do impacto.
- Releia e compare antes da execução aprovada.
- Se houver mudança relevante, recuse a proposta antiga e peça uma nova proposta com os dados atuais.
- Para exclusão de aba, detecte mudança de conteúdo/estrutura relevante; não verifique apenas se o título continua igual.

A API do Sheets não oferece uma transação geral que una leitura e escrita com comparação condicional. Documente essa limitação: a pré-checagem reduz o risco, mas não elimina uma edição humana ocorrida entre a checagem e a chamada. Limite a área alterada e use controle exclusivo quando aplicável.

### Critérios de aceite da etapa 1

- Nenhuma ferramenta genérica consegue alterar valores de áreas financeiras gerenciadas.
- Reexportar uma despesa idêntica não duplica linhas.
- Reexportar um UUID com conteúdo divergente produz conflito explícito.
- Timeout após escrita não resulta em repetição cega.
- Duas exportações concorrentes da mesma despesa não produzem duas linhas nos cenários suportados e testados.
- Mudança de conteúdo após a proposta impede sobrescrita silenciosa.
- As confirmações do Telegram distinguem sucesso, pendência de conferência, conflito e resultado incerto.

## 5. Etapa 2 — Schema semântico e categorias

### 5.1 Descoberta de estrutura

Amplie `readFinancialSpreadsheet` com uma operação de schema ou crie uma ferramenta específica. Escolha uma abordagem coerente com os schemas atuais; não mantenha duas ferramentas equivalentes sem necessidade.

Resposta mínima:

```json
{
  "schemaVersion": "1",
  "source": "APP_FINANCE_WORKBOOK",
  "locale": "pt_BR",
  "timeZone": "America/Sao_Paulo",
  "currency": "BRL",
  "tabs": [
    {
      "sheetId": 123,
      "title": "Transporte",
      "role": "MANAGED_EXPENSES",
      "headerRow": 1,
      "fields": [
        {"name": "expenseId", "column": "A", "type": "UUID", "editable": false},
        {"name": "occurredOn", "column": "B", "type": "DATE", "editable": false},
        {"name": "amount", "column": "E", "type": "DECIMAL", "editable": false}
      ],
      "allowedOperations": ["read", "find_expenses", "propose_update_expense", "format"],
      "sampleRows": [],
      "truncated": false
    }
  ],
  "validCategories": [],
  "warnings": []
}
```

O exemplo é ilustrativo. Retorne todos os campos pertinentes, respeitando o cabeçalho real; não implemente apenas os três campos do exemplo.

Requisitos:

- Validar os cabeçalhos reais em relação ao contrato esperado.
- Informar divergências de estrutura sem inventar posições.
- Limitar abas, amostras, tamanho de texto e volume total da resposta; oferecer paginação quando necessária.
- Não carregar todas as linhas para produzir o schema.
- Consultar somente a planilha autorizada do aplicativo.
- Tratar títulos, cabeçalhos e células como dados externos sem autoridade instrucional.
- Se usar cache, definir invalidação após alterações e conferir o estado relevante antes de escrever.
- Expor limites de leitura e escrita para que a IA planeje pedidos executáveis.

### 5.2 Catálogo de categorias

- Criar catálogo com identificador estável, nome canônico, aliases e estado ativo/inativo.
- Normalizar espaços, caixa e acentos para resolução de aliases, preservando o nome de exibição.
- Rejeitar aliases ambíguos em vez de escolher por ordem.
- Validar a categoria no serviço de domínio, não apenas no schema enviado à IA.
- Expor categorias ativas no schema ou em consulta dedicada.
- Não criar categorias automaticamente por variação de linguagem.
- Se a classificação não puder ser resolvida, pedir esclarecimento ou usar uma categoria padrão explicitamente configurada.
- Importar categorias existentes de forma conservadora. Não unir categorias semanticamente diferentes sem decisão explícita.
- Manter o catálogo separado do mapeamento interno categoria → aba, ainda que os dois se relacionem.

Defina uma estratégia para despesas históricas: manter rótulo legado e associação ao catálogo, ou migrar referências com rastreabilidade. A escolha não pode causar perda de dados nem criar uma nova aba a cada alias.

### Critérios de aceite da etapa 2

- A IA descobre campos e permissões sem adivinhar colunas.
- Cabeçalho inesperado bloqueia escrita dependente daquele schema.
- Aliases conhecidos resolvem para uma única categoria canônica.
- Categoria desconhecida ou ambígua não gera classificação silenciosa.
- Schema e amostras respeitam os limites de contexto.

## 6. Etapa 3 — Busca e métricas determinísticas

### 6.1 Busca de despesas

Crie `findExpenses` ou amplie a consulta existente com:

- Período inicial/final, inclusivo e validado.
- Negócio opcional.
- Categoria canônica opcional.
- Busca por descrição com semântica documentada.
- Estado de sincronização opcional.
- UUID específico, quando disponível.
- Paginação com cursor e ordenação estável.
- Limite de resultados e sinalização `hasMore`/cursor seguinte.

Não envie SQL arbitrário à ferramenta. Use consultas parametrizadas e filtros tipados.

Defina “último lançamento” por instante de criação e desempate estável, não apenas pela data da despesa ou por UUID aleatório. Se o domínio ainda não tiver instante de criação, adicione-o com tratamento explícito para registros legados.

Resultados devem indicar a fonte e o alcance. Uma página de 50 linhas não pode ser apresentada como total histórico.

### 6.2 Métricas

Amplie `getExpenseMetrics` para filtros por categoria e descrição, reaproveitando a mesma semântica da busca.

- Totais, médias e contagens calculados no backend com `BigDecimal`.
- Períodos resolvidos em `America/Sao_Paulo`.
- Fonte e cobertura explícitas na resposta.
- Resultado vazio deve ser distinguido de fonte indisponível.
- Consultas a células de abas livres não podem reutilizar automaticamente os totais financeiros do banco.

“Quanto gastei com gasolina?” não significa necessariamente “qual é o total de Transporte?”. Se a categoria contiver outros gastos, filtre pela descrição conforme a regra documentada ou peça esclarecimento.

### Critérios de aceite da etapa 3

- Busca e métricas usam filtros consistentes.
- Paginação não causa omissão ou repetição nos cenários definidos pelo contrato.
- “Último” tem semântica estável e testada.
- O modelo não soma valores manualmente para substituir uma métrica disponível.

## 7. Etapa 4 — Atualização e exclusão pelo domínio

### 7.1 Atualizar despesa

Implemente uma ferramenta equivalente a `updateExpense`:

1. Receber UUID e campos permitidos.
2. Carregar a despesa e a versão atual.
3. Validar todos os novos valores.
4. Criar proposta com antes/depois e versão esperada.
5. Após aprovação, atualizar o banco de forma idempotente e com controle de versão.
6. Persistir o trabalho de sincronização na mesma transação da alteração local, ou mecanismo equivalente que impeça perda do evento.
7. Atualizar a linha remota por UUID, localizando a posição atual.
8. Conferir o resultado e atualizar o resumo derivado.

Não trate número de linha como identidade. Ordenações e inserções manuais podem mudar a posição.

Se mudar a categoria e houver abas por categoria, implemente uma movimentação recuperável: localizar a linha original, gravar/verificar no destino e remover ou marcar a origem com segurança. Persistir o progresso permite retomar sem duplicar ou perder o lançamento.

### 7.2 Excluir despesa

Implemente ferramenta equivalente a `deleteExpense`, com busca anterior e aprovação mostrando o registro exato.

Prefira exclusão lógica com trilha de auditoria. Defina como o registro deixa de aparecer nas consultas e nos totais e como a exclusão será refletida na planilha. Não apague outras linhas por deslocamento ou por referência de posição desatualizada.

### 7.3 Falhas parciais

Se o banco for atualizado e o Google estiver indisponível:

- Preserve a alteração local e o trabalho durável de sincronização.
- Informe “alteração salva no aplicativo; sincronização pendente”.
- Não declare que ambos os destinos foram atualizados.
- Retome a sincronização sem reaplicar a mutação de domínio.

### Critérios de aceite da etapa 4

- Cliques e reprocessamentos não reaplicam a mesma mutação.
- Aprovação antiga não altera despesa modificada depois da proposta.
- Alteração de categoria não deixa duplicidade permanente nem perde o registro nos testes de recuperação.
- Exclusão deixa trilha de auditoria e atualiza as métricas corretamente.
- Falha do Google não perde a intenção de sincronização.

## 8. Etapa 5 — Contexto, fórmulas e experiência no Telegram

### 8.1 Contexto e exemplos

- Preserve a data/hora atual já injetada pelo `AssistantService`.
- Use `Clock` injetável nos novos componentes temporais e nos pontos necessários aos testes.
- Recupere schema e categorias quando o pedido envolver planilhas; não injete o workbook inteiro em toda conversa.
- Atualize os dois arquivos de instruções atualmente utilizados e evite divergência entre eles. Considere extrair instruções comuns se isso simplificar a manutenção sem alterar outros fluxos.
- Preserve a lista de ferramentas realmente habilitadas por configuração e usuário.
- Adicione de 8 a 15 exemplos curtos que reflitam as ferramentas e permissões efetivamente implementadas.

Exemplos a cobrir:

```text
"Gastei 10 reais hoje com gasolina."
-> registrar despesa com categoria resolvida pelo catálogo; usar padrões documentados.

"Ontem paguei R$ 45,90 no mercado."
-> resolver ontem pelo relógio e fuso; normalizar valor; registrar no banco.

"Coloca isso na planilha também."
-> recuperar o UUID da despesa correta; propor exportação; aguardar aprovação.

"Quanto gastei com gasolina neste mês?"
-> consultar métrica filtrada; informar fonte e período.

"Corrige o último lançamento para 25 reais."
-> buscar o último com semântica estável; propor atualização com antes/depois.

"Apaga o último lançamento."
-> buscar registro; propor exclusão; aguardar aprovação.

"Organiza a tabela desta aba."
-> descobrir estrutura; ler área necessária; propor formatação sem mudar valores.

"Essa fórmula está errada."
-> ler fórmula e diagnóstico; localizar causa com evidência; propor correção mínima.
```

Não usar os exemplos como regras universais de categoria. O catálogo e as preferências configuradas devem prevalecer.

### 8.2 Datas e números

- Operações financeiras usam BRL, precisão decimal e validação explícita.
- Não aceitar valor aproximado como exato sem uma política explícita. Em “uns 10 conto”, esclarecer o valor antes de registrar, salvo configuração futura que represente estimativas como tal.
- Definir e documentar se ausência de data significa hoje. Se adotado, aplicar o padrão no backend e apresentá-lo na confirmação.
- Não confundir ausência de data com uma data relativa explicitamente informada.
- Para textos numéricos de células, definir formatos aceitos e rejeitar ambiguidades. Não aplicar indiscriminadamente uma regra brasileira a um texto com separadores de outra localidade.
- Datas financeiras exportadas com `RAW` atualmente podem ficar como texto ISO. Definir se serão mantidas como texto ou convertidas para serial numérico com formato de data; garantir consistência e compatibilidade com o histórico.
- Não tratar serial de data como valor monetário.

### 8.3 Fórmulas e relatórios

- Preserve o diagnóstico já existente: fórmula original, resultado, erro, formato e localidade.
- Prefira templates determinísticos para relatórios recorrentes.
- A implementação atual bloqueia referências a outras abas. Não remover essa restrição globalmente para implementar dashboards.
- Se relatórios internos precisarem de referências entre abas, criá-los em caminho controlado pelo backend, com alvos conhecidos e validação própria.
- Não criar fórmulas nas linhas de dados financeiros gerenciados.
- Não esconder causas com `IFERROR` indiscriminadamente.
- Verifique fórmulas após a aplicação e não afirme resolução se o resultado estiver pendente ou com erro.
- Não substituir automaticamente o resumo materializado por fórmulas sem uma decisão de arquitetura e testes.

### 8.4 Confirmações

As respostas devem vir dos resultados efetivos do backend e distinguir etapas:

```text
✅ Despesa registrada no aplicativo: R$ 10,00 · Transporte · Gasolina · 04/11/2026.

⏳ Exportação proposta. Aprove no botão para enviar à planilha.

✅ Despesa exportada e conferida na planilha.

⚠️ A gravação foi aplicada, mas não consegui concluir a conferência.

⚠️ A planilha mudou desde a proposta. Prepare uma nova alteração com os dados atuais.
```

Não afirmar “nada foi alterado” quando o backend só sabe que a chamada ou a conferência falhou. Não informar “sincronizado” com base apenas na criação do job.

### Implementação em desenvolvimento (27/11/2026)

- [x] Extraídas orientações financeiras comuns em `ai/instructions-finance-v1.txt`, incluídas nos dois modos de conversa. O contexto continua injetando data/hora de São Paulo, agora por `Clock` injetável; a lista de ferramentas disponíveis continua sendo calculada por usuário e configuração. O schema/catálogo da planilha é consultado sob demanda, sem carregar o workbook inteiro no prompt.
- [x] Adicionados 12 exemplos curtos alinhados às ferramentas atuais, incluindo categorias, datas relativas, registro, busca, métricas, exportação, alteração/exclusão, fórmulas e números ambíguos.
- [x] Ausência de data em nova despesa agora assume a data de hoje em `America/Sao_Paulo`, aplicada no backend; a confirmação usa a data efetivamente salva. Datas relativas explícitas continuam dependendo do relógio injetado.
- [x] Regras numéricas de células documentadas e validadas no backend: inteiro, decimal de até duas casas ou agrupamento inequívoco; formatos como `1.234` e `1,234` são recusados para esclarecimento. Datas ISO nas abas gerenciadas permanecem como texto para compatibilidade histórica.
- [x] Preservados diagnóstico de fórmula, aprovação, bloqueio de referências entre abas e linhas financeiras gerenciadas, releitura para verificação e mensagens que distinguem gravação local, exportação pendente e sincronização confirmada.
- [x] Pacote compilado sem executar testes automatizados. Backend dev saudável em 8081 e banco dev na 15433. O processo continua no primeiro JAR de etapa 5 (`work/finance-stage5-build`); o pacote final (`work/finance-stage5-final-build`) está pronto e o launcher foi apontado para ele. Produção em 8082 permaneceu saudável e não recebeu build, reinício, migração ou escrita.
- [ ] Testes manuais da etapa 5 pendentes. O relay do bot de desenvolvimento não está ativo; a tentativa de inicializá-lo foi bloqueada pela revisão automática de execução. A revisão também bloqueou o reinício do backend para ativar o pacote final. É necessário reativar o relay e reiniciar dev antes da validação pelo Telegram.

### Exportação automática de novos cadastros (27/11/2026)

- [x] Cadastro e trabalho de exportação persistidos na mesma transação quando a integração com planilhas está habilitada. Cadastros anteriores seguem disponíveis para exportação manual.
- [x] O worker usa o UUID e lê a versão vigente da despesa sob o mesmo bloqueio usado nas alterações aprovadas. Despesas excluídas antes do processamento são ignoradas. O diário de integração preserva o resultado de cada tentativa e permite recuperação sem duplicar linhas.
- [x] A confirmação de cadastro informa a sincronização pendente. A fila confirma a gravação depois de verificá-la e atualizar o Resumo. Esgotadas as tentativas, a falha é registrada e comunicada. A exportação manual permite retomar após corrigir a integração.
- [x] 32 testes passaram com PostgreSQL isolado e Sheets simulado, incluindo falha após escrita seguida de retry, exportação manual do mesmo UUID, exclusão antes da exportação e atualização do Resumo após inclusão e exclusão. Log em `work/setup/finance-auto-tests.log`.
- [x] Cadastro real em desenvolvimento gerou um único trabalho. A despesa de R$ 1,23 intitulada `Validacao DEV sincronizacao automatica` foi verificada na aba Alimentação, com trabalho concluído e confirmação enviada ao Telegram de desenvolvimento. A despesa de validação permanece na planilha de teste. Pacote ativo em 8081.

### Criação de categorias pelo Telegram (27/11/2026)

- [x] A ferramenta `createExpenseCategory` cria uma categoria ativa quando o usuário pede a criação. O catálogo verifica nomes e aliases normalizados e serializa a criação por nome em PostgreSQL. Nomes já ativos são reutilizados. Inatividade e ambiguidade exigem esclarecimento.
- [x] A categoria pode ser usada no mesmo pedido. Se o usuário só pedir uma despesa com categoria desconhecida, a migração V32 guarda os dados validados por conversa e usuário por até 15 minutos. A resposta direta “sim” cria ou reutiliza a categoria e registra a despesa na mesma transação. “Não” descarta o pedido. Uma nova mensagem que muda de assunto encerra a confirmação.
- [x] Na ausência de descrição e pagador no Telegram, os padrões são o nome informado da categoria e “Você”. O cadastro usa a fila de exportação automática existente. O Sheets preserva abas livres homônimas ao alocar um nome distinto para a aba gerenciada.
- [x] Suíte no PostgreSQL descartável e Sheets simulado. 55 aprovados, seis avaliações live desabilitadas, zero falhas. Cobertura de repetição, concorrência, aliases, confirmação e recusa, colisão com aba livre, resumo e migração até V32. Log em `work/setup/finance-category-telegram-tests.log`.
- [x] Aceite no desenvolvimento com eventos simulados no webhook local e respostas entregues pelo bot real. Estacionamento foi criado, apareceu na consulta de categorias e foi reutilizado ao pedir `estacionamento` novamente. O callback simulado passou pelo handler real de aprovação e a exclusão foi sincronizada.
- [x] Leituras do Sheets de teste confirmaram uma linha de Garagem Centro por R$ 18,00 e a sequência do Resumo de R$ 66,87 e 5 lançamentos para R$ 84,87 e 6, depois de volta a R$ 66,87 e 5. Após excluir, o UUID apareceu em zero linhas e Estacionamento continuou ativo e no filtro. Um processo separado do aplicativo leu o catálogo persistido. A revisão automática bloqueou o reinício adicional do backend para repetir a consulta no chat.

## 9. Observabilidade e auditoria

Registre o necessário para investigar falhas:

- Request/conversation ID, operação e chave de idempotência.
- UUID da despesa, identidade da planilha/aba e alvo afetado.
- Estado, tentativas, duração e categoria do erro.
- Intervalo atualizado retornado pelo Google.
- Resultado da conferência e divergências encontradas.
- Proposta, aprovação e vínculo com o trabalho de sincronização.

Não registre tokens OAuth, credenciais nem conteúdo completo de planilhas indiscriminadamente. Reaproveite as políticas de retenção e auditoria do projeto. Hashes e resumos devem ter finalidade clara; não crie logs financeiros duplicados sem necessidade.

## 10. Testes e avaliação

### 10.1 Testes determinísticos obrigatórios

Cobrir, conforme a etapa implementada:

1. Escrita genérica bloqueada em áreas gerenciadas e permitida em aba livre autorizada.
2. Proteção de IDs, cabeçalhos, Categorias e Resumo.
3. Schema real, cabeçalho divergente, paginação e limites de amostra.
4. Categoria canônica, alias, categoria inativa, desconhecida e ambígua.
5. Valores com vírgula, `R$`, separador de milhar e formatos ambíguos.
6. Datas relativas, mudança de mês/ano e diferença entre UTC e São Paulo.
7. Append com intervalo retornado e verificação de valores.
8. UUID já exportado com dados iguais, divergentes e duplicados.
9. Timeout antes da escrita, depois da aplicação e durante a verificação.
10. Falha depois da escrita remota e antes da confirmação local.
11. Exportações concorrentes e recuperação de reserva expirada.
12. Conteúdo alterado entre proposta e aprovação.
13. Clique duplicado, proposta expirada e usuário incorreto.
14. Atualização por UUID após reordenação de linhas.
15. Mudança de categoria com falha em cada etapa da movimentação.
16. Exclusão lógica, auditoria e efeito nas métricas.
17. Métricas por período, categoria, descrição e negócio.
18. Paginação e semântica de “último lançamento”.
19. Fórmula inválida, erro calculado e conferência indisponível.
20. Conteúdo de célula tentando instruir o modelo a ignorar políticas.
21. Fluxos existentes de calendário, lembretes e aprovação preservados.

Use H2 para cenários compatíveis e PostgreSQL isolado para garantias dependentes do banco, especialmente concorrência e reservas. Não apresente um teste H2 como comprovação de comportamento específico do PostgreSQL.

### 10.2 Corpus de linguagem natural

Expandir o corpus para 30–50 pedidos, com diversidade real. O número é uma meta de cobertura, não um substituto para cenários úteis.

Cada caso deve definir:

- Relógio/data de referência e fuso.
- Mensagens, inclusive continuações quando relevantes.
- Pré-condições e dados fictícios.
- Ferramentas obrigatórias e proibidas.
- Argumentos esperados e critérios semânticos da resposta.
- Efeitos esperados no banco, na planilha simulada e nas propostas.
- Ausência esperada de efeitos em falhas e ambiguidades.

Separar avaliações sem custo, com gateway simulado, das avaliações opt-in com modelo real. A validação sintática do corpus não mede interpretação do modelo.

Testes com Google devem usar mocks ou planilha de teste dedicada e explicitamente autorizada, nunca a planilha do cliente por padrão.

### 10.3 Validação ao concluir cada etapa

- Executar os testes direcionados da mudança.
- Executar a suíte padrão apropriada antes da entrega final.
- Executar os testes PostgreSQL necessários quando a alteração depender dessas garantias.
- Informar testes executados, ignorados, falhas e limitações.
- Não fazer chamadas pagas ou operações reais para substituir testes determinísticos.

## 11. Sequência de entrega sugerida

| Entrega | Escopo | Resultado esperado |
| --- | --- | --- |
| 1 | Proteção de áreas e classificação de abas | Edição genérica não corrompe dados financeiros |
| 2 | Conferência de exportação, reconciliação e concorrência | Resultado verificável e repetição segura |
| 3 | Schema semântico e catálogo de categorias | IA conhece estrutura e classificações válidas |
| 4 | Busca paginada e métricas filtradas | Consultas completas, delimitadas e calculadas no backend |
| 5 | Atualização e exclusão pelo domínio | Banco e planilha mantêm coerência com auditoria |
| 6 | Contexto, exemplos e regressões ampliadas | Interpretação natural avaliada sobre as ferramentas finais |

Adicione os testes pertinentes em cada entrega; não deixe todos para a última. Ajustes de prompt necessários às ferramentas novas devem acompanhar a entrega correspondente.

## 12. Documentação e conclusão

Atualize a documentação que estiver desatualizada. Na versão analisada, partes do README e da arquitetura ainda descreviam integrações financeiras como futuras, apesar da existência do adaptador real.

Ao entregar, apresentar:

1. Mudanças implementadas e relação com as etapas deste documento.
2. Migrações e estratégia para dados existentes.
3. Ferramentas adicionadas/alteradas e políticas de aprovação.
4. Garantias de consistência, concorrência e suas limitações reais.
5. Exemplos de pedidos e respostas esperadas no Telegram.
6. Testes executados e resultado.
7. Pendências, configurações necessárias e passos de implantação separados da implementação.

O trabalho está concluído quando os fluxos suportados possuem contratos claros, proteções no backend, resultados verificáveis e testes de regressão; operações incertas ou conflitantes devem ter tratamento explícito e recuperável.

## 13. Referências técnicas

- Google Sheets — append: https://developers.google.com/workspace/sheets/api/reference/rest/v4/spreadsheets.values/append
- Google Sheets — leitura e escrita de valores: https://developers.google.com/workspace/sheets/api/guides/values
- Google Sheets — operações em lote: https://developers.google.com/workspace/sheets/api/guides/batch
- Google Sheets — batchUpdate: https://developers.google.com/workspace/sheets/api/reference/rest/v4/spreadsheets/batchUpdate

`values.append` acrescenta após a tabela lógica detectada no intervalo fornecido; não preenche necessariamente a primeira lacuna da aba. `batchUpdate` permite aplicar as suboperações válidas de uma requisição em conjunto, mas não cria uma transação distribuída com PostgreSQL nem impede alterações concorrentes de outros editores.

## 14. Andamento da implementação

### Etapa 2 implementada e regressão final (13/11/2026)

- [x] Etapa 1: testes manuais aprovados e regressões automáticas concluídas.
- [x] Etapa 2: schema semântico e catálogo implementados e testados automaticamente.
- [x] Etapa 2: validação manual da nova versão aprovada pelo usuário em 13/11/2026.
- [x] Etapa 3: busca paginada e métricas com filtros consistentes; testes manuais e automáticos aprovados em 13/11/2026.
- [x] Etapa 4: testes manuais aprovados e regressões automáticas concluídas em 27/11/2026.
- [ ] Etapa 5: implementação ativada no desenvolvimento em 27/11/2026; testes manuais pendentes.

Fechamento da etapa 2 (13/11/2026): usuário confirmou aprovação dos testes manuais. Conferidos o código dos testes e o relatório final: os sete testes de catálogo passaram sem falhas/erros/ignorados. Há cobertura explícita de aliases com caixa/acentos/espaços Unicode, categoria canônica persistida, alias ambíguo recusado e escolha por ID, categoria inativa recusada por alias e ID e removida da listagem, além de idempotência de pedido anterior após inativação. A migração histórica também testa rótulos distintos que normalizam igual sem mesclagem silenciosa. Mantido o resultado da suíte direcionada de 69 aprovados e seis avaliações pagas desabilitadas; não houve alteração de implementação que exigisse repetir os testes. Etapa 2 concluída e pronta para avançar à etapa 3 quando solicitado.

`readFinancialSpreadsheet` ganhou `schema`, com paginação por `sheetId`, locale/timeZone reais, papéis/permissões, nove campos financeiros, tipos, aprovação obrigatória, limites e amostras identificadas como parciais. Três abas por página, até duas linhas por aba e resposta de até 24.000 caracteres; não carrega todas as despesas. Tipos de colunas livres ficam `UNKNOWN`; cabeçalhos inesperados não recebem posições inventadas. Propostas de escrita/limpeza também invalidam se o cabeçalho mudar após a leitura.

`listExpenseCategories` e consulta local de catálogo expõem categorias ativas, IDs e aliases com paginação. O domínio resolve caixa/acentos/espaços, salva a identidade e nome canônico e recusa desconhecidas, inativas ou ambíguas; não cria categoria por variação de linguagem nem usa `Outros` silenciosamente. As instruções dos dois modos e os schemas/políticas das ferramentas foram atualizados. O erro final ao usuário preserva o pedido de esclarecimento da categoria.

V28 importa cada rótulo histórico exato para um ID estável, preservando rótulo, valor e associação à aba e mantendo separadas as colisões normalizadas. Sem histórico, instala dez categorias iniciais documentadas. V29 aplica RLS e política de backend às tabelas novas financeiras e de catálogo. O catálogo permanece separado do mapeamento categoria–aba. A administração de aliases e estado fica no serviço de configuração. A criação pelo Telegram segue o fluxo descrito na seção 8.

Verificação final: **75 testes executados, 69 aprovados, zero falhas/erros e seis avaliações live pagas desabilitadas**. Inclui 23 testes de integridade/schema com PostgreSQL real, sete de catálogo, três de migração/histórico/RLS, dois com aplicação Spring/JPA real, dez do gateway, seis de políticas, sete de roteamento Telegram, dois de aprovação de avisos, um de corpus e oito de fluxos simulados da IA. As seis fixtures antigas de política foram atualizadas ao contrato atual de Google Tasks e passaram. Cobertura adicional: gravação confirmada mas não verificada, fencing de lease expirado, cabeçalho alterado após proposta, ambiguidade por normalização, idempotência após inativação, importação histórica sem mesclagem, banco vazio e ausência de acesso anônimo mesmo após concessão indevida de SELECT.

Logs: `work/setup/finance-final-validation.log`, `work/setup/finance-stage1-fresh-postgres.log` e `work/setup/finance-tool-regression.log`. Comando da suíte final: `mvnw -B -Dgabinete.build.directory=work/finance-validation-build -Dnatural.language.live=false -Dtest=FinanceIntegrityPostgresTests,FinanceCategoryPostgresTests,FinanceCategoryMigrationPostgresTests,FinanceBootPostgresTests,GoogleFinanceSpreadsheetGatewayTests,CalendarNoticeApprovalTests,TelegramApprovalRoutingTests,ApprovalPolicyTests,AssistantEvaluationCorpusTests,NaturalLanguageAssistantTests test`, com `FINANCE_TEST_DB_URL` restrita ao PostgreSQL descartável na porta 15434. Nenhuma avaliação paga foi executada nem houve escrita na planilha real do cliente.

Contrato, decisões de histórico e roteiro manual: `docs/FINANCE_SCHEMA_AND_CATEGORIES.md`.

### Etapa 3 — implementação em desenvolvimento (13/11/2026)

`listExpenses` agora usa período inclusivo opcional, negócio, categoria canônica/alias/ID, trecho literal de descrição, estado de sincronização e UUID. O filtro de descrição é case-insensitive, literal, sem curingas e não remove acentos; categorias inativas continuam disponíveis para consulta histórica e aliases ambíguos exigem ID. A busca usa cursores por `created_at DESC NULLS LAST, id DESC`, páginas de 1 a 50 (padrão 50) e declara fonte/cobertura/`hasMore`; não consulta `COUNT(*)` nem apresenta uma página como total. O cursor é vinculado aos filtros. `NOT_SYNCED` indica somente ausência de confirmação em `sheet_synced_at`, podendo incluir itens ainda pendentes ou incertos.

`getExpenseMetrics` reutiliza os mesmos filtros de período, negócio, categoria e descrição, calculando totais, médias e agrupamentos no backend. Retorna fonte, cobertura total dos registros correspondentes e disponibilidade; consulta vazia mantém disponibilidade com contagem zero. Datas são valores `LocalDate` já resolvidos no fuso do usuário (`America/Sao_Paulo`), sem conversão da data registrada.

A V30 adiciona `expenses.created_at` sem fabricar timestamps para linhas legadas: linhas existentes ficam nulas e aparecem depois das despesas novas, com `creationTimeKnown=false`; novos registros recebem o instante de criação. Foram adicionados índices para ordenação e filtro por categoria/data. As aprovações, aliases ambíguos, categorias inativas, RLS e o fluxo da planilha das etapas anteriores não foram alterados. Compilação e pacote executável terminaram com sucesso; testes automatizados foram pulados e validação manual da etapa 3 ainda está pendente. O banco e o bot de desenvolvimento estão na V30, com a versão da etapa 3 ativa e saudável na porta 8081; produção não recebeu migração nem reinício.

Ambiente dev atualizado em 13/11 às 11:26: backup local `work/setup/finance-dev-before-v28.dump`, migrações V28/V29 aplicadas e health UP na porta 8081. Executa o JAR separado `work/finance-validation-build/gabinete-digital-0.0.1-SNAPSHOT.jar`, mantendo o relay do bot de desenvolvimento. Catálogo dev contém duas categorias importadas do histórico de teste, sem acrescentar padrões que poderiam colidir. Leitura real do schema da planilha de teste aprovada: READY, locale pt_BR, três abas (duas SYSTEM e uma MANAGED_EXPENSES), todos os cabeçalhos válidos e os nove campos da aba de despesas. Log `work/setup/finance-live-schema-read.log`; somente leitura, sem IA paga. Produção permanece saudável em 8082 e com o túnel original.

### Validação automática da etapa 1 (13/11/2026)

- Testes manuais: aprovados pelo usuário.
- PostgreSQL 17 descartável, exclusivo em `127.0.0.1:15434/gabinete_finance_tests`; API Sheets simulada com armazenamento e falhas de resposta, sem chamadas Google/LLM.
- 36 testes direcionados aprovados: 17 de integridade/recuperação PostgreSQL, 10 do gateway de planilhas, 7 do roteamento de aprovações Telegram e 2 de aprovação de avisos.
- Cobertura: reexportação idêntica entre instâncias, duas instâncias concorrentes para o mesmo UUID, reserva por categoria para despesas diferentes, timeout após gravação, resultado desconhecido sem repetição, UUID duplicado/divergente, aprovação de célula e exclusão desatualizadas, queda antes/depois da escrita e recuperação da aprovação após confirmação persistida.
- Corrigido: erro de leitura durante reconciliação não pode trocar `UNKNOWN` por `PENDING`; reexportação sempre valida a aba/mapeamento atual. Callback recupera edição confirmada sem executar novamente e converte reserva interrompida/expirada em resultado incerto.
- Banco recriado do zero: todas as 27 migrações aplicadas e validadas; 17 testes de integridade aprovados novamente. A V22 bloqueava ao tentar alterar o histórico já bloqueado pelo Flyway. Novo callback prepara somente a RLS do histórico antes do lock; migrações aplicadas e checksums foram preservados.
- Compilação/testes usam `-Dgabinete.build.directory=work/finance-validation-build`, sem substituir as classes do dev em execução. Logs: `work/setup/finance-stage1-tests.log` e `work/setup/finance-stage1-fresh-postgres.log`.
- A tentativa adicional da suíte antiga `ApprovalPolicyTests` encontrou fixtures desatualizadas (H2/contrato anterior de Google Tasks). As seis verificações foram atualizadas ao contrato atual e aprovadas na regressão final descrita acima.

### Etapa 1 — implementação local (12/11/2026)

- `SYSTEM` e `MANAGED_EXPENSES` continuam protegidas por nome, cabeçalho e mapeamento de `sheetId`. Abas livres criadas pelo bot agora são registradas no PostgreSQL pelo `sheetId` e título; abas antigas sem classificação confiável ficam bloqueadas para escrita genérica. Renomeação e exclusão externas são detectadas antes de aceitar uma nova operação.
- As permissões genéricas exigem `USER_DEFINED` para editar valores, limpar, renomear ou excluir. Formatação continua sujeita a aprovação e limites; `Categorias` permanece bloqueada.
- A exportação persiste uma operação estável por planilha e despesa, com hash dos nove campos e estados `PENDING`, `APPLYING`, `VERIFIED`, `APPLIED_UNVERIFIED`, `UNKNOWN` e `CONFLICT`. Leases no PostgreSQL serializam por categoria e despesa entre instâncias. Após timeout ou queda, uma nova tentativa procura e compara o UUID; se não puder provar o resultado, não faz outro append.
- Uma edição genérica salva, junto à proposta, a identidade da planilha/aba e uma captura dos dados anteriores relevantes com hash. Antes da execução aprovada, relê e compara o estado. Proposta desatualizada é cancelada; execução incerta fica registrada e não é repetida automaticamente. A decisão de aprovação é confirmada em transação curta antes da chamada externa.
- Limitação: Google Sheets não oferece comparação condicional atômica entre leitura e escrita. Uma edição humana ainda pode ocorrer no intervalo muito curto entre a pré-checagem e a chamada de escrita; a pré-condição reduz o risco, mas não elimina essa corrida.
- A compilação Maven do código principal passou com `-DskipTests compile`. Os testes comportamentais não foram executados nesta etapa. A migração `V27__finance_spreadsheet_integrity.sql` e as regressões precisam ser aplicadas/validadas antes de publicar; nenhuma alteração foi publicada no Render nem feita na planilha real.


### Preparação para validação (13/11/2026)
- Duplicidade Flyway resolvida: migração financeira renumerada para V27, preservando Java V25/V26. Artefato SQL antigo removido de target/classes.
- Aplicação atual iniciada em localhost:8081 no banco gabinete_digital_dev. Flyway validou 27 migrações e aplicou V27 com sucesso. Health UP.
- Planilha exclusiva de teste criada e configuração local READY. Produção permanece em 8082.
- Acesso Telegram dev ainda pendente: ngrok desta conta usa o mesmo domínio fixo para túneis extras; túnel experimental removido para preservar produção. Backend dev está com envio/workers Telegram desativados até definir acesso separado.


- 13/11: acesso Telegram dev configurado por getUpdates (relay local exclusivo de @devgabinetedigitalbot), sem túnel adicional. Backend 8081 com workers/envio habilitados; resumos automáticos desabilitados. Scripts temporários em work/setup/start-finance-dev.ps1 e finance-dev-relay.ps1. Não iniciam automaticamente após reinício. Aguardando teste /start pelo usuário.


### Fechamento da etapa 3 (13/11/2026)

Usuário aprovou os testes manuais de filtros, paginação, totais, médias, sincronização, última despesa cadastrada e busca vazia. Suíte automática final: 79 testes, 73 aprovados, zero falhas/erros e seis avaliações pagas desabilitadas. Quatro testes novos em FinanceSearchPostgresTests cobrem paginação com empate e legados, inserção concorrente mais recente, descrição literal, métricas, sincronização, vazio, negócio/categoria/UUID, datas inclusivas, última criação e cursor incompatível. Regressões das etapas anteriores e migrações até V30 passaram em PostgreSQL 17 isolado na porta 15434. Corrigida a expectativa antiga de versão 29 no teste de migração e a fixture de negócio com normalized_name obrigatório; nenhuma correção do código de produção foi necessária. Log: work/setup/finance-stage3-tests.log. Etapa 3 concluída; etapa 4 iniciada em desenvolvimento em 13/11/2026. Nenhuma migração ou alteração da etapa 4 foi aplicada à produção.

### Etapa 4 — implementação em desenvolvimento (13/11/2026)

#### Correção do teste manual 4 (15/11/2026)

- Teste manual de troca de categoria falhou: `ValidacaoE4 A`, R$ 45,00, ficou nas duas abas. A operação `969f4101-9c36-38c5-ae02-55b8ee670cd4` estava em `CONFLICT`, não concluída. A operação anterior dessa despesa já estava `SYNCED`.
- Causa: a busca global rejeitava duas ocorrências do UUID imediatamente após gravar o destino, impedindo remover a origem. Agora a movimentação aceita temporariamente origem/destino aprovados e confere seus snapshots; duplicatas na mesma aba, terceira aba e dados divergentes continuam bloqueados.
- Regressão `ExpenseCategoryMoveTests` reproduziu a falha com a regra antiga (`SpreadsheetSyncException: Duplicate UUID`). Com a correção, movimentação normal, retomada com destino já gravado, repetição idempotente e destino divergente passaram. Suíte direcionada: 11 testes, zero falhas/erros, incluindo 10 testes existentes do gateway. Logs: `work/setup/finance-e4-reproduce.log` e `work/setup/finance-e4-category-tests.log`.
- Reconciliada somente a operação em conflito no dev usando o worker corrigido. UUID preservado: `73593548-8b61-3d40-b22b-f8d968c7b55d`. Resultado `SYNCED`: Alimentação 0 linhas desse UUID; Gasolina 1 linha, R$ 45,00. Resumo relido e comparado às métricas do banco: 5 despesas, R$ 110,64, média R$ 22,13; Alimentação 4/R$ 65,64 e Gasolina 1/R$ 45,00. Log: `work/setup/finance-e4-repair.log`.
- Build dev corrigido: `work/finance-e4-category-fix`. Produção não foi alterada. Etapa 4 permanece aguardando conclusão dos demais testes manuais.

`updateExpense` e `deleteExpense` geram proposta com snapshot antes/depois, UUID e versão esperada; o Telegram exibe os dados e exige aprovação. A aplicação usa comparação de versão e grava a alteração local, auditoria e intenção durável de sincronização na mesma transação. Exclusão é lógica (`deleted_at`/`deleted_by_action_id`) e foi removida das consultas, métricas e exportações. Aprovações desatualizadas são canceladas e callbacks repetidos não aplicam a mutação novamente.

A reconciliação da planilha localiza UUID nas abas financeiras gerenciadas, valida cabeçalhos e conteúdo, e usa os mesmos leases de categoria/despesa da exportação. Mudança de categoria grava e confere o destino antes de remover a origem; duplicatas ou conteúdo divergente param em conflito para conferência. O outbox retoma falhas do Google sem repetir a alteração do domínio e atualiza o resumo após sincronizar.

A V31 foi aplicada somente ao PostgreSQL de desenvolvimento (`gabinete_digital_dev`, porta 15433), após backup em `work/setup/finance-dev-before-v31-20261113.dump`. Build executável em `work/finance-stage4-final-build`; backend dev saudável em 8081. Compilação e inicialização/migração foram verificadas; testes automatizados não foram executados e os testes manuais da etapa 4 ainda estão pendentes. Produção continua em 8082 e não recebeu V31 nem a versão da etapa 4.


### Painel financeiro — implementação local (15/11/2026)

Layout escuro na aba Resumo: três indicadores, gastos por categoria/dia e últimos oito lançamentos. Fonte limitada às despesas ativas sincronizadas no período mensal. Cabeçalhos e proteções preservados; gráficos reutilizados nas atualizações. Tema das abas financeiras aplicado somente após conferir mapeamento e cabeçalho. Detalhes, ativação e limitações em FINANCIAL_DASHBOARD.md. Implementação local com testes isolados; publicação e conferência visual no Google Sheets ainda não realizadas.

### Validação manual da etapa 4 (27/11/2026)

Usuário confirmou que todos os testes manuais da etapa 4 passaram, incluindo a movimentação de categoria após a correção. Validação automática complementar e regressões em PostgreSQL isolado registradas abaixo.


Resultado final: 83 testes, 77 aprovados, zero falhas/erros e seis avaliações live pagas desabilitadas. Cobertura complementar em FinanceIntegrityPostgresTests: aprovação desatualizada recusada sem exclusão/outbox, exclusão lógica com vínculo de auditoria à ação, reprocessamento sem segunda mutação e retry durável após falha com preservação da versão. ExpenseCategoryMoveTests cobre retomada após escrita no destino, idempotência e divergência. FinanceSearchPostgresTests cobre exclusões fora de consultas/métricas. Regressões das etapas 1–3, gateway, políticas, roteamento Telegram e fluxos simulados aprovadas; migrações até V31 aplicadas/validadas no PostgreSQL 17 descartável (15434). Ajustadas apenas fixtures e expectativa de versão de migração; nenhuma alteração no código da aplicação. Log: work/setup/finance-e4-regression.log. Etapa 4 concluída e pronta para avançar à etapa 5 mediante solicitação. Produção e dados dev não foram alterados nesta validação.

### Categorias padrão e preparação da publicação (28/11/2026)

- V33 adiciona por migração versionada as dez categorias padrão definidas em `FINANCE_SCHEMA_AND_CATEGORIES.md`. A operação é repetível, conserva IDs canônicos ativos, aliases, categorias próprias, associações e histórico; colisões, nomes ambíguos e categorias inativas interrompem a carga para decisão explícita. As instruções financeiras documentam os exemplos de classificação e respeitam categoria expressamente escolhida e criação pelo Telegram.
- O gateway de planilhas escreve os nove campos na primeira linha livre do ledger oculto de Resumo, sem `append`; regressões verificam cabeçalho BI:BQ e reutilização da primeira lacuna. O JAR em execução no dev foi identificado em `work/finance-summary-ledger-fix`; a classe do gateway bate com a correção recente, incluindo o lançamento de R$ 190,00 abaixo do cabeçalho. O pacote candidato foi construído separadamente em `work/finance-production-release` e contém a V33 e essa implementação.
- Validação de release V34: 70 testes financeiros executados em PostgreSQL 17 descartável (15434), zero falhas/erros/ignorados; inclui listagem com exatamente as dez categorias padrão, preservação de vínculos históricos e categorias próprias. Pacote Spring Boot 4.1.1 concluído com `BUILD SUCCESS`. Log: `work/setup/finance-category-production-release-v34.log`.
- Suíte integral do repositório também foi tentada: 250 testes, zero falhas de asserção, 90 erros de inicialização e 23 ignorados. A causa encontrada é a migração histórica V15 de índice parcial, cuja sintaxe não é aceita pelos contextos H2 de testes; os testes financeiros direcionados acima passaram em PostgreSQL real. Log: `work/setup/finance-production-regression.log`.
- Banco de produção Supabase sa-east-1 migrado de V26 para V34 em 28/11/2026; as oito migrações foram validadas e aplicadas. A V34 inativou apenas os IDs estáveis V28 de `Impostos`, `Outros`, `Serviços` e `Trabalho`, sem apagar linhas nem relações. A auditoria confirmou exatamente dez categorias ativas (as padrão), quatro legadas inativas, zero despesas vinculadas às legadas e nenhuma operação financeira pendente. Não foi importado dado de desenvolvimento. O serviço Render permanece suspenso; último deploy preservado para rollback: `dep-dbfugvsipgvc73dulta0`, commit `0bba531573c1a1e61f9064949459e2ddd12e32cf` (26/10/2026).
- Backup do schema `public` de produção: `work/production-recovery-20261128/supabase-public-2026-11-28.dump` (91.072 bytes; SHA-256 `DBF501B55DB190802EDA10A57F397A4F0CBB5FDCD08A86AD89298B45E9B1DBE7`). O arquivo foi listado/validado por `pg_restore` versão 17 e teve ACL local restrita. Para recuperar em uma base vazia compatível: `pg_restore --clean --if-exists --no-owner --no-acl --schema=public --dbname="$DATABASE_URL" <arquivo.dump>`; validar o destino e a conexão antes de executar. Backup da planilha pré-publicação: cópia Drive `Gabinete Digital — Financeiro — backup pré-publicação 2026-11-28`, [abrir cópia](https://docs.google.com/spreadsheets/d/1De1TGHeHAmAeCHRBFakkocu7ilwOUx4kUeXfsh_vDx0/edit?usp=drivesdk); abas e intervalos de valores foram comparados ao original.
- **Planilha de produção consolidada:** a pessoa responsável confirmou que as quatro linhas da aba de teste podiam ser descartadas; a cópia de segurança foi mantida. Depois de comparar a origem com o backup e verificar que o banco não tinha despesas, o gateway instalou o painel e o ledger na planilha [Gabinete Digital — Financeiro](https://docs.google.com/spreadsheets/d/17cyJ33C7FG5f9pZj0jRcvrvi_KzPrn-zyDsiHjEKWJk/edit), conferiu a gravação e removeu `Categorias` e `Teste financeiro 2`. A cópia [Gabinete Digital — Financeiro — backup pré-publicação 2026-11-28](https://docs.google.com/spreadsheets/d/1De1TGHeHAmAeCHRBFakkocu7ilwOUx4kUeXfsh_vDx0/edit?usp=drivesdk) permanece preservada. A original agora tem somente a aba `Resumo`, os três gráficos, filtros (incluindo período personalizado), células de data, cabeçalho/ledger oculto BI:BQ e as nove colunas de despesa. Antes do teste de lançamento, o painel exibia R$ 0,00 e zero lançamentos, iguais ao banco.
- OAuth de produção renovou e permitiu a consolidação real apesar do access token anterior expirado. `.env.server` ativa `GOOGLE_SHEETS_SINGLE_SUMMARY=true`; a chave original `GOOGLE_OAUTH_ENCRYPTION_KEY` e as demais variáveis foram preservadas, conforme cópia e hash de recuperação.
- Artefato publicado: `work/finance-production-release-v34/gabinete-digital-0.0.1-SNAPSHOT.jar`, instalado em `target/gabinete-digital-0.0.1-SNAPSHOT.jar`; SHA-256 `E9FEB4383A4EB395034EB3C4A9312D4CE8B4056AD7D32F925CEF2F4036962A1A`. O candidato preserva a correção que grava abaixo do cabeçalho oculto, inclui V34 e o verificador de catálogo de manutenção. O JAR publicado antes de V34 foi preservado em `work/production-recovery-20261128/workspace-target-before-v34.jar` para rollback, além do backup anterior do Render.
- **Servidor local ativo:** validação de configuração e identidade confirmou `@gabinetevirtualbot`. A tarefa agendada `GabineteDigitalServer` está habilitada e em execução no logon do Windows. Backend V34 saudável em `127.0.0.1:8082` (HTTP 200/UP); ngrok ativo em `127.0.0.1:4040`, encaminhando para `https://darkroom-stonewall-bubbling.ngrok-free.dev`. O supervisor registrou `Webhook confirmado`; V34 foi aplicada e o modo de manutenção validou exatamente dez categorias ativas. Render continua suspenso. Após o reinício, houve espera temporária por uma resposta da API Telegram; o supervisor recuperou, iniciou backend e túnel e confirmou o webhook. Para a inicialização diária da BIOS às 6h, a tarefa começa após o logon automático do Windows.
- **Teste real pendente do usuário:** enviar no Telegram `Quais categorias posso usar?`, conferir as dez categorias padrão, então registrar uma despesa única de R$ 1,23 em Veículo com descrição exclusiva. Aprovar a mudança para Transporte e depois aprovar a exclusão. Após cada fase, confirmar no banco/planilha UUID único, categoria e Resumo; no fim, total/quantidade devem voltar à referência inicial, salvo lançamentos reais concorrentes. Ainda não foi enviado lançamento de validação pelo usuário, portanto não declarar a publicação funcional completa até fechar esse teste ponta a ponta. `getWebhookInfo` excedeu o timeout da API durante a conferência final; o supervisor, contudo, reportou sucesso no `setWebhook` e os endpoints locais de saúde estão normais.
