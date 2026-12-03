param([Parameter(Mandatory=$true)][string]$ExpectedBotUsername)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
# Validate only: installation never starts a second production consumer.
& powershell.exe -NoProfile -File (Join-Path $PSScriptRoot 'start-windows-server.ps1') -ExpectedBotUsername $ExpectedBotUsername -ValidateOnly
if ($LASTEXITCODE -ne 0) { throw 'Configuracao do servidor nao validada.' }
$account = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$script = Join-Path $PSScriptRoot 'start-windows-server.ps1'
if ($ExpectedBotUsername -notmatch '^[A-Za-z0-9_]+$') { throw 'Username invalido.' }
$arguments = '-NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy RemoteSigned -File "' + $script + '" -ExpectedBotUsername ' + $ExpectedBotUsername
$action = New-ScheduledTaskAction -Execute (Join-Path $env:SystemRoot 'System32/WindowsPowerShell/v1.0/powershell.exe') -Argument $arguments -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $account
$trigger.Delay = 'PT45S'
$settings = New-ScheduledTaskSettingsSet -Disable -StartWhenAvailable -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$taskPrincipal = New-ScheduledTaskPrincipal -UserId $account -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName 'GabineteDigitalServer' -Action $action -Trigger $trigger -Settings $settings -Principal $taskPrincipal -Description 'Backend e tunel apos entrada automatica no Windows. Sem senha armazenada; banco externo.' -Force | Out-Null
Write-Output 'Tarefa registrada DESABILITADA, para iniciar apos login. Habilite somente no corte coordenado com o Render.'
