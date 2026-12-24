param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Emulator,
    [string]$Sdk = $env:ANDROID_SDK_ROOT,
    [switch]$StateOnly,
    [switch]$FilesOnly,
    [switch]$PickerOnly,
    [switch]$AutonomousOnly,
    [string]$OutputDir = "$PSScriptRoot/../../build/release-test"
)

$ErrorActionPreference = 'Stop'
$adb = Join-Path (Resolve-Path -LiteralPath $Sdk).Path 'platform-tools/adb.exe'
$lite = 'app.codexphonelite'
$fixture = 'app.codexphonelite.qa'
$access = "$lite/app.codexphonelite.PhoneAccess"
$runner = "$fixture/app.codexphonelite.EmulatorSmoke"
$model = (Resolve-Path -LiteralPath "$PSScriptRoot/../phone-work-model.cjs").Path
$output = (New-Item -ItemType Directory -Force -Path $OutputDir).FullName

function Invoke-Emulator([string[]]$Arguments) {
    $response = & $adb -s $Emulator @Arguments
    if ($LASTEXITCODE -ne 0) { throw "adb failed during $($Arguments -join ' ')" }
    $response
}

if ((Invoke-Emulator @('shell','getprop','ro.kernel.qemu')) -ne '1' -or
    (Invoke-Emulator @('shell','getprop','ro.build.version.sdk')) -ne '36') {
    throw 'Use a dedicated Android 16 emulator with initialized, signed-out Termux.'
}

function Reset-Apps([string]$Mode) {
    Invoke-Emulator @('shell','am','force-stop',$lite) | Out-Null
    Invoke-Emulator @('shell','am','force-stop',$fixture) | Out-Null
    Invoke-Emulator @('shell','settings','delete','secure','enabled_accessibility_services') | Out-Null
    if ($Mode -notin @('runtime','ui','notice-restart','auto-nav','model-direct','model-files')) {
        Invoke-Emulator @('shell','settings','put','secure','enabled_accessibility_services',$access) | Out-Null
        Invoke-Emulator @('shell','settings','put','secure','accessibility_enabled','1') | Out-Null
    }
    if ($Mode -notin @('ui','notice-restart','auto-nav')) {
        Invoke-Emulator @('shell','am','start','-n',"$lite/.MainActivity") | Out-Null
    }
}

function Invoke-Case([string]$Mode, [int]$ModelPort = 0) {
    Reset-Apps $Mode
    $argsForTest = @('shell','am','instrument','-w')
    if ($Mode -notin @('ui','notice-restart','auto-nav')) { $argsForTest += '--no-restart' }
    $argsForTest += @('-e','phone_lite_qa',$Mode)
    if ($ModelPort) { $argsForTest += @('-e','phone_lite_model_port',$ModelPort) }
    $result = Invoke-Emulator ($argsForTest + $runner)
    $result | Set-Content -LiteralPath (Join-Path $output "$Mode.log") -Encoding utf8
    $result
    if (-not ($result -match '^PASS ') -or ($result -match '^(FAIL|Error|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED)')) {
        throw "$Mode failed. See $output"
    }
}

function Invoke-ModelCase([string]$Mode, [string]$Scenario) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    try {
        $listener.Start()
        $port = $listener.LocalEndpoint.Port
    } finally { $listener.Stop() }
    $stdout = Join-Path $output "$Mode-provider.log"
    $stderr = Join-Path $output "$Mode-provider-error.log"
    $options = @{
        ArgumentList = @(('"' + $model + '"'), $port, $Scenario)
        WindowStyle = 'Hidden'
        RedirectStandardOutput = $stdout
        RedirectStandardError = $stderr
        PassThru = $true
    }
    $server = Start-Process (Get-Command node.exe).Source @options
    $tunnel = $false
    try {
        $deadline = [DateTime]::UtcNow.AddSeconds(5)
        while ((Get-Content -LiteralPath $stdout -Raw -ErrorAction SilentlyContinue) -notmatch '^READY' -and
                [DateTime]::UtcNow -lt $deadline -and -not $server.HasExited) {
            Start-Sleep -Milliseconds 100
        }
        if ($server.HasExited -or (Get-Content -LiteralPath $stdout -Raw) -notmatch '^READY') {
            throw "Responses test fixture did not start. See $stderr"
        }
        Invoke-Emulator @('reverse',"tcp:$port","tcp:$port") | Out-Null
        $tunnel = $true
        Invoke-Case $Mode $port
    } finally {
        try { if ($tunnel) { Invoke-Emulator @('reverse','--remove',"tcp:$port") | Out-Null } }
        finally { if (-not $server.HasExited) { Stop-Process -Id $server.Id } }
    }
}

if (($FilesOnly -or $PickerOnly) -and (Invoke-Emulator @('emu','avd','name'))[0].Trim() -notin @('Lite040','Lite050')) {throw 'Requires a disposable Lite040 emulator'}
Invoke-Emulator @('shell','pm','grant',$lite,'android.permission.POST_NOTIFICATIONS') | Out-Null
if ($PickerOnly) { Invoke-Case 'work'; return }
if ($FilesOnly) {
    try {
        Invoke-Emulator @('shell','appops','set','--uid',$lite,'MANAGE_EXTERNAL_STORAGE','allow') | Out-Null
        Invoke-ModelCase 'model-files' 'files'
    } finally {
        Invoke-Emulator @('shell','appops','set','--uid',$lite,'MANAGE_EXTERNAL_STORAGE','default') | Out-Null
    }
    return
}
if ($AutonomousOnly) {
    Invoke-Emulator @('shell','pm','grant',$lite,'android.permission.READ_CALENDAR') | Out-Null
    Invoke-Emulator @('shell','pm','grant',$lite,'android.permission.READ_CONTACTS') | Out-Null
    Invoke-Emulator @('shell','pm','grant',$fixture,'android.permission.WRITE_CALENDAR') | Out-Null
    Invoke-Emulator @('shell','pm','grant',$fixture,'android.permission.WRITE_CONTACTS') | Out-Null
    $seed = Invoke-Emulator @('shell','am','instrument','-w','-e','qa','disposable',"$fixture/.SeedData")
    if(!($seed -match '^PASS ')){throw "Cannot seed QA data: $seed"}
    Invoke-Emulator @('shell','pm','revoke',$fixture,'android.permission.WRITE_CALENDAR') | Out-Null
    Invoke-Emulator @('shell','pm','revoke',$fixture,'android.permission.WRITE_CONTACTS') | Out-Null
    Invoke-ModelCase 'model-direct' 'direct'
    Invoke-ModelCase 'model-chain' 'chain'
    Invoke-ModelCase 'model-risk' 'risk'
    return
}
if ($StateOnly) { Invoke-ModelCase 'model-state' 'state'; return }
foreach ($case in @('ui','runtime','auto-nav','screen-tools','tab-tools','storage','notice-restart')) {
    Invoke-Case $case
}
Invoke-ModelCase 'model-risk' 'risk'
Invoke-ModelCase 'model-all' 'all-apps'
Invoke-ModelCase 'model-attachments' 'attachments'
Invoke-ModelCase 'model-page' 'current-page'
Invoke-ModelCase 'model-recovery' 'recovery'
