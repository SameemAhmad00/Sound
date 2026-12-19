$ErrorActionPreference = 'Stop'
$native = Join-Path $PSScriptRoot '../app/src/main/cpp'
$build = Join-Path $PSScriptRoot 'build'
New-Item -ItemType Directory -Force $build | Out-Null
g++ -O2 -std=c++17 -shared -static -DGGWAVE_DISABLE_LOG "-I$native" "-I$native/ggwave/include" `
    "$PSScriptRoot/modem_dll.cpp" "$native/ggwave/src/ggwave.cpp" -o "$build/soundfi.dll"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
