param([switch]$InsideSandbox)
$ErrorActionPreference = 'Stop'

if ($InsideSandbox) {
    if ($env:USERNAME -notin 'WDAGUtilityAccount','RemoteDockTest' -or !(Test-Path 'C:\RemoteDockInput') -or
        !(Get-LocalUser -Name WDAGUtilityAccount -ErrorAction SilentlyContinue)) {
        throw '此安装检查只在已映射测试目录的 Windows 沙盒内运行。'
    }
    $result = [ordered]@{ computer=$env:COMPUTERNAME; before=@(); after=@() }
    function Components {
        foreach ($name in 'SunshineService','WireGuardManager','usbip2_ude') {
            $service = Get-Service -Name $name -ErrorAction SilentlyContinue
            [ordered]@{name=$name;status=if($service){[string]$service.Status}else{'Absent'}}
        }
    }
    $output = 'C:\RemoteDockResults'
    try {
        $result.before = @(Components)
        $result.phase = '安装中'
        $result | ConvertTo-Json -Depth 4 | Set-Content "$output\result.json" -Encoding UTF8
        if (@($result.before | Where-Object status -ne 'Absent').Count) { throw '测试基线中已有组件。' }
        $setup = 'C:\RemoteDockInput\RemoteDock-Setup-0.2.0-x64.exe'
        $result.sha256 = (Get-FileHash $setup).Hash
        $pkg = Start-Process $setup -ArgumentList '/quiet /norestart /log C:\RemoteDockResults\setup.log' -PassThru -Wait
        $result.exitCode = $pkg.ExitCode
        $result.after = @(Components)
        $result.usbDriver = @(Get-CimInstance Win32_SystemDriver -Filter "Name='usbip2_ude'" | Select-Object Name,State,StartMode)
        $result.usbController = @(Get-CimInstance Win32_PnPEntity -Filter "Service='usbip2_ude'" |
            Select-Object Name,PNPDeviceID,Status,ConfigManagerErrorCode)
        $exe = "$env:LOCALAPPDATA\Programs\RemoteDock\RemoteDock.Desktop.exe"
        $result.installedApp = Test-Path $exe
        if($pkg.ExitCode -notin 0,3010 -or !$result.installedApp -or !$result.usbDriver.Count -or
            !@($result.usbController | Where-Object { $_.Status -eq 'OK' -and $_.ConfigManagerErrorCode -eq 0 }).Count -or
            !(Test-Path "$env:ProgramFiles\WireGuard\wireguard.exe") -or !(Get-Service SunshineService -ErrorAction SilentlyContinue)) {
            throw '组件安装未全部通过，详见安装日志及驱动状态。'
        }
        $app = Start-Process $exe -PassThru
        Start-Sleep -Seconds 8
        $app.Refresh()
        $result.firstLaunch = !$app.HasExited
        $result.desktopSession = $app.SessionId
        $result.visibleWindow = $app.MainWindowHandle -ne 0
        if(!$result.firstLaunch) { throw '工作台首次运行后退出。' }
        if($result.desktopSession -ne 0 -and !$result.visibleWindow) { throw '交互会话中未检测到工作台窗口。' }
        $result.phase='已完成'
    } catch { $result.phase='失败'; $result.error=$_.Exception.Message }
    $result | ConvertTo-Json -Depth 5 | Set-Content "$output\result.json" -Encoding UTF8
    return
}

$launcher = Get-Command WindowsSandbox.exe -ErrorAction SilentlyContinue
if (!$launcher) { throw 'Windows 沙盒启动器尚未就绪。' }
$run = Join-Path ([IO.Path]::GetTempPath()) ('RemoteDock-clean-' + [guid]::NewGuid())
$inputDir = (New-Item -ItemType Directory -Path "$run\input" -Force).FullName
$outDir = (New-Item -ItemType Directory -Path "$run\result").FullName
Copy-Item "$PSScriptRoot\..\..\artifacts\RemoteDock-Setup-0.2.0-x64.exe" $inputDir
[IO.File]::WriteAllText((Join-Path $inputDir 'Test-CleanWindows.ps1'),
    [IO.File]::ReadAllText($PSCommandPath),[Text.UTF8Encoding]::new($true))
$inXml = [Security.SecurityElement]::Escape($inputDir)
$outXml = [Security.SecurityElement]::Escape($outDir)
$wsb = Join-Path $run 'first-run.wsb'
@"
<Configuration>
  <VGpu>Disable</VGpu>
  <MemoryInMB>4096</MemoryInMB>
  <MappedFolders>
    <MappedFolder><HostFolder>$inXml</HostFolder><SandboxFolder>C:\RemoteDockInput</SandboxFolder><ReadOnly>true</ReadOnly></MappedFolder>
    <MappedFolder><HostFolder>$outXml</HostFolder><SandboxFolder>C:\RemoteDockResults</SandboxFolder></MappedFolder>
  </MappedFolders>
  <LogonCommand><Command>powershell.exe -NoProfile -ExecutionPolicy Bypass -File C:\RemoteDockInput\Test-CleanWindows.ps1 -InsideSandbox</Command></LogonCommand>
</Configuration>
"@ | Set-Content -LiteralPath $wsb -Encoding utf8
Start-Process $launcher.Source -ArgumentList ('"' + $wsb + '"')
Write-Output $outDir
