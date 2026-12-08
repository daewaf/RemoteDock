param([string]$Wix = 'wix')
$ErrorActionPreference = 'Stop'
$project = Join-Path $PSScriptRoot '../desktop/RemoteDock.Desktop.csproj'
$output = (New-Item -ItemType Directory -Force (Join-Path $PSScriptRoot '../artifacts')).FullName
$work = (New-Item -ItemType Directory (Join-Path ([IO.Path]::GetTempPath()) ('RemoteDock-Package-' + [guid]::NewGuid()))).FullName
$payload = Join-Path $work 'payload'
$cache = (New-Item -ItemType Directory -Force (Join-Path ([IO.Path]::GetTempPath()) 'RemoteDock-dependencies')).FullName
$driver = Join-Path $cache 'USBip-0.9.8.1-x64.exe'
$digest = '38CAD6D4432B52D5BB9409D9AD03B72FDFFC4ADA4CD3A48FBECA1A2752A8518A'
if (!(Test-Path $driver) -or (Get-FileHash $driver).Hash -ne $digest) {
    curl.exe -fsSL --retry 2 --max-time 120 -H 'Accept: application/octet-stream' 'https://api.github.com/repos/vadimgrn/usbip-win2/releases/assets/592292138' -o $driver
    if ($LASTEXITCODE -or (Get-FileHash $driver).Hash -ne $digest) { throw 'USB 驱动安装包下载或校验失败' }
}
dotnet publish $project -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -p:DebugType=None -o $payload --nologo
if ($LASTEXITCODE) { throw 'Windows 发布失败' }
& $Wix build -arch x64 -d "Payload=$payload" -d "Driver=$driver" -intermediateFolder (Join-Path $work 'obj') -pdbtype none -o (Join-Path $output 'RemoteDock-0.2.4-x64.msi') (Join-Path $PSScriptRoot 'Package.wxs')
if ($LASTEXITCODE) { throw 'MSI 打包失败' }

# Build the single user-facing installer. Preserve existing machine-wide components.
function Get-PackageFile($name, $url, $sha256) {
    $path = Join-Path $cache $name
    if (!(Test-Path $path) -or (Get-FileHash $path).Hash -ne $sha256) {
        curl.exe -fLsS --retry 2 $url -o $path
        if ($LASTEXITCODE -or (Get-FileHash $path).Hash -ne $sha256) { throw "包校验失败：$name" }
    }
}
Get-PackageFile 'wireguard-amd64-1.1.1.msi' 'https://download.wireguard.com/windows-client/wireguard-amd64-1.1.1.msi' '7BFED60AD61B785C914B38B61555A975488E1D3EC472DBFB2FCDF498FCA75242'
Get-PackageFile 'Sunshine-Windows-AMD64-installer.msi' 'https://github.com/LizardByte/Sunshine/releases/download/v2026.906.222525/Sunshine-Windows-AMD64-installer.msi' '59ED473A5BD77C6886F74674D9424336E829BAE40494C76F9D69B3D5BD2BC89D'
$webview = Join-Path $cache 'MicrosoftEdgeWebview2Setup.exe'
if (!(Test-Path $webview)) {
    curl.exe -fLsS --retry 2 'https://go.microsoft.com/fwlink/p/?LinkId=2124703' -o $webview
    if ($LASTEXITCODE) { throw 'WebView2 下载失败' }
}
$signature = Get-AuthenticodeSignature $webview
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch '(^|, )O=Microsoft Corporation(,|$)') { throw 'WebView2 发布者校验失败' }
$msi = Join-Path $output 'RemoteDock-0.2.4-x64.msi'
& $Wix build -arch x64 -ext WixToolset.Bal.wixext -ext WixToolset.Util.wixext -d "Deps=$cache" -d "AppMsi=$msi" -intermediateFolder (Join-Path $work 'bundle') -pdbtype none -o (Join-Path $output 'RemoteDock-Setup-0.2.4-x64.exe') (Join-Path $PSScriptRoot 'Bundle.wxs')
if ($LASTEXITCODE) { throw 'Windows 一体化安装包构建失败' }
