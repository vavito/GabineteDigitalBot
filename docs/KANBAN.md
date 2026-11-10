# Kanban do Gabinete Digital

Última atualização: 25/10/2026.

Este é o quadro de referência para tarefas, sprints e dependências do projeto. Os números das sprints indicam uma ordem proposta de entrega, sem compromisso de duração ou datas. Trabalho independente pode avançar em outra sprint quando houver bloqueios de acesso.

## Como atualizar

- Cada tarefa tem um ID permanente, como `S2.1`. Use esse ID nas conversas e commits.
- Atualize o status na linha da tarefa; os cartões não devem ser duplicados entre sprints.
- **Backlog:** planejado, ainda não selecionado ou com dependências internas pendentes.
- **Pronto:** pode começar com as informações e recursos disponíveis.
- **Em andamento:** implementação iniciada. Manter preferencialmente uma tarefa por vez.
- **Em validação:** implementação pronta, verificando o critério de aceite.
- **Bloqueado:** falta uma condição externa identificada. Registre a dependência correspondente.
- **Concluído:** critério de aceite verificado, com evidência na coluna de dependências ou registro de progresso.
- **Adiado:** fora da primeira entrega, sem compromisso de implementação.

Uma tarefa que funciona apenas com simulação não conclui a tarefa de integração real. Ao receber um acesso, atualize o registro de dependências e reavalie as tarefas bloqueadas. Não registre chaves, tokens, senhas nem documentos pessoais neste quadro.

## Visão das sprints

| Sprint | Entrega | Situação |
| --- | --- | --- |
| S1 | Base Java e API de domínio | Base e fluxos validados em PostgreSQL 17; refino de DTOs e exemplos pendente |
| S2 | Conversa por texto e ferramentas de IA | Memória, apelidos e métricas validados; avaliação ampla pendente |
| S3 | Trabalhos persistentes, lembretes e `summary` | Fila, agendamentos e ferramenta de lembrete pontual no código; lembretes e entregas com ativação operacional em 26/10/2026 |
| S4 | Telegram e aprovações | Texto, aprovações e entregas agendadas implementados; piloto real e regras finais pendentes |
| S5 | Áudio, imagens e `document-extraction` | Análise genérica de imagem/PDF e formatação implantadas no Render; falta validação de custo e resistência |
| S6 | Integrações e financeiro | Agenda/Gmail conectados; planilha financeira e Google Tasks implantados, aguardando APIs/permissões Google e validação |
| S7 | Operação e piloto com o cliente | Planejada após fluxos essenciais e proteção de acesso |

A S4.6 está implementada. Em 26/10/2026 foram concluídos os cinco ajustes de interpretação/execução abaixo. Lembretes e entregas agendadas passam a ser habilitados juntos; Google Tasks tem consentimento confirmado e sua flag também foi ativada. Resumo automático das 07h permanece uma configuração separada (`SUMMARY_ENABLED`). RLS é aplicado também às tabelas novas. Ver `NATURAL_LANGUAGE_IMPROVEMENTS.md` para evidências e limites.

### Melhoria de interpretação e continuidade — 26/10/2026

| ID | Status | Entrega | Evidência |
| --- | --- | --- | --- |
| NL.1 | Concluído | Lembretes avulsos e antecedência por compromisso | Persistência, fila, despacho, cancelamento e aprovação testados em banco isolado |
| NL.2 | Concluído | Intenção natural e padrões seguros | Seis cenários com Sol 6.1 low passaram, incluindo o print do cliente |
| NL.3 | Concluído | Estado operacional por conversa com expiração | Continuidade sem histórico testada com modelo real; isolamento/expiração testados |
| NL.4 | Concluído | Ações compostas e todas as aprovações | Deduplicação, falha parcial e múltiplos cartões cobertos por regressão |
| NL.5 | Concluído | Avaliação reproduzível com casos reais adaptados | `NaturalLanguageAssistantTests` e `EVALUATION.md` |


## S1  Base e API de domínio

Objetivo: executar e verificar o núcleo sem LLM ou contas externas.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S1.1 | Concluído | Criar projeto Java 21, Spring Boot e Maven Wrapper | Compilação e JAR executável gerados | Build e empacotamento concluídos |
| S1.2 | Concluído | Estruturar módulos e documentar arquitetura | Pacotes por funcionalidade, `summary` e `documentextraction` definidos | Código e `ARCHITECTURE.md` |
| S1.3 | Concluído | Configurar banco, Flyway e perfis | Migração executa e Hibernate valida o esquema no teste | H2 em modo PostgreSQL; Compose e variáveis disponíveis |
| S1.4 | Concluído | Cadastrar e listar negócios e contextos financeiros | API permite separar contextos e criar negócios | Testes HTTP existentes |
| S1.5 | Em validação | Registrar e consultar despesas | Associação a negócio opcional; quando informada, UUID existente; reenvio sem duplicação | Implementado V24 e consultas/exportações para “Sem negócio”; falta validar após deploy |
| S1.6 | Concluído | Criar, listar e concluir tarefas | Conclusão persiste e reenvio não reabre tarefa | Testes HTTP; cinco testes totais passaram na base |
| S1.7 | Concluído | Validar migração e fluxos em PostgreSQL real | Executar os fluxos essenciais em PostgreSQL e registrar o resultado | Suite com 34 testes passou usando PostgreSQL 17 isolado para os servicos e HTTP; migracoes V1–V3 aplicadas |
| S1.8 | Pronto | Separar contratos de resposta das entidades JPA e organizar serviço de negócios | Controllers usam DTOs; regras de criação ficam no serviço; comportamento HTTP preservado | BusinessService e DTOs de negocios entregues na S2.5; faltam respostas de despesas e tarefas antes de exposicao publica |
| S1.9 | Pronto | Preparar dados e pedidos fictícios reutilizáveis | Exemplos reproduzíveis cobrem negócio, despesa e tarefa sem dados reais | `API.md` já contém exemplos; ampliar para avaliação de IA |

## S2  Conversa por texto e ferramentas de IA

Objetivo: receber um pedido de texto, esclarecer lacunas e executar operações de domínio corretamente.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S2.1 | Concluído | Definir `LlmGateway` e adaptador simulado | Fluxo pode ser exercitado sem chave, cobrança ou rede | Testes de fluxo simulado passaram; comandos em `AI.md` |
| S2.2 | Concluído | Versionar instruções e definir ferramentas | Contratos de despesas, tarefas e consultas têm campos, regras e erros explícitos | `instructions-v1.txt`, `tools-v1.json` e validação backend |
| S2.3 | Concluído | Implementar execução controlada de ferramentas | Argumentos e permissões validados; resposta só afirma sucesso após execução real | Testes de ferramentas, precisão, reenvio, limite de escrita e falha após gravação passaram |
| S2.4 | Concluído | Persistir conversa, contexto e esclarecimentos | Pedido incompleto pode continuar em outra mensagem sem perder o assunto | conversationId, historico limitado e isolamento testados; OpenAI criou tarefa apos resposta Alta e reinicio; reenvio nao duplicou |
| S2.5 | Concluído | Identificar negócios e contextos por nomes alternativos | Referência inequívoca é resolvida; nomes ambíguos geram pergunta | Aliases explicitos, normalizacao, filtro de contexto e bloqueio de escrita implementados; OpenAI perguntou entre dois negocios e criou a tarefa no escritorio apos esclarecimento |
| S2.6 | Concluído | Escolher provedor e conectar adaptador real | Um pedido de texto percorre a API real com credencial fora do repositório | Teste real HTTP 200, provider openai, gpt-6-luna, COMPLETED e listBusinesses bem-sucedida; chave fora do codigo |
| S2.7 | Concluído | Medir consumo e limitar execução | Registrar tokens informados, modelo, esforço, duração e custo estimado; limitar chamadas, tempo e orçamento configurável | V6 aplicada no PostgreSQL local; `GET /api/assistant/usage` e consulta OpenAI concluídos: 2 chamadas, 2.215 tokens de entrada, 24 de saída e US$ 0,0002335 estimados; teto mensal permanece desativado (`0.00`) até definição do valor |
| S2.8 | Concluído | Montar conjunto inicial de avaliação | Casos fictícios cobrem pedido completo, ambiguidade, falha, reenvio e tentativa de ação não autorizada | Corpus JSON versionado com 13 casos; teste local valida estrutura e categorias; regras de backend já cobertas por testes determinísticos; sem chamadas pagas |
| S2.9 | Concluído | Validar o fluxo de texto de ponta a ponta com o modelo | Rodada em banco isolado avalia os cenários e confirma argumentos, gravações, esclarecimentos e respostas | 12 cenários passaram com Luna `xhigh` em H2 descartável; 28.940/1.997 tokens e US$ 0,0038925 estimados; resultado em `EVALUATION_RESULTS.md`; testes padrão não fazem chamadas pagas |

## S3  Trabalhos persistentes e resumo diário

Objetivo: executar operações demoradas e compromissos agendados sem depender da conversa aberta.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S3.1 | Concluído | Implementar fila de trabalhos no PostgreSQL | Reserva transacional, tentativas limitadas e recuperação após reinício | Migração V7; seis testes H2 e teste de 32 reservas concorrentes em PostgreSQL 17 isolado passaram |
| S3.2 | Concluído | Persistir entregas e tratar falhas de envio | Reprocessamento tem chave idempotente; resultado incerto de envio externo tem tratamento explícito | Migração V8; dez testes H2; PostgreSQL 17 isolado confirmou idempotência concorrente e 32 reservas sem duplicação; transporte simulado |
| S3.3 | Em validação | Criar e consultar lembretes pelo bot | Pedidos pontuais em linguagem natural são persistidos com fuso e enviados ao Telegram no horário | API V9 e entrega S4.6; RLS ativo; ferramenta `createReminder` aguarda definição de D7 e ativação controlada |
| S3.4 | Concluído | Definir fontes do resumo e adaptadores simulados | Contratos distinguem dados presentes, fonte desconectada e erro | Oito fontes nomeadas; coleta isola falhas e marca dados simulados; cinco testes locais passaram; nenhum adaptador externo conectado |
| S3.5 | Concluído | Agendar e compor `summary` às 07h | Uma execução persistida por data em `America/Sao_Paulo`; snapshot registra dados ou estado de cada fonte | V10 e testes de concorrência; fontes locais ativas; snapshots ligados à entrega pela S4.6; fontes externas desconectadas |
| S3.6 | Em andamento | Tratar atrasos e alertas relevantes | Política para execução atrasada, falha e ciência de alertas definida e testada | S4.6 implementa validade persistente, registro de atrasos ignorados e falhas incertas sem reenvio; valores de desenvolvimento 1h/6h; decisão final, ciência e escalonamento dependem de D7 |

## S4  Telegram e aprovações

Objetivo: usar um bot de desenvolvimento com operações controladas e acesso restrito.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S4.1 | Concluído | Criar bot de desenvolvimento no BotFather | Token configurado como segredo e usuário de teste identificado | Bot `@gabinetevirtualbot` criado; token validado sem exibi-lo; segredo e ID autorizado gravados no `.env`; não alterar o bot financeiro atual |
| S4.2 | Concluído | Implementar entrada Telegram com testes locais | Validar origem e usuário; deduplicar atualizações; persistir antes de confirmar recebimento | Endpoint `/api/telegram/webhook`, segredo Telegram, allowlist e fila `TELEGRAM.UPDATE`; V11; seis testes HTTP e 24 reentregas concorrentes em PostgreSQL passaram |
| S4.3 | Em validação | Conectar conversa e enviar respostas | Pedido de texto é recebido, processado e respondido pelo bot real | Worker cria conversa persistente por chat, usa IDs estáveis e prepara entrega idempotente; adaptador Bot API classifica falhas e só é instanciado com envio ativado. Testes H2 e transporte HTTP simulado passaram; validação real depende de S4.7 e HTTPS |
| S4.4 | Concluído | Definir política de ações e modelo de aprovação | Toda ferramenta declara autonomia; ação pendente vincula parâmetros, usuário e validade | Catálogo v1 validado; migração V12 aplicada no PostgreSQL local e esquema verificado pelo Hibernate; suíte: 106 testes, 96 aprovados, 10 opt-in ignorados |
| S4.5 | Concluído | Implementar botões de confirmação e execução | Confirmar uma vez; rejeitar aprovação vencida, alterada ou obsoleta; cancelar sem executar | V13 guarda teclado junto à entrega; callback privado autorizado; teste ponta a ponta mensagem→botão→conclusão; 110 testes padrão passam (10 opt-in ignorados) |
| S4.6 | Em validação | Entregar lembretes, resumo e avisos de compromissos no Telegram | Testar entrega, reinício, atraso e falha sem exposição de dados a outro usuário | V21 aplicada; RLS ativo; aviso próximo a 30 minutos implementado. Flag desligada até definição das janelas D7; falta teste pelo bot |
| S4.7 | Em validação | Proteger a superfície HTTP antes de publicação | Endpoints internos não ficam públicos; webhook tem validação e configuração apropriadas | Instância separada em 8081 e túnel HTTPS temporário; endpoints internos responderam 404 pelo túnel e webhook sem segredo 401; revisar após teste do usuário |

## S5  Áudio e documentos

Objetivo: aceitar os formatos escolhidos pelo cliente e encaminhar extrações às regras do domínio.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S5.1 | Concluído | Definir armazenamento e política de anexos | Tipos, tamanho, retenção, acesso e limites documentados; metadados separados do conteúdo | Política em `ATTACHMENTS.md`: Supabase Storage privado; tipos e limites iniciais; expiração em 30 dias; exclusão confirmada; backup de até 30 dias como meta |
| S5.2 | Concluído | Receber e armazenar anexos Telegram | Download autorizado, validação e trabalho persistido; arquivo não publicado por padrão | PDF real enviado pelo usuário: registro `STORED`, tipo detectado `application/pdf`, 617 bytes; objeto correspondente confirmado pela listagem autenticada do bucket privado; webhook sem erros e sem atualizações pendentes |
| S5.3 | Concluído | Transcrever áudio | Transcrição segue o fluxo de texto; falhas e trechos incertos geram tratamento adequado | Implementação com `gpt-transcribe`, conversão OGG/Opus para MP3, entrada efêmera e tratamento seguro de falha; áudio real no Telegram transcrito corretamente e resposta do assistente confirmou contexto do negócio |
| S5.4 | Em validação | Analisar qualquer foto pelo contexto do pedido | Extrair fatos úteis, apontar incertezas e sugerir ação ou perguntar; nunca executar instruções contidas na imagem | Analisador visual genérico e repasse efêmero ao assistente implementados localmente. Build e validação real no Telegram pendentes; Render continua desligado fora de teste controlado. |
| S5.5 | Concluído | Processar documentos extensos | Particionamento, limites, referência de origem e indicação de cobertura parcial | PDFBox extrai texto por página; blocos limitados e referências de páginas implementados; deploy no Render e PDF real do cliente interpretado bem pelo bot, conforme validação do usuário |
| S5.6 | Concluído | Gerar resumos, pendências, análises e rascunhos | Resultado referencia conteúdo fornecido e permite revisão humana; sem protocolo ou prazo autônomo | Síntese e pontos com referências de página implementados; o PDF real foi interpretado bem pelo bot, conforme validação do usuário; não executa ferramentas nem calcula prazo jurídico |
| S5.7 | Backlog | Validar custo e resistência a instruções em anexos | Medir consumo por arquivo e verificar que conteúdo externo não altera permissões | S2.7 e S5.3–S5.6 |

## S6  Integrações do cliente

Objetivo: substituir simulações por fontes reais, preservando os fluxos existentes.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S6.1 | Concluído | Definir contratos de Agenda, Gmail e planilhas | Portas de leitura e simuladores distinguem disponibilidade, desconexão, falha e dados fictícios | Contratos e limites em `INTEGRATION_CONTRACTS.md`; OAuth e leituras Gmail/Agenda validados diretamente; leitura/escrita de planilhas ainda não integrada |
| S6.2 | Em andamento | Definir regras financeiras e planilha | Mapear contextos, categorias, contas, receitas, rateios e planilha pessoal | Primeira fatia limitada a despesas em BRL já registradas no app; abas `Resumo`, `Categorias` e uma aba por categoria. Receitas, contas, rateios e planilha pessoal ainda precisam de regras; ver `FINANCIAL_AND_QUEUE_PLAN.md` |
| S6.3 | Concluído | Definir fonte canônica e autorização de escrita para a primeira fatia | PostgreSQL mantém os lançamentos; exportação explícita exige aprovação no Telegram e tem deduplicação por UUID | Planilha de negócios é espelho sob pedido; mudança restrita ao fluxo de despesas já registradas |
| S6.4 | Concluído | Configurar autorização Google | OAuth seguro; credenciais externas e consentimento da conta cliente validados | Console configurado pelo usuário; sete variáveis Google aplicadas no Render. Deploy `3709d2b` live e health UP; autorização real concluída em 24/10/2026 às 19h22; status OAuth configured=true/connected=true e escopos Gmail/Agenda confirmados |
| S6.5 | Em validação | Implementar métricas determinísticas de despesas | Calcular total, média e agrupamentos por período, negócio e categoria | Implementado para despesas em BRL registradas no app; não cobre receitas, saldo bancário, dívidas, contas ou planilha pessoal. Cálculos no backend |
| S6.6 | Em validação | Integrar Google Agenda | Ler compromissos e alimentar o resumo com datas e fuso corretos | Adaptador real, paginação limitada e criação idempotente após aprovação implementados; OAuth real concluído; adaptador corrigido validado com API real (Agenda principal sem eventos nos próximos sete dias); falta validação pelo bot após deploy e criação aprovada |
| S6.7 | Em validação | Integrar Gmail e seleção de relevância | Leitura e identificação de pendências com origem; sem envio autônomo | Adaptador de leitura limitada e fonte do resumo implementados; OAuth real concluído; adaptador corrigido validado com API real, incluindo metadados de uma mensagem; falta validação pelo bot após deploy e refinamento de relevância com D6 |
| S6.8 | Backlog | Consolidar resumo com fontes reais | Financeiro, tarefas, Agenda e Gmail; erros e fontes desconectadas visíveis | S3.5 e S6.5–S6.7; Projuris e Drive continuam fora |
| S6.9 | Em validação | Criar planilha de negócios e sincronização sob pedido | Criar abas de resumo/configuração e abas por categoria; exportar com ID estável e sem duplicar em retentativas | V20 aplicada; agora inclui criação vazia idempotente após pedido explícito, sem confirmação Telegram. Exportação de despesas segue com aprovação e fila persistente. Cliente informou que autorizou os escopos Google; Blueprint ativa `GOOGLE_SHEETS_ENABLED=true`. Falta publicar o código e validar criação e exportação reais |
| S6.10 | Backlog | Enfileirar balanços financeiros e entregas agendadas | Trabalho único por escopo/período, processamento assíncrono e entrega Telegram rastreável | Sincronização aprovada ao Sheets já usa a fila; falta criar `FINANCE.REPORT` e agendar entregas financeiras após definir conteúdo, frequência e comportamento de atraso |
| S6.11 | Em validação | Usar Google Tasks como fonte canônica de tarefas | Criar/listar tarefas, concluir com aprovação e incluir pendências no resumo sem duplicar os dados no banco local | Cliente escolheu Google Tasks; V21 aplicada e código implantado; requer habilitar Google Tasks API, novo consentimento OAuth, ativar `GOOGLE_TASKS_ENABLED` e validar pelo bot |

## S7  Operação e piloto

Objetivo: disponibilizar uma primeira versão utilizável com capacidade de recuperar falhas e medir resultados.

| ID | Status | Tarefa | Critério de aceite | Dependências e evidências |
| --- | --- | --- | --- | --- |
| S7.1 | Pronto | Preparar integração contínua | Build e testes automatizados sem segredos nem dependência de contas reais | Hospedagem do repositório ainda a definir; pode preparar configuração local |
| S7.2 | Concluído | Configurar Supabase e Render | Ambiente acessível, migrações, segredos, conexão SSL e saúde verificados | Repositório privado conectado; Supabase V1–V17 aplicadas; role exclusiva `gabinete_bot` sem administração do banco; Render publicado e health HTTP 200/UP confirmado. Variáveis nativas `SPRING_DATASOURCE_*`; IA real, envios/notificações e resumo seguem desligados; entrada Telegram/anexos ativa e S5.2 validada. Monitor externo ainda a configurar |
| S7.3 | Backlog | Definir backup, restauração e retenção | Restauração testada e tratamento dos arquivos definido | S7.2 e D8; não presumir backup automático do plano |
| S7.4 | Backlog | Operar com logs e limites de custo | Identificar falha por pedido, acompanhar fila/entregas e bloquear gasto acima da regra configurada | S2.7, S3.1–S3.2 e S7.2 |
| S7.5 | Backlog | Validar a primeira entrega com dados do cliente | Fluxos prioritários e formatos passam na revisão; limites e falhas conhecidos documentados | S4–S6 e acesso D6; sem credenciais ou dados sensíveis no repositório |
| S7.6 | Backlog | Executar piloto e revisar backlog | Medir acerto, latência, custo e utilidade do resumo; registrar ajustes por tarefa | S7.3–S7.5; duração do piloto a combinar |

## Registro de dependências

| ID | Dependência | Situação atual | Como desbloquear |
| --- | --- | --- | --- |
| D1 | PostgreSQL real para validação | Liberada; PostgreSQL do projeto em 15432 e suite validada em container PostgreSQL isolado | S1.7 concluida; repetir verificacoes quando o esquema mudar |
| D2 | Provedor, modelo e chave de LLM | Liberada: créditos adicionados; teste real e S2.9 validados com OpenAI/Luna | Acompanhar saldo e consumo; novas avaliações opt-in fazem chamadas cobradas |
| D3 | Bot de desenvolvimento e usuário Telegram permitido | Bot/token validados; segredo e ID autorizado configurados no `.env`; teste HTTPS temporário encerrado | A instância em 8081 e o túnel foram parados a pedido do usuário; webhook removido sem descartar atualizações; configuração normal no `.env` continua desligada |
| D4 | Google e financeiro | Console Google configurado; Gmail/Agenda conectados. Cliente informou em 25/10/2026 que concluiu as configurações e autorizou tudo solicitado, incluindo `drive.file`; código e V20/V21 publicados anteriormente. `GOOGLE_TASKS_ENABLED` ainda requer ativação/validação; o Blueprint agora ativa Sheets | Publicar a implementação da planilha vazia e validar a Sheets API no bot. Planilha pessoal, XP/Mercado Pago/Santander, receitas e rateios seguem fora do escopo atual |
| D5 | Ambiente Render e Supabase | Deploy `86f4e44` live com health UP; V22 aplicada pelo Flyway; RLS forçado nas 27 tabelas públicas; `anon` e `authenticated` sem privilégios de tabela; advisor sem alertas | Manter RLS e políticas de acesso nas migrações de novas tabelas |
| D6 | Regras e exemplos do cliente | Contexto financeiro amplo conhecido; categorias, regras de rateio, identificação dos negócios e critérios de e-mail ainda pendentes | Confirmar mapeamento após inspeção; obter exemplos anonimizados de mensagens e transações |
| D7 | Antecedência, atrasos e ciência de lembretes | Janelas aprovadas em 24/10/2026: lembrete até 1h atrasado; resumo das 07h até antes das 13h no mesmo dia; aviso do Calendar até 3min após o marco de 30min (no máximo 27min antes do evento). Alertas e ferramenta `createReminder` continuam desligados | Fazer validação operacional e definir confirmação de leitura, repetição/escalonamento e recorrência antes de ligar `TELEGRAM_NOTIFICATIONS_ENABLED` e `REMINDER_TOOLS_ENABLED` |
| D8 | Retenção de dados e arquivos | Parcialmente definida: anexos originais ficam até 30 dias após processamento (ou recebimento se falharem); cliente aprovou expurgo após 7 dias de trechos de e-mail e conteúdo derivado em conversas/snapshots/entregas. V23 aplicada no Render pelo deploy `86f4e44`; serviço health UP e os três marcadores de expiração existem no Supabase. Não havia registros vencidos para verificar o expurgo em dados antigos; testes automatizados não foram executados. Backup pode reter cópias até 30 dias; Telegram e OpenAI ficam fora do expurgo local. Retenção geral de conversas/dados estruturados e transparência do uso continuam pendentes | Validar expurgo com dados controlados; decidir retenção de backups/dados restantes e informar o cliente sobre o fluxo Google/OpenAI antes de ligar o resumo; validar restauração em S7.3 |
| D9 | Responsável pelos prazos jurídicos | Cliente informou outra pessoa, sem identificá-la | Confirmar nome ou função antes de qualquer cobertura jurídica operacional |

## Evolução adiada

| ID | Status | Item | Condição para reconsiderar |
| --- | --- | --- | --- |
| F1 | Adiado | Integração Google Drive | Necessidade concreta após a primeira entrega |
| F2 | Adiado | Integração Projuris | Definir caso de uso, acesso, viabilidade e D9 |
| F3 | Adiado | Captura e tratamento automático de prazos jurídicos | Fonte confiável, responsável e processo de validação definidos; não faz parte da cobertura atual |
| F4 | Adiado | Fine-tuning, agentes adicionais e infraestrutura distribuída | Avaliações mostrarem necessidade e benefício mensurável |

## Histórico do quadro

| Data | Atualização |
| --- | --- |
| 24/10/2026 | Segurança Supabase: RLS habilitado e forçado nas 27 tabelas de `public`, com política `gabinete_bot_backend_access`; privilégios de tabela/sequência revogados de `anon` e `authenticated` e privilégios futuros limitados. Consulta com o papel `gabinete_bot` confirmou acesso operacional; advisor sem alertas. Flyway V22 aplicada no Render pelo deploy `6a3587d`, health 200/UP. |
| 24/10/2026 | S6.4, S6.6 e S6.7 implementadas localmente: OAuth Google web com state de uso único, PKCE, tokens AES-GCM criptografados, endpoints protegidos, Gmail limitado a cabeçalhos/trecho curto, leitura paginada da Agenda, consultas nas ferramentas e resumo diário, e criação de evento somente após aprovação Telegram. Flyway V19 cria tabelas de conexão. Falta configurar/validar credenciais OAuth e autorização do cliente. Gmail `gmail.readonly` é escopo restrito; manter resumo desligado enquanto D8 e requisitos de verificação/avaliação Google forem confirmados. S6.2/S6.5 (planilha e fluxo financeiro novos) continuam backlog para depois das integrações Google. |
| 24/10/2026 | S6.4, S6.6 e S6.7 implementadas e publicadas: OAuth Google web com state de uso único, PKCE, tokens AES-GCM criptografados, endpoints protegidos, Gmail limitado a cabeçalhos/trecho curto, leitura paginada da Agenda, consultas nas ferramentas e resumo diário, e criação de evento somente após aprovação Telegram. Flyway V19 aplicado no Supabase e serviço Render saudável. A primeira inicialização no Render não aplicou a migração pendente; ela foi executada pelo Flyway localmente. Investigar essa diferença antes da próxima migração de produção. Falta configurar/validar credenciais OAuth e autorização do cliente. Gmail `gmail.readonly` é escopo restrito; manter resumo desligado enquanto D8 e requisitos de verificação/avaliação Google forem confirmados. S6.2/S6.5 (planilha e fluxo financeiro novos) continuam backlog para depois das integrações Google. |
| 24/10/2026 | S6.1 concluída: contratos tipados somente de leitura para Agenda, Gmail e planilhas, resultados `AVAILABLE`/`DISCONNECTED`/`ERROR` e simuladores explícitos. Correção do cliente: bot financeiro de negócios e planilha ainda não existem e serão construídos; a planilha pessoal citada é separada. OAuth Google ainda não implementado. |
| 24/10/2026 | Primeira fatia financeira implementada localmente: V20 persiste o estado do livro e marca despesas exportadas; o backend calcula métricas determinísticas de despesas; após aprovação no Telegram, worker persistente cria a planilha no Google autorizado, com `Resumo`, `Categorias` e uma aba por categoria, e deduplica linhas pelo UUID. `GOOGLE_SHEETS_ENABLED=false` continua no Render. A compilação Maven passou; testes e validação real não foram executados. Falta implantar V20, habilitar Sheets API, reconectar o cliente para `drive.file`, ligar a flag e validar a exportação. Receitas, saldos, contas, planilha pessoal e relatórios financeiros agendados ficam para etapas posteriores. |
| 25/10/2026 | S6.9 ampliada localmente: além da criação idempotente da planilha e exportação aprovada, o bot passa a poder listar abas, ler intervalos, criar/renomear/excluir abas, editar valores tipados e fórmulas, limpar intervalos e aplicar formatos. Toda edição geral exige aprovação no Telegram; leituras ficam limitadas a 200 células, e abas internas têm proteções. Compilação Maven concluída; não publicado nem validado no Telegram. Próximo: publicar e validar criação, fórmula, edição/leitura, aprovação e exportação no Google Sheets do cliente. |
| 24/10/2026 | Imagens e respostas Telegram: análise ampliada para qualquer JPEG/PNG orientada pela legenda/contexto; confirmações amigáveis e sem nomes internos de ferramentas. Compilação limpa passou; deploy e validação real pendentes. Decisão posterior do cliente: tarefas na lista padrão do Google Tasks; compromissos no Calendar com recibo local para aviso Telegram cerca de 30 minutos antes. Código e V21 compilam; ativação depende de deploy, migração e novo consentimento Google. |
| 24/10/2026 | S5.1 concluída após aprovação da política: bucket privado no Supabase Storage; áudio OGG/MP3/M4A, imagens JPEG/PNG e documentos PDF/DOCX; limite de 20 MB, 10 minutos de áudio e 50 páginas; expiração do arquivo em 30 dias e confirmação para exclusão antecipada. O limite de backup de 30 dias é meta a validar na implantação; retenção de conversa e de dados estruturados fica separada. S5.2 pronta para implementação. |
| 24/10/2026 | S5.2 implementada e em validação: entrada Telegram restrita ao usuário autorizado, fila persistente e deduplicada, download pelo Bot API, validação por assinatura, upload ao bucket privado do Supabase, legenda separada dos metadados e expiração automática do objeto em 30 dias. V15–V17 aplicadas localmente; compilação Java 21 em cópia limpa e inicialização sem serviços externos passaram. Não foram executados testes automatizados nem usada conta real do Telegram/Supabase. Para validação final faltam criar/configurar o bucket e testar arquivo real; transcrição, extração, exclusão antecipada confirmada e limite de páginas ficam em tarefas seguintes. |
| 24/10/2026 | Validação real de Storage: PDF mínimo temporário enviado, baixado e excluído do bucket privado; listagem confirmou remoção. |
| 24/10/2026 | Preparação para Render: Dockerfile Java 21, `.dockerignore` que exclui `.env`/artefatos locais e Blueprint `render.yaml` criados. O Blueprint Free mantém IA, Telegram, resumo e anexos desligados e guarda credenciais como campos a preencher no painel. `PUBLIC_WEBHOOK_ONLY` permitirá `GET /actuator/health` sem detalhes para o monitor externo planejado. Render Free pode reiniciar instâncias e o cron nativo tem cobrança mínima; S7.2 continuava bloqueada até Git remoto, conexão Supabase Postgres e deploy. |
| 24/10/2026 | S5.2 concluída: PDF de teste recebido pelo webhook real e armazenado no bucket privado. Banco registrou `STORED`, tipo `application/pdf`, 617 bytes; a listagem autenticada do Storage confirmou o objeto. Telegram reportou zero atualizações pendentes e nenhum erro de webhook. OpenAI, respostas automáticas e notificações continuaram desligadas. |
| 24/10/2026 | S5.3 concluída após teste real: áudio de voz enviado pelo Telegram foi transcrito corretamente; em segundo áudio, Luna entendeu a solicitação e respondeu usando o contexto do negócio. A solicitação incluía duas tarefas; a política limita escrita a uma por mensagem e exige prioridade explícita para criar tarefa. Validar criação com pedido isolado e prioridade informada. Flags temporárias de transcrição/envio redefinidas para `false` no Render; deploy de aplicação em andamento. Custo por minuto ainda não entra no relatório de tokens; medir na S5.7. |
| 24/10/2026 | S5.4 implementada e implantada no Render: fotos JPEG/PNG (inclusive enviadas como arquivo) são validadas e seguem à extração estruturada pelo GPT‑6 Luna. Valores incertos são anulados e enviados ao assistente para esclarecimento, sem OCR integral no histórico. A chamada usa `store=false` e registra tokens/custo estimado; V18 remove a dependência de uma solicitação do assistente para métricas de extração. Teste de fatura/boleto LINQ: a foto permite ler R$ 119,99 e várias datas, mas o bot não extraiu valor nem data. Investigar suporte explícito a faturas e diferenciar emissão, vencimento e período antes de concluir S5.4. |
| 24/10/2026 | S5.5/S5.6 em andamento: PDFs pesquisáveis são extraídos localmente por página, divididos em blocos limitados e analisados pelo GPT‑6 Luna com saídas estruturadas, resumo, resposta ao pedido e citações de páginas. Limites atuais: 20 MB, 50 páginas, 12 blocos e texto temporário em memória; páginas sem texto selecionável aparecem como cobertura parcial. Nenhuma ferramenta é executada nem prazo jurídico calculado. Falta build/deploy e validação com PDF real no Telegram. |
| 24/10/2026 | S5.5/S5.6 validadas com PDF real do cliente no Telegram: segundo o usuário, o bot interpretou bem o documento. A análise de documentos sem texto selecionável ainda não faz OCR; validação de custo e resistência a instruções em anexos segue na S5.7. Flags temporárias de análise e envio redefinidas para `false` no Render; deploy concluído e serviço saudável. |
| 23/10/2026 | Quadro criado com sete sprints, base entregue registrada e dependências externas separadas. Próxima tarefa sugerida: S2.1. |
| 23/10/2026 | OpenAI escolhido. S2.1, S2.2 e S2.3 concluídas; S2.7 e S2.8 parciais. 21 testes passaram, incluindo contrato HTTP local da Responses API. S2.6 permanece bloqueada até validação real. Próxima tarefa: S2.4. |
| 23/10/2026 | Luna configurado com xhigh por escolha do usuario. .env preparado sem chave, importacao automatica habilitada, limites de saida e timeout ampliados para raciocinio extra alto. D2 continua pendente de validacao real. |
| 23/10/2026 | Corrigido conflito com servico existente na porta 5432: PostgreSQL do projeto usa 15432. Container iniciado e healthy, volume preservado. D1 liberada e S1.7 pronta para validacao dos fluxos reais. |
| 23/10/2026 | Diagnostico de HTTP 502: provedor retorna HTTP 429 credit_balance_exhausted. Chave presente, mas conta sem creditos. Adicionado tratamento de erro explicito; S2.6 continua bloqueada por saldo de API. |
| 23/10/2026 | Usuario adicionou creditos. Consulta real de negocios retornou HTTP 200, COMPLETED, listBusinesses bem-sucedida e lista vazia. Uso reportado: 1443 tokens de entrada e 24 de saida. D2 liberada; S2.6 concluida. |
| 23/10/2026 | S2.4 e S1.7 concluidas: memoria por conversationId, turnos limitados, migracao V3, isolamento e bloqueio de concorrencia. Suite de 34 testes passou em H2 e com servicos em PostgreSQL 17. Teste OpenAI em ambiente isolado continuou esclarecimento apos reinicio e gravou uma unica tarefa; reenvio devolveu o resultado salvo. |
| 23/10/2026 | S2.5 concluida: cadastro idempotente de aliases, resolucao exata normalizada e bloqueio de escrita apos ambiguidade. 46 testes passaram em H2 e com servicos em PostgreSQL 17; migracoes V4/V5 preservam negocios existentes. Teste OpenAI em banco isolado pediu escolha para apelido compartilhado e associou a tarefa ao escritorio apos a resposta do usuario. |
| 23/10/2026 | S2.7 implementada: migração V6 registra tokens, modelo, esforço, duração e custo estimado por chamada; teto mensal USD configurável e endpoint local de uso. Em validação; o orçamento fica desativado por padrão até ser definido. |
| 23/10/2026 | S2.7 concluída: Flyway V6 aplicada no PostgreSQL local; health UP; GET de uso mostra 2 chamadas da consulta OpenAI, 2.215 tokens de entrada, 24 de saída e US$ 0,0002335 estimados. Teto de gastos segue desativado até definir o orçamento mensal. |
| 23/10/2026 | S2.8 concluída: corpus fictício em português com 13 casos e teste estrutural local; cobre pedidos completos, consultas, ambiguidades, dados ausentes, falhas, reenvio, ações não autorizadas e instruções maliciosas em dados. Sem chamadas pagas. Próxima tarefa: S2.9, avaliação ponta a ponta isolada. |
| 23/10/2026 | Validação da S2.8 concluída: `mvnw test` passou com 47 testes e nenhuma falha; perfil de teste simulado, sem cobrança de IA. |
| 23/10/2026 | S2.9 concluída: avaliação opt-in de 12 casos com Luna `xhigh` passou no H2 descartável; 28.940 tokens de entrada, 1.997 de saída, 43,272 s e US$ 0,0038925 estimados. Falha forçada permanece coberta pelos testes sem cobrança. |
| 23/10/2026 | S3.1 concluída: migração V7 e fila interna com reservas transacionais `SKIP LOCKED`, tokens de reserva, limite de tentativas, reagendamento, expiração e recuperação. Seis testes H2 e 32 reservas concorrentes em PostgreSQL 17 isolado passaram; o container temporário foi removido e o PostgreSQL local do projeto não foi alterado. Próxima tarefa: S3.2. |
| 23/10/2026 | S3.2 concluída: migração V8, chave idempotente por entrega, reserva e limite de tentativas, transporte simulado, classificação de falha segura/permanente/incerta e reconciliação sem reenvio automático após estado `UNKNOWN`. Dez testes H2 passaram; no PostgreSQL 17 isolado passaram 24 criações concorrentes com uma única entrega e 32 reservas concorrentes sem duplicação; banco local do projeto não foi alterado. A suíte padrão completa passou com 67 testes (63 aprovados, quatro opt-in ignorados). Próxima tarefa: S3.3. |
| 23/10/2026 | S3.3 concluída: migração V9 e API para criar, consultar, listar e cancelar lembretes pontuais. Horário local e fuso IANA são persistidos junto ao instante; padrão `America/Sao_Paulo` pode ser configurado por `REMINDER_TIME_ZONE`; mudança de fuso é validada. Seis testes H2, teste HTTP e dois testes PostgreSQL 17 isolado passaram; a criação concorrente com o mesmo `requestId` mantém um registro. Não há envio automático nem recorrência. Próxima tarefa: S3.4. |
| 23/10/2026 | S3.4 concluída: contratos de fontes para tarefas, lembretes, despesas, planilhas financeiras, Google Agenda, Gmail e prazos jurídicos. A coleta distingue dados disponíveis (inclusive resultado vazio), fonte desconectada e falha, sem ocultar o estado das outras fontes. Dados simulados têm marca explícita e nenhum adaptador externo está ativo. Cinco testes de contrato passaram. Próxima tarefa: S3.5. |
| 23/10/2026 | S3.5 concluída: migração V10 cria uma execução persistida por data local; o scheduler agenda `SUMMARY.DAILY` às 07h em `America/Sao_Paulo` e o worker exclusivo grava o snapshot e estados das fontes, sem consumir outros tipos de trabalho. Quatro testes H2 e validações de concorrência e reserva seletiva em PostgreSQL 17 passaram; suíte completa: 88 testes, 80 aprovados e oito opt-in ignorados. Migração V10 aplicada ao PostgreSQL local; aplicação encerrada após validar. Nenhum adaptador de fonte está ativo e o envio Telegram permanece pendente. Próxima tarefa: S3.6. |
| 23/10/2026 | Fontes locais conectadas ao `summary`: tarefas pendentes (até 100 itens), lembretes agendados para o dia e despesas registradas na data do resumo (até 100 itens); fontes externas continuam desconectadas. A consulta H2 passou e PostgreSQL 17 validou consultas vazias disponíveis. Suíte completa: 90 testes, 81 aprovados e nove opt-in ignorados. Próxima tarefa: S3.6. |
| 23/10/2026 | S4.2 concluída: webhook Telegram opcional exige segredo, aceita apenas texto privado do usuário configurado, ignora mensagens sem suporte sem retentativa e persiste mensagens autorizadas na fila com idempotência por `update_id`. Migração V11 aplicada ao PostgreSQL local; seis testes HTTP H2 e 24 reentregas concorrentes em PostgreSQL 17 isolado passaram; suíte padrão: 97 testes, 87 aprovados, dez opt-in ignorados. Bot real continua desligado até S4.1. Próxima tarefa: S4.3. |
| 23/10/2026 | Preparação da S4.1: variáveis `TELEGRAM_BOT_TOKEN` e validação de configuração adicionadas. A integração continua desligada; falta criar o bot no BotFather e identificar o usuário autorizado. O token deve ser inserido somente no `.env` local, nunca nesta conversa nem no repositório. Próximo passo disponível: S3.6 com política inicial ou concluir S4.1 após a ação do cliente. |
| 24/10/2026 | S4.1 em andamento: bot `@gabinetevirtualbot` criado; token validado via API sem exibi-lo; segredo de webhook gerado e gravado no `.env`. `getUpdates` ainda sem mensagens; falta o cliente enviar `/start` para obter o ID numérico autorizado. `TELEGRAM_ENABLED` continua `false`. |
| 24/10/2026 | S4.1 concluída para desenvolvimento: após `/start`, o ID privado do remetente foi identificado e gravado no `.env` sem registrar o valor no quadro. Bot e token estão validados, segredo local configurado. `TELEGRAM_ENABLED=false` permanece até implantação com HTTPS; próximo passo: S4.3. |
| 24/10/2026 | S4.3 implementada e em validação: atualização enfileirada segue para `AssistantService`, com conversa persistente por chat e IDs idempotentes de pedido/entrega. Resposta é persistida antes da conclusão do trabalho; dispatcher filtra o canal para não consumir outras entregas. Adaptador `sendMessage` oficial só é carregado com `TELEGRAM_ENABLED` e `TELEGRAM_SEND_ENABLED`; worker também exige ativação explícita. Testes com H2 e transporte simulado passaram, sem chamadas OpenAI ou Telegram. Falta implantação HTTPS para validar com o bot real; próxima tarefa pronta: S4.4. |
| 24/10/2026 | S4.4 implementada e em validação: catálogo independente atribui `READ_ONLY`, `AUTOMATIC` ou `REQUIRES_APPROVAL`; schemas do provedor só podem publicar ações de leitura ou gravação local autorizada. Migração V12 adiciona propostas persistentes com usuário, pedido de origem, parâmetros JSON canônicos, hash, status e TTL configurável de 15 minutos. ID repetido com conteúdo igual retorna a proposta original sem prolongar validade; diferenças de usuário ou payload são rejeitadas. A S4.5 ainda implementará botões, transições e execução. |
| 24/10/2026 | S4.4 concluída: 106 testes executados, 96 aprovados e dez opt-in ignorados. Migração V12 aplicada no PostgreSQL local; Hibernate validou o esquema. A tentativa de iniciar outro backend encontrou a porta local 8080 já ocupada e encerrou sem afetar o processo que a utiliza. Próxima tarefa: S4.5, botões e decisão humana. |
| 24/10/2026 | S4.5 implementada: proposta `completeTask` envia mensagem Telegram com botões Aprovar/Cancelar; callbacks autenticados são idempotentes; aprovação vencida, repetida ou com tarefa obsoleta não executa; bloqueio pessimista serializa conclusões concorrentes. V13 foi aplicada no PostgreSQL local. Teste ponta a ponta cobre recebimento, teclado, callback e conclusão. Suíte: 110 testes, 100 aprovados, 10 opt-in ignorados. S4.7 iniciada com filtro de instância pública que permite apenas POST do webhook. |
| 24/10/2026 | S4.7 em validação: instância isolada na porta 8081 com `PUBLIC_WEBHOOK_ONLY=true`; túnel HTTPS ngrok temporário registrado no bot com segredo e atualizações `message`/`callback_query`. Pelo endpoint público, API interna e health retornaram 404, webhook sem segredo retornou 401. Uma atualização pendente chegou, foi processada no PostgreSQL e o Telegram confirmou uma entrega `SENT`; o uso real foi 1.175 tokens de entrada, 73 de saída e US$ 0,000154 estimados em OpenAI/Luna `xhigh`. Sem erros reportados pelo webhook. Aguardando o usuário confirmar a resposta no app. |
| 24/10/2026 | Teste temporário pausado a pedido do usuário: webhook do Telegram removido com `drop_pending_updates=false`; instância da porta 8081 e túnel ngrok encerrados. Backend preexistente na porta 8080 e PostgreSQL na 15432 continuam ativos. `getWebhookInfo` confirmou URL vazia e zero atualizações pendentes. |
| 24/10/2026 | S4.6 implementada e em validação: V14 persiste recibos de notificações e expiração das entregas; lembretes vencidos e snapshots prontos geram uma entrega por origem para o usuário autorizado. Cancelamento antes do envio, atraso expirado, snapshot inválido, falhas de transporte e destinatário divergente cobertos por testes. Suíte final em cópia isolada: 121 testes, 111 aprovados, dez opt-in ignorados; oito cenários também validados no PostgreSQL 17 descartável, incluindo 24 chamadas concorrentes sem duplicação. V14 aplicada ao banco local sem servidor HTTP, bot ou IA real; container de teste removido. S3.6 recebe a parte técnica de atraso, mas D7 continua pendente para política final e ciência de alertas. |

| 24/10/2026 | Respostas Telegram restabelecidas: duas respostas PENDING em modo simulado identificadas; OpenAI e envio real reativados e flags de IA/audio/documentos preservadas com sync: false no Blueprint. Deploy 00d3c00 live às 19h31, health UP; duas entregas confirmadas SENT com recibos Telegram reais 64 e 65. Pedidos anteriores não foram reexecutados. Falta novo prompt para validar linguagem natural e consultas Google. |

| 24/10/2026 | Consultas Google: URLs corrigidas, cinco testes aprovados e adaptadores reais validados (Gmail com metadados e Agenda principal vazia sem erro); deploy b7fd956 live e health UP. Botões Telegram: webhook corrigido de apenas message para message/callback_query, preservando segredo e atualizações; proposta de evento ainda PENDING e válida. Aguardando novo clique do usuário e confirmação da criação. |
| 25/10/2026 | Ajuste do fluxo financeiro: despesa pode ser registrada sem negócio; negócio é cadastro/contexto do app (pessoal, escritório ou negócio), enquanto categoria classifica o gasto. Ferramenta de cadastro explícito de negócio adicionada ao Telegram; métricas e exportação preservam despesas sem associação. Migração V24 corrige a associação opcional; alterações locais ainda precisam ser implantadas e validadas. |

| 25/10/2026 | S6.9: leitura de fórmulas originais, resultados, erro/localidade/formato numérico e conferência pós-gravação; validador de QUERY corrigido para ignorar literais. Novas abas com padrão visual; TABLE/REPORT/AUTO_FIT/WRAP/INTEGER/PERCENT e formato automático em datas tipadas. Dez testes focados sem chamadas ao Google ou IA; integração H2 bloqueada por índice parcial na V15 preexistente. Publicação e validação pelo Telegram pendentes. |

| 25/10/2026 | Correção das aprovações: a busca por pendingActionId percorre todos os resultados, inclusive quando a consulta da planilha vem antes da edição. Duas propostas reais de delete_tab estavam PENDING sem entrega associada; nenhuma exclusão havia ocorrido. Treze testes focados aprovados (dez de planilhas e três de roteamento Telegram); aguardando deploy da correção. |

| 25/10/2026 | Deploy 0d9c66f live no Render, health UP e sem erros recentes nos logs. Correção compartilhada de aprovação validada em 16 testes focados: planilhas, Agenda, conclusão de tarefas e exportação. Recuperado somente o trabalho da proposta mais recente de exclusão, reutilizando o resultado persistido; entrega com botões confirmada SENT (recibo Telegram 189), ação ainda PENDING. Nenhuma exclusão executada. Melhorias de diagnóstico, conferência e apresentação de planilhas também publicadas; validação final no Telegram continua a cargo do usuário. |

| 25/10/2026 | Preparação da migração entre contas Render: Blueprint completo com 37 variáveis do export (22 públicas, 15 campos do serviço), sem Environment Group; `.env` local e aliases JDBC alinhados ao export. `*.env` protegido no Git/Docker, backup local preservado e JSON Schema oficial validado. Credenciais individuais, vínculo Google/webhook e troca efetiva do serviço ainda dependem da configuração da nova conta. |

| 26/10/2026 | NL.1–NL.5 publicados no commit `770bd27`, deploy `dep-dbfnjljl550s7396b1q0` live. V25 aplicada; RLS forçado nas duas tabelas novas, políticas exclusivas para `gabinete_bot` e sem SELECT para anon/authenticated. Health UP, webhook sem erros e log confirma reminders/notifications/googleTasks/spreadsheets=true. Build com 36 testes automatizados aprovados; seis cenários com modelo real aprovados. |


## Agenda unificada e aviso opcional

| ID | Status | Entrega | Evidência |
| --- | --- | --- | --- |
| CAL.1 | Concluído | Atividades pessoais no Calendar e banco, criação automática | Serviço e migração V26; identidade determinística e estado de sincronização |
| CAL.2 | Concluído | Avisos nativos Google + Telegram ou nenhum aviso | Contrato HTTP com overrides vazios/pop-up e testes de fila |
| CAL.3 | Concluído | Esclarecimento oferecendo só registrar e continuidade da escolha | Sete cenários com Sol 6.1 low aprovados em ambiente isolado |
| CAL.4 | Concluído | Publicar, desativar Tasks e migrar os pendentes | Deploy live, V26 aplicada, flags conferidas; duas tarefas e um evento existente ativos no registro unificado |

Google Tasks passa a ser substituído por atividades no Calendar; sua autorização existente é usada apenas para importar os registros antigos. O fluxo antigo de lembrete local é desabilitado. Ver `UNIFIED_CALENDAR_ACTIVITIES.md`.

| 26/10/2026 | Agenda unificada publicada em `0bba531`, deploy `dep-dbfugvsipgvc73dulta0` live. V26 aplicada; RLS forçado e política de `gabinete_bot`, sem SELECT para anon/authenticated. Health UP; logs confirmam Calendar activities=true, notifications=true, Google Tasks=false e legacyReminders=false. Migração: duas tarefas antigas com data e um evento existente ativos, todos sem aviso; zero PENDING/NEEDS_DATE. 51 testes automatizados e sete cenários com modelo real aprovados. |

## Polimento do fluxo de planilhas

| ID | Status | Entrega | Evidência |
| --- | --- | --- | --- |
| SHEETS.1 | Em andamento | Proteger abas financeiras e conferir exportações | Edições genéricas bloqueadas nas abas identificadas como `Resumo`, `Categorias` ou despesas gerenciadas por ID/cabeçalho. Exportação compara todos os campos, relê a linha após `append` e interrompe em divergência ou resultado incerto. Compilação Maven passou; testes comportamentais pendentes. Proteção contra concorrência entre instâncias ainda precisa de reserva distribuída antes de escalar o backend. |
| SHEETS.2 | Backlog | Contextualizar abas e categorias | Schema semântico, aliases de categorias e proteção conservadora de abas desconhecidas |
| SHEETS.3 | Backlog | Busca e métricas completas | Filtros por categoria/descrição, paginação e semântica estável de “último lançamento” |
| SHEETS.4 | Backlog | Corrigir e excluir despesas pelo domínio | Propostas com versão, auditoria e sincronização recuperável com o Google Sheets |
| SHEETS.5 | Backlog | Refinar linguagem natural e regressões | Corpus ampliado para os fluxos e permissões já implementados |

| 04/11/2026 | SHEETS.1 iniciada localmente: proteção por `sheetId` e reconhecimento de cabeçalhos, conferência completa por UUID após exportação e bloqueio de repetição automática quando o resultado é incerto. Nenhuma alteração publicada no Render ou feita na planilha real. Compilação passou; testes comportamentais e reserva distribuída pendentes. |
