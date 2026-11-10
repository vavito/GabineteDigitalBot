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

### Etapa 1 — primeira fatia local (04/11/2026)

- Edições genéricas de valores e limpeza agora bloqueiam `Resumo`, `Categorias` e abas identificadas como gerenciadas por cabeçalho ou pelo `sheetId` registrado na coluna D de `Categorias`.
- Renomeação e exclusão de abas financeiras gerenciadas também são bloqueadas no momento da validação e novamente antes da execução aprovada. Formatação continua disponível.
- A exportação localiza o UUID, compara os nove campos da linha e interrompe em caso de duplicidade ou divergência. Depois do `append`, verifica a resposta do Google e relê a linha pelo UUID antes de retornar sucesso.
- Se a chamada tiver resultado incerto, a fila encerra a tentativa sem retentar automaticamente e orienta conferir o UUID antes de pedir nova exportação.
- A compilação Maven com `-DskipTests` passou. Testes comportamentais ainda precisam ser executados; nenhuma alteração foi publicada no Render nem feita na planilha real durante esta etapa.
- O bloqueio concorrente de exportações cobre threads dentro da mesma instância Java. Antes de executar múltiplas instâncias do backend em paralelo, adicionar uma reserva distribuída no PostgreSQL e validar a recuperação de leases.
