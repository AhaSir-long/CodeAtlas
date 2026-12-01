param([string]$Check)

$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    mvn -q package
    if ($LASTEXITCODE -ne 0) { throw 'Maven 编译或打包失败。' }

    $codeAtlasJava = 'java'
    if ($env:JAVA_HOME) { $codeAtlasJava = Join-Path $env:JAVA_HOME 'bin/java.exe' }
    $codeAtlasArguments = @('-Dfile.encoding=UTF-8', '-cp', 'target/test-classes',
        'io.github.ahasirlong.codeatlas.CodeAtlasCliChecks', 'target/codeatlas-0.1.0-SNAPSHOT.jar')
    if ($Check) { $codeAtlasArguments += $Check }
    & $codeAtlasJava @codeAtlasArguments
    if ($LASTEXITCODE -ne 0) { throw 'CLI 验收失败。' }
} finally {
    Pop-Location
}
