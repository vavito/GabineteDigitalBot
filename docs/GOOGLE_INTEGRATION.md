# Conectar a conta Google do cliente

Este guia configura Gmail e Google Agenda no serviço Render `gabinete-digital-bot`. A conta do cliente é autorizada numa página do Google; não é necessário pedir a senha nem a conta precisa ser Google Workspace. O Google informa o e-mail autorizado ao callback.

## O que o app acessa

- **Gmail:** pesquisa da caixa de entrada por mensagens recentes, retornando remetente, assunto e trecho curto. Sem envio, alteração, leitura de anexos ou exposição do corpo completo.
- **Agenda:** consulta eventos do calendário padrão. O cliente pode pedir a criação de um evento, mas o app só envia a criação depois de aprovação explícita no Telegram. O app não altera nem apaga eventos.
- **Tarefas:** quando `GOOGLE_TASKS_ENABLED=true`, cria, consulta e conclui itens na lista padrão do Google Tasks. Criar é automático; concluir continua exigindo aprovação no Telegram. O prazo é somente uma data, sem horário exato.
- **Planilha financeira:** após a autorização Google `drive.file`, o app cria um arquivo financeiro próprio na conta conectada. A criação vazia ocorre após pedido explícito, sem botão de aprovação no Telegram; exportações de despesas selecionadas continuam exigindo aprovação. O arquivo terá as abas `Resumo`, `Categorias` e uma aba para cada categoria registrada. O escopo `drive.file` limita o app a arquivos que ele criou ou que o usuário abriu explicitamente com ele; o app não lista nem lê outras planilhas.
- **IA e armazenamento:** em uma consulta feita por conversa, remetente, assunto e trecho curto podem entrar no histórico persistido e ser enviados à OpenAI para responder ao pedido do usuário. O cliente aprovou expurgo após sete dias para trechos de e-mail e conteúdo derivado em conversas, snapshots e entregas armazenadas pelo app. A V23 foi aplicada no deploy `86f4e44`; ainda falta validar o descarte com dados controlados. O resumo diário das 07h usa Google Agenda e Projuris. Ele é montado sem LLM e não consulta o Gmail. O expurgo local não apaga mensagens já entregues no Telegram, registros do provedor OpenAI nem cópias preservadas em backups (até 30 dias).

O Google classifica `gmail.readonly` como escopo restrito. O caso de uso de resumo generativo para produtividade é permitido pela política do Gmail, mas usar a API por um servidor que recebe, guarda ou transmite esses dados pode exigir verificação OAuth e avaliação anual de segurança CASA. O Google tem exceção de verificação para uso pessoal com poucos usuários, mas isso não elimina o dever de cumprir a política de dados. Antes de produção contínua, confirmar no Console/Google a aplicabilidade da avaliação ao modelo de uso deste cliente e considerar o custo do avaliador independente. No modo **Testing**, autorizações para esses escopos expiram em sete dias.

## 1. Criar o projeto e habilitar APIs

1. Entre no [Google Cloud Console](https://console.cloud.google.com/) com uma conta que possa administrar o projeto.
2. Crie um projeto para o Gabinete Digital ou selecione um projeto exclusivo para esse app.
3. Em **APIs e serviços → Biblioteca**, habilite **Gmail API**, **Google Calendar API**, **Google Sheets API** e **Google Tasks API**.
4. Em **Google Auth Platform → Branding**, configure o nome `Gabinete Digital`, e-mail de suporte e contato do desenvolvedor. Se o Console pedir domínio, política de privacidade e página inicial, use endereços públicos do produto antes de solicitar revisão.
5. Em **Audience**, escolha **External** para uma conta Google pessoal. No piloto, mantenha **Testing** e inclua o e-mail do cliente como test user.
6. Em **Data Access**, adicione os escopos abaixo. `drive.file` é usado para criar e atualizar somente o arquivo financeiro criado pelo próprio app; não dá acesso geral ao Drive.

```text
openid
email
https://www.googleapis.com/auth/gmail.readonly
https://www.googleapis.com/auth/calendar.events.owned
https://www.googleapis.com/auth/drive.file
https://www.googleapis.com/auth/tasks
```

7. Em **Clients → Create client**, selecione **Web application**. Cadastre este redirect URI exatamente:

```text
https://gabinete-digital-bot.onrender.com/api/integrations/google/oauth/callback
```

8. Guarde o **Client ID** e o **Client secret** diretamente no gerenciador de segredos/Render. Não os envie pelo Telegram, GitHub ou chat.

## 2. Configurar os segredos do Render

Em Render → serviço `gabinete-digital-bot` → **Environment**, defina:

O `.env` local não é enviado ao Render. As entradas `sync: false` do Blueprint pedem segredos apenas na criação inicial do serviço; adicioná-las depois ao `render.yaml` não cria automaticamente essas variáveis em um serviço existente. Nesse caso, adicione as variáveis abaixo ao serviço existente, preservando as demais configurações.

| Variável | Valor |
| --- | --- |
| `GOOGLE_OAUTH_ENABLED` | `true` |
| `GOOGLE_OAUTH_CLIENT_ID` | Client ID Web do Google Cloud |
| `GOOGLE_OAUTH_CLIENT_SECRET` | Client secret do Google Cloud |
| `GOOGLE_OAUTH_REDIRECT_URI` | `https://gabinete-digital-bot.onrender.com/api/integrations/google/oauth/callback` |
| `GOOGLE_OAUTH_START_TOKEN` | Segredo aleatório longo para proteger os endpoints de conexão |
| `GOOGLE_OAUTH_ENCRYPTION_KEY` | Chave aleatória de 32 bytes codificada em Base64 |
| `GOOGLE_OAUTH_ALLOWED_EMAIL` | Opcional: e-mail do cliente para restringir qual conta pode conectar |
| `GOOGLE_SHEETS_ENABLED` | `true` no Blueprint de produção após habilitar Sheets API e o cliente autorizar `drive.file`; `false` continua sendo o padrão local |
| `GOOGLE_SHEETS_WORKER_DELAY_MS` | Opcional: intervalo do worker, padrão `5000` |
| `GOOGLE_TASKS_ENABLED` | `false` até habilitar Google Tasks API e autorizar o novo escopo; depois `true` para publicar as ferramentas |

Para gerar o token de início e a chave de criptografia no PowerShell, execute este bloco duas vezes e guarde os dois resultados como segredos diferentes:

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
$rng.GetBytes($bytes)
[Convert]::ToBase64String($bytes)
$rng.Dispose()
```

A chave Base64 não deve ser alterada depois de conectar a conta: ela é necessária para descriptografar os tokens persistidos. Se a chave for perdida, será preciso desconectar e autorizar novamente.

Salve as variáveis. A aplicação executa as migrações Flyway pendentes no startup. Esta versão inclui `V19` para OAuth, `V20` (estado da planilha financeira), `V21` (recibos de alertas do Calendar), `V22` (RLS) e `V23` (expiração de conteúdo Gmail). Como uma migração anterior não foi aplicada automaticamente em um deploy, confira o histórico no banco antes de ativar as novas flags. Mantenha `GOOGLE_TASKS_ENABLED=false` até habilitar a API e o cliente autorizar o escopo. O Blueprint ativa `GOOGLE_SHEETS_ENABLED` após a API e `drive.file` estarem configurados. A seção de teste local abaixo descreve as flags do resumo diário.

## 3. Gerar e enviar o link de autorização

O link vale 10 minutos e pode ser usado uma vez. Gere-o no seu PowerShell; envie somente o `authorizationUrl` ao cliente por um canal direto:

```powershell
$secure = Read-Host 'GOOGLE_OAUTH_START_TOKEN' -AsSecureString
$token = [System.Net.NetworkCredential]::new('', $secure).Password
$headers = @{ Authorization = "Bearer $token" }
$result = Invoke-RestMethod `
  -Uri 'https://gabinete-digital-bot.onrender.com/api/integrations/google/oauth/start' `
  -Method Post -Headers $headers
$result.authorizationUrl
$token = $null
$secure.Dispose()
```

O cliente abre o link, escolhe a própria conta Google, revisa as permissões e aprova. Depois que um escopo novo, como Sheets ou Tasks, for adicionado, gere um novo link: o consentimento existente não inclui essa permissão. O callback conclui a conexão e mostra uma confirmação. Se falhar ou expirar, gere outro link. Não encaminhe o token `GOOGLE_OAUTH_START_TOKEN` ao cliente.

Para confirmar a conta conectada, use o endpoint protegido `GET /api/integrations/google/oauth/status` com o mesmo cabeçalho `Authorization: Bearer ...`. Para revogar e apagar os tokens locais, use `POST /api/integrations/google/oauth/disconnect`. Esses endpoints não devem ser chamados pelo navegador público.

## 4. Ativar as funcionalidades novas

Faça estas etapas nesta ordem para o serviço Render existente:

1. Publique o código atualizado no repositório e aguarde o deploy terminar. Mantenha `GOOGLE_TASKS_ENABLED=false` e `TELEGRAM_NOTIFICATIONS_ENABLED=false` enquanto confirma o startup.
2. No Beekeeper, confira se Flyway registrou as migrações `20` e `21` com `success=true`:

```sql
SELECT version, description, success, installed_on
FROM flyway_schema_history
WHERE version IN ('20', '21', '22', '23')
ORDER BY version;
```

   Se alguma não aparecer ou estiver com falha, não ative os alertas ainda. Resolva a migração no banco Supabase antes de continuar. A V21 é necessária para gravar os recibos de alerta do Calendar.
3. No Google Cloud, habilite **Google Tasks API**. Gere um novo link de autorização usando o comando da seção anterior e envie ao cliente. Ele precisa autorizar novamente a mesma conta Google para conceder `https://www.googleapis.com/auth/tasks`. Depois, confira no endpoint `/oauth/status` se a conta continua conectada e se `grantedScopes` contém esse escopo.
4. No Render → serviço `gabinete-digital-bot` → **Environment**, altere as flags:

| Variável | Valor para ativar | Efeito |
| --- | --- | --- |
| `DOCUMENT_EXTRACTION_ENABLED` | `true` | Analisa fotos JPEG/PNG de acordo com a legenda e o contexto. Requer anexos e armazenamento Supabase já configurados. |
| `GOOGLE_TASKS_ENABLED` | `true` após a nova autorização | Publica criação, consulta e conclusão aprovada de tarefas no Google Tasks. |
| `TELEGRAM_NOTIFICATIONS_ENABLED` | `false` até a validação operacional das janelas aprovadas em D7 | Ativa avisos do Calendar perto de 30 minutos antes e entrega lembretes já agendados. |
| `REMINDER_TOOLS_ENABLED` | `false` até a validação operacional das janelas aprovadas em D7 | Publica a criação de lembretes pontuais por linguagem natural no bot. |

   As três flags acima são desligadas no Blueprint por padrão. No serviço já criado, defina-as no Environment do Render; `sync: false` no `render.yaml` não preenche variáveis de um serviço existente.
5. Mantenha `TELEGRAM_NOTIFICATIONS_ENABLED=false` e `REMINDER_TOOLS_ENABLED=false` até validar operacionalmente as janelas D7 aprovadas e as decisões restantes de ciência/escalonamento. RLS já está ativo e forçado nas tabelas públicas do Supabase. Depois da validação, confirme que `TELEGRAM_ENABLED`, `TELEGRAM_WORKER_ENABLED` e `TELEGRAM_SEND_ENABLED` continuam `true`; o sender é necessário para mensagens proativas.
6. Faça um teste real de cada fluxo: envie uma foto com um pedido específico, crie e consulte uma tarefa, teste a aprovação de conclusão e coloque um evento com horário no Calendar para verificar o alerta. O aviso é aproximado e pode ser perdido se o serviço ficar fora durante toda a janela de atraso.

Antes de ligar `TELEGRAM_NOTIFICATIONS_ENABLED`, verifique se há lembretes ou resumos antigos aguardando envio. A consulta atual encontrou zero notificações agendadas; valide novamente depois de proteger RLS.

O resumo diário das 07h exige `SUMMARY_ENABLED=true`. Ele permanece desligado até implantar e validar o expurgo D8 de sete dias e informar ao cliente como os trechos Google são usados. A integração de planilhas é independente e controlada por `GOOGLE_SHEETS_ENABLED`.

O prazo do Google Tasks é somente uma data, sem horário. O código agora inclui `createReminder` para pedidos como “me lembre daqui a 2 minutos”, independente do Google Tasks. A ferramenta permanece desligada com `REMINDER_TOOLS_ENABLED=false` até a validação operacional de D7; a entrega também requer `TELEGRAM_NOTIFICATIONS_ENABLED=true`.

## 5. Piloto controlado

1. Confirme o status OAuth e o e-mail esperado.
2. Com o usuário Telegram autorizado, teste uma pergunta de leitura da Agenda e uma pergunta sobre e-mails recentes.
3. Peça a criação de um compromisso na Agenda. Confira o título, a data e o horário sugeridos; aprove no botão do Telegram e confirme o evento no Google Agenda. O lembrete Telegram perto de 30 minutos antes depende de `TELEGRAM_NOTIFICATIONS_ENABLED=true` e da migração V21.
4. Com a Sheets API habilitada e o cliente já tendo autorizado `drive.file`, publique o Blueprint com `GOOGLE_SHEETS_ENABLED=true`. Peça ao bot para criar a planilha financeira: ele cria as abas `Resumo` e `Categorias` e responde com o link, sem pedir confirmação adicional no Telegram. Para exportar despesas existentes, peça a exportação e aprove a proposta; o app usará esse mesmo arquivo e enviará o link após concluir a fila.
5. Só habilite o resumo automático depois de implantar e validar o expurgo de sete dias, revisar a retenção geral do histórico e informar ao cliente que trechos de Gmail podem aparecer nas respostas e no resumo; trechos usados em respostas podem ser enviados à OpenAI.
6. Antes de manter o serviço para além do piloto, definir se o app continuará em uso pessoal/teste ou se será submetido à publicação e verificação OAuth requeridas. Testing expira o consentimento em sete dias.

## Limites implementados

- Não há envio, alteração ou exclusão de e-mail.
- A busca do Gmail considera no máximo 20 mensagens nos últimos sete dias e oculta categorias Promoções, Social e Fóruns.
- A consulta da Agenda cobre até 31 dias por chamada e lê no máximo 500 eventos por calendário.
- A criação de evento precisa de aprovação explícita e é idempotente.
- Tarefas usam a lista padrão do Google Tasks; a API descarta a parte de horário do prazo.
- `calendar.events.owned` permite mais ações no Google do que o backend expõe. O código implementa somente leitura e criação aprovada; update/delete continuam sem ferramenta.


## Testar o resumo diário no bot de desenvolvimento

1. Use um projeto Google Cloud separado para desenvolvimento. Habilite a **Google Calendar API** e a **Google Tasks API**. Em **Google Auth Platform**, configure Branding e **Audience → External → Testing**, adicionando a conta Google de teste. Em **Data Access**, cadastre os escopos listados na seção 1. O fluxo OAuth compartilhado ainda solicita Gmail, Tasks e Drive junto com Agenda.
2. Crie um cliente OAuth do tipo **Web application**. Em **Authorized redirect URIs**, use exatamente `http://localhost:8081/api/integrations/google/oauth/callback` quando for autorizar no mesmo PC. Esse callback local é independente do webhook do Telegram.
3. Em `.env.development`, configure `GOOGLE_OAUTH_ENABLED=true`, `GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`, `GOOGLE_OAUTH_REDIRECT_URI`, `GOOGLE_OAUTH_START_TOKEN`, `GOOGLE_OAUTH_ENCRYPTION_KEY` e, para restringir a autorização, `GOOGLE_OAUTH_ALLOWED_EMAIL`. Gere segredos próprios para desenvolvimento conforme a seção 2.
4. Configure `SUMMARY_ENABLED=true`, `SUMMARY_GOOGLE_TASKS_ENABLED=true`, `TELEGRAM_NOTIFICATIONS_ENABLED=true`, `TELEGRAM_ENABLED=true`, `TELEGRAM_WORKER_ENABLED=true` e `TELEGRAM_SEND_ENABLED=true`. Essa flag só inclui tarefas com vencimento hoje no resumo. Ela não ativa criação de tarefas pelo assistente. Para incluir o Projuris, use `PROJURIS_SUMMARY_ENABLED=true` e mantenha a sessão de consulta disponível no PC.
5. Execute `.\start-development.ps1`. Para gerar o link de conexão, use o bloco da seção 3 com a URL `http://localhost:8081/api/integrations/google/oauth/start`. Abra o link no mesmo PC e confirme a conta no endpoint `/status`.
6. Em outro terminal, execute `ngrok http 8081` e, na pasta do projeto, execute `.\connect-development-bot.ps1`. Envie `/start` no bot de desenvolvimento e peça os eventos de hoje para conferir a leitura. Crie na Agenda um evento para hoje com descrição. Para conferir as duas fontes e os botões sem esperar pelo envio das 07h, ative `SUMMARY_PREVIEW_ENABLED=true` no ambiente de desenvolvimento, reinicie o backend e envie `/resumohoje` ao bot. O teste não consome o envio automático do dia.
