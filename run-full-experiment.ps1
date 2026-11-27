[CmdletBinding()]
param(
    [ValidateRange(1,128)][int]$HeapGb = 8,
    [ValidateRange(1,128)][int]$ChThreads = 4,
    [string]$DataRoot,
    [switch]$ForceCh,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$runner = Join-Path $PSScriptRoot 'run-experiment.ps1'
$options = @{ HeapGb = $HeapGb; ChThreads = $ChThreads; ForceCh = $ForceCh; SkipBuild = $SkipBuild }
if ($DataRoot) { $options.DataRoot = (Resolve-Path -LiteralPath $DataRoot).Path }

foreach ($region in 'test1','test2','test3','test4','test5') {
    Write-Host "Preparing graphs for $region"
    & $runner @options -Mode prepare -Region $region
    $options.SkipBuild = $true
    Write-Host "Measuring graphs for $region"
    & $runner @options -Mode dataset -Region $region -IncludeGrid
}
