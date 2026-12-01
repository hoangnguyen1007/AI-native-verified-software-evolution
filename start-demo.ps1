<#
.SYNOPSIS
    Lenh chay nhanh Evo Workbench demo tren https://evoarch.tech
.EXAMPLE
    .\start-demo.ps1
.EXAMPLE
    .\start-demo.ps1 -Rebuild
.EXAMPLE
    .\start-demo.ps1 -LocalOnly
.EXAMPLE
    .\start-demo.ps1 -ResetState
#>
[CmdletBinding()]
param(
    [switch]$ResetState,
    [int]$Port = 8080,
    [switch]$LocalOnly,
    [string]$ModelEnvFile = '',
    [switch]$Rebuild
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$scriptPath = Join-Path $PSScriptRoot 'scripts\demo-cloudflare.ps1'
$envFile = Join-Path $PSScriptRoot '.env.demo.local'
$jarPath = Join-Path $PSScriptRoot 'backend\target\evo-workbench.jar'

if ($Rebuild -or -not (Test-Path -LiteralPath $jarPath)) {
    $mvnw = Join-Path $PSScriptRoot 'mvnw.cmd'
    Write-Host 'Building Evo Workbench JAR...' -ForegroundColor Cyan
    & $mvnw -o -B -ntp -pl .,analyzer,analyzer-maven,analyzer-filesystem,analyzer-execution,analyzer-javaparser,analyzer-treesitter,backend -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw "Maven package failed with exit code $LASTEXITCODE"
    }
}

if (-not $ModelEnvFile) {
    $defaultDotEnv = Join-Path $PSScriptRoot '.env'
    if (Test-Path -LiteralPath $defaultDotEnv) {
        $ModelEnvFile = $defaultDotEnv
    }
}

$demoArgs = @{
    EnvFile    = $envFile
    Port       = $Port
    ResetState = $ResetState
    LocalOnly  = $LocalOnly
}
if ($ModelEnvFile) {
    $demoArgs['ModelEnvFile'] = $ModelEnvFile
}

& $scriptPath @demoArgs
