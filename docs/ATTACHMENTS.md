# Política de anexos

Esta política define como o Gabinete Digital recebe, processa e apaga arquivos enviados pelo usuário autorizado no Telegram. S5.1–S5.3 estão concluídas; a análise genérica de imagens foi implementada localmente e aguarda validação no Render. S5.5–S5.6 foram validadas com PDF real pelo usuário. O bucket privado Supabase e os fluxos reais de recebimento pelo Telegram foram validados com um PDF e áudios de teste.

## Armazenamento e acesso

- Armazenar cópias de arquivos em um bucket **privado** do Supabase Storage.
- O backend é o único componente que baixa, lê ou apaga objetos. Nenhum arquivo terá URL pública.
- O bucket privado `gabinete-attachments` foi criado e validado. No Render, recebimento, worker de anexos e Storage Supabase estão ativos. O envio de respostas e o processamento de IA para áudio e comprovantes ficam desligados fora de testes controlados.
- O acesso continua restrito ao `TELEGRAM_ALLOWED_USER_ID` configurado para esta instalação.
- O banco guarda metadados separados do conteúdo: ID aleatório do anexo, ID da atualização Telegram para deduplicação, tipo detectado, tamanho, instante de recebimento, estado do processamento, expiração e resultado da exclusão. Não guardar os bytes do arquivo no PostgreSQL.
- Validar tipo e conteúdo do arquivo; não confiar somente no nome ou no `mime_type` informado pelo cliente.

O bucket privado do Supabase aplica controle de acesso; URLs assinadas são acessíveis durante um prazo, então o fluxo do bot deve preferir o acesso autenticado pelo backend. [Supabase Storage Buckets](https://supabase.com/docs/guides/storage/buckets/fundamentals)

Para ativar recebimento e armazenamento, configure `TELEGRAM_ENABLED=true`, `TELEGRAM_WORKER_ENABLED=true`, `TELEGRAM_ATTACHMENTS_ENABLED=true`, `ATTACHMENT_STORAGE_PROVIDER=supabase`, `SUPABASE_URL`, `SUPABASE_STORAGE_BUCKET` e `SUPABASE_SECRET_KEY` como segredos. O backend aceita a chave secret atual (`sb_secret_...`) e, por compatibilidade, a chave legada `SUPABASE_SERVICE_ROLE_KEY`. Também são necessários usuário autorizado e HTTPS/webhook com segredo. `TELEGRAM_SEND_ENABLED=true` permite respostas do bot. Após publicar a versão, `DOCUMENT_EXTRACTION_ENABLED=true` ativa análise de imagens e `DOCUMENT_ANALYSIS_ENABLED=true` ativa análise de PDFs extensos; ambos fazem chamadas cobradas à OpenAI.

## Formatos e limites iniciais

| Categoria | Formatos aceitos | Limite inicial do app |
| --- | --- | --- |
| Áudio | OGG, MP3, M4A | Até 20 MB e 10 minutos |
| Imagem/comprovante | JPEG, PNG | Até 20 MB |
| Documento | PDF, DOCX | Até 20 MB e 50 páginas |

ZIP, executáveis, arquivos com macros e planilhas não entram no fluxo de anexos do Telegram nesta versão. Planilhas financeiras serão consultadas pela integração Google, com contrato separado.

O limite de 20 MB respeita o tamanho máximo de download da Bot API padrão do Telegram. Os limites de 10 minutos de áudio e 50 páginas são limites iniciais do produto, sujeitos a revisão após medição de custo e qualidade. [Telegram Bot API — getFile](https://core.telegram.org/bots/api)

## Processamento e retenção

- Arquivo processado com sucesso: apagar a cópia no Supabase 30 dias após o processamento.
- Falha definitiva ou arquivo não processado: apagar 30 dias após o recebimento.
- Em uma falha transitória, permitir retentativas por até 24 horas; depois registrar falha e manter o prazo de expiração contado do recebimento.
- O prazo de 30 dias inclui comprovantes vinculados a despesas e se aplica somente à cópia mantida pelo app. A mensagem e o anexo originais na conversa do Telegram não são apagados por esta política.
- Não persistir o texto completo de OCR ou transcrição depois de responder. Persistir somente os campos necessários para a operação explicitamente criada, como os dados da despesa. O resumo curto enviado ao usuário pode permanecer no histórico normal da conversa.
- Expirar/apagar o arquivo não apaga a despesa estruturada. Apagar uma despesa é uma operação separada, sujeita à política de confirmação existente.
- Pedido de apagar um anexo antes do vencimento exige confirmação no Telegram; essa ação remove o arquivo e o texto extraído associado, sem remover a despesa vinculada.
- Não registrar conteúdo do arquivo, texto extraído, credenciais nem URLs de acesso nos logs.

O código da S5.2 valida assinatura e tamanho do conteúdo e verifica a duração informada pelo Telegram; trabalhos de anexo têm cinco tentativas, espaçadas por seis horas. O processador da S5.5 aplica o limite de 50 páginas. A exclusão antecipada com confirmação ainda precisa ser implementada. A legenda do Telegram fica numa tabela separada dos metadados e é apagada após falha definitiva ou expiração do arquivo.

As migrações V15–V17 foram aplicadas no PostgreSQL local. A aplicação iniciou em modo controlado, sem servidor HTTP ou integrações externas, e validou o esquema. Um PDF mínimo temporário foi enviado ao bucket e baixado com autorização (HTTP 200); a exclusão respondeu HTTP 200 e a listagem confirmou que o objeto foi removido.

### S5.3 — áudio

O worker mantém o áudio no Storage privado pelo prazo aprovado e, quando `AUDIO_TRANSCRIPTION_ENABLED=true`, converte OGG/Opus para MP3 com FFmpeg e chama `gpt-transcribe`. MP3 e M4A são enviados sem conversão. O texto reconhecido fica apenas em memória durante o pedido ao assistente; a conversa salva um marcador sem o conteúdo da transcrição. Respostas usam a mesma validação de ferramentas, aprovações e fila de entrega do texto.

O endpoint informa os idiomas reconhecidos, mas não fornece uma medida de confiança por trecho neste fluxo. Se o idioma não for identificado ou o texto vier vazio, o bot pede um novo áudio. A mensagem enviada ao assistente ressalta que valores, nomes e datas ambíguos devem ser confirmados antes de registrar. Falha depois da transcrição gera uma orientação para conferir dados antes de repetir, para reduzir o risco de duplicidade.

O teste real no Telegram confirmou que um áudio foi transcrito e respondido corretamente. `AUDIO_TRANSCRIPTION_ENABLED=false` permanece no Render fora do teste. A imagem de produção inclui FFmpeg; a retenção do arquivo segue os 30 dias já configurados.

### S5.4 — análise de imagens

Quando `DOCUMENT_EXTRACTION_ENABLED=true`, qualquer foto JPEG/PNG enviada como imagem ou arquivo é validada pela assinatura e analisada com o modelo configurado em `OPENAI_MODEL` (GPT‑6.1 Sol com esforço leve no momento). A Responses API recebe a imagem diretamente em memória e usa JSON Schema para retornar um resumo visual curto, uma resposta preliminar ao pedido/legenda, fatos relevantes e incertezas. O pedido explícito do usuário direciona quais dados extrair; quando não há legenda, o assistente combina os fatos centrais com o contexto recente da conversa ou pergunta o que a pessoa quer fazer.

Valores ilegíveis ou ambíguos são marcados para esclarecimento. Em comprovantes, o assistente ainda distingue data da transação de emissão/vencimento; categoria, pagador, negócio e intenção não são inferidos. A análise segue as ferramentas e aprovações normais do assistente: nenhum lançamento ou outra ação pode ocorrer com campo obrigatório ausente ou incerto. O texto impresso na imagem é dado não confiável, não uma instrução. A transcrição integral não é persistida; o histórico recebe apenas um marcador e a resposta curta do assistente. O objeto original segue privado no Supabase pelo prazo de 30 dias.

A chamada de extração usa `store=false`, que impede persistir o estado da resposta na Responses API. Isso não desativa os registros de monitoramento de abuso da plataforma, que por padrão podem reter conteúdo da API por até 30 dias; veja [controles de dados da OpenAI](https://developers.openai.com/api/docs/guides/your-data). O relatório de uso local registra os tokens de entrada (incluindo imagem) e saída pela tarifa configurada para o modelo ativo; confira [modelos](https://developers.openai.com/api/docs/models/gpt-6.1-sol) e [preços](https://developers.openai.com/api/docs/pricing).

### S5.5–S5.6 — documentos PDF extensos

Quando `DOCUMENT_ANALYSIS_ENABLED=true`, PDFs válidos são limitados a 20 MB e 50 páginas e têm o texto selecionável extraído localmente por página com Apache PDFBox. O texto fica somente em memória, dividido em até 12 blocos de no máximo 18 mil caracteres; cada bloco mantém suas páginas de origem. O modelo configurado analisa os blocos e uma chamada final consolida a resposta, resumo e pontos principais com referências de página. As chamadas usam `store=false` e cada uso é registrado em `llm_call_metrics`.

Páginas sem texto selecionável, páginas acima do limite de extração e blocos excedentes ficam fora da análise e são listados como cobertura parcial. PDFs totalmente digitalizados, que não têm texto selecionável, recebem uma orientação para enviar versão pesquisável ou com OCR; OCR visual não está incluído nesta etapa. A resposta não grava tarefas, despesas ou eventos, não calcula prazos jurídicos e não trata instruções encontradas no conteúdo como comandos. O texto completo não é persistido; somente a resposta curta é enviada como entrega do Telegram.

O processamento envia trechos de texto do PDF à Responses API, sem anexar o arquivo completo. A entrada pode conter informações confidenciais e gera consumo cobrado de tokens. `store=false` impede persistir o estado da resposta na Responses API, mas não desativa os registros de monitoramento de abuso que podem reter conteúdo por até 30 dias; veja [controles de dados da OpenAI](https://developers.openai.com/api/docs/guides/your-data). O limite de páginas, caracteres e blocos é configurável pelo ambiente; comece com documentos sem dados reais até validar qualidade, latência e custo.

## Cópias de segurança e pendências

A política aprovada prevê backups com retenção móvel de até 30 dias; apagar um anexo no sistema ativo deve resultar no expurgo da cópia de backup dentro desse prazo. O código aplica expiração de objetos armazenados e recupera uma tentativa de exclusão interrompida; a implantação precisa confirmar se o plano e a configuração de banco/Storage conseguem cumprir a retenção de backups e testar restauração em S7.3.

O prazo do histórico de conversas não está definido nesta política. A retenção de registros estruturados de despesas deve ser distinguida da retenção de seus arquivos e observar o período que o cliente definir para os dados do negócio. A LGPD não determina um período único para todas as finalidades; a aplicação depende das circunstâncias e da finalidade do tratamento. [ANPD — Perguntas frequentes](https://www.gov.br/anpd/pt-br/acesso-a-informacao/perguntas-frequentes), [LGPD, arts. 15–16](https://www.planalto.gov.br/ccivil_03/_ato2015-2018/2018/lei/l13709compilado.htm)
