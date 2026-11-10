$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

# A separate process prevents inherited production settings from overriding the dev file.
$devValues = @{}
Get-Content -LiteralPath '.env.development' | ForEach-Object {
    if ($_ -match '^([A-Za-z_][A-Za-z0-9_]*)=(.*)$') {
        $devValues[$matches[1]] = $matches[2].Trim()
    }
}
if ($devValues['DB_URL'] -ne 'jdbc:postgresql://127.0.0.1:15433/gabinete_digital_dev') {
    throw 'DB_URL deve apontar para o banco local de desenvolvimento na porta 15433.'
}
if (-not $devValues['DB_PASSWORD']) { throw 'Defina DB_PASSWORD em .env.development.' }

$envNames = @([Environment]::GetEnvironmentVariables('Process').Keys)
foreach ($envName in $envNames) {
    if ($envName -match '^(SPRING_|DB_|TELEGRAM_|GOOGLE_|OPENAI_|SUPABASE_|AI_|SUMMARY_|CALENDAR_|REMINDER_|ATTACHMENT_|AUDIO_|DOCUMENT_|PDF_|PUBLIC_WEBHOOK_ONLY$|PORT$|SERVER_ADDRESS$)') {
        [Environment]::SetEnvironmentVariable($envName, $null, 'Process')
    }
}
foreach ($entry in $devValues.GetEnumerator()) {
    [Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
}
$env:SPRING_CONFIG_IMPORT = 'optional:file:.env.development[.properties]'
if (-not $env:JAVA_HOME -and (Test-Path 'C:/Program Files/Eclipse Adoptium/jdk-21.0.10.7-hotspot')) {
    $env:JAVA_HOME = 'C:/Program Files/Eclipse Adoptium/jdk-21.0.10.7-hotspot'
}
& docker compose --env-file .env.development -f compose.development.yaml up -d --wait
if ($LASTEXITCODE -ne 0) { throw 'Falha ao iniciar o PostgreSQL de desenvolvimento.' }
& .\mvnw.cmd spring-boot:run
exit $LASTEXITCODE
