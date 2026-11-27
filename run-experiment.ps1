[CmdletBinding()]
param(
    [ValidateSet('prepare','dataset','single','query','graph')][string]$Mode = 'dataset',
    [Alias('Dataset')][string]$Region = 'test1',
    [string]$DataRoot,
    [string]$Graph,
    [ValidateCount(2,2)][double[]]$Source,
    [ValidateCount(2,2)][double[]]$Destination,
    [string]$OutputXlsx,
    [int]$PairLimit,
    [int]$Repeats,
    [int]$Warmup,
    [switch]$IncludeGrid,
    [ValidateRange(1,128)][int]$HeapGb = 4,
    [ValidateRange(1,128)][int]$ChThreads = 4,
    [switch]$ForceCh,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
if ($Mode -in 'single','graph' -and -not $Graph) { throw 'This mode requires -Graph ID.' }
if ($Mode -eq 'dataset' -and $Graph) { throw 'Use -Mode single to measure one graph.' }
if ($Mode -in 'prepare','graph' -and $OutputXlsx) { throw 'Preparation saves graphs and pairs, not measurement results.' }
if ($Mode -ne 'single' -and ($PSBoundParameters.ContainsKey('PairLimit') -or $PSBoundParameters.ContainsKey('Repeats') -or $PSBoundParameters.ContainsKey('Warmup'))) {
    throw '-PairLimit, -Repeats and -Warmup are only supported in -Mode single.'
}
if ($PSBoundParameters.ContainsKey('PairLimit') -and $PairLimit -lt 1) { throw '-PairLimit must be at least 1.' }
if ($PSBoundParameters.ContainsKey('Repeats') -and $Repeats -lt 1) { throw '-Repeats must be at least 1.' }
if ($PSBoundParameters.ContainsKey('Warmup') -and $Warmup -lt 0) { throw '-Warmup must be at least 0.' }
if ($Mode -ne 'dataset' -and $IncludeGrid) { throw '-IncludeGrid is only supported in -Mode dataset.' }
if ($Mode -eq 'query' -and (-not $Graph -or -not $Source -or -not $Destination -or $OutputXlsx)) {
    throw 'Query mode requires -Graph ID -Source X,Y -Destination X,Y and prints the route to the console.'
}
if ($Mode -ne 'query' -and ($Source -or $Destination)) { throw 'Coordinates require -Mode query.' }
Push-Location $PSScriptRoot
try {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw 'Java 21 or newer is required.' }
    $classpathFile = Join-Path $PSScriptRoot 'target/experiment-classpath.txt'
    if (-not $SkipBuild) {
        $maven = (Get-Command mvn -ErrorAction SilentlyContinue).Source
        if (-not $maven) {
            $maven = Get-ChildItem (Join-Path $HOME '.m2/wrapper/dists') -Filter mvn.cmd -Recurse -ErrorAction SilentlyContinue |
                Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName
        }
        if (-not $maven) { throw 'Install Maven and put mvn on PATH.' }
        & $maven -q compile org.apache.maven.plugins:maven-dependency-plugin:3.6.1:build-classpath '-Dmdep.outputFile=target/experiment-classpath.txt'
        if ($LASTEXITCODE -ne 0) { throw 'Maven compilation or dependency resolution failed.' }
    }
    if (-not (Test-Path -LiteralPath $classpathFile)) { throw 'Run without -SkipBuild first.' }
    $classpath = (Join-Path $PSScriptRoot 'target/classes') + [IO.Path]::PathSeparator + [IO.File]::ReadAllText($classpathFile).Trim()
    $entryPoint = switch ($Mode) {
        'query' { 'SingleQuery' }
        'graph' { 'PrepareExperiments' }
        'prepare' { 'PrepareExperiments' }
        'single' { 'SingleGraphExperiment' }
        'dataset' { 'DatasetExperiment' }
    }
    $arguments = @('--region', $Region)
    if ($Mode -eq 'graph') { $arguments += '--graph-only' }
    if ($DataRoot) { $arguments += @('--data-root', $DataRoot) }
    if ($Graph) { $arguments += @('--graph', $Graph) }
    if ($OutputXlsx) { $arguments += @('--output', $OutputXlsx) }
    if ($Mode -eq 'dataset' -and $IncludeGrid) { $arguments += @('--include-grid', 'true') }
    if ($PSBoundParameters.ContainsKey('PairLimit')) { $arguments += @('--pair-limit', $PairLimit) }
    if ($PSBoundParameters.ContainsKey('Repeats')) { $arguments += @('--repeats', $Repeats) }
    if ($PSBoundParameters.ContainsKey('Warmup')) { $arguments += @('--warmup', $Warmup) }
    if ($Mode -eq 'query') {
        $culture = [Globalization.CultureInfo]::InvariantCulture
        $arguments += @('--source-x', $Source[0].ToString('R',$culture), '--source-y', $Source[1].ToString('R',$culture),
                        '--destination-x', $Destination[0].ToString('R',$culture), '--destination-y', $Destination[1].ToString('R',$culture))
    }
    $javaArguments = @("-Xmx${HeapGb}g", "-Dwrp.ch.threads=$ChThreads")
    if ($ForceCh) { $javaArguments += '-Dwrp.ch.force=true' }
    & java @javaArguments -cp $classpath "com.graduation.experiment.$entryPoint" @arguments
    if ($LASTEXITCODE -ne 0) { throw "Experiment $Mode failed. See console output; completed prepared files are retained." }
} finally { Pop-Location }
