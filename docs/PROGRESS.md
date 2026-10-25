# Progresso da implementação

O status por tarefa, as sprints e os bloqueios são acompanhados em [KANBAN.md](KANBAN.md). Este arquivo registra os marcos técnicos e a evidência de validação.

## Base implementada

- Java 21, Spring Boot 4.1.1, Maven Wrapper e pacote `br.com.gabinetedigital`.
- Organização inicial por funcionalidade; limites futuros identificados com `package-info.java`.
- Nomes `summary` e `documentextraction` (módulo funcional `document-extraction`).
- PostgreSQL por variáveis de ambiente, migrações Flyway e validação de esquema pelo Hibernate.
- Docker Compose opcional para PostgreSQL local com porta restrita ao loopback.
- Cadastro e consulta de negócios, despesas e tarefas; conclusão de tarefas.
- Validação de campos, valores com `BigDecimal`, referências a negócios e proteção contra reprocessamento duplicado.
- Erros HTTP estruturados e endpoint de saúde.
- Testes HTTP de fluxos de domínio e migração em banco de teste H2.

## Limites atuais

A API é local e não possui autenticação nesta etapa. Não implantar publicamente antes da tarefa S4.7. Há modo simulado e adaptador OpenAI implementados. Após adicionar créditos, uma consulta real de negócios foi validada. Entrada, processamento de texto e envio de resposta Telegram estão implementados atrás de flags, mas aguardam HTTPS para validação real. Integração Google, processamento de arquivos e aprovações continuam pendentes.

H2 em modo PostgreSQL permite testes sem Docker, mas nao substitui validacao em PostgreSQL real; a suite tambem foi executada em PostgreSQL isolado. Rateios, correcoes e filtros adicionais ainda sao incrementos futuros. Aliases ja foram implementados.

## Validação realizada

Na base inicial, cinco testes passaram. A camada de IA ampliou a cobertura e a etapa de memoria passou com **34 testes**, incluindo migracoes V1–V3, chamadas HTTP, isolamento financeiro, validacao de valores, idempotencia, ferramentas permitidas, precisao decimal, continuidade e concorrencia entre mensagens. A suite foi executada com H2 e repetida apontando os servicos e a API para PostgreSQL 17 em container isolado; o teste de upgrade legado usa H2. O contrato Responses usa servidor HTTP local e credencial ficticia, sem chamadas pagas nos testes automatizados.

A etapa de aliases ampliou a suite para **46 testes**, todos passando em H2 e com os servicos/API em PostgreSQL 17 isolado. Inclui migracoes V4/V5, preservacao de nomes existentes, acentos e pontuacao, ambiguidades entre nome e alias, filtro de contexto, inclusao concorrente, limite de aliases/candidatos, contrato HTTP e bloqueio de escritas mesmo apos tentativa do modelo de escolher sozinho no mesmo pedido. Os testes de upgrade legado usam H2.

## Camada de IA implementada

- OpenAI escolhido como primeiro provedor, isolado por `LlmGateway`.
- Adaptador HTTP da Responses API com configuração de modelo, esforço, timeout e limite de saída.
- Modo simulado padrão, sem custo de IA, com comandos determinísticos documentados em `AI.md`.
- Instruções e schemas estritos versionados; ferramentas de registro e consulta de despesas, tarefas e negócios.
- Validação de argumentos e uma tentativa de escrita por mensagem. IDs de operação atribuídos pelo backend.
- Resultados de pedidos persistidos em `assistant_requests`, com proteção contra reenvio e conflito de IDs.
- Loop limitado de ferramentas, contadores conhecidos de tokens e confirmação de escritas baseada no backend.
- Endpoint local `POST /api/assistant/messages`.
- `.env` local importado automaticamente na inicialização. Luna com esforço `xhigh`, saída máxima de 32768 tokens por chamada e timeout de 120 segundos por escolha do usuário; chave deve ser preenchida localmente.

## Memoria de conversa implementada

- `conversationId` opcional na entrada e presente na resposta. Cada mensagem nova recebe seu proprio `requestId`.
- Conversas e mensagens persistidas no PostgreSQL, sem dependencia de memoria da JVM.
- Janela de ate oito turnos anteriores e 24 mil caracteres, com resultados de ferramentas limitados e omissao explicita quando necessario.
- Historico em ordem, separado por conversa, preservando pares completos e IDs de gravacoes anteriores.
- Pedido ativo por conversa, protegido por bloqueio transacional; chamadas a IA nao mantem a transacao de banco aberta.
- Falhas finalizadas liberam a conversa e permanecem no historico. Interrupcoes antes da finalizacao ainda exigem conferencia manual ate a S3.
- Comando `complemento {JSON}` no modo simulado para testar preenchimento de campos sem custo de IA.
- Migracao V3 preserva pedidos antigos sem inventar mensagens que nao haviam sido armazenadas.

Um teste real OpenAI foi feito em instancia e banco separados do ambiente do usuario: o modelo perguntou a prioridade de uma tarefa ficticia; a instancia foi reiniciada; a resposta `Alta.` foi enviada na mesma conversa e resultou em uma tarefa `HIGH`. O reenvio retornou o resultado anterior. A consulta direta ao banco confirmou uma tarefa e quatro mensagens. A primeira resposta usou 843 tokens de entrada e 100 de saida; a continuacao, 1966 e 92. Sao amostras, nao media de consumo.

A memoria nao cria automaticamente preferencias permanentes nem substitui consultas atualizadas ao banco.

## Seguranca do banco

Em 24/10/2026, RLS foi habilitado e forçado nas 27 tabelas do schema `public`, com política de acesso para `gabinete_bot`, o papel JDBC privado da aplicação. Os privilégios de tabela e sequência de `anon` e `authenticated` foram revogados; privilégios padrão futuros foram restringidos. A consulta de validação confirmou RLS ativo para o papel do backend, sem remover seu acesso. O Supabase Security Advisor retornou sem alertas. Flyway V22 foi aplicada no Render pelo deploy `6a3587d`; o health check respondeu `UP`.

## Nomes alternativos de negocios implementados

- Negocios tem nomes normalizados e ate 20 apelidos explicitos, preservando a grafia original para exibicao.
- Inclusao idempotente pela API local e consulta `resolveBusiness` por nome, apelido ou UUID; contexto financeiro opcional.
- Correspondencia exata normalizada, sem escolha por aproximacao ou substring.
- Apelidos compartilhados e colisoes entre nome e alias retornam candidatos e exigem esclarecimento.
- Uma resolucao ambigua ou sem correspondencia bloqueia escritas no restante da mensagem; nova mensagem do usuario permite resolver novamente.
- DTOs de negocios e servico de dominio separam o contrato HTTP da entidade JPA; DTOs de despesas e tarefas permanecem pendentes em S1.8.
- Migracoes V4/V5 criam aliases e preenchem a normalizacao de nomes existentes sem trocar identificadores.

Teste real em instancia e PostgreSQL isolados: dois negocios ficticios compartilhavam `Casa de teste S25`, um pessoal e outro do escritorio. A primeira mensagem retornou os candidatos sem gravar tarefa. A resposta `E a do escritorio.` resolveu a referencia e criou a tarefa associada ao negocio correto. Nenhum dado de negocio do ambiente em uso foi alterado. Uso das duas mensagens: 2489/98 e 4707/194 tokens de entrada/saida, respectivamente; nao representam media de consumo.


S2.8 criou `src/test/resources/evaluation/assistant-text-cases.json` com 13 casos fictícios, em português, e um teste local que valida o formato, IDs únicos, ferramentas implementadas e cobertura das categorias. O corpus cobre pedidos completos, consultas, ambiguidade, campos ausentes, falhas de ferramenta, reenvio, ações não autorizadas e instruções maliciosas contidas em dados. A suíte completa passou com 48 testes, um opcional de avaliação real ignorado por padrão; nenhuma chamada paga foi feita pela suíte padrão.

S2.9 executou 12 cenários reais com Luna `xhigh` no teste opt-in e H2 descartável. Todos passaram: 28.940 tokens de entrada, 1.997 de saída, 43,272 segundos acumulados e US$ 0,0038925 estimados na execução completa registrada. Foram gravadas duas despesas e duas tarefas fictícias; o reenvio não duplicou a tarefa. A falha de ferramenta continua coberta por teste determinístico sem chamada paga. Detalhes em [`EVALUATION_RESULTS.md`](EVALUATION_RESULTS.md).

## Fila persistente

A migração V7 cria `background_jobs`. `JobQueueService` recebe trabalhos tipados, reserva-os com `FOR UPDATE SKIP LOCKED`, limita tentativas, registra tokens exclusivos por reserva e permite concluir ou reagendar após falha. Reservas abandonadas voltam a ser processáveis quando vencem; tentativas esgotadas terminam em `FAILED`. A reserva pode filtrar por tipo para que cada consumidor deixe os demais trabalhos na fila.

Seis testes de fila passaram em H2, incluindo concorrência, reagendamento, tentativas esgotadas e recuperação de reserva. A validação opt-in em PostgreSQL 17 isolado reservou 32 trabalhos sem duplicações em oito threads. A suíte padrão completa passou com 53 testes; ficam ignorados os testes opt-in de LLM real e de concorrência em PostgreSQL.

## Entregas persistentes

A migração V8 cria `deliveries` e sua proteção transacional de idempotência. `DeliveryService` conserva destinatário, conteúdo, canal, estado, tentativas e recibo externo; `DeliveryDispatcher` chama o gateway fora da transação. O gateway padrão é simulado e não envia mensagens reais.

Repetir a mesma chave com o mesmo destinatário e conteúdo devolve a entrega original; usar a chave para conteúdo diferente é rejeitado. Falhas classificadas como seguras podem ser reagendadas até o limite; falhas permanentes encerram o envio. Resultado incerto e reserva expirada durante o envio entram em `UNKNOWN` e não são reenviados automaticamente. A resolução explícita confirma envio ou registra que não foi enviado; nesse último caso, um novo envio requer nova chave.

Dez testes H2 cobrem idempotência concorrente, envio simulado, falha segura e permanente, timeout, reconciliação, expiração e validações. Dois testes opt-in em PostgreSQL 17 isolado confirmaram que 24 criações concorrentes com a mesma chave persistem uma única entrega e que 32 entregas podem ser reservadas concorrentemente sem duplicação. A suíte padrão completa passou com 67 testes (63 aprovados, quatro opt-in ignorados).

## Lembretes persistentes

A migração V9 cria `reminders`, que guarda a hora de parede solicitada, o fuso IANA e o instante resolvido. `REMINDER_TIME_ZONE` configura o fuso padrão (`America/Sao_Paulo`); um lembrete pode substituir o padrão individualmente. Horários inexistentes durante mudança de horário de verão são recusados; uma hora ambígua escolhe sua primeira ocorrência. O `requestId` torna a criação idempotente, e reusá-lo com dados diferentes gera conflito.

A API permite criar, listar por estado, consultar por identificador e cancelar. Seis testes H2 cobrem fuso padrão e explícito, persistência do instante, horário de verão, idempotência, concorrência, consulta, cancelamento e validação. Um teste HTTP cobre o contrato da API. Dois testes opt-in no PostgreSQL 17 isolado verificaram a migração, o instante/fuso persistido e 24 repetições concorrentes criando uma só linha. A suíte padrão completa passou com 76 testes (70 aprovados, seis opt-in ignorados).

Esta etapa persiste e expõe os lembretes, sem enviá-los automaticamente nem criar recorrências. As janelas de atraso foram aprovadas em D7; a validação operacional e as decisões restantes sobre ciência, repetição e escalonamento ainda precedem a ativação.

## Fontes do resumo

`SummaryRequest` representa uma data local e o fuso que define a janela `[início do dia, início do dia seguinte)`. O contrato enumera tarefas, lembretes, despesas, planilhas financeiras dos negócios, finanças pessoais, Google Agenda, Gmail e prazos jurídicos. Cada fonte informa `AVAILABLE`, `DISCONNECTED` ou `ERROR`; `AVAILABLE` com lista vazia significa consulta bem-sucedida sem itens, diferente de fonte desconectada.

`SummarySourcesService` consulta cada adaptador separadamente, inclui estado para todas as fontes previstas e transforma exceções em erro daquela fonte sem expor a mensagem de baixo nível ou interromper as demais. `SimulatedSummarySource` produz dados fictícios explicitamente marcados; não é registrado como bean da aplicação e não pode substituir silenciosamente uma fonte real.

Cinco testes verificam a janela temporal no fuso, ausência de fontes, dado disponível e simulado, resultado vazio, falha isolada, proteção contra vazamento de detalhes de exceção e duplicidade de adaptadores. Nenhuma integração externa está ativa.

Os adaptadores locais estão ativos: tarefas pendentes do app (até 100 itens, incluindo tarefas sem prazo), lembretes agendados dentro do dia local do resumo e despesas cuja data de registro coincide com esse dia (até 100 itens). Todos usam dados persistidos no PostgreSQL e informam `AVAILABLE` mesmo quando a consulta retorna lista vazia. Planilhas de finanças, Gmail, Agenda e prazos jurídicos seguem `DISCONNECTED` até acesso e implementação.

## Resumo diário persistido

A migração V10 cria `summary_runs`, com uma execução por data local e vínculo ao trabalho `SUMMARY.DAILY`. `DailySummaryPoller` verifica o calendário de São Paulo a cada minuto e agenda o trabalho para as 07h; `DailySummaryWorker` reserva somente esse tipo, consulta cada fonte isoladamente e grava um snapshot JSON com os estados e itens disponíveis. A fila mantém tentativas limitadas e reagenda falhas após um minuto.

Quatro testes H2 cobrem agendamento às 07h, virada da data local, persistência do snapshot pelo worker e 24 chamadas concorrentes gerando uma execução. O teste das fontes locais verifica tarefas pendentes, exclusão de concluídas/canceladas, associação ao negócio e data/fuso dos lembretes. Em PostgreSQL 17 isolado, passaram 24 agendamentos concorrentes, 32 reservas simultâneas sem duplicação, reserva seletiva por tipo e consultas locais vazias como disponíveis. A suíte completa passou com 90 testes (81 aprovados, nove opt-in ignorados). A migração V10 foi aplicada ao PostgreSQL local do projeto e a aplicação foi encerrada após validar o esquema.

O worker persiste os itens e os estados das fontes, mas ainda não converte o snapshot em uma mensagem pronta para o cliente nem envia pelo Telegram. A política de execução atrasada segue para S3.6 e o envio depende de S4.6.

## Entrada de mensagens Telegram

A migração V11 cria `telegram_update_receipts` e uma linha de bloqueio para garantir que entregas repetidas ou concorrentes não criem mais de um trabalho. Com `TELEGRAM_ENABLED=true`, `POST /api/telegram/webhook` valida o cabeçalho de segredo do Telegram, aceita somente texto em chat privado do `TELEGRAM_ALLOWED_USER_ID` e grava a atualização como `TELEGRAM.UPDATE` antes de responder. Mensagens não suportadas ou de outros usuários são ignoradas; um segredo ausente ou incorreto retorna 401. O endpoint fica desabilitado por padrão.

Seis testes HTTP H2 verificam persistência antes do ACK, repetição idempotente, repetição conflitante, segredo, usuário, grupo e conteúdo não suportado. Vinte e quatro reentregas concorrentes criaram um único recibo e um único trabalho em PostgreSQL 17 isolado. A suíte padrão passou com 97 testes (87 aprovados, dez opt-in ignorados). A migração V11 foi aplicada ao PostgreSQL local. O bot `@gabinetevirtualbot` foi criado; o token em `.env` foi validado sem ser exposto, e o segredo do webhook foi gerado no mesmo arquivo. As variáveis estão preparadas, mas o webhook segue desligado até o cliente enviar `/start` e o ID numérico autorizado ser configurado.

Após o cliente enviar `/start`, o ID numérico privado foi identificado sem ler ou registrar o texto da mensagem e salvo em `TELEGRAM_ALLOWED_USER_ID` no `.env`. S4.1 está concluída para desenvolvimento. `TELEGRAM_ENABLED` permanece `false`; entrada real aguarda proteção dos endpoints em S4.7 e HTTPS público.

## Processamento e resposta Telegram

`TelegramMessageWorker` reserva somente `TELEGRAM.UPDATE`, valida o payload persistido e associa cada `chat_id` a uma conversa durável. O ID do pedido é estável por `update_id`, então uma repetição do trabalho reutiliza o resultado já salvo pela IA; a chave `telegram:assistant:update:<update_id>` impede criar entregas duplicadas. A resposta é gravada na fila de entregas antes de concluir o trabalho. O `DeliveryDispatcher` pode reservar por canal, assim o consumidor Telegram deixa intactas entregas de outros canais.

`TelegramDeliveryGateway` chama `sendMessage` via HTTPS, separa respostas longas em blocos seguros para o limite por mensagem e trata erros de modo conservador: limite explícito antes do primeiro bloco permite nova tentativa; erro permanente encerra; resposta incerta ou falha após envio parcial vira `UNKNOWN` e não é reenviada automaticamente. O worker e o sender são pollers separados e permanecem inativos por padrão (`TELEGRAM_WORKER_ENABLED=false`, `TELEGRAM_SEND_ENABLED=false`); ambos exigem também `TELEGRAM_ENABLED=true`. No `.env` atual, toda a integração continua desligada.

Testes H2 validam conversa por chat, reprocessamento idempotente, canal de entrega isolado e resposta simulada. Testes de unidade do gateway usam `HttpClient` simulado para validar request, recibo, rate limit e falha em envio multipart; não fizeram rede externa. A suíte completa passou com **102 testes: 92 aprovados, 10 opt-in ignorados**. S4.3 segue **em validação** até S4.7 proteger os endpoints e permitir uma implantação HTTPS para validar o ciclo com o BotFather.

## Política de autonomia e propostas de aprovação

`ai/action-policies-v1.json` é a fonte de política do backend e fica separada dos schemas enviados à LLM. Cada operação tem autonomia `READ_ONLY`, `AUTOMATIC` ou `REQUIRES_APPROVAL`, e disponibilidade explícita. A inicialização falha se uma ferramenta publicada não tiver política correspondente ou se uma ação protegida estiver exposta antes da S4.5. Despesas, tarefas e lembretes podem ser registrados automaticamente conforme o escopo; alterações, conclusões, cancelamentos, exclusões e escritas externas aguardam autorização humana.

A migração V12 cria `pending_actions` com usuário Telegram, pedido de origem, nome da operação, parâmetros JSON com ordenação canônica, SHA-256, status e validade. `ApprovalService` permite apenas operações classificadas para aprovação; a criação é idempotente por UUID, não renova validade em repetição e rejeita troca de dono, pedido, ação ou parâmetros. Consultas são filtradas pelo usuário e revalidam o hash. `APPROVAL_TTL` configura a validade (15 minutos padrão). A S4.4 não implementa botões nem execução após confirmação; esses estados serão aplicados na S4.5.

Quatro testes H2 cobrem o alinhamento entre política e schemas, bloqueio de ferramentas protegidas, persistência/idempotência, vínculo com usuário e pedido, JSON canônico, hash, validade e rejeição de reutilização conflitante. A suíte completa passou com **106 testes: 96 aprovados, 10 opt-in ignorados**. A migração V12 foi aplicada ao PostgreSQL local e o Hibernate validou o esquema. A tentativa de iniciar outra instância HTTP foi encerrada porque a porta 8080 já estava ocupada; nenhum processo existente foi parado.

Definir o valor de `AI_MONTHLY_BUDGET_USD` antes de ativar o teto mensal. Os apelidos reais precisam ser cadastrados conforme `API.md`; os testes de negócio anteriores usaram somente fixtures isoladas.

## Aprovação de tarefa no Telegram

Ao receber uma proposta de concluir tarefa, o assistente não altera o estado da tarefa. O backend cria a proposta vinculada ao usuário autorizado, pedido, parâmetros canônicos e validade de 15 minutos; uma entrega persistida apresenta os botões **Aprovar** e **Cancelar**. O teclado acompanha a chave idempotente da entrega.

O callback do Telegram só é aceito para o usuário autorizado em conversa privada e entra na mesma fila durável com deduplicação por `update_id`. Na aprovação, a proposta e a tarefa são validadas dentro de transação: hash de parâmetros, status pendente e validade. A linha da tarefa é bloqueada durante a conclusão para evitar que propostas simultâneas concluam a mesma tarefa. Cancelamento, expiração, tarefa já resolvida/alterada e callback duplicado não executam a operação novamente. A primeira operação que exige aprovação é apenas `completeTask`; envio de e-mail, exclusões e gravações externas ainda não possuem executor.

A migração V13 adiciona `reply_markup_json` à entrega persistida e foi aplicada ao PostgreSQL local. O teste HTTP ponta a ponta percorre mensagem, criação da proposta, teclado, callback e conclusão, sem chamar OpenAI ou Telegram real. A suíte padrão passou com **110 testes: 100 aprovados e 10 opt-in ignorados**. Os testes focados foram repetidos após corrigir a seleção do construtor do gateway real Telegram.

Para o teste real, foi implementada a configuração `PUBLIC_WEBHOOK_ONLY=true`: a instância retorna 404 para todas as rotas, exceto `POST /api/telegram/webhook`, que continua protegido pelo segredo do Telegram e pela allowlist de usuário. A instância separada esteve em `127.0.0.1:8081`, com HTTPS temporário via ngrok. Pelo túnel, a API interna e o health retornaram 404, e um POST ao webhook sem segredo retornou 401. O webhook recebeu uma atualização pendente, processada no PostgreSQL, e o Bot API confirmou uma entrega. A chamada OpenAI real usou Luna `xhigh`, com 1.175 tokens de entrada, 73 de saída e custo estimado em US$ 0,000154. A pedido do usuário, o webhook foi removido com `drop_pending_updates=false`, a instância 8081 e o túnel foram parados; a API confirmou URL vazia e zero atualizações pendentes. O backend preexistente em 8080, o PostgreSQL em 15432 e as flags comuns do `.env` não foram alterados.

## Entrega agendada de lembretes e resumo — S4.6

`TelegramScheduledNotificationService` consulta lembretes vencidos não cancelados e snapshots diários concluídos, com bloqueio de origem e lotes limitados. A V14 cria `telegram_scheduled_notifications`: um recibo por tipo/UUID de origem, destinatário imutável, vencimento e vínculo à entrega. Recibo e entrega são criados na mesma transação; reprocessamento e recriação do serviço reutilizam o estado persistido. Um snapshot inválido registra falha para investigação sem desfazer lembretes válidos do lote.

O formatador monta mensagens sem LLM: data e fuso, estados das fontes, itens disponíveis, marca de simulação e aviso de redução quando necessário. As disponibilidades aparecem antes dos itens, para que uma fonte extensa não oculte integrações desconectadas ou em erro. O texto cabe em uma mensagem Telegram. `TelegramDeliveryGateway` valida o destinatário contra o usuário configurado antes de qualquer chamada externa, incluindo entregas antigas após uma troca de configuração.

`deliveries.expires_at` impede que uma notificação expirada seja reservada para envio, inclusive depois de recuperação da aplicação ou retentativa. Expiração integra o contrato idempotente e é normalizada à precisão de microssegundos do banco. Cancelar um lembrete também encerra a entrega pendente; envio já iniciado, confirmado ou incerto não pode ser recolhido e causa conflito no cancelamento. A política existente continua diferenciando falha segura, permanente e incerta (`UNKNOWN` sem reenvio automático).

O produtor exige `TELEGRAM_NOTIFICATIONS_ENABLED=true`, além de Telegram e sender ligados. Continua desligado. Em 24/10/2026, o cliente aprovou as janelas D7: 1h para lembretes; até antes das 13h para o resumo das 07h; e 3min após o marco de 30min para aviso do Calendar. Restam validação operacional e decisões sobre confirmação de leitura, repetição/escalonamento e recorrência. Não foram habilitados recorrência, criação de lembretes por ferramenta da LLM nem integrações externas. Configuração e SQL para Beekeeper em [TELEGRAM_NOTIFICATIONS.md](TELEGRAM_NOTIFICATIONS.md).

O cliente aprovou expurgo após sete dias dos trechos Gmail e texto derivado mantidos pelo app. A V23 e o serviço periódico de expurgo agora marcam resultados do assistente, snapshots e entregas; removem trechos/contextos vencidos e preservam as demais fontes do resumo. A rotina também elimina cópias pendentes do outbox de entrega. `mvnw -DskipTests compile` passou; testes não foram executados. O deploy `86f4e44` ficou live, V23 foi aplicada e o health check retornou UP; não havia registros vencidos no banco para verificar a exclusão em conteúdo antigo. A política cobre o banco operacional do app, não mensagens já entregues no Telegram, retenção do provedor OpenAI nem backups de até 30 dias.

A suíte final passou com **121 testes: 111 aprovados e dez opt-in ignorados**, a partir de uma cópia isolada dos fontes sem `.env` ou classes anteriores, pois arquivos no diretório de compilação compartilhado foram recriados durante uma tentativa anterior. Os oito cenários de notificações também passaram no PostgreSQL 17 descartável; cobrem concorrência (24 chamadas), repetição após recriar o serviço, atraso, cancelamento, recuperação de pendências, resumo com falhas de fontes e tratamento de falhas de transporte. O container temporário foi removido. A V14 foi aplicada ao PostgreSQL local e a aplicação de migração encerrou normalmente, sem servidor HTTP, scheduler de resumo, bot, túnel ou IA real. O banco local permanece ativo para inspeção, sem notificações geradas pela migração. S4.6 permanece em validação até o teste real e a validação operacional das janelas D7 aprovadas.

## Contratos Google e financeiros — S6.1

Foram definidos gateways de leitura para Agenda, Gmail e planilhas, com pedidos limitados e registros normalizados. `IntegrationResult` mantém separados consulta disponível (inclusive sem itens), desconexão, falha e dado simulado. Os adaptadores simulados aceitam fixtures fornecidas pelo código e também representam desconexão/falha; não são beans Spring e não usam contas do cliente. O contrato Gmail devolve metadados e trecho limitado, sem envio ou edição; a planilha não possui operação de escrita.

O briefing já informa o fluxo financeiro existente (`bot Telegram → Apps Script → Controle_Financeiro.xlsx`), a planilha pessoal `Controle_Financeiro_LG.xlsx` com abas identificadas em alto nível, as contas XP/Mercado Pago/Santander e a exigência de separar pessoa física, escritório e cada negócio. O mapa de IDs, abas/colunas, fórmulas, categorias, rateios e fonte definitiva segue dependente de acesso autorizado. As planilhas continuam desconectadas no resumo e nenhum dado real foi consultado. Ver `INTEGRATION_CONTRACTS.md`. A compilação Java 21 passou com `-DskipTests` em cópia isolada do projeto; testes não foram executados.

## Política de anexos — S5.1 e D8

O usuário aprovou a política completa em `ATTACHMENTS.md`: bucket privado no Supabase Storage; OGG/MP3/M4A, JPEG/PNG e PDF/DOCX; limite de 20 MB, 10 minutos de áudio e 50 páginas; expiração dos arquivos em 30 dias; exclusão antecipada com confirmação; texto integral extraído não persistido; backups com retenção-alvo de até 30 dias. A retenção do histórico de conversa e dos dados estruturados permanece independente.

A S5.2 implementa entrada Telegram privada e allowlisted, deduplicação persistente, fila com cinco tentativas para anexos, download pelo Bot API, validação do tipo real e upload via credencial de servidor para bucket Supabase privado. O adaptador aceita a chave secret atual `sb_secret_` pelo cabeçalho `apikey` e mantém compatibilidade com a chave legada `service_role`. Metadados ficam no PostgreSQL; a legenda está separada e é eliminada com a falha definitiva/expiração. V15–V17 foram aplicadas no PostgreSQL local. Compilação limpa Java 21 e inicialização controlada com integrações desligadas passaram. A Storage API real foi validada com PDF temporário: upload/download privado HTTP 200, exclusão HTTP 200 e objeto ausente na listagem. Não foram executados testes automatizados nem validado o fluxo pelo bot. S5.2 segue em validação até testar o webhook/worker Telegram. Exclusão antecipada confirmada, processamento de áudio/recibos/documentos, limite efetivo de páginas e verificação de backups continuam pendentes nas tarefas correspondentes.

### S5.3 — transcrição de áudio

Implementado o caminho OGG/Opus → MP3 via FFmpeg, transcrição pela API OpenAI `gpt-transcribe` e encaminhamento ao assistente com o modelo e esforço configurados. O texto reconhecido é transitório: `assistant_requests` guarda o hash do ID do anexo e `conversation_messages` salva somente um marcador. Falhas de transcrição e falhas ao preparar a resposta têm mensagens separadas para reduzir o risco de repetição de uma operação já executada. O modelo não fornece confiança por trecho neste fluxo; idioma não identificado gera pedido de novo áudio e valores, nomes ou datas ambíguos devem ser confirmados pelo assistente.

`AUDIO_TRANSCRIPTION_ENABLED=false` no Render; a chave existente não foi lida nem alterada. Compilação Java 21 passou com testes ignorados. Falta teste real com áudio. O custo de transcrição é por minuto e ainda não está no relatório `GET /api/assistant/usage`; S5.7 deve completar a medição. Nenhum teste automatizado ou chamada paga foi executado nesta etapa.
### Tarefas Google e aviso de compromissos — S6.11 / S4.6

Decisão do cliente: tarefas passam a usar Google Tasks como fonte canônica, mantendo eventos na Google Agenda. A implementação local adiciona gateway Tasks para criação, consulta e conclusão aprovada; o resumo lê tarefas pendentes por essa API; prioridades e vínculos de negócio seguem nas notas. O prazo do Google Tasks é somente data, sem horário. A migração V21 amplia o tipo do recibo de notificação para que avisos Telegram perto de 30 minutos antes de eventos cronometrados sejam idempotentes; os eventos continuam lidos diretamente do Calendar.

`GOOGLE_TASKS_ENABLED=false` por padrão em Render e `.env.example`; requer habilitar Tasks API e gerar novo consentimento OAuth com `https://www.googleapis.com/auth/tasks`. A compilação Java 21 passou. A janela de atraso do alerta Calendar é 3 minutos e consulta a cada 60 segundos. Ainda faltam aplicar V21, fazer deploy, obter a nova autorização e validar pelo bot; testes automatizados não foram executados. Lembretes arbitrários como “me lembre daqui a 2 minutos” continuam indisponíveis pela ferramenta da LLM; o campo de prazo do Google Tasks não aceita horário.
