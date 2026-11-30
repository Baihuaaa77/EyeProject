param(
    [string]$DatasetRoot = 'E:\MyProjects\AierEye\StrabismusDataset',
    [string]$PatchCacheRoot = 'C:\Users\lenovo\.gemini\antigravity\brain\24156ddd-9310-47b5-855a-6026bf11da2d\scratch\kmp_replay_cache'
)

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$repo = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$gradleCache = $env:GRADLE_USER_HOME
if ([string]::IsNullOrWhiteSpace($gradleCache)) {
    $gradleCache = Join-Path $env:USERPROFILE '.gradle'
}
$modules = Join-Path $gradleCache 'caches/modules-2/files-2.1'

function Get-CachedJar([string]$Group, [string]$Artifact, [string]$Version) {
    $path = Join-Path $modules "$Group/$Artifact/$Version"
    $jar = Get-ChildItem -LiteralPath $path -Recurse -File -Filter "$Artifact-$Version.jar" |
        Select-Object -First 1
    if ($null -eq $jar) {
        throw "缺少本机 Gradle 缓存依赖 $Group / $Artifact / $Version"
    }
    $jar.FullName
}

function Get-BuildJar([string]$ModuleDir) {
    $libs = Join-Path $repo "shared/$ModuleDir/build/libs"
    $jar = Get-ChildItem -LiteralPath $libs -File -Filter "*.jar" | Where-Object { $_.Name -like "*jvm*" } | Select-Object -First 1
    if ($null -eq $jar) {
        $jar = Get-ChildItem -LiteralPath $libs -File -Filter "*.jar" | Select-Object -First 1
    }
    if ($null -eq $jar) { throw "缺少构建产物 $libs/*.jar，请先运行 gradlew -p shared :screening:jvmJar" }
    $jar.FullName
}

$compilerVersion = '2.4.21'
$stdlib = Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-stdlib' $compilerVersion
$annotations = Get-CachedJar 'org.jetbrains' 'annotations' '13.0'
$runtimeJars = @(
    $stdlib
    (Get-BuildJar 'model')
    (Get-BuildJar 'domain')
    (Get-BuildJar 'screening')
    Get-CachedJar 'org.jetbrains.kotlinx' 'kotlinx-serialization-core-jvm' '1.11.0'
    Get-CachedJar 'org.jetbrains.kotlinx' 'kotlinx-serialization-json-jvm' '1.11.0'
    Get-CachedJar 'org.jetbrains.kotlinx' 'kotlinx-coroutines-core-jvm' '1.10.2'
)
$compilerJars = @(
    $stdlib
    $annotations
    Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-compiler-embeddable' $compilerVersion
    Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-daemon-embeddable' $compilerVersion
    Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-script-runtime' $compilerVersion
    Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-reflect' '1.6.10'
    Get-CachedJar 'org.jetbrains.kotlinx' 'kotlinx-coroutines-core-jvm' '1.10.2'
)
$serialization = Get-CachedJar 'org.jetbrains.kotlin' 'kotlin-serialization-compiler-plugin-embeddable' $compilerVersion

$scratch = Join-Path ([System.IO.Path]::GetTempPath()) ("strabismus-kmp-replay-" + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $scratch
$outputJar = Join-Path $scratch 'kmp-replay.jar'
try {
    & java '-Dfile.encoding=UTF-8' -cp ($compilerJars -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler `
        -no-stdlib -no-reflect -jvm-target 17 -classpath ($runtimeJars -join ';') "-Xplugin=$serialization" `
        -d $outputJar (Join-Path $PSScriptRoot 'KmpDatasetReplay.kt')
    if ($LASTEXITCODE -ne 0) { throw "KmpDatasetReplay 编译失败，退出码 $LASTEXITCODE" }
    & java '-Dfile.encoding=UTF-8' -cp ((@($outputJar) + $runtimeJars) -join ';') KmpDatasetReplayKt $DatasetRoot $PatchCacheRoot
    if ($LASTEXITCODE -ne 0) { throw "KmpDatasetReplay 运行失败，退出码 $LASTEXITCODE" }
} finally {
    if (Test-Path -LiteralPath $outputJar -PathType Leaf) { Remove-Item -LiteralPath $outputJar }
    if (Test-Path -LiteralPath $scratch) { Remove-Item -LiteralPath $scratch -Recurse -Force }
}
