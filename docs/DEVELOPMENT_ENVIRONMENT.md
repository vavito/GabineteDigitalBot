# Ambiente de desenvolvimento

Bot exclusivo: `@devgabinetedigitalbot`. Produção continua no bot do cliente e no Render.

## Configuração local

- `.env.development`: credenciais locais, ignoradas pelo Git e pelo Docker build.
- PostgreSQL: `127.0.0.1:15433`, banco `gabinete_digital_dev`, usuário `gabinete_dev`.
- Docker Compose e volume exclusivos: `compose.development.yaml`.
- Backend: `127.0.0.1:8081`.
- OpenAI: chave existente reutilizada; Sol 6.1 com esforço low.
- Google, anexos e notificações desativados até configurar recursos de teste.

## Iniciar

Na raiz do projeto, em um terminal:

```powershell
powershell -NoProfile -File .\start-development.ps1
```

O script inicia o banco e carrega exclusivamente as configurações de desenvolvimento. Execute em um processo PowerShell separado, pois ele limpa variáveis de ambiente de integrações herdadas para impedir que substituam as configurações dev.

Em outro terminal:

```powershell
ngrok http 8081
```

Depois registre a URL atual do túnel, somente no bot dev:

```powershell
.\connect-development-bot.ps1
```

Esse script confere o username do bot antes de alterar seu webhook. A URL é descoberta pela API local do ngrok. Rode-o novamente quando o endereço do túnel mudar.

## Verificar

```powershell
Invoke-RestMethod http://127.0.0.1:8081/actuator/health
```

Envie mensagens para o bot dev. O computador, o backend, o Docker e o túnel precisam permanecer ativos durante o teste.

## Estado em 05/11/2026

Banco isolado saudável, Flyway V26 aplicada, usuário identificado por `/start`, backend ativo e webhook do bot dev conectado. Processos iniciados em segundo plano nesta configuração inicial; logs em `work/development/`.

Na primeira migração do banco vazio, V22 bloqueou ao alterar RLS de `flyway_schema_history`, enquanto outra conexão do Flyway retinha lock. A aplicação foi encerrada e a política/RLS da tabela de histórico foram preparados somente neste banco local; depois a inicialização concluiu. Não foram reescritas migrações históricas. Se recriar o volume vazio, esse caso ainda precisa ser considerado.

Próxima etapa: cliente OAuth de desenvolvimento, autorização da conta Google de teste e planilha de teste. Não copiar tokens OAuth nem referências de planilhas do cliente.
