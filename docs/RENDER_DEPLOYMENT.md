# Deploy no Render

## Arquivos preparados

- `Dockerfile`: build multi-stage com Java 21, roda como usuário não-root e inicia o JAR Spring Boot.
- `.dockerignore`: impede que `.env`, saídas locais, documentação e a pasta `work` entrem na imagem.
- `render.yaml`: Blueprint inicial de teste; credenciais são solicitadas pelo painel do Render (`sync: false`) e não ficam no repositório.

O serviço escuta em `0.0.0.0` e usa a variável `PORT` fornecida pelo Render. O modo `PUBLIC_WEBHOOK_ONLY=true` deixa acessíveis apenas o webhook e `GET /actuator/health`; o healthcheck não expõe detalhes. As integrações Telegram, anexos, resumo e IA real começam desligadas; `AI_PROVIDER=simulated` evita chamadas pagas na validação inicial.

## Dependências ainda necessárias

1. Criar um repositório Git remoto privado para o código e conectar esse repositório ao Render. Esta pasta ainda não possui `.git` nem `remote` configurado.
2. No painel do Supabase, abrir **Connect** e obter os dados do Postgres. Para backend Render em rede IPv4, usar o **Session pooler**. O `DB_URL` usado pelo Spring deve ser JDBC (`jdbc:postgresql://HOST:PORT/postgres?sslmode=require`); `DB_USERNAME` e `DB_PASSWORD` ficam em campos separados no Render. Não colocar a senha na URL.
3. Criar o Blueprint a partir do repositório e preencher os segredos solicitados no painel. Não importar o `.env` completo, pois ele contém credenciais locais e configurações de desenvolvimento.
4. Após deploy e migrações, habilitar Telegram/webhook e depois anexos com validação controlada. A configuração inicial permanece desligada.

## Limite do plano Free

O Blueprint usa `plan: free`. Um monitor/cron externo pode chamar `GET /actuator/health` a cada 10 minutos para manter tráfego de entrada e reduzir o spin-down por inatividade. Isso não garante disponibilidade: o Render pode reiniciar uma instância Free a qualquer momento, e os schedulers do Spring param durante o sono. Um Cron Job criado no próprio Render tem cobrança mínima de US$ 1/mês. Confira [limitações oficiais do plano Free](https://render.com/docs/free) e [preço/funcionamento de Cron Jobs](https://render.com/docs/cronjobs). Para resumo às 07h e lembretes confiáveis, um serviço sempre ativo continua sendo mais previsível.

Não há deploy criado ainda. A conexão do Postgres Supabase, o repositório Git remoto e o teste do endpoint no Render continuam pendentes.
