$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$devValues = @{}
Get-Content -LiteralPath '.env.development' | ForEach-Object {
    if ($_ -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') { $devValues[$matches[1]] = $matches[2].Trim() }
}
$devApi = 'https://api.telegram.org/bot' + $devValues['TELEGRAM_BOT_TOKEN']
$identity = Invoke-RestMethod -Uri ($devApi + '/getMe')
if ($identity.result.username -ne 'devgabinetedigitalbot') {
    throw 'O token não pertence ao bot de desenvolvimento esperado. Nenhum webhook foi alterado.'
}
if (-not $devValues['TELEGRAM_WEBHOOK_SECRET']) { throw 'Segredo do webhook dev ausente.' }
$tunnels = Invoke-RestMethod -Uri 'http://127.0.0.1:4040/api/tunnels'
$tunnel = @($tunnels.tunnels | Where-Object { $_.public_url -like 'https://*' }) | Select-Object -First 1
if (-not $tunnel) { throw 'Inicie ngrok http 8081 antes de conectar o bot.' }
$body = @{
    url = $tunnel.public_url + '/api/telegram/webhook'
    secret_token = $devValues['TELEGRAM_WEBHOOK_SECRET']
    allowed_updates = @('message', 'callback_query')
}
$result = Invoke-RestMethod -Method Post -Uri ($devApi + '/setWebhook') -ContentType 'application/json' -Body ($body | ConvertTo-Json)
if (-not $result.ok) { throw 'O Telegram não confirmou o webhook de desenvolvimento.' }
Write-Host ('Bot de desenvolvimento conectado: @' + $identity.result.username)
Write-Host ('URL: ' + $tunnel.public_url)
