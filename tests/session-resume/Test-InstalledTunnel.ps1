$ErrorActionPreference='Stop'
trap {
    if(Test-Path C:\RemoteDockResults) {
        ($_ | Out-String) | Out-File C:\RemoteDockResults\installed-test-error.txt -Encoding UTF8
    }
    exit 1
}
$inputDir=$PSScriptRoot
if($env:USERNAME -ne 'RemoteDockTest' -or !(Get-LocalUser WDAGUtilityAccount -ErrorAction SilentlyContinue) -or !(Test-Path "$inputDir\fixture\SessionResume.exe")) {
    throw '请在专用 Windows 沙盒测试账户中运行，并映射已发布的测试程序。'
}
$result=Get-Content C:\RemoteDockResults\result.json -Raw | ConvertFrom-Json
if(!$result.installedApp -or $result.exitCode -notin 0,3010) {throw '一体化安装未完成。'}
$exe=Join-Path $env:LOCALAPPDATA 'Programs\RemoteDock\RemoteDock.Desktop.exe'
$root=(New-Item -ItemType Directory -Path (Join-Path $env:TEMP ('RemoteDock-fixture-'+[guid]::NewGuid()))).FullName
Copy-Item "$inputDir\fixture\*" -Destination $root -Recurse
# Read this project's DLL from the installed .NET 8 single-file manifest.
# The fixture then runs the exact installed workbench with its production WebView2 and native handlers.
[byte[]]$bundle=[IO.File]::ReadAllBytes($exe)
$latin=[Text.Encoding]::GetEncoding(28591)
$name='RemoteDock.Desktop.dll'
$entry=$latin.GetString($bundle).LastIndexOf(([char]$name.Length)+$name,[StringComparison]::Ordinal)
if($entry -lt 25 -or $bundle[$entry-1] -ne 1) {throw '无法定位工作台程序集。'}
$offset=[BitConverter]::ToInt64($bundle,$entry-25)
$length=[BitConverter]::ToInt64($bundle,$entry-17)
$compressed=[BitConverter]::ToInt64($bundle,$entry-9)
$stored=if($compressed -eq 0){$length}else{$compressed}
if($stored -le 0 -or $length -le 0 -or $length -gt 8MB -or $offset -le 0 -or $offset+$stored -gt $entry) {throw '安装包内的程序集目录无效。'}
$data=[IO.MemoryStream]::new($bundle,[int]$offset,[int]$stored,$false)
$src=if($compressed -eq 0){$data}else{[IO.Compression.DeflateStream]::new($data,[IO.Compression.CompressionMode]::Decompress)}
$dest=[IO.File]::Create((Join-Path $root $name))
try { $src.CopyTo($dest); if($dest.Length -ne $length){throw '解压后长度不一致。'} }
finally { $dest.Dispose(); $src.Dispose(); $data.Dispose() }
$workbench=Get-Process RemoteDock.Desktop -ErrorAction SilentlyContinue | Where-Object Path -eq $exe
if($workbench) { $workbench | Stop-Process; $workbench.WaitForExit() }
$log='C:\RemoteDockResults\installed-profiles.txt'
$env:REMOTEDOCK_FIXTURE_INPUT=$inputDir
& (Join-Path $root 'SessionResume.exe') --installed-profiles
if($LASTEXITCODE -ne 0) {throw "工作台页面验收失败。见 $log"}
$shell=New-Object -ComObject WScript.Shell
$startup=[Environment]::GetFolderPath('Startup')
$links=@(Get-ChildItem -LiteralPath $startup -Filter '*.lnk' | ForEach-Object { $shell.CreateShortcut($_.FullName) } |
    Where-Object { $_.TargetPath -eq $exe -and $_.Arguments -eq '--resume' })
if($links.Count -ne 1) {throw '未找到安装程序创建的登录恢复快捷方式。'}
$app=Start-Process $links[0].TargetPath -ArgumentList $links[0].Arguments -PassThru
for($i=0;$i -lt 45;$i++) {
    $receiver=Get-NetTCPConnection -LocalAddress 10.203.18.2 -LocalPort 53317 -State Listen -ErrorAction SilentlyContinue
    if($receiver -and $receiver.OwningProcess -eq $app.Id) {
        'PASS 已安装的工作台通过 --resume 恢复隧道地址上的文件接收。' | Out-File $log -Encoding UTF8 -Append
        return
    }
    Start-Sleep 1
}
throw '使用登录启动参数重新打开后，没有恢复文件接收。'
