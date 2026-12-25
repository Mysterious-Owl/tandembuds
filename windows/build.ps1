# Builds dist\TandemBuds.exe with the C# compiler included in Windows. Add -Test to also build and run the tests.
param([switch]$Test)
$ErrorActionPreference = 'Stop'
$fw = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319"
$md = "$env:WINDIR\System32\WinMetadata"
$dist = Join-Path $PSScriptRoot 'dist'
$src = Join-Path $PSScriptRoot 'src'
New-Item -ItemType Directory -Force $dist | Out-Null

$refs = "$md\Windows.Devices.winmd", "$md\Windows.Foundation.winmd", "$md\Windows.Storage.winmd", "$md\Windows.Media.winmd", "$md\Windows.Networking.winmd",
    "$fw\System.Runtime.WindowsRuntime.dll", "$fw\System.Runtime.dll", "$fw\System.Runtime.InteropServices.WindowsRuntime.dll",
    "$fw\WPF\WindowsBase.dll", "$fw\WPF\PresentationCore.dll", "$fw\WPF\PresentationFramework.dll", "$fw\WPF\UIAutomationTypes.dll",
    "$fw\System.Xaml.dll", "$fw\System.Drawing.dll", "$fw\System.Windows.Forms.dll" | ForEach-Object { "/r:$_" }
$common = @('/nologo', '/codepage:65001', '/platform:x64', '/optimize+', "/win32manifest:$src\app.manifest", "/resource:$src\Panel.xaml,Panel.xaml") + $refs

& "$fw\csc.exe" @common /target:winexe /main:TandemBuds.App "/out:$dist\TandemBuds.exe" "$src\*.cs"
if ($LASTEXITCODE) { throw 'Build failed (if TandemBuds is running, quit it first).' }
Write-Host "Built $dist\TandemBuds.exe"

if ($Test) {
    & "$fw\csc.exe" @common /target:exe /main:Tests "/out:$dist\TandemBuds.Tests.exe" "$src\*.cs" "$PSScriptRoot\tests\Tests.cs"
    if ($LASTEXITCODE) { throw 'Test build failed.' }
    & "$dist\TandemBuds.Tests.exe"
    if ($LASTEXITCODE) { throw 'Tests failed.' }
}
