<#
Изолированный dev-сервер opencode для проверки WebView из эмулятора.

Зачем: рабочий opencode на этом ПК использует ~/.config/opencode и свою БД.
Второй сервер с тем же HOME ломает текущую сессию, поэтому здесь отдельный
HOME в _work/devhome — никакого общего состояния с основным opencode.

  python tools\build.py --install
  powershell -File tools\devserver.ps1 start
  adb shell am start -n com.spz.octomobile/.MainActivity -e server http://10.0.2.2:4199 -e pass devpass123
  powershell -File tools\devserver.ps1 stop
#>
param(
    [ValidateSet('start', 'stop', 'status', 'log')]
    [string]$Action = 'status',
    [int]$Port = 4199
)

$ErrorActionPreference = 'Stop'

$Root     = Split-Path -Parent $PSScriptRoot
$Home_    = Join-Path $Root '_work\devhome'
$PidFile  = Join-Path $Home_ 'server.pid'
$OutLog   = Join-Path $Home_ 'server.out.log'
$ErrLog   = Join-Path $Home_ 'server.err.log'
$Password = 'devpass123'

function Get-ServerPid {
    if (-not (Test-Path $PidFile)) { return 0 }
    $raw = (Get-Content $PidFile -Raw).Trim()
    if (-not $raw) { return 0 }
    return [int]$raw
}

function Test-Alive([int]$ServerPid) {
    if ($ServerPid -le 0) { return $false }
    return [bool](Get-Process -Id $ServerPid -ErrorAction SilentlyContinue)
}

$serverPid = Get-ServerPid

switch ($Action) {
    'start' {
        if (Test-Alive $serverPid) {
            Write-Host "[devserver] уже запущен, pid=$serverPid, порт $Port"
            return
        }
        New-Item -ItemType Directory -Force -Path $Home_, (Join-Path $Home_ 'tmp') | Out-Null
        $cfg = Join-Path $Home_ '.config\opencode'
        New-Item -ItemType Directory -Force -Path $cfg | Out-Null
        # пустой конфиг: изоляция от пользовательских провайдеров и моделей
        $cfgFile = Join-Path $cfg 'opencode.json'
        if (-not (Test-Path $cfgFile)) {
            [IO.File]::WriteAllText($cfgFile, "{`n  `"`$schema`": `"https://opencode.ai/config.json`"`n}`n")
        }
        $env:HOME = $Home_
        $env:TMPDIR = Join-Path $Home_ 'tmp'
        $env:XDG_CONFIG_HOME = Join-Path $Home_ '.config'
        $env:XDG_DATA_HOME = Join-Path $Home_ '.local\share'
        $env:OPENCODE_SERVER_PASSWORD = $Password
        $cmd = (Get-Command opencode -CommandType Application -ErrorAction Stop |
                Select-Object -First 1).Source
        # .cmd-шим нельзя отдать напрямую в Start-Process — запускаем через cmd /c
        $proc = Start-Process -FilePath "cmd.exe" `
            -ArgumentList '/c', "`"$cmd`"", 'serve', '--hostname', '127.0.0.1', '--port', "$Port" `
            -WorkingDirectory $Home_ -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput $OutLog -RedirectStandardError $ErrLog
        [IO.File]::WriteAllText($PidFile, "$($proc.Id)")
        Write-Host "[devserver] запущен pid=$($proc.Id), HOME=$Home_, порт $Port"
        Write-Host "[devserver] креды: opencode / $Password"
        Write-Host "[devserver] из эмулятора: http://10.0.2.2:$Port"
    }
    'stop' {
        if (Test-Alive $serverPid) {
            # /T — иначе node-потомок переживёт убийство cmd.exe
            & taskkill /PID $serverPid /T /F 2>&1 | Out-Null
            Write-Host "[devserver] остановлен pid=$serverPid"
        }
        else {
            Write-Host "[devserver] не запущен"
        }
        Remove-Item $PidFile -ErrorAction SilentlyContinue
    }
    'status' {
        if (Test-Alive $serverPid) {
            Write-Host "[devserver] pid=$serverPid жив, порт $Port"
        }
        else {
            Write-Host "[devserver] не запущен"
        }
        try {
            $basic = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("opencode:$Password"))
            $r = Invoke-WebRequest -Uri "http://127.0.0.1:$Port/api/info" `
                -Headers @{ Authorization = "Basic $basic" } -UseBasicParsing -TimeoutSec 3
            Write-Host "[devserver] /api/info -> $($r.StatusCode) $($r.Content)"
        }
        catch {
            Write-Host "[devserver] /api/info недоступен: $($_.Exception.Message)"
        }
    }
    'log' {
        if (Test-Path $OutLog) { Get-Content $OutLog -Tail 30 }
        if (Test-Path $ErrLog) { Get-Content $ErrLog -Tail 30 }
    }
}
