# Deploy no Render

## Arquivos preparados

- `Dockerfile`: build multi-stage com Java 21, roda como usuário não-root e inicia o JAR Spring Boot.
- `.dockerignore`: impede que `.env`, saídas locais, documentação e a pasta `work` entrem na imagem.
- `render.yaml`: Blueprint inicial de teste; credenciais são solicitadas pelo painel do Render (`sync: false`) e não ficam no repositório.

O serviço escuta em `0.0.0.0` e usa a variável `PORT` fornecida pelo Render. O modo `PUBLIC_WEBHOOK_ONLY=true` deixa acessíveis apenas o webhook e `GET /actuator/health`; o healthcheck não expõe detalhes. As integrações Telegram, anexos, resumo e IA real começam desligadas; `AI_PROVIDER=simulated` evita chamadas pagas na validação inicial.

## Configuração

1. O repositório privado `https://github.com/vavito/GabineteDigitalBot` está conectado ao serviço Render `gabinete-digital-bot`, branch `main`.
2. No painel do Supabase, abrir **Connect** e obter os dados do Postgres. Para backend Render em rede IPv4, usar o **Session pooler**. No Render, configurar as variáveis nativas `SPRING_DATASOURCE_URL` (`jdbc:postgresql://HOST:5432/postgres?sslmode=require`), `SPRING_DATASOURCE_USERNAME` (`gabinete_bot.<project-ref>`) e `SPRING_DATASOURCE_PASSWORD` em campos separados. O host deve ser copiado do painel; o usuário deste aplicativo é a role exclusiva `gabinete_bot`, seguida do ponto e referência do projeto exigidos pelo pooler. A senha fica literal no campo separado, sem aspas e sem codificação de URL. O desenvolvimento local continua usando `DB_URL`, `DB_USERNAME` e `DB_PASSWORD` do `.env`.
3. Criar o Blueprint a partir do repositório e preencher os segredos solicitados no painel. Não importar o `.env` completo, pois ele contém credenciais locais e configurações de desenvolvimento.
4. Após deploy e migrações, habilitar Telegram/webhook e depois anexos com validação controlada. A configuração inicial permanece desligada.

## Limite do plano Free

O Blueprint usa `plan: free`. Um monitor/cron externo pode chamar `GET /actuator/health` a cada 10 minutos para manter tráfego de entrada e reduzir o spin-down por inatividade. Isso não garante disponibilidade: o Render pode reiniciar uma instância Free a qualquer momento, e os schedulers do Spring param durante o sono. Um Cron Job criado no próprio Render tem cobrança mínima de US$ 1/mês. Confira [limitações oficiais do plano Free](https://render.com/docs/free) e [preço/funcionamento de Cron Jobs](https://render.com/docs/cronjobs). Para resumo às 07h e lembretes confiáveis, um serviço sempre ativo continua sendo mais previsível.

## Diagnóstico de autenticação em 24/10/2026

A URL e o usuário do Session Pooler foram conferidos entre Supabase e Render. A credencial salva no Render conectou com sucesso usando `psql` e o driver PostgreSQL JDBC 42.7.13. A mesma imagem Docker iniciou localmente contra o Supabase, aplicou V1–V17 e retornou `UP` no health check. Isso confirma a credencial e a compatibilidade da imagem com o banco.

O projeto Supabase foi reiniciado e voltou a `Healthy`, mas os deploys com a conta administrativa ainda apresentaram `28P01`, inclusive depois de reaplicar as variáveis nativas. Esses resultados não permitem atribuir a falha anterior exclusivamente à senha, ao Render ou ao cache do pooler.

Foi criada a role exclusiva `gabinete_bot`, com senha aleatória, `LOGIN`, acesso ao banco e `USAGE`/`CREATE` no schema da aplicação. As 24 tabelas da aplicação, incluindo o histórico Flyway, foram atribuídas a essa role para permitir a execução de migrações futuras. A role não tem `SUPERUSER`, `CREATEDB`, `CREATEROLE` ou `REPLICATION`. A conta administrativa manteve capacidade de gerenciar esses objetos por membership na role da aplicação.

A nova credencial autenticou por JDBC e a imagem Docker retornou `UP` com V1–V17 validadas. Os três valores persistidos no Render foram comparados com a configuração validada antes do deploy. O deploy `dep-dbeeomegej5s739qdlig` publicou o commit `49b18c2`; os logs confirmaram conexão Hikari, validação das 17 migrações e inicialização do Spring Boot. `GET https://gabinete-digital-bot.onrender.com/actuator/health` retornou HTTP 200 com `status: UP` em 24/10/2026. A solução validada foi usar a credencial exclusiva do aplicativo e reaplicar a configuração efetiva do serviço; a origem exata da divergência da conta administrativa não foi comprovada.

A cópia local da conexão está em `.env.render-app`, ignorada pelo Git; o `.env` de desenvolvimento continua apontando ao PostgreSQL local. O arquivo temporário com a senha administrativa e os utilitários locais do diagnóstico foram removidos. IA real, Telegram, resumo e anexos continuam desativados pelo Blueprint inicial; o webhook ainda precisa ser registrado para validar o fluxo pelo Telegram.

Os valores das credenciais não pertencem à documentação nem ao repositório. Arquivos locais `.env.*` de diagnóstico e `work/` são ignorados pelo Git e excluídos da imagem.
