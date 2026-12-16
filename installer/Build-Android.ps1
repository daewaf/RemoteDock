param(
    [Parameter(Mandatory)][string]$Sdk,
    [Parameter(Mandatory)][string]$JavaHome
)
$ErrorActionPreference = 'Stop'
$env:ANDROID_HOME = (Resolve-Path $Sdk).Path
$env:JAVA_HOME = (Resolve-Path $JavaHome).Path
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$src = Join-Path $workspace 'android-usb'
# Android Gradle Plugin 在 Windows 上检查工程路径，使用 ASCII 临时目录兼容中文工作区。
$stage = (New-Item -ItemType Directory -Force (Join-Path ([IO.Path]::GetTempPath()) ('RemoteDockAndroid-' + [guid]::NewGuid()))).FullName
robocopy $src $stage /E /XD .gradle build .cxx /NFL /NDL /NJH /NJS /NP | Out-Null
if ($LASTEXITCODE -gt 7) { throw '准备 Android 构建目录失败' }
Push-Location $stage
try {
    .\gradlew.bat :app:assembleDebug :dockkeys:assembleDebug --max-workers=3 --console=plain
    if ($LASTEXITCODE) { throw "编译失败，构建目录：$stage" }
    $output = New-Item -ItemType Directory -Force (Join-Path $workspace 'artifacts')
    $packages = @{
        'RemoteDock-Android-dev.apk' = 'app/build/outputs/apk/debug/app-debug.apk'
        'DockKeys-Android-dev.apk' = 'dockkeys/build/outputs/apk/debug/dockkeys-debug.apk'
    }
    foreach ($name in $packages.Keys) {
        $apk = Join-Path $stage $packages[$name]
        & (Join-Path $env:ANDROID_HOME 'build-tools/36.0.0/apksigner.bat') verify $apk
        if ($LASTEXITCODE) { throw "$name 签名校验失败" }
        Copy-Item -LiteralPath $apk -Destination (Join-Path $output.FullName $name) -Force
    }
} finally { Pop-Location }
