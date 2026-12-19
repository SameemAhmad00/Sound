$ErrorActionPreference = 'Stop'
$audioPackages = Join-Path $PSScriptRoot 'build/python'
if (Test-Path $audioPackages) {
    $env:PYTHONPATH = "$audioPackages;$env:PYTHONPATH"
}
python "$PSScriptRoot/client.py" @args
exit $LASTEXITCODE
