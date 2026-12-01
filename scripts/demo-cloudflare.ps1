<#
.SYNOPSIS
    Starts Evo Architecture Workbench (--online) safely on localhost and exposes it over HTTPS via Cloudflare Tunnel.
.DESCRIPTION
    Supports two modes:
      1. Instant Quick Tunnel (default, zero Cloudflare account needed): generates https://<random>.trycloudflare.com
      2. Permanent Named Tunnel: provide -TunnelToken (or CLOUDFLARE_TUNNEL_TOKEN) and optional -PublicBaseUrl (or EVO_PUBLIC_BASE_URL)
.EXAMPLE
    .\scripts\demo-cloudflare.ps1
.EXAMPLE
    .\scripts\demo-cloudflare.ps1 -ResetState -Port 8080
.EXAMPLE
    .\scripts\demo-cloudflare.ps1 -EnvFile .\.env.demo.local
.EXAMPLE
    .\scripts\demo-cloudflare.ps1 -EnvFile .\.env.demo.local -ModelEnvFile C:\private\evo-models.env
#>
[CmdletBinding()]
param(
    [int]$Port = 8080,
    [string]$EnvFile = '',
    [string]$ModelEnvFile = '',
    [string]$StateDir = '.evo\demo-online',
    [string]$MavenCache = '',
    [switch]$IsolatedMavenCache,
    [string]$TunnelToken = $env:CLOUDFLARE_TUNNEL_TOKEN,
    [string]$PublicBaseUrl = $env:EVO_PUBLIC_BASE_URL,
    [switch]$LocalOnly,
    [switch]$ResetState
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Resolve-RepoRoot {
    return (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
}

function Import-EnvFile {
    param([string]$Path)
    if (-not $Path) { return @{} }
    if (-not (Test-Path -LiteralPath $Path)) {
        throw "Env file not found: $Path"
    }
    $loaded = @{}
    foreach ($rawLine in Get-Content -LiteralPath $Path -Encoding UTF8) {
        $line = $rawLine.Trim()
        if (-not $line -or $line.StartsWith('#')) { continue }
        $eq = $line.IndexOf('=')
        if ($eq -le 0) { continue }
        $key = $line.Substring(0, $eq).Trim()
        $val = $line.Substring($eq + 1).Trim()
        if (($val.StartsWith('"') -and $val.EndsWith('"')) -or ($val.StartsWith("'") -and $val.EndsWith("'"))) {
            if ($val.Length -ge 2) { $val = $val.Substring(1, $val.Length - 2) }
        }
        if ($key) { $loaded[$key] = $val }
    }
    return $loaded
}

function Find-CloudflaredExecutable {
    $cmd = Get-Command cloudflared -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $candidates = @(
        (Join-Path $env:ProgramFiles 'cloudflared\cloudflared.exe'),
        (Join-Path ${env:ProgramFiles(x86)} 'cloudflared\cloudflared.exe'),
        (Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Links\cloudflared.exe')
    )
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return $candidate
        }
    }
    $wingetPkgRoot = Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Packages'
    if (Test-Path -LiteralPath $wingetPkgRoot) {
        $found = Get-ChildItem -Path $wingetPkgRoot -Filter 'cloudflared.exe' -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($found) { return $found.FullName }
    }
    return $null
}

function Find-JavaExecutable {
    $cmd = Get-Command java -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    if ($env:JAVA_HOME) {
        $candidate = Join-Path $env:JAVA_HOME 'bin\java.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    return $null
}

function Invoke-HttpProbe {
    param(
        [Parameter(Mandatory = $true)][string]$Url,
        [hashtable]$Headers = @{},
        [int]$TimeoutSec = 5
    )
    try {
        $resp = Invoke-WebRequest -Uri $Url -Headers $Headers -Method Get -UseBasicParsing -TimeoutSec $TimeoutSec
        return [pscustomobject]@{
            StatusCode = [int]$resp.StatusCode
            Body       = [string]$resp.Content
        }
    } catch {
        $ex = $_.Exception
        $hasResp = ($null -ne $ex) -and ($null -ne $ex.PSObject.Properties['Response']) -and ($null -ne $ex.Response)
        if ($hasResp) {
            $httpResp = $ex.Response
            $code = [int]$httpResp.StatusCode
            $bodyText = if ($null -ne $_.ErrorDetails) { [string]$_.ErrorDetails.Message } else { '' }
            if (-not $bodyText -and ($httpResp -is [System.Net.WebResponse])) {
                try {
                    $stream = $httpResp.GetResponseStream()
                    if ($null -ne $stream) {
                        $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
                        $bodyText = $reader.ReadToEnd()
                        $reader.Dispose()
                    }
                } catch {}
            }
            return [pscustomobject]@{
                StatusCode = $code
                Body       = $bodyText
            }
        }
        throw
    }
}

function Stop-ChildSafely {
    param($Process, [string]$Label)
    if ($null -eq $Process) { return }
    try {
        if (-not $Process.HasExited) {
            Write-Host "Stopping $Label (PID $($Process.Id))..." -ForegroundColor DarkGray
            Stop-Process -Id $Process.Id -Force -ErrorAction SilentlyContinue
            $Process.WaitForExit(5000) | Out-Null
        }
    } catch {}
}

$repoRoot = Resolve-RepoRoot
$jarPath = Join-Path $repoRoot 'backend\target\evo-workbench.jar'
if (-not (Test-Path -LiteralPath $jarPath)) {
    Write-Host ''
    Write-Host 'Missing backend\target\evo-workbench.jar.' -ForegroundColor Red
    Write-Host 'Build it first with:' -ForegroundColor Yellow
    Write-Host "  .\mvnw.cmd -o -B -ntp -pl .,analyzer,analyzer-maven,analyzer-filesystem,analyzer-execution,analyzer-javaparser,analyzer-treesitter,backend -DskipTests package" -ForegroundColor Cyan
    exit 1
}

$javaExe = Find-JavaExecutable
if (-not $javaExe) {
    Write-Host 'Java 21 executable not found on PATH or JAVA_HOME.' -ForegroundColor Red
    exit 1
}

$cloudflaredExe = $null
if (-not $LocalOnly) {
    $cloudflaredExe = Find-CloudflaredExecutable
    if (-not $cloudflaredExe) {
        Write-Host ''
        Write-Host 'cloudflared is not installed yet.' -ForegroundColor Yellow
        Write-Host 'Install it in PowerShell with:' -ForegroundColor White
        Write-Host '  winget install --id Cloudflare.cloudflared -e' -ForegroundColor Cyan
        Write-Host 'Then re-run: .\scripts\demo-cloudflare.ps1' -ForegroundColor White
        exit 1
    }
}

$envOverrides = Import-EnvFile -Path $EnvFile
$modelOverrides = Import-EnvFile -Path $ModelEnvFile
foreach ($entry in $modelOverrides.GetEnumerator()) {
    if ($entry.Key -match '^EVO_(?:ARCH_CHAT|REPAIR_AI|DIAGNOSIS_AI)_(?:ENDPOINT|MODEL|PROVIDER|API_KEY|ALLOW_REMOTE|REQUEST_BYTES|MAX_OUTPUT_TOKENS|TOKEN_PARAMETER|JSON_MODE)$') {
        $envOverrides[$entry.Key] = $entry.Value
    }
}
if (-not $TunnelToken -and $envOverrides.ContainsKey('CLOUDFLARE_TUNNEL_TOKEN')) {
    $TunnelToken = $envOverrides['CLOUDFLARE_TUNNEL_TOKEN']
}
if (-not $PublicBaseUrl -and $envOverrides.ContainsKey('EVO_PUBLIC_BASE_URL')) {
    $PublicBaseUrl = $envOverrides['EVO_PUBLIC_BASE_URL']
}
if ($envOverrides.ContainsKey('EVO_PORT') -and $envOverrides['EVO_PORT'] -and -not $PSBoundParameters.ContainsKey('Port')) {
    $Port = [int]$envOverrides['EVO_PORT']
}

$resolvedStateDir = if ([System.IO.Path]::IsPathRooted($StateDir)) { $StateDir } else { Join-Path $repoRoot $StateDir }
if ($ResetState -and (Test-Path -LiteralPath $resolvedStateDir)) {
    Write-Host "Resetting demo state directory: $resolvedStateDir" -ForegroundColor DarkGray
    Remove-Item -LiteralPath $resolvedStateDir -Recurse -Force
}

$logDir = Join-Path $resolvedStateDir 'logs'
$sqliteTmpDir = Join-Path $resolvedStateDir 'sqlite-tmp'
$defaultHostM2 = Join-Path $env:USERPROFILE '.m2\repository'
if ($MavenCache) {
    $m2Dir = $MavenCache
} elseif (-not $IsolatedMavenCache -and (Test-Path -LiteralPath $defaultHostM2)) {
    $m2Dir = $defaultHostM2
} else {
    $m2Dir = Join-Path $resolvedStateDir 'm2-cache'
}
New-Item -ItemType Directory -Force -Path $logDir, $sqliteTmpDir, $m2Dir | Out-Null

$evoStdout = Join-Path $logDir 'evo-stdout.log'
$evoStderr = Join-Path $logDir 'evo-stderr.log'
$cfStdout = Join-Path $logDir 'cloudflared-stdout.log'
$cfStderr = Join-Path $logDir 'cloudflared-stderr.log'
foreach ($f in @($evoStdout, $evoStderr, $cfStdout, $cfStderr)) {
    if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue }
}

$evoProc = $null
$cfProc = $null

$envKeysToManage = @(
    'EVO_ONLINE_MODE', 'EVO_BIND_HOST', 'EVO_PORT', 'EVO_STATE_DIR', 'EVO_M2_REPOSITORY',
    'EVO_TRUST_PROXY_HEADERS', 'EVO_PUBLIC_BASE_URL', 'EVO_GITHUB_ALLOW_HOST_TOKEN',
    'EVO_GITHUB_TOKEN', 'GITHUB_TOKEN', 'GH_TOKEN',
    'GITHUB_CLIENT_ID', 'GITHUB_CLIENT_SECRET', 'EVO_MULTI_USER', 'EVO_MULTI_USER_MODE',
    'EVO_LLM_PROVIDER', 'OPENAI_API_KEY', 'GEMINI_API_KEY', 'ANTHROPIC_API_KEY'
)
foreach ($k in $envOverrides.Keys) {
    if ($envKeysToManage -notcontains $k) { $envKeysToManage += $k }
}
$savedEnv = @{}
foreach ($k in $envKeysToManage) {
    $savedEnv[$k] = [System.Environment]::GetEnvironmentVariable($k, 'Process')
}

try {
    foreach ($entry in $envOverrides.GetEnumerator()) {
        if ($entry.Key -notin @('EVO_GITHUB_TOKEN', 'GITHUB_TOKEN', 'GH_TOKEN')) {
            [System.Environment]::SetEnvironmentVariable($entry.Key, $entry.Value, 'Process')
        }
    }

    # Hardened online isolation: loopback bind, proxy headers enabled, zero ambient host GitHub tokens.
    [System.Environment]::SetEnvironmentVariable('EVO_ONLINE_MODE', 'true', 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_BIND_HOST', '127.0.0.1', 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_PORT', "$Port", 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_STATE_DIR', $resolvedStateDir, 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_M2_REPOSITORY', $m2Dir, 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_TRUST_PROXY_HEADERS', 'true', 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_GITHUB_ALLOW_HOST_TOKEN', 'false', 'Process')
    $pubBaseTrimmed = if ($PublicBaseUrl) { $PublicBaseUrl.Trim() } else { '' }
    [System.Environment]::SetEnvironmentVariable('EVO_PUBLIC_BASE_URL', $pubBaseTrimmed, 'Process')
    [System.Environment]::SetEnvironmentVariable('EVO_GITHUB_TOKEN', $null, 'Process')
    [System.Environment]::SetEnvironmentVariable('GITHUB_TOKEN', $null, 'Process')
    [System.Environment]::SetEnvironmentVariable('GH_TOKEN', $null, 'Process')

    $javaArgs = @(
        '-Xms512m',
        '-Xmx4g',
        '-XX:+UseG1GC',
        '-Dfile.encoding=UTF-8',
        "-Dorg.sqlite.tmpdir=$sqliteTmpDir",
        '-Djava.net.preferIPv4Stack=true',
        '-jar', $jarPath,
        '--online',
        '--host', '127.0.0.1',
        '--port', "$Port",
        '--state-dir', $resolvedStateDir
    )

    try {
        $portOccupied = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue
        if ($portOccupied) {
            $ownerPid = ($portOccupied | Select-Object -First 1).OwningProcess
            throw "Port $Port is already in use by PID $ownerPid. Stop that process or pass -Port <other>."
        }
    } catch {
        if ($_.Exception.Message -like 'Port * is already in use*') { throw }
    }

    Write-Host ''
    Write-Host '[1/3] Starting Evo Workbench (--online, loopback 127.0.0.1)...' -ForegroundColor Cyan
    $evoProc = Start-Process -FilePath $javaExe -ArgumentList $javaArgs -WorkingDirectory $repoRoot `
        -RedirectStandardOutput $evoStdout -RedirectStandardError $evoStderr -PassThru -WindowStyle Hidden
} finally {
    # Child inherited environment at CreateProcess; restore parent shell env immediately.
    foreach ($kv in $savedEnv.GetEnumerator()) {
        [System.Environment]::SetEnvironmentVariable($kv.Key, $kv.Value, 'Process')
    }
}

try {
    $localBase = "http://127.0.0.1:$Port"
    $ready = $false
    $deadline = (Get-Date).AddSeconds(35)
    while ((Get-Date) -lt $deadline) {
        if ($evoProc.HasExited) {
            $errTail = if (Test-Path -LiteralPath $evoStderr) { (Get-Content -LiteralPath $evoStderr -Tail 20) -join "`n" } else { '' }
            throw "Evo server exited prematurely (exit $($evoProc.ExitCode)).`n$errTail"
        }
        try {
            $health = Invoke-HttpProbe -Url "$localBase/api/v1/health" -TimeoutSec 2
            if ($health.StatusCode -eq 200) {
                $ready = $true
                break
            }
        } catch {}
        Start-Sleep -Milliseconds 400
    }
    if (-not $ready) {
        throw "Timed out waiting for Evo health check at $localBase/api/v1/health"
    }
    $chatModelSummary = 'Snapshot lookup (no LLM env configured)'
    $repairModelSummary = 'Deterministic recipes only'
    try {
        $providersResponse = Invoke-HttpProbe -Url "$localBase/api/v1/ai/providers" -TimeoutSec 3
        if ($providersResponse.StatusCode -eq 200) {
            $provDoc = ($providersResponse.Body | ConvertFrom-Json).data.providers
            if ($provDoc.chat -and $provDoc.chat.configured) {
                $chatModelSummary = "$($provDoc.chat.model) [$($provDoc.chat.kind)]"
                Write-Host "Architecture Chat : $chatModelSummary" -ForegroundColor Green
            } else {
                Write-Host 'Architecture Chat : Snapshot lookup (use -ModelEnvFile .\.env to enable LLM).' -ForegroundColor DarkGray
            }
            if ($provDoc.repair -and $provDoc.repair.configured) {
                $repairModelSummary = "$($provDoc.repair.model) [$($provDoc.repair.kind)]"
                Write-Host "AI Repair Studio  : $repairModelSummary" -ForegroundColor Green
            }
        }
    } catch {
        try {
            $capabilitiesResponse = Invoke-HttpProbe -Url "$localBase/api/v1" -TimeoutSec 3
            if ($capabilitiesResponse.StatusCode -eq 200) {
                $capabilityDocument = $capabilitiesResponse.Body | ConvertFrom-Json
                $chatProperty = $capabilityDocument.data.PSObject.Properties['architectureChatProvider']
                if ($null -ne $chatProperty -and $null -ne $chatProperty.Value) {
                    $chatModelSummary = "$($chatProperty.Value.model)"
                    Write-Host "Architecture Chat : $chatModelSummary" -ForegroundColor Green
                }
            }
        } catch {}
    }

    # Pre-flight security verification before exposing tunnel
    $healthJson = (Invoke-HttpProbe -Url "$localBase/api/v1/health").Body | ConvertFrom-Json
    if (-not $healthJson.data.onlineMode) {
        throw 'Security check failed: onlineMode is not true.'
    }
    $ghAuthJson = (Invoke-HttpProbe -Url "$localBase/api/v1/github/auth/status").Body | ConvertFrom-Json
    if ($ghAuthJson.data.authenticated) {
        throw 'Security check failed: ambient personal GitHub token leaked into server.'
    }
    $uiProbe = Invoke-HttpProbe -Url "$localBase/"
    if ($uiProbe.StatusCode -ne 200) {
        throw "UI check failed with HTTP $($uiProbe.StatusCode)"
    }
    Write-Host "      Local health OK | onlineMode=true | personal gh token isolated" -ForegroundColor Green

    if ($LocalOnly) {
        Write-Host ''
        Write-Host "Local-only demo ready at: $localBase" -ForegroundColor Green
        Write-Host "  AI Chat   : $chatModelSummary" -ForegroundColor Cyan
        Write-Host "  AI Repair : $repairModelSummary" -ForegroundColor Cyan
        Write-Host 'Press Ctrl+C to stop Evo Workbench.' -ForegroundColor Yellow
        while (-not $evoProc.HasExited) {
            Start-Sleep -Seconds 1
        }
        return
    }

    Write-Host '[2/3] Starting Cloudflare Tunnel...' -ForegroundColor Cyan
    $publicUrl = ''
    if ($TunnelToken) {
        $cfArgs = @('tunnel', '--no-autoupdate', 'run', '--token', $TunnelToken)
        $cfProc = Start-Process -FilePath $cloudflaredExe -ArgumentList $cfArgs -WorkingDirectory $repoRoot `
            -RedirectStandardOutput $cfStdout -RedirectStandardError $cfStderr -PassThru -WindowStyle Hidden
        if ($PublicBaseUrl) {
            $publicUrl = $PublicBaseUrl.Trim().TrimEnd('/')
            Start-Sleep -Seconds 3
        } else {
            Write-Host '      Named Tunnel started (set -PublicBaseUrl or EVO_PUBLIC_BASE_URL to auto-verify HTTPS).' -ForegroundColor Green
        }
    } else {
        $maxQuickAttempts = 2
        $cfArgs = @('tunnel', '--no-autoupdate', '--url', $localBase, '--protocol', 'http2')
        for ($attempt = 1; $attempt -le $maxQuickAttempts; $attempt++) {
            foreach ($f in @($cfStdout, $cfStderr)) {
                if (Test-Path -LiteralPath $f) { Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue }
            }
            $cfProc = Start-Process -FilePath $cloudflaredExe -ArgumentList $cfArgs -WorkingDirectory $repoRoot `
                -RedirectStandardOutput $cfStdout -RedirectStandardError $cfStderr -PassThru -WindowStyle Hidden

            $cfErrTail = ''
            $cfDeadline = (Get-Date).AddSeconds(35)
            while ((Get-Date) -lt $cfDeadline) {
                if ($cfProc.HasExited) {
                    $cfErrTail = if (Test-Path -LiteralPath $cfStderr) { (Get-Content -LiteralPath $cfStderr -Tail 20) -join "`n" } else { '' }
                    break
                }
                foreach ($logFile in @($cfStderr, $cfStdout)) {
                    if (Test-Path -LiteralPath $logFile) {
                        $content = Get-Content -LiteralPath $logFile -Raw -ErrorAction SilentlyContinue
                        if ($content -match 'https://[a-z0-9-]+\.trycloudflare\.com') {
                            $publicUrl = $Matches[0]
                            break
                        }
                    }
                }
                if ($publicUrl) { break }
                Start-Sleep -Milliseconds 500
            }

            if ($publicUrl) { break }

            $isRateLimited = $cfErrTail -match 'status 429|Tunnelstore request failed'
            if ($isRateLimited -and $attempt -lt $maxQuickAttempts) {
                Write-Host '      Quick Tunnel hit Cloudflare rate limit (429); retrying in 6s...' -ForegroundColor Yellow
                Start-Sleep -Seconds 6
                continue
            }
            if ($isRateLimited) {
                Write-Host ''
                Write-Host '========================================================================' -ForegroundColor Yellow
                Write-Host '  Cloudflare Quick Tunnel Rate-Limited (HTTP 429)' -ForegroundColor Yellow
                Write-Host '========================================================================' -ForegroundColor Yellow
                Write-Host '  trycloudflare.com is temporarily rejecting anonymous Quick Tunnel' -ForegroundColor White
                Write-Host '  requests from your current public IP (ISP CGNAT / campus Wi-Fi / VPN).' -ForegroundColor White
                Write-Host ''
                Write-Host '  Fastest ways to get a working link:' -ForegroundColor Cyan
                Write-Host '   1. Switch network (turn off VPN or use phone 4G/5G hotspot) and re-run:' -ForegroundColor White
                Write-Host '        .\scripts\demo-cloudflare.ps1' -ForegroundColor Gray
                Write-Host '   2. Wait 5-15 minutes for the anonymous IP quota to reset.' -ForegroundColor White
                Write-Host '   3. Use a permanent Cloudflare Named Tunnel (zero 429 rate limits):' -ForegroundColor White
                Write-Host '        .\scripts\demo-cloudflare.ps1 -EnvFile .\.env.demo.local' -ForegroundColor Gray
                Write-Host '      See docs\deployment-cloudflare-demo.md (Section 2).' -ForegroundColor DarkGray
                Write-Host '========================================================================' -ForegroundColor Yellow
                Write-Host ''
                exit 1
            }
            if ($cfProc.HasExited) {
                throw "cloudflared exited prematurely (exit $($cfProc.ExitCode)).`n$cfErrTail"
            }
            throw "Timed out waiting for trycloudflare.com URL. Check $cfStderr"
        }
    }

    if ($publicUrl) {
        Write-Host '[3/3] Verifying live public HTTPS endpoint...' -ForegroundColor Cyan
        $verified = $false
        $pubDeadline = (Get-Date).AddSeconds(30)
        while ((Get-Date) -lt $pubDeadline) {
            try {
                $pubHealth = Invoke-HttpProbe -Url "$publicUrl/api/v1/health" -TimeoutSec 6
                if ($pubHealth.StatusCode -eq 200) {
                    $verified = $true
                    break
                }
            } catch {}
            Start-Sleep -Seconds 2
        }
        if (-not $verified) {
            Write-Host "      Warning: DNS propagation for $publicUrl is still warming up; try opening it in 10-15s." -ForegroundColor Yellow
        } else {
            $sameOrigin = Invoke-HttpProbe -Url "$publicUrl/api/v1/health" -Headers @{ Origin = $publicUrl } -TimeoutSec 6
            $evilOrigin = Invoke-HttpProbe -Url "$publicUrl/api/v1/health" -Headers @{ Origin = 'https://evil.example' } -TimeoutSec 6
            if ($sameOrigin.StatusCode -ne 200) {
                throw "Public same-origin check failed with HTTP $($sameOrigin.StatusCode)"
            }
            if ($evilOrigin.StatusCode -ne 403) {
                throw "Public Origin protection check expected 403, got HTTP $($evilOrigin.StatusCode)"
            }
            Write-Host "      Live HTTPS verified (200 OK same-origin, 403 FORBIDDEN_ORIGIN on foreign Origin)" -ForegroundColor Green
        }
    }

    Write-Host ''
    Write-Host '========================================================================' -ForegroundColor DarkCyan
    Write-Host '  EVO WORKBENCH DEMO IS LIVE' -ForegroundColor Green
    if ($publicUrl) {
        Write-Host "  Share URL : $publicUrl" -ForegroundColor White
    }
    Write-Host "  Local URL : $localBase" -ForegroundColor DarkGray
    Write-Host "  AI Chat   : $chatModelSummary" -ForegroundColor Cyan
    Write-Host "  AI Repair : $repairModelSummary" -ForegroundColor Cyan
    Write-Host "  Features  : Dark Graph Explorer (New tab) · Coalesced Limits (<500)" -ForegroundColor DarkGray
    Write-Host "  State Dir : $resolvedStateDir" -ForegroundColor DarkGray
    Write-Host "  Logs      : $logDir" -ForegroundColor DarkGray
    Write-Host '------------------------------------------------------------------------' -ForegroundColor DarkCyan
    Write-Host '  Security  : --online active | local paths blocked | no host gh token' -ForegroundColor DarkGray
    Write-Host '  Note      : Keep this window open & prevent Windows from sleeping.' -ForegroundColor Yellow
    Write-Host '  Stop      : Press Ctrl+C to stop both Evo and Cloudflare Tunnel.' -ForegroundColor Yellow
    Write-Host '========================================================================' -ForegroundColor DarkCyan
    Write-Host ''

    while (-not $evoProc.HasExited -and -not $cfProc.HasExited) {
        Start-Sleep -Seconds 1
    }
    if ($evoProc.HasExited) {
        throw "Evo Workbench exited unexpectedly (exit $($evoProc.ExitCode)). Check $evoStderr"
    }
    if ($cfProc.HasExited) {
        throw "cloudflared exited unexpectedly (exit $($cfProc.ExitCode)). Check $cfStderr"
    }
} finally {
    Stop-ChildSafely -Process $cfProc -Label 'cloudflared'
    Stop-ChildSafely -Process $evoProc -Label 'Evo Workbench'
}
