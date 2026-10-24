# Conectar a conta Google do cliente

Este guia configura Gmail e Google Agenda no serviço Render `gabinete-digital-bot`. A conta do cliente é autorizada numa página do Google; não é necessário pedir a senha nem a conta precisa ser Google Workspace. O Google informa o e-mail autorizado ao callback.

## O que o app acessa

- **Gmail:** pesquisa da caixa de entrada por mensagens recentes, retornando remetente, assunto e trecho curto. Sem envio, alteração, leitura de anexos ou exposição do corpo completo.
- **Agenda:** consulta eventos do calendário padrão. O cliente pode pedir a criação de um evento, mas o app só envia a criação depois de aprovação explícita no Telegram. O app não altera nem apaga eventos.
- **IA e armazenamento:** em uma consulta feita por conversa, remetente, assunto e trecho curto podem entrar no histórico persistido e ser enviados à OpenAI para responder ao pedido do usuário. O resumo diário atual não usa LLM, mas persiste um snapshot que contém os trechos e pode entregá-los no Telegram. Ele permanece desligado até decidir a retenção D8 e obter concordância informada do cliente sobre esse fluxo.

O Google classifica `gmail.readonly` como escopo restrito. O caso de uso de resumo generativo para produtividade é permitido pela política do Gmail, mas usar a API por um servidor que recebe, guarda ou transmite esses dados pode exigir verificação OAuth e avaliação anual de segurança CASA. O Google tem exceção de verificação para uso pessoal com poucos usuários, mas isso não elimina o dever de cumprir a política de dados. Antes de produção contínua, confirmar no Console/Google a aplicabilidade da avaliação ao modelo de uso deste cliente e considerar o custo do avaliador independente. No modo **Testing**, autorizações para esses escopos expiram em sete dias.

## 1. Criar o projeto e habilitar APIs

1. Entre no [Google Cloud Console](https://console.cloud.google.com/) com uma conta que possa administrar o projeto.
2. Crie um projeto para o Gabinete Digital ou selecione um projeto exclusivo para esse app.
3. Em **APIs e serviços → Biblioteca**, habilite **Gmail API** e **Google Calendar API**.
4. Em **Google Auth Platform → Branding**, configure o nome `Gabinete Digital`, e-mail de suporte e contato do desenvolvedor. Se o Console pedir domínio, política de privacidade e página inicial, use endereços públicos do produto antes de solicitar revisão.
5. Em **Audience**, escolha **External** para uma conta Google pessoal. No piloto, mantenha **Testing** e inclua o e-mail do cliente como test user.
6. Em **Data Access**, adicione os escopos abaixo. Declare apenas esses escopos; não adicione Drive nem Projuris.

```text
openid
email
https://www.googleapis.com/auth/gmail.readonly
https://www.googleapis.com/auth/calendar.events.owned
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

Para gerar o token de início e a chave de criptografia no PowerShell, execute este bloco duas vezes e guarde os dois resultados como segredos diferentes:

```powershell
$rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
$rng.GetBytes($bytes)
[Convert]::ToBase64String($bytes)
$rng.Dispose()
```

A chave Base64 não deve ser alterada depois de conectar a conta: ela é necessária para descriptografar os tokens persistidos. Se a chave for perdida, será preciso desconectar e autorizar novamente.

Salve as variáveis. O deploy novo aplica Flyway `V19` e cria as tabelas OAuth. Mantenha `SUMMARY_ENABLED=false` durante o teste; ele continua desligado no Blueprint.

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

O cliente abre o link, escolhe a própria conta Google, revisa as permissões e aprova. O callback conclui a conexão e mostra uma confirmação. Se falhar ou expirar, gere outro link. Não encaminhe o token `GOOGLE_OAUTH_START_TOKEN` ao cliente.

Para confirmar a conta conectada, use o endpoint protegido `GET /api/integrations/google/oauth/status` com o mesmo cabeçalho `Authorization: Bearer ...`. Para revogar e apagar os tokens locais, use `POST /api/integrations/google/oauth/disconnect`. Esses endpoints não devem ser chamados pelo navegador público.

## 4. Piloto controlado

1. Confirme o status OAuth e o e-mail esperado.
2. Com o usuário Telegram autorizado, teste uma pergunta de leitura da Agenda e uma pergunta sobre e-mails recentes.
3. Peça um lembrete/evento simples. Confira o título, data e horário sugeridos; aprove no botão do Telegram e confirme o evento no Google Agenda.
4. Não habilite o resumo automático até resolver D8, revisar a retenção do histórico e informar ao cliente que Gmail/Agenda podem alimentar a OpenAI para responder às solicitações.
5. Antes de manter o serviço para além do piloto, definir se o app continuará em uso pessoal/teste ou se será submetido à publicação e verificação OAuth requeridas. Testing expira o consentimento em sete dias.

## Limites implementados

- Não há envio, alteração ou exclusão de e-mail.
- A busca do Gmail considera no máximo 20 mensagens nos últimos sete dias e oculta categorias Promoções, Social e Fóruns.
- A consulta da Agenda cobre até 31 dias por chamada e lê no máximo 500 eventos por calendário.
- A criação de evento precisa de aprovação explícita e é idempotente.
- `calendar.events.owned` permite mais ações no Google do que o backend expõe. O código implementa somente leitura e criação aprovada; update/delete continuam sem ferramenta.
