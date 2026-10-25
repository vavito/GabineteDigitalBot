# Escopo do Gabinete Digital

Decisões acordadas em 23 de outubro de 2026.

Para consultar o briefing original e as regras de interpretação dessa fonte, veja [CLIENT_BRIEFING.md](CLIENT_BRIEFING.md). Este documento registra as decisões consolidadas; confirmações posteriores podem detalhar ou atualizar o briefing.

## Objetivo e usuário

Atender uma única pessoa que administra advocacia, negócios próprios, finanças e compromissos pessoais. O Telegram será o canal de interação. Não haverá gestão de múltiplos usuários na primeira versão; o backend deverá restringir o acesso ao identificador Telegram autorizado.

## Prioridades da primeira versão

1. Registrar despesas e separar por negócio.
2. Organizar tarefas e pendências.
3. Enviar resumo diário e lembretes.

Despesas devem conter valor, moeda, data, negócio ou contexto financeiro, categoria, descrição e pagador quando aplicável. Campos obrigatórios ausentes ou referências ambíguas devem gerar perguntas antes da gravação. Regras de rateio precisam ser cadastradas e confirmadas; não podem ser presumidas.

Tarefas serão criadas e consultadas na lista padrão do Google Tasks, sem cópia completa na base local. Prioridade, negócio e detalhes adicionais ficam nas notas quando informados. O prazo do Google Tasks é somente uma data; lembretes em horário exato são um recurso separado. Concluir tarefa continua exigindo aprovação no Telegram.

## Resumo diário e lembretes

O resumo será enviado todos os dias às **07h**, no fuso `America/Sao_Paulo`. Deverá consolidar tarefas, pendências, compromissos, vencimentos financeiros, e-mails relevantes e prazos jurídicos já validados, conforme as fontes efetivamente conectadas.

Na utilização real, o resumo consulta tarefas do Google Tasks e eventos do Google Calendar, além das outras fontes conectadas. Fontes indisponíveis ou não conectadas deverão ser identificadas como tal; ausência de acesso não significa ausência de compromissos ou pendências. Compromissos seguem no Calendar; o banco local guarda apenas recibos dos avisos Telegram enviados cerca de 30 minutos antes.

Os horários de antecedência dos lembretes ainda não foram definidos. O sistema deve permitir configurá-los. As entregas precisam persistir no banco, com controle de tentativas e prevenção de duplicidades.

### Retenção de anexos

Arquivos originais enviados ao bot, incluindo comprovantes vinculados a despesas, ficam no armazenamento do app por **30 dias após o processamento** e depois são excluídos. Se o processamento falhar, o prazo conta do recebimento. O app usará um bucket privado do Supabase Storage; os formatos, limites, exclusão antecipada, metadados e backups estão definidos em [ATTACHMENTS.md](ATTACHMENTS.md). O registro estruturado da despesa é separado do arquivo e não é apagado por essa regra. O prazo de histórico de conversas e dos dados estruturados segue política separada. Este prazo cobre a cópia armazenada pelo app; não apaga a mensagem ou o anexo da conversa do Telegram.

## Autonomia

O assistente poderá registrar tarefas, despesas e lembretes automaticamente, quando o pedido for explícito e os dados necessários estiverem completos e válidos. Consultas sem alteração de dados são somente leitura.

Como a autorização inicial cobre o registro, atualizações/conclusões de tarefas e cancelamentos de lembretes exigirão aprovação até o cliente autorizar essas operações separadamente. Envios a terceiros, exclusões, protocolos jurídicos e outras escritas em serviços externos também exigirão aprovação. Uma integração não herda permissão de escrita por estar conectada.

A aprovação deve se referir a uma ação concreta, com todos os parâmetros exibidos ao cliente. O backend vincula a proposta ao usuário Telegram autorizado, ao pedido de origem, ao nome da operação e a uma cópia imutável dos parâmetros. A validade inicial é de 15 minutos e pode ser configurada. A confirmação precisará vir do usuário autorizado e só valerá uma vez; parâmetros alterados ou uma proposta vencida não poderão ser executados. Uma instrução da LLM, um e-mail ou um documento não constitui aprovação. Na S4.4, as propostas e sua persistência ficam definidas; a confirmação por botão e execução ainda dependem da S4.5.

## Formatos de entrada

Uso previsto de 5 a 15 mensagens por dia, incluindo:

- Texto.
- Áudio, com transcrição.
- Fotos e comprovantes, com extração de dados.
- Documentos extensos, para extração de despesas e vencimentos, identificação de tarefas, resumos, análise e revisão de conteúdo jurídico.

Análises e rascunhos jurídicos serão apresentados para revisão humana. Não haverá protocolo automático nem definição autônoma de prazos processuais. Arquivos extensos poderão ser processados em partes, com limites e acompanhamento do trabalho.

## Integrações

| Fonte | Decisão de escopo |
| --- | --- |
| Bot financeiro atual e suas planilhas | Integrar na primeira entrega, após inspecionar estrutura e funcionamento |
| Planilha de finanças pessoais | Integrar na primeira entrega, mantendo separação dos contextos financeiros |
| Google Agenda | Integrar na primeira entrega; leitura para o resumo e operações conforme autorização |
| Gmail | Integrar na primeira entrega para identificar e-mails relevantes; critérios refinados em testes com o cliente |
| Google Drive | Adiado; não obrigatório na primeira entrega |
| Projuris | Adiado enquanto acesso, necessidades e viabilidade não estiverem definidos |

O adiamento da integração com Drive não impede o cliente de enviar arquivos diretamente pelo Telegram.

O briefing descreveu um bot financeiro para despesas de negócios com Apps Script e `Controle_Financeiro.xlsx`, mas o cliente esclareceu em 24/10/2026 que esse bot e essa planilha ainda não existem e precisam ser construídos. A planilha pessoal `Controle_Financeiro_LG.xlsx` é separada e foi descrita com abas de transações, resumo mensal, honorários por caso, recebíveis de imóveis, patrimônio líquido e dívidas. XP, Mercado Pago e Santander foram citados como contas. Honorários, recebíveis de imóveis, rateios com sócia e despesas pessoais se misturam; pessoa física, escritório e cada negócio precisam permanecer separados. Categorias, estrutura, regras de rateio e reconciliação ainda precisam ser definidos.

## Prazos jurídicos

A origem informada é o sistema do escritório. Outra pessoa confere e valida, mas ainda não foi identificada. Sem integração com Projuris e sem responsável definido, o produto não poderá prometer cobertura automática dos prazos. Poderá exibir prazos cadastrados manualmente como já validados, com origem e responsável registrados.

## Informações ainda necessárias

Estas pendências não bloqueiam o desenvolvimento do núcleo:

- IDs e estrutura detalhada das planilhas, fórmulas, categorias e pontos de escrita do Apps Script; fonte principal e reconciliação de cada conjunto financeiro.
- Regras de rateio, identificação dos negócios e separação entre pessoa física, escritório e negócios.
- Acessos e permissões Google, além de exemplos para refinar relevância de e-mails.
- Identidade da pessoa responsável pelos prazos jurídicos.
- Antecedências dos lembretes e tratamento de alertas não confirmados.
- Exemplos anonimizados de mensagens, comprovantes e documentos.
- Política de retenção e exclusão de dados e arquivos.

## Custos de IA

As estimativas discutidas são hipóteses de planejamento, não preço mensal fixo. O consumo depende de modelo, histórico, ferramentas, anexos e esforço de raciocínio. Deve somar todas as chamadas de um pedido, incluindo raciocínio faturável quando aplicável. O piloto medirá tokens, latência e custo por fluxo concluído antes de consolidar uma previsão comercial. Não há tarifa ou orçamento definitivo aprovado nesta documentação.

