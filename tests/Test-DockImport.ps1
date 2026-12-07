$ErrorActionPreference = 'Stop'
$project = Join-Path $PSScriptRoot '../windows'
dotnet build $project -c Release --nologo
if ($LASTEXITCODE) { throw '编译失败' }
$runner = Join-Path $project 'bin/Release/net8.0/RemoteDock.exe'
$scratch = New-Item -ItemType Directory (Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString()))
$fakeSource = Join-Path $scratch 'UsbIpFixture.cs'
$fakeExe = Join-Path $scratch 'usbip.exe'
@'
using System;
using System.IO;
class Fixture {
    static int Main(string[] args) {
        string folder = AppDomain.CurrentDomain.BaseDirectory;
        if (args[0] == "port") {
            Console.Write(File.ReadAllText(Path.Combine(folder,"ports")));
        } else if (args[2] == "list") {
            Console.Write(File.ReadAllText(Path.Combine(folder,"exports")));
        } else if (args[2] == "attach") {
            File.AppendAllText(Path.Combine(folder,"calls"),args[6]+"\n");
            File.AppendAllText(Path.Combine(folder,"ports")," -> usbip://"+args[4]+":"+args[1]+"/"+args[6]+"\n");
        } else return 1;
        return 0;
    }
}
'@ | Set-Content -LiteralPath $fakeSource
& "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo "/out:$fakeExe" $fakeSource
if ($LASTEXITCODE) { throw '模拟客户端编译失败' }
$ports = Join-Path $scratch 'ports'
$exports = Join-Path $scratch 'exports'
$calls = Join-Path $scratch 'calls'
function Invoke-Scan {
    & $runner dock 192.0.2.1 --port 53240 --usbip $fakeExe --once
    if ($LASTEXITCODE) { throw '扫描失败' }
}
' -> usbip://192.0.2.2:53240/1-2' | Set-Content $ports
@('  1-2  : USB bridge (1234:abcd)', '  2-4  : USB camera (1234:dddd)') | Set-Content $exports
Invoke-Scan
Invoke-Scan
if (((Get-Content $calls) -join ',') -ne '1-2,2-4') { throw '初次导入或重复扫描未通过' }
# 模拟驱动确认 1-2 已拔出，另一台设备仍在使用。
' -> usbip://192.0.2.1:53240/2-4' | Set-Content $ports
'  2-4  : USB camera (1234:dddd)' | Set-Content $exports
Invoke-Scan
'  1-2  : USB bridge (1234:abcd)' | Add-Content $exports
Invoke-Scan
if (((Get-Content $calls) -join ',') -ne '1-2,2-4,1-2') { throw '重插测试未通过' }
'   4-3:0   : QinHeng Electronics : CH340 serial converter (1a86:7523)' | Add-Content $exports
Invoke-Scan
Invoke-Scan
if (((Get-Content $calls) -join ',') -ne '1-2,2-4,1-2,4-3:0') { throw '含冒号的平板总线号未正确接入或被重复接入' }
Write-Output '通过：多设备接入、相同总线号的对端隔离、重复扫描、驱动释放后的重新接入。'
