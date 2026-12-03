param(
    [Parameter(Mandatory=$true)][string]$ExpectedBotUsername,
    [ValidateSet('Production','Development')][string]$Environment = 'Production',
    [switch]$ValidateOnly
)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
trap {
    $failureFolder = if ($Environment -eq 'Production') { 'work/server' } else { 'work/server-development' }
    New-Item -ItemType Directory -Path $failureFolder -Force -ErrorAction SilentlyContinue | Out-Null
    Add-Content -LiteralPath (Join-Path $failureFolder 'startup-failure.log') -Value ((Get-Date -Format o) + ' Falha no inicializador, linha ' + $_.InvocationInfo.ScriptLineNumber + ', tipo ' + $_.Exception.GetType().Name) -ErrorAction SilentlyContinue
    exit 1
}
function Test-DockerReady {
    # Windows PowerShell 5.1 promotes native stderr to a terminating error with Stop.
    $ErrorActionPreference = 'Continue'
    & docker info *> $null
    return ($LASTEXITCODE -eq 0)
}
$configName = if ($Environment -eq 'Production') { '.env.server' } else { '.env.development' }
$configPath = Join-Path $PSScriptRoot $configName
if (-not (Test-Path -LiteralPath $configPath)) { throw 'Arquivo .env.server ausente.' }
$values = @{}
Get-Content -LiteralPath $configPath | ForEach-Object {
    if ($_ -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { $values[$matches[1]] = $matches[2].Trim() }
}
foreach ($required in 'DB_URL','DB_USERNAME','DB_PASSWORD','TELEGRAM_BOT_TOKEN','TELEGRAM_WEBHOOK_SECRET','GOOGLE_OAUTH_ENCRYPTION_KEY') {
    if (-not $values[$required]) { throw "Configuracao obrigatoria ausente: $required" }
}
if ($Environment -eq 'Production') {
    if ($values['DB_URL'] -match 'localhost|127\.0\.0\.1|gabinete_digital_dev') { throw 'Configuracao de desenvolvimento recusada neste inicializador.' }
    if ($values['SUMMARY_ENABLED'] -ne 'true') { throw 'SUMMARY_ENABLED deve ser true no servidor.' }
} elseif ($values['DB_URL'] -ne 'jdbc:postgresql://127.0.0.1:15433/gabinete_digital_dev' -or $ExpectedBotUsername -ne 'devgabinetedigitalbot') {
    throw 'Validacao de desenvolvimento exige banco local e bot dev.'
}
if ($values['PUBLIC_WEBHOOK_ONLY'] -ne 'true') { throw 'PUBLIC_WEBHOOK_ONLY deve ser true no servidor.' }
if ($values['SERVER_ADDRESS'] -ne '127.0.0.1') { throw 'SERVER_ADDRESS deve ser 127.0.0.1.' }
$serverPort = 0
if (-not [int]::TryParse($values['PORT'], [ref]$serverPort) -or $serverPort -lt 1024 -or $serverPort -gt 65535) { throw 'PORT deve estar entre 1024 e 65535.' }
# Do not inherit integration settings from another environment.
foreach ($name in @([Environment]::GetEnvironmentVariables('Process').Keys)) {
    if ($name -match '^(SPRING_|DB_|TELEGRAM_|GOOGLE_|OPENAI_|SUPABASE_|AI_|SUMMARY_|CALENDAR_|REMINDER_|ATTACHMENT_|AUDIO_|DOCUMENT_|PDF_|PROJURIS_|PUBLIC_WEBHOOK_ONLY$|PORT$|SERVER_ADDRESS$)') {
        [Environment]::SetEnvironmentVariable($name, $null, 'Process')
    }
}
foreach ($entry in $values.GetEnumerator()) { [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process') }
$env:SPRING_CONFIG_IMPORT = 'optional:file:' + $configName + '[.properties]'
$env:SERVER_LOG_DIR = if ($Environment -eq 'Production') { 'work/server' } else { 'work/server-development' }
$env:JAVA_HOME = [Environment]::GetEnvironmentVariable('JAVA_HOME','Machine')
$env:Path = [Environment]::GetEnvironmentVariable('Path','Machine') + ';' + [Environment]::GetEnvironmentVariable('Path','User')
$javaPath = Join-Path $env:JAVA_HOME 'bin/java.exe'
$ngrokPath = (Get-Command ngrok -ErrorAction Stop).Source
$jarPath = Join-Path $PSScriptRoot 'target/gabinete-digital-0.0.1-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $javaPath) -or -not (Test-Path -LiteralPath $jarPath)) { throw 'Java ou JAR ausente.' }
$logDir = Join-Path $PSScriptRoot $env:SERVER_LOG_DIR
New-Item -ItemType Directory -Path $logDir -Force | Out-Null
function Write-ServerEvent([string]$message) {
    $eventPath = Join-Path $logDir 'supervisor.log'
    if ((Test-Path $eventPath) -and (Get-Item $eventPath).Length -gt 1MB) {
        Move-Item -LiteralPath $eventPath -Destination ($eventPath + '.previous') -Force
    }
    Add-Content -LiteralPath $eventPath -Value ((Get-Date -Format o) + ' ' + $message)
}
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$identity = $null
$identityAttempts = if ($ValidateOnly) { 1 } else { 30 }
for ($identityAttempt = 1; $identityAttempt -le $identityAttempts; $identityAttempt++) {
    try {
        $identity = Invoke-RestMethod ('https://api.telegram.org/bot' + $values['TELEGRAM_BOT_TOKEN'] + '/getMe') -TimeoutSec 10
        break
    } catch {
        Write-ServerEvent "Telegram indisponivel na inicializacao; aguardando rede, tentativa $identityAttempt de $identityAttempts."
        if ($identityAttempt -lt $identityAttempts) { Start-Sleep -Seconds 10 }
    }
}
if (-not $identity) { throw 'Falha ao conferir identidade do bot apos aguardar a rede; detalhes omitidos.' }
if ($identity.result.username -ne $ExpectedBotUsername) { throw 'Token nao corresponde ao bot esperado.' }
if ($ValidateOnly) { Write-Output 'Configuracao e identidade validadas. Nenhum backend, tunel ou webhook alterado.'; exit 0 }
$mutex = New-Object Threading.Mutex($false, ('Global\GabineteDigitalServer' + $Environment))
if (-not $mutex.WaitOne(0)) { $mutex.Dispose(); throw 'Supervisor do servidor ja esta em execucao.' }
$backend = $null
$tunnel = $null
try {
    if ($Environment -eq 'Development') {
        if (-not (Test-DockerReady)) {
            Write-ServerEvent 'Aguardando Docker Desktop para banco dev.'
            $desktopPath = Join-Path $env:LOCALAPPDATA 'Programs/DockerDesktop/Docker Desktop.exe'
            if (-not (Test-Path -LiteralPath $desktopPath)) { throw 'Docker Desktop ausente no ambiente dev.' }
            Start-Process -FilePath $desktopPath -WindowStyle Hidden
            for ($attempt = 0; $attempt -lt 60; $attempt++) {
                Start-Sleep -Seconds 2
                if (Test-DockerReady) { break }
            }
        }
        if (-not (Test-DockerReady)) { throw 'Docker Desktop nao iniciou dentro do prazo.' }
        & docker compose --env-file .env.development -f compose.development.yaml up -d --wait
        if ($LASTEXITCODE -ne 0) { throw 'Banco dev indisponivel.' }
    }
    if (Get-NetTCPConnection -LocalPort $serverPort -State Listen -ErrorAction SilentlyContinue) { throw 'Porta do backend ocupada; nao iniciar segunda instancia.' }
    if (Get-NetTCPConnection -LocalPort 4040 -State Listen -ErrorAction SilentlyContinue) { throw 'Outro ngrok ocupa a porta 4040; encerre-o antes de iniciar.' }
    $lastWebhook = ''
    while ($true) {
        if (-not $backend -or $backend.HasExited) {
            $backend = Start-Process -FilePath $javaPath -ArgumentList '-jar',('"' + $jarPath + '"'),'--logging.config=server/logback-server.xml' -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru
            Write-ServerEvent 'Backend iniciado.'
        }
        $ngrokLog = Join-Path $logDir 'ngrok.log'
        $rotateTunnel = (Test-Path $ngrokLog) -and (Get-Item $ngrokLog).Length -gt 10MB
        if ($rotateTunnel -and $tunnel -and -not $tunnel.HasExited) { $tunnel.Kill(); $tunnel.WaitForExit() }
        if (-not $tunnel -or $tunnel.HasExited) {
            if ($rotateTunnel) { Move-Item -LiteralPath $ngrokLog -Destination ($ngrokLog + '.previous') -Force }
            $tunnel = Start-Process -FilePath $ngrokPath -ArgumentList 'http',"$serverPort",('--log=' + $env:SERVER_LOG_DIR + '/ngrok.log'),'--log-format=json' -WorkingDirectory $PSScriptRoot -WindowStyle Hidden -PassThru
            $lastWebhook = ''
            Write-ServerEvent 'Tunel iniciado.'
        }
        try {
            $health = Invoke-RestMethod "http://127.0.0.1:$serverPort/actuator/health" -TimeoutSec 5
            $tunnels = Invoke-RestMethod 'http://127.0.0.1:4040/api/tunnels' -TimeoutSec 5
            $https = @($tunnels.tunnels | Where-Object public_url -Like 'https://*') | Select-Object -First 1
            if ($health.status -eq 'UP' -and $https -and $https.public_url -ne $lastWebhook) {
                $body = @{url=($https.public_url + '/api/telegram/webhook');secret_token=$values['TELEGRAM_WEBHOOK_SECRET'];allowed_updates=@('message','callback_query')}
                $result = Invoke-RestMethod -Method Post -Uri ('https://api.telegram.org/bot' + $values['TELEGRAM_BOT_TOKEN'] + '/setWebhook') -ContentType 'application/json' -Body ($body | ConvertTo-Json) -TimeoutSec 15
                if ($result.ok) { $lastWebhook=$https.public_url; Write-ServerEvent 'Webhook confirmado.' }
            }
        } catch { Write-ServerEvent 'Aguardando saude, rede ou webhook; nova tentativa em 10 segundos.' }
        Start-Sleep -Seconds 10
    }
} finally {
    foreach ($child in @($backend,$tunnel)) { if ($child -and -not $child.HasExited) { $child.Kill(); $child.WaitForExit() } }
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}
