# Gabinete Digital

Assistente pessoal de uso individual, com interface no Telegram e backend em Spring Boot. Organiza despesas por negócio, tarefas, pendências, lembretes e um resumo diário às 07h no fuso `America/Sao_Paulo`.

Base implementada com Java 21, Spring Boot 4.1.1 e Maven Wrapper. Inclui API local de negócios, despesas, tarefas e lembretes persistentes com fuso configurável, agendador para compor um snapshot diário às 07h, PostgreSQL, migrações Flyway, camada de IA com modo simulado e adaptador OpenAI Responses, fila persistente e entrada e resposta Telegram protegidas por segredo e usuário autorizado. A autonomia das ferramentas é declarada no backend; concluir tarefa e criar evento na Agenda geram propostas com botões de aprovar/cancelar, validade e execução idempotente após confirmação. `PUBLIC_WEBHOOK_ONLY=true` deixa públicas somente o webhook, o callback OAuth Google, endpoints OAuth protegidos e `GET /actuator/health`, sem detalhes de saúde. A integração Google tem OAuth, armazenamento criptografado dos tokens e adaptadores de Gmail/Agenda; depende de credenciais Cloud e autorização do cliente para funcionar. O resumo, Gmail e IA seguem desligados no Render até validação e decisão de retenção. O fluxo financeiro com planilha/Apps Script ainda será construído.

O assistente ja possui memoria persistente por conversa: reutilize o `conversationId` retornado para continuar um pedido. O historico enviado a IA e limitado e conversas diferentes ficam separadas. Veja exemplos em [AI.md](docs/AI.md).

Negocios tambem aceitam apelidos cadastrados. A resolucao normaliza acentos e espacos; referencias ambiguas geram esclarecimento antes de gravar. Cadastro e exemplos em [API.md](docs/API.md).

## Executar localmente

Requisitos: Java 21 e PostgreSQL (Docker é opcional). Não é necessário instalar Maven.

Copie `.env.example` para `.env` caso o arquivo ainda nao exista. Edite os valores locais e, para OpenAI real, preencha a chave e selecione `AI_PROVIDER=openai`. Nao versione o `.env`.

No PowerShell, a partir da raiz:

```powershell
docker compose up -d
.\mvnw.cmd spring-boot:run
```

O PostgreSQL deste projeto usa `localhost:15432` no Windows, mapeado para a porta `5432` dentro do container. Isso evita conflito com uma instalacao PostgreSQL existente na porta padrao.

O Spring importa `.env` da pasta de execucao como Java Properties; use valores sem aspas. Docker Compose tambem le esse arquivo. Variaveis ja definidas no terminal prevalecem sobre os valores do arquivo.

`DB_PASSWORD` e a senha do usuario PostgreSQL, nao da OpenAI. No banco local novo, Compose cria o usuario `gabinete` com essa senha, e o backend usa o mesmo valor. Pode manter o valor de desenvolvimento fornecido. Se o volume ja foi inicializado, editar `.env` nao altera a senha armazenada no banco. Para usar Supabase ou outro PostgreSQL existente, substitua URL, usuario e senha pelos dados reais daquele banco, usando SSL no Supabase.

A API escuta apenas em `127.0.0.1:8080` por padrão. É uma interface de desenvolvimento, ainda sem autenticação; não altere o bind para exposição pública. Para um teste local via túnel, use uma instância separada com `PUBLIC_WEBHOOK_ONLY=true`, além da autenticação do webhook e do usuário Telegram autorizado. Não há dados de cliente nem carga automática de exemplos.

## Testar e empacotar

```powershell
.\mvnw.cmd test
.\mvnw.cmd package
```

Por padrao, os testes nao precisam de PostgreSQL, Docker ou credenciais: usam H2 e provedor simulado. A suite padrao executa testes H2 e deixa os testes opt-in ignorados (avaliação real da LLM e validações em PostgreSQL). A validação de idempotência concorrente do webhook em PostgreSQL usa `JOB_QUEUE_TEST_DB_URL`, como os demais testes dessa categoria. Os testes de upgrade legado usam H2. Detalhes em `docs/PROGRESS.md`.

Veja [exemplos da API](docs/API.md) para cadastrar dados fictícios. O histórico de implementação está em [progresso](docs/PROGRESS.md).

## Documentação

- [IA com OpenAI e modo simulado](docs/AI.md) — configuração, ferramentas, exemplos e limites.
- [Kanban por sprints e dependências](docs/KANBAN.md) — quadro de acompanhamento do trabalho.
- [Notificações agendadas no Telegram](docs/TELEGRAM_NOTIFICATIONS.md) — ativação, atraso, cancelamento e acompanhamento no Beekeeper.
- [Política de anexos](docs/ATTACHMENTS.md) — formatos, limites, acesso e retenção.
- [Escopo e comportamento esperado](docs/SCOPE.md)
- [Briefing original do cliente e orientação de consulta](docs/CLIENT_BRIEFING.md)
- [Arquitetura e organização do código](docs/ARCHITECTURE.md)
- [Contratos das integrações Google e financeiras](docs/INTEGRATION_CONTRACTS.md)
- [Configuração OAuth do Gmail e Google Agenda](docs/GOOGLE_INTEGRATION.md) — escopos, Google Cloud, segredos Render, autorização e limites para uso contínuo.
- [Preparação de deploy no Render](docs/RENDER_DEPLOYMENT.md)
- [Sequência de implementação](docs/IMPLEMENTATION_PLAN.md)

## Decisões principais

- Backend em Spring Boot, organizado como monólito modular.
- PostgreSQL no Supabase e hospedagem inicial no Render Free para validar. O responsável pelo projeto pretende manter tráfego com ping periódico; isso reduz o spin-down por inatividade, mas o Render ainda pode reiniciar instâncias gratuitas. Para resumo às 07h e lembretes confiáveis, será necessário manter o serviço ativo. Detalhes em [RENDER_DEPLOYMENT.md](docs/RENDER_DEPLOYMENT.md).
- OpenAI como primeiro fornecedor, via Responses API. Modelo e esforço configuráveis; `gpt-6-luna` e `xhigh` por escolha do usuário. Sem configuração, o provedor é simulado; o `.env` local preparado usa OpenAI e exige preenchimento da chave.
- Desenvolvimento inicial com dados fictícios e integrações simuladas, sem depender das contas do cliente.
- Módulo de resumo denominado `summary`.
- Módulo de extração denominado `document-extraction`; seu pacote Java será `documentextraction`, pois identificadores Java não aceitam hífen.
- Drive e Projuris ficam fora da primeira entrega.



### Agenda unificada

Tarefas, compromissos e lembretes pessoais são registrados automaticamente no Google Agenda e no banco. O usuário pode escolher avisos no Telegram/Google ou só registrar, sem avisos. Uma atividade com apenas data e sem aviso é criada como dia inteiro. Google Tasks foi substituído nesse fluxo. Ver [comportamento e operação](docs/UNIFIED_CALENDAR_ACTIVITIES.md).
