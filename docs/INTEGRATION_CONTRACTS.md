# Contratos das integrações

## Resultado comum

`IntegrationResult<T>` distingue:

- `AVAILABLE` com dados ou lista vazia: consulta concluída, inclusive quando não há itens.
- `DISCONNECTED`: falta autorização ou a fonte ainda não está configurada.
- `ERROR`: a fonte estava configurada, mas a consulta falhou.

Resultados não disponíveis não podem conter dados. O campo `simulated` identifica explicitamente dados fictícios. Os gateways simulados são classes comuns, não beans Spring: não substituem uma implementação real nem entram por acidente no resumo de produção.

## Google Agenda

`GoogleCalendarApiGateway` lê eventos do calendário padrão por uma janela semiaberta de instantes e converte eventos de dia inteiro preservando datas locais. A leitura percorre páginas, até 500 eventos por calendário. A ferramenta de IA permite consultas de até 31 dias.

Criação de eventos também está implementada. A IA cria uma proposta de ação; o evento só é inserido após o usuário autorizado aprovar no Telegram. O identificador remoto é determinístico para permitir uma repetição segura. Atualização e exclusão de eventos não estão habilitadas.

O OAuth usa `calendar.events.owned`, necessário para ler e criar eventos nos calendários que pertencem à conta. A permissão Google também permite alterar e excluir eventos, mas o backend não oferece essas operações. Não é solicitado acesso aos outros calendários compartilhados.

## Gmail

`GoogleGmailApiGateway` pesquisa mensagens da caixa de entrada por período, no máximo 25 por chamada. Retorna remetente, assunto, data e trecho curto; não expõe corpo completo, anexos, envio nem alteração de mensagens. A ferramenta de IA limita o intervalo a sete dias e 20 e-mails. O filtro inicial omite categorias Promoções, Social e Fóruns; a relevância será refinada com exemplos do cliente.

Para obter o trecho curto, a chamada `messages.get` pede somente `id`, `threadId`, `internalDate`, `snippet` e cabeçalhos selecionados por uma máscara de campos. Corpo, partes MIME e anexos não são baixados para o objeto usado pelo assistente.

O resumo diário consulta os eventos do dia e mensagens recebidas nas últimas 24 horas. O cliente aprovou expurgo após sete dias para trechos de e-mail e conteúdo derivado em conversas, snapshots e entregas armazenadas pelo app. A V23 e o expurgo periódico estão implementados localmente, mas ainda precisam ser implantados e validados. O resumo permanece desligado no Render até isso e a comunicação sobre o uso de dados Google serem concluídos. O resumo atual não usa LLM, mas persiste um snapshot com trechos e pode entregá-los pelo Telegram. Mensagens consultadas em conversa podem aparecer no histórico persistido e seus trechos podem ser enviados à OpenAI para responder ao pedido do cliente. Backups podem reter cópias por até 30 dias; mensagens já entregues ao Telegram e retenção do provedor OpenAI não são apagadas pelo expurgo do banco do app. O uso desses dados pela OpenAI e sua inclusão no resumo precisam ser explicados ao cliente e confirmados antes de ativar essas funções.

`gmail.readonly` é escopo restrito. O Google lista resumos de e-mail com IA como caso de uso de produtividade permitido. A documentação Google diz que apps que acessam dados restritos por servidor de terceiros precisam de avaliação anual de segurança; o Google também lista uso pessoal com poucos usuários como exceção de verificação, então a aplicabilidade exata ao piloto deste cliente precisa ser confirmada antes de uso contínuo. O modo Testing expira autorizações após sete dias para estes escopos. Confira o guia [Google OAuth/Gmail](GOOGLE_INTEGRATION.md) antes de ativar acesso persistente.

## Escopo financeiro corrigido pelo cliente

- **Despesas dos negócios:** o briefing descreveu um fluxo Telegram → Google Apps Script → `Controle_Financeiro.xlsx`, mas o cliente esclareceu em 24/10/2026 que o bot e a planilha ainda não existem; ele espera que sejam construídos neste projeto.
- **Finanças pessoais:** `Controle_Financeiro_LG.xlsx`, com abas de transações, resumo mensal, honorários por caso, recebíveis de imóveis, patrimônio líquido e dívidas.
- **Contas citadas:** XP, Mercado Pago e Santander.
- **Separação necessária:** pessoa física, escritório e cada negócio. Honorários, recebíveis de imóveis, rateios com sócia e despesas pessoais podem se misturar.

O negócio/contexto é uma entidade cadastrada na tabela `businesses` do banco do app; categoria é a classificação do gasto. O vínculo `expenses.business_id` é opcional, de modo que o usuário pode registrar despesa como “Sem negócio”. O bot pode criar um cadastro somente após pedido explícito e contexto financeiro definido. Métricas e exportações incluem as despesas sem associação sob o rótulo “Sem negócio”.

Para a planilha financeira gerida pelo app, `readFinancialSpreadsheet` lista as abas ou lê um intervalo A1 limitado, e `editFinancialSpreadsheet` propõe alterações comuns: criar aba, gravar valores tipados ou fórmulas, limpar intervalos, renomear/excluir abas e formatar células. Cada edição exige aprovação no Telegram. O acesso é restrito à planilha criada pelo Gabinete Digital; a aba `Categorias` é estrutural, `Resumo` e `Categorias` não podem ser renomeadas ou excluídas, e a planilha pessoal continua fora deste fluxo. `createFinancialSpreadsheet` cria sob pedido explícito a planilha vazia, de modo idempotente, sem aprovação adicional; exige `GOOGLE_SHEETS_ENABLED=true`, Sheets API ativa e consentimento OAuth `drive.file`. A exportação de despesas existentes continua exigindo aprovação no Telegram. O plano está em `FINANCIAL_AND_QUEUE_PLAN.md`.

Os simuladores de cada gateway aceitam fixtures fornecidas pelo código de desenvolvimento e devolvem `simulated=true`. Nunca use dados reais do cliente como fixture versionada.

## Estado e próximos passos

- OAuth, persistência criptografada dos tokens, leitura de Gmail/Agenda e criação aprovada de eventos estão implementados localmente e validados diretamente.
- A integração de planilhas é criada em nome da conta Google conectada. Ela precisa da Sheets API ativada e consentimento para `drive.file`; veja `GOOGLE_INTEGRATION.md`.
- OAuth Google e chamadas reais de leitura do Gmail/Agenda foram validados diretamente; falta confirmar os fluxos correspondentes pelo Telegram e validar uma criação aprovada de evento após deploy.
- O financeiro de negócios e sua planilha serão construídos neste projeto. A planilha pessoal continua separada e requer mapeamento e compartilhamento autorizado ou amostra anonimizada.
- S6.2 ainda define categorias oficiais, receitas/rateios e layout da planilha pessoal. O PostgreSQL é a fonte canônica da primeira fatia de despesas; outras fontes não serão consolidadas antes de regras próprias.
