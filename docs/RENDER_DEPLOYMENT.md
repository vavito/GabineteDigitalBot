# Deploy no Render

## Arquivos preparados

- `Dockerfile`: build multi-stage com Java 21, roda como usuário não-root e inicia o JAR Spring Boot.
- `.dockerignore`: impede que `.env`, saídas locais, documentação e a pasta `work` entrem na imagem.
- `render.yaml`: Blueprint inicial de teste; credenciais são solicitadas pelo painel do Render (`sync: false`) e não ficam no repositório.

O serviço escuta em `0.0.0.0` e usa a variável `PORT` fornecida pelo Render. O modo `PUBLIC_WEBHOOK_ONLY=true` libera o webhook, o callback OAuth Google, os endpoints OAuth protegidos por bearer token e `GET /actuator/health`; o healthcheck não expõe detalhes. Desde 24/10/2026, Telegram, worker e anexos estão ativos no Render para validação controlada, com Storage privado Supabase. `TELEGRAM_SEND_ENABLED=true` e `AI_PROVIDER=openai` habilitam respostas reais; áudio, extração de imagens e análise de PDF também estão habilitados. A configuração atual usa agenda unificada e notificações; Google Tasks e criação de lembretes locais separados foram substituídos. O resumo automático permanece desligado em `SUMMARY_ENABLED=false`. OAuth Google está habilitado e a conta do cliente foi conectada. As flags operacionais públicas ficam versionadas com `value` no Blueprint; os segredos continuam com `sync: false`. Consulte [GOOGLE_INTEGRATION.md](GOOGLE_INTEGRATION.md) antes de conectar a conta do cliente.

## Configuração

1. O repositório privado `https://github.com/vavito/GabineteDigitalBot` está conectado ao serviço Render `gabinete-digital-bot`, branch `main`.
2. No painel do Supabase, abrir **Connect** e obter os dados do Postgres. Para backend Render em rede IPv4, usar o **Session pooler**. No Render, configurar as variáveis nativas `SPRING_DATASOURCE_URL` (`jdbc:postgresql://HOST:5432/postgres?sslmode=require`), `SPRING_DATASOURCE_USERNAME` (`gabinete_bot.<project-ref>`) e `SPRING_DATASOURCE_PASSWORD` em campos separados. O host deve ser copiado do painel; o usuário deste aplicativo é a role exclusiva `gabinete_bot`, seguida do ponto e referência do projeto exigidos pelo pooler. A senha fica literal no campo separado, sem aspas e sem codificação de URL. O desenvolvimento local continua usando `DB_URL`, `DB_USERNAME` e `DB_PASSWORD` do `.env`.
3. Criar o Blueprint a partir do repositório e preencher os segredos solicitados no painel. Não importar o `.env` completo, pois ele contém credenciais locais e configurações de desenvolvimento.
4. O webhook HTTPS foi registrado em 24/10/2026 com segredo e somente atualizações `message`; a atualização pendente foi recebida sem descartes. A rota autenticada passou pela sondagem e um PDF real foi recebido, validado e gravado no bucket privado. A consulta ao banco confirmou `STORED`; Telegram reportou zero atualizações pendentes e nenhum erro.
5. Flyway V19 foi aplicado no Supabase em 24/10/2026 usando a versão publicada do app; confirme a versão 19 em `flyway_schema_history`. A primeira inicialização da nova imagem no Render informou não haver migração pendente, então essa diferença precisa ser investigada antes de uma próxima migração de produção. Quando o projeto Google OAuth estiver configurado, defina os segredos `GOOGLE_OAUTH_*` diretamente no painel e habilite `GOOGLE_OAUTH_ENABLED=true`. Gere o link com o endpoint protegido `/api/integrations/google/oauth/start`; não coloque o token de início no bot ou numa URL pública.

## Limite do plano Free

O Blueprint usa `plan: free`. Um monitor/cron externo pode chamar `GET /actuator/health` a cada 10 minutos para manter tráfego de entrada e reduzir o spin-down por inatividade. Isso não garante disponibilidade: o Render pode reiniciar uma instância Free a qualquer momento, e os schedulers do Spring param durante o sono. Um Cron Job criado no próprio Render tem cobrança mínima de US$ 1/mês. Confira [limitações oficiais do plano Free](https://render.com/docs/free) e [preço/funcionamento de Cron Jobs](https://render.com/docs/cronjobs). Para resumo às 07h e lembretes confiáveis, um serviço sempre ativo continua sendo mais previsível.

## Diagnóstico de autenticação em 24/10/2026

A URL e o usuário do Session Pooler foram conferidos entre Supabase e Render. A credencial salva no Render conectou com sucesso usando `psql` e o driver PostgreSQL JDBC 42.7.13. A mesma imagem Docker iniciou localmente contra o Supabase, aplicou V1–V17 e retornou `UP` no health check. Isso confirma a credencial e a compatibilidade da imagem com o banco.

O projeto Supabase foi reiniciado e voltou a `Healthy`, mas os deploys com a conta administrativa ainda apresentaram `28P01`, inclusive depois de reaplicar as variáveis nativas. Esses resultados não permitem atribuir a falha anterior exclusivamente à senha, ao Render ou ao cache do pooler.

Foi criada a role exclusiva `gabinete_bot`, com senha aleatória, `LOGIN`, acesso ao banco e `USAGE`/`CREATE` no schema da aplicação. As 24 tabelas da aplicação, incluindo o histórico Flyway, foram atribuídas a essa role para permitir a execução de migrações futuras. A role não tem `SUPERUSER`, `CREATEDB`, `CREATEROLE` ou `REPLICATION`. A conta administrativa manteve capacidade de gerenciar esses objetos por membership na role da aplicação.

A nova credencial autenticou por JDBC e a imagem Docker retornou `UP` com V1–V17 validadas. Os três valores persistidos no Render foram comparados com a configuração validada antes do deploy. O deploy `dep-dbeeomegej5s739qdlig` publicou o commit `49b18c2`; os logs confirmaram conexão Hikari, validação das 17 migrações e inicialização do Spring Boot. `GET https://gabinete-digital-bot.onrender.com/actuator/health` retornou HTTP 200 com `status: UP` em 24/10/2026. A solução validada foi usar a credencial exclusiva do aplicativo e reaplicar a configuração efetiva do serviço; a origem exata da divergência da conta administrativa não foi comprovada.

A cópia local da conexão está em `.env.render-app`, ignorada pelo Git; o `.env` de desenvolvimento continua apontando ao PostgreSQL local. O arquivo temporário com a senha administrativa e os utilitários locais do diagnóstico foram removidos. O commit `dc414bd` habilitou no Blueprint a entrada Telegram e o processamento/armazenamento de anexos. A validação S5.2 concluiu com um PDF real armazenado no bucket privado.

Os valores das credenciais não pertencem à documentação nem ao repositório. Arquivos locais `.env.*` de diagnóstico e `work/` são ignorados pelo Git e excluídos da imagem.

## Correção da inicialização Google em 24/10/2026

Os deploys `dep-dbehv7ga6lpc73e9edm0` e `dep-dbei38bphbkc739qfoa0` falharam por ausência do bean `RestClient.Builder`. No Spring Boot 4, o cliente HTTP precisa do starter `spring-boot-starter-restclient`, acrescentado ao `pom.xml`. A validação revelou também dois construtores em `GmailSummarySource` sem seleção explícita; o construtor de produção recebeu `@Autowired`.

O teste existente `GabineteDigitalApplicationTests` passou após as correções, sem importar `.env`, com H2 e schema gerado pelo Hibernate. Flyway ficou desligado somente nessa execução: o H2 não suporta o índice parcial PostgreSQL da V15. Nenhuma migração de produção foi alterada.

As sete variáveis Google presentes no `.env` foram aplicadas ao serviço por merge, sem substituir as demais variáveis. `GOOGLE_OAUTH_ENABLED=true`; o e-mail permitido permanece opcional. A chave de criptografia foi validada como Base64 de 32 bytes. O Blueprint usa `sync: false` também para a flag Google: o valor do serviço é a referência e sincronizações futuras não o redefinem para `false`. O `render.yaml` passou na validação do JSON Schema oficial. O resumo automático segue desligado.

A validação do callback aceita o escopo canônico `https://www.googleapis.com/auth/userinfo.email` como equivalente a `email`, preservando a exigência de Gmail e Agenda. Três testes passaram: inicialização Spring e dois callbacks simulados, incluindo rejeição quando falta Gmail; sem chamadas Google/OpenAI reais. Referências: [starters do Spring Boot 4](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide), [OpenID Connect Google](https://developers.google.com/identity/openid-connect/openid-connect) e [variáveis do Blueprint](https://render.com/docs/blueprint-spec#prompting-for-secret-values).

O deploy `dep-dbeinl0a6lpc73e9udf0` publicou o commit `3709d2b` e ficou `live` em 24/10/2026 às 19h12 (America/Sao_Paulo). Os logs confirmaram as 19 migrações válidas e a inicialização do servidor. A verificação externa retornou `health=UP`; o status OAuth protegido retornou `configured=true` e `connected=false`. Falta a autorização da conta do cliente para validar Gmail e Agenda reais.

Em 24/10/2026 às 19h22 (America/Sao_Paulo), o cliente concluiu a autorização. O endpoint protegido confirmou configured=true e connected=true, com gmail.readonly e calendar.events.owned concedidos. A leitura real de Gmail/Agenda e a criação de evento aprovado ainda precisam de validação pelo bot. Nenhuma mensagem ou evento foi consultado nesta conferência.

## Respostas Telegram restabelecidas em 24/10/2026

O webhook estava correto e sem atualizações pendentes no Telegram. As mensagens das 19h24 e 19h26 haviam sido processadas em modo simulado, mas suas respostas ficaram PENDING: o Blueprint ainda declarava AI_PROVIDER=simulated e TELEGRAM_SEND_ENABLED=false e uma sincronização podia reaplicar esses valores.

AI_PROVIDER=openai e TELEGRAM_SEND_ENABLED=true foram reaplicados ao serviço, com Telegram/worker habilitados e as funções de áudio, extração e análise de PDF restauradas. As flags operacionais passaram a sync: false no Blueprint; o serviço mantém os valores efetivos e sincronizações futuras não restauram a simulação. Resumo e notificações agendadas continuam desligados.

O render.yaml passou no JSON Schema oficial. Deploy dep-dbej1s8m7kps73e27i5g, commit 00d3c00, live às 19h31; health externo UP. As duas respostas pendentes passaram para SENT com recibos reais Telegram 64 e 65. Seu conteúdo antigo continua sendo do modo simulado; um novo pedido deve validar a interpretação pela OpenAI e as consultas Google. Não houve exclusão ou reexecução dos pedidos anteriores.
## Consultas Google corrigidas em 24/10/2026

A falha da Agenda vinha de uma URL absoluta passada como path ao UriBuilder. No Gmail, a busca previamente codificada era passada à sobrecarga String do RestClient, que codificava novamente os espaços; a leitura dos metadados também usava uma URL absoluta como path. A correção usa UriComponentsBuilder.fromUriString e entrega objetos URI ao cliente, incluindo expansão segura de IDs e tokens de paginação.

Cinco testes passaram: três de requisição (Agenda paginada com token contendo caracteres reservados, Gmail com metadados e busca realmente vazia) e os dois de OAuth já existentes. A validação com os adaptadores Java corrigidos e a conexão autorizada do cliente retornou Agenda AVAILABLE/count=0 para o calendário principal nos sete dias seguintes e Gmail AVAILABLE/count=1 para uma busca limitada a uma mensagem nos sete dias anteriores. Os mesmos filtros de caixa de entrada e categorias foram preservados. O diagnóstico exibiu somente status e contagens, sem conteúdo de e-mails, eventos ou credenciais; não criou eventos nem enviou e-mails.

Referência do comportamento de codificação: https://docs.spring.io/spring-framework/reference/integration/rest-clients.html#rest-restclient
O deploy dep-dbej6n15efls73b3vjd0 publicou b7fd956 e ficou live às 19h44 em 24/10/2026. Health externo UP confirmado. A validação dos adaptadores reais acima foi executada com esse mesmo código; a criação de evento aprovado e a confirmação das leituras pelo Telegram continuam em validação.

## Recebimento dos botões Telegram em 24/10/2026

O botão de aprovação não chegava ao backend: getWebhookInfo mostrava allowed_updates contendo somente message. O registro foi corrigido para message e callback_query, preservando o segredo e sem descartar atualizações pendentes. A API confirmou a alteração e getWebhookInfo retornou os dois tipos, sem erros. A proposta createCalendarEvent existente permanecia PENDING e dentro da validade; o usuário precisa tocar novamente em Aprovar para enviar um novo callback. Nenhuma decisão foi executada pelo diagnóstico.

## Blueprint independente de Environment Group (25/10/2026)

O arquivo exportado `gabinete-digital-bot.env` serviu de referência para completar as 37 variáveis do serviço. O `render.yaml` declara 22 configurações públicas com `value` e 15 campos com `sync: false` para credenciais e valores específicos do serviço. Não há `fromGroup`; o arquivo exportado e o `.env` estão ignorados pelo Git e pelo Docker. Modelo, esforço, tarifas e flags operacionais passam a ter seus valores públicos versionados no Blueprint.

Em um Blueprint novo, preencha os campos `sync: false` na criação. Em um serviço já criado, uma sincronização não solicita nem importa esses valores: copie os 15 campos do arquivo exportado para as variáveis individuais do serviço antes de remover o grupo. Apenas remover o vínculo com um grupo não copia as credenciais para o serviço. O callback Google também é individual, permitindo que contas antiga e nova usem URLs diferentes com o mesmo repositório.

O `.env` local recebeu os valores do export, com escaping Java Properties, e os aliases DB_URL/DB_USERNAME/DB_PASSWORD foram alinhados às três configurações SPRING_DATASOURCE_* porque o `application.yaml` local usa esses placeholders. Um backup anterior fica apenas em `work/config-backups/`, ignorado pelo Git/Docker. Essa configuração local utiliza as mesmas conexões e flags do arquivo exportado; a importação não inicia o backend.

Validado contra o JSON Schema oficial do Render, com 37 chaves sem duplicação, sem referências a grupos e sem divergência entre o export e o parser Java Properties. A validação estrutural não substitui o deploy no novo serviço. Após o deploy, atualizar o webhook Telegram e o callback autorizado no Google Cloud e suspender o serviço antigo na troca, conforme o plano de migração.

## Ativação de lembretes e interpretação — 26/10/2026

A implantação aplica a migração Flyway V25 (estado de conversa e antecedência dos eventos), com RLS forçado e política exclusiva para a role do backend. Configurar no serviço joao discente: `REMINDER_TOOLS_ENABLED=true`, `TELEGRAM_NOTIFICATIONS_ENABLED=true`, `GOOGLE_TASKS_ENABLED=true` e `AI_MAX_CALLS=10`. Telegram, worker, envio e OAuth já precisam estar ativos. O consentimento Tasks foi conferido no banco sem acessar credenciais. O log `Assistant capabilities` confirma as flags efetivas após o deploy. A atualização não requer nova autorização Google.

Implantação confirmada: commit `770bd27`, deploy `dep-dbfnjljl550s7396b1q0`, live em 26/10/2026 às 13h08 (America/Sao_Paulo), conta joao discente, serviço `srv-dbf4kqdg1s2s73ef96rg`, URL `https://gabinete-digital-bot-ozuo.onrender.com`. V25 aplicada com sucesso; health UP; webhook na URL nova, zero atualizações pendentes e sem erro. O log de startup confirmou reminders=true, notifications=true, googleTasks=true, spreadsheets=true. Não há intervenção manual pendente para habilitar lembretes. `SUMMARY_ENABLED=false` continua separado.

## Agenda unificada com aviso opcional — configuração atual

A implantação com V26 usa `CALENDAR_ACTIVITIES_ENABLED=true`, `GOOGLE_TASKS_ENABLED=false`, `REMINDER_TOOLS_ENABLED=false`, `TELEGRAM_NOTIFICATIONS_ENABLED=true`, `TELEGRAM_CALENDAR_REMINDER_POLL_DELAY_MS=5000` e `SCHEDULING_POOL_SIZE=4`. O fluxo novo cria automaticamente atividades pessoais privadas no Google Agenda, com espelho no banco. Alertas são configurados explicitamente nos dois canais ou desligados em ambos. A flag REMINDER_TOOLS_ENABLED refere-se somente à ferramenta local antiga; não reativá-la para habilitar o fluxo novo.

A primeira inicialização importa registros antigos de forma idempotente. Não é necessário novo consentimento OAuth. Ver `UNIFIED_CALENDAR_ACTIVITIES.md` para o comportamento de importação e a opção sem aviso.

Confirmação da agenda unificada: commit `0bba531`, deploy `dep-dbfugvsipgvc73dulta0`, live em 26/10/2026 às 20h59 (America/Sao_Paulo). V26 aplicada; novo registro com RLS forçado e política exclusiva para gabinete_bot. Startup sem erro, health UP e flags confirmadas nos logs. Duas tarefas do Google Tasks foram importadas e um evento existente foi adotado, sem pendências de sincronização. Os registros importados só tinham data e ficaram sem aviso, sem inventar horário. Nenhum evento fictício de teste foi criado na conta do cliente.
