[CmdletBinding(DefaultParameterSetName='Prepare')]
param(
    [Parameter(Mandatory,ParameterSetName='Prepare')][switch]$Prepare,
    [Parameter(Mandatory,ParameterSetName='Query')][switch]$Query,
    [Parameter(Mandatory,ParameterSetName='Benchmark')][switch]$Benchmark,
    [Parameter(Mandatory)][string]$Region,
    [Parameter(Mandatory)][string]$Graph,
    [Parameter(Mandatory,ParameterSetName='Query')][ValidateCount(2,2)][double[]]$Source,
    [Parameter(Mandatory,ParameterSetName='Query')][ValidateCount(2,2)][double[]]$Destination,
    [Parameter(ParameterSetName='Benchmark')][ValidateRange(1,1000)][int]$PairLimit,
    [Parameter(ParameterSetName='Benchmark')][ValidateRange(1,2147483647)][int]$Repeats,
    [Parameter(ParameterSetName='Benchmark')][ValidateRange(0,2147483647)][int]$Warmup,
    [Parameter(ParameterSetName='Benchmark')][string]$OutputXlsx,
    [string]$DataRoot,
    [ValidateRange(1,128)][int]$HeapGb = 4,
    [ValidateRange(1,128)][int]$ChThreads = 4,
    [switch]$ForceCh,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$mode = @{ Prepare = 'graph'; Query = 'query'; Benchmark = 'single' }[$PSCmdlet.ParameterSetName]
$options = @{ Mode = $mode; Region = $Region; Graph = $Graph; HeapGb = $HeapGb }
foreach ($key in 'Source','Destination','PairLimit','Repeats','Warmup','OutputXlsx','ChThreads','ForceCh','SkipBuild') {
    if ($PSBoundParameters.ContainsKey($key)) { $options[$key] = $PSBoundParameters[$key] }
}
if ($DataRoot) { $options.DataRoot = (Resolve-Path -LiteralPath $DataRoot).Path }
$runner = Join-Path $PSScriptRoot 'run-experiment.ps1'
if ($Benchmark) {
    $preparation = @{ Mode = 'prepare'; Region = $Region; Graph = $Graph; HeapGb = $HeapGb; ChThreads = $ChThreads; ForceCh = $ForceCh; SkipBuild = $SkipBuild }
    if ($options.ContainsKey('DataRoot')) { $preparation.DataRoot = $options.DataRoot }
    & $runner @preparation
    $options.SkipBuild = $true
}
& $runner @options
