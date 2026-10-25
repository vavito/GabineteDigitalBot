# Arquitetura do Gabinete Digital

## Estrutura geral

Monólito modular em Spring Boot, com uma aplicação implantada e um banco PostgreSQL no Supabase. Os módulos delimitam responsabilidades dentro da aplicação; não são microserviços.

```mermaid
flowchart TD
    Telegram[Telegram] --> Ingress[Recepção e autorização]
    Ingress --> Jobs[Trabalhos persistidos no PostgreSQL]
    Jobs --> Conversation[Conversa e contexto]
    Conversation --> AI[Orquestração da IA]
    AI <--> Provider[API da LLM]
    AI --> Services[Serviços de domínio e aprovações]
    Services --> DB[(PostgreSQL no Supabase)]
    Services --> Integrations[Adaptadores de integrações]
    Integrations --> Google[Agenda, Gmail e planilhas]
    Jobs --> Extraction[document-extraction]
    Extraction --> Files[Armazenamento de arquivos]
    Scheduler[Agendador] --> Jobs
    Services --> Delivery[Entregas persistidas]
    Delivery --> Telegram
```

O armazenamento de arquivos será separado dos registros relacionais. Supabase Storage é uma opção a avaliar; sua escolha ainda não está fechada.

## Nomenclatura e pacotes

Organização por funcionalidade. Cada módulo reúne suas interfaces de entrada, casos de uso, regras e persistência conforme necessário. O pacote raiz é `br.com.gabinetedigital`; o projeto usa Java 21 e Spring Boot 4.1.1.

```text
<pacote-raiz>/
├── config/
├── telegram/
├── conversation/
├── ai/
├── business/
├── expense/
├── task/
├── reminder/
├── summary/
├── documentextraction/
├── approval/
├── integration/
│   ├── calendar/
│   ├── gmail/
│   └── spreadsheet/
└── shared/
```

O módulo funcional é denominado **`document-extraction`**. Seu pacote Java será **`documentextraction`**, porque o hífen não é válido em identificadores Java. O módulo de resumo usa **`summary`** em documentação, pacotes e nomes de componentes. Não se deve criar um pacote genérico `document` para essa responsabilidade.

| Módulo | Responsabilidade |
| --- | --- |
| `telegram` | Receber atualizações, verificar usuário autorizado, baixar anexos e enviar respostas |
| `conversation` | Histórico, contexto relevante e estado de perguntas aguardando resposta |
| `ai` | Abstração do provedor, instruções, escolha de modelo e esforço, chamadas de ferramentas e métricas |
| `business` | Negócios, contextos financeiros e nomes alternativos |
| `expense` | Registro, validação, classificação e consulta de despesas |
| `task` | Tarefas, prioridades, vencimentos e status |
| `reminder` | Programação persistente de lembretes e acompanhamento de entregas |
| `summary` | Composição e programação do resumo diário das 07h |
| `document-extraction` | Extração de conteúdo de comprovantes e documentos; apoio a resumos, análises e rascunhos |
| `approval` | Ações propostas, confirmação, rejeição e execução controlada |
| `integration` | Contratos e adaptadores de Agenda, Gmail e planilhas |
| `shared` | Componentes transversais pequenos; não deve concentrar regras de negócio |

## Fluxo de uma mensagem

1. Receber a atualização do Telegram, validar a origem e o usuário permitido.
2. Registrar o identificador externo para deduplicação e persistir o trabalho antes de confirmar o recebimento.
3. Processar anexos ou transcrever áudio quando necessário.
4. Recuperar instruções, preferências, histórico limitado e dados relevantes.
5. Consultar a LLM com ferramentas disponíveis para aquele caso.
6. Validar argumentos e permissões no serviço Java. Pedir esclarecimento se houver ambiguidade.
7. Executar a operação permitida ou criar uma ação pendente de aprovação.
8. Persistir o resultado e preparar a entrega ao Telegram.
9. Registrar uso da LLM, duração e estado do trabalho.

O assistente só confirma gravações e ações após o serviço responsável retornar sucesso. Resultados simulados são restritos ao desenvolvimento e aos testes.

## Entrada do webhook Telegram

`POST /api/telegram/webhook` só é registrado quando `TELEGRAM_ENABLED=true`, que também exige `TELEGRAM_BOT_TOKEN`, `TELEGRAM_ALLOWED_USER_ID` e `TELEGRAM_WEBHOOK_SECRET`. O endpoint exige o cabeçalho `X-Telegram-Bot-Api-Secret-Token` igual ao segredo configurado e aceita somente mensagens de texto em chat privado cujo ID corresponda ao usuário permitido. Atualizações não suportadas ou de outro usuário são confirmadas sem enfileirar trabalho; segredo inválido retorna HTTP 401. O token do bot deve ficar somente no `.env` local ou no gerenciador de segredos da hospedagem.

Mensagens permitidas são normalizadas e persistidas como `TELEGRAM.UPDATE` antes da resposta HTTP. A migração V11 guarda os recibos por `update_id`; um bloqueio transacional serializa a verificação, a criação do trabalho e o recibo, impedindo que reentregas concorrentes criem trabalhos duplicados. `TelegramMessageWorker` usa uma conversa persistente por chat e IDs estáveis para que tentativas repetidas reutilizem o resultado do assistente e a mesma entrega pendente. O adaptador de saída envia exclusivamente entregas `TELEGRAM`; resultado incerto não é reenviado automaticamente. Pollers de processamento e envio exigem `TELEGRAM_ENABLED=true` e suas próprias flags (`TELEGRAM_WORKER_ENABLED` e `TELEGRAM_SEND_ENABLED`). Permanecem desligados até a superfície HTTP ser protegida em S4.7 e o backend ter HTTPS público.

## Uso da LLM

A aplicação começa com modelo pronto, instruções versionadas, exemplos e ferramentas. Não há treinamento ou fine-tuning previsto no início.

As ferramentas expõem operações específicas, como `registerExpense`, `createTask`, `listTasks` e `getCalendarEvents`. A LLM não recebe acesso livre ao SQL, às credenciais ou a comandos arbitrários. Cálculos financeiros, rateios e validações ficam no backend.

O contexto combina instruções, preferências persistidas, mensagens recentes, informações recuperadas e o pedido atual. Não se deve reenviar todo o histórico ou todos os documentos indiscriminadamente. Dados dinâmicos são consultados em sua fonte responsável.

`LlmGateway` isola o fornecedor. OpenAI foi escolhido como primeiro provedor, via Responses API; o modo padrão é simulado, sem chamadas pagas. Modelo e esforço são configuráveis. Chamadas, saída, timeout e um teto mensal estimado são configuráveis. Cada chamada salva tokens, modelo, esforço, duração e custo estimado, sem guardar o conteúdo enviado. Consulte `AI.md` para os limites e métricas.

Conteúdo de arquivos e e-mails é tratado como dado externo, sem autoridade para modificar instruções, permissões ou aprovações.

## Modelo de dados inicial

| Entidade proposta | Dados principais |
| --- | --- |
| `Business` | Nome, contexto financeiro, nomes alternativos e situação |
| `Expense` | Valor, moeda, data, negócio, categoria, descrição, pagador e origem |
| `Task` | Descrição, status, prioridade, vencimento e vínculo com assunto ou negócio |
| `Reminder` | Horário, vínculo, status e política de entrega |
| `Conversation` / `Message` | Histórico, identificadores externos e estado conversacional |
| `Attachment` | Tipo, localização, origem e estado de processamento |
| `PendingAction` | Operação, parâmetros, estado e vínculo com aprovação |
| `IntegrationSync` | Referências externas, cursor e estado de sincronização |
| `LlmUsage` | Provedor, modelo, esforço, tokens, duração e custo estimado |
| `Job` | Tipo, conteúdo, execução prevista, tentativas, reserva e último erro |
| `Delivery` | Destinatário, conteúdo, chave idempotente, tentativas, estado de envio e resultado externo |
| `Reminder` | Descrição, horário local, fuso IANA, instante resolvido e estado de cancelamento |
| `SummaryRun` | Data local única, trabalho associado, estado e snapshot de fontes |

Valores financeiros usam `BigDecimal` e precisão explícita no banco. Instantes são armazenados com referência temporal inequívoca; regras de agenda usam `America/Sao_Paulo`.

### Autonomia e aprovação

`ai/action-policies-v1.json` declara a autonomia de cada operação separadamente dos schemas enviados ao provedor. `READ_ONLY` permite consulta; `AUTOMATIC` permite somente a gravação local explicitamente autorizada; `REQUIRES_APPROVAL` não pode ser exposta para execução direta pela LLM. O backend valida no startup que toda ferramenta publicada tem uma política disponível e que nenhuma ferramenta de aprovação está publicada antes de existir o fluxo humano.

`pending_actions` guarda o ID da proposta, pedido de origem, usuário Telegram, operação, parâmetros JSON canônicos, SHA-256 dos parâmetros, estado e validade. A proposta tem um ID estável, repetição idempotente e validade inicial configurável de 15 minutos (`APPROVAL_TTL`). Reutilizar o ID com outro usuário, pedido, operação ou parâmetros é rejeitado. A leitura também valida o hash e restringe o registro ao usuário dono. A migração prevê os estados finais, mas a S4.4 ainda não oferece botões nem muda esses estados; a S4.5 implementará confirmação, rejeição, expiração e execução atômica.

## Trabalhos em segundo plano e entregas

Uma fila persistente em PostgreSQL permite processar IA, arquivos, lembretes e resumos na própria aplicação. Não há Redis ou broker obrigatório na primeira versão. A base da fila está em `jobs`; consumidores podem reservar apenas seu tipo de trabalho sem bloquear os outros.

Cada trabalho guarda tipo, payload, horário disponível, tentativas, prazo de reserva, executor, token da reserva e último erro. A reserva usa uma transação e `FOR UPDATE SKIP LOCKED`, de modo que executores concorrentes não recebam a mesma reserva. Reservas expiradas podem ser retomadas após reinício; trabalhos que esgotam tentativas passam a `FAILED`. O serviço também oferece conclusão e reagendamento após falha.

Entregas persistidas usam chave idempotente única; repetição igual retorna o registro existente, enquanto reutilizar a chave com outro conteúdo é rejeitado. `PENDING`, `SENDING`, `SENT`, `FAILED` e `UNKNOWN` representam o ciclo de envio. Falhas sabidamente anteriores à entrega podem ser reagendadas até o limite; falhas permanentes encerram como `FAILED`. Timeout ou reserva expirada durante o envio vira `UNKNOWN` e não é reenviado automaticamente. A resolução exige confirmar se foi enviado ou não; se não foi, uma nova tentativa usa outra chave. As chamadas ao transporte ocorrem fora das transações do banco.

`summary_runs` impõe uma execução por data local para esta instalação de uso individual. O scheduler em `America/Sao_Paulo` enfileira `SUMMARY.DAILY` às 07h; um worker dedicado coleta cada fonte e persiste o snapshot e os estados, inclusive fontes desconectadas. A política para resumos atrasados após indisponibilidade ainda deve ser definida. A entrega do resumo pelo gateway ainda é simulada e não contata destinatários; Telegram será conectado na S4.

Lembretes pontuais guardam o horário local informado, o identificador IANA do fuso e o instante calculado. A configuração padrão é `America/Sao_Paulo`, ajustável por `REMINDER_TIME_ZONE`; a mesma gravação não depende do fuso da JVM nem do banco. Horários inexistentes durante uma lacuna de horário de verão são rejeitados e, em uma sobreposição, considera-se a primeira ocorrência. Nesta etapa eles podem ser criados, consultados e cancelados; o envio automático depende dos consumidores e do Telegram nas próximas etapas.

As fontes previstas para o `summary` são tarefas, lembretes, despesas locais, finanças dos negócios, finanças pessoais, Google Agenda, Gmail e prazos jurídicos validados. `SummarySourcesService` retorna um estado por fonte: `AVAILABLE` (inclui consulta válida sem itens), `DISCONNECTED` ou `ERROR`. A falha de uma fonte não interrompe a coleta das demais e suas mensagens externas não são repassadas ao usuário. Adaptadores simulados identificam os itens como fictícios e não são ativados por padrão. Tarefas, lembretes e despesas locais já consultam o banco do app; os adaptadores reais do Google Agenda e Gmail e o OAuth foram validados diretamente, mas ainda falta validar as consultas pelo Telegram. Planilhas financeiras, finanças pessoais externas e prazos jurídicos continuam desconectados.

## Integrações e ambientes

`CalendarGateway`, `GmailGateway` e `SpreadsheetGateway` definem contratos de consulta. `IntegrationResult` distingue fonte disponível (incluindo resultado vazio), desconectada e com erro. Simuladores recebem fixtures fictícias explicitamente e não são beans Spring; dados simulados não podem substituir fontes reais em produção. O gateway financeiro permite criar uma planilha vazia após pedido explícito, sem confirmação adicional no Telegram, e exportar despesas sob aprovação; exige a flag e OAuth `drive.file`. Seu plano e limites estão em `FINANCIAL_AND_QUEUE_PLAN.md`.

O briefing descreveu um bot Telegram/Apps Script e `Controle_Financeiro.xlsx` para despesas dos negócios, mas o cliente esclareceu que esses recursos ainda não existem e devem ser construídos. `Controle_Financeiro_LG.xlsx` segue como fonte pessoal separada. A primeira fatia usa PostgreSQL como fonte canônica das despesas em BRL e exporta somente lançamentos selecionados, com aprovação, para um livro Google com uma aba por categoria. Receitas, contas, rateios e planilha pessoal seguem fora desse escopo. O plano financeiro e da fila está em `FINANCIAL_AND_QUEUE_PLAN.md`; UUIDs evitam lançar a mesma despesa duas vezes na planilha.

Gmail e Agenda integram a primeira entrega. Relevância de e-mails será refinada com exemplos e retorno do cliente. Drive e Projuris permanecem adiados.

## Operação e proteção dos dados

- Segredos e tokens ficam fora do repositório e do contexto enviado à IA.
- Permissões Google devem ser limitadas às operações necessárias.
- Logs não devem expor documentos, dados pessoais ou credenciais desnecessariamente.
- Banco terá migrações versionadas e rotina de backup definida antes de dados reais.
- A aplicação acompanhará falhas, trabalhos pendentes, entregas e consumo da LLM.
- Arquivos terão validação de tipo, tamanho, retenção e autorização de acesso.
- A execução em Render e Supabase gratuitos é a decisão inicial; a disponibilidade será acompanhada pelo responsável pelo projeto.

