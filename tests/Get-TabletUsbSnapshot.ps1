param(
    [Parameter(Mandatory)][string]$HdcPath,
    [string]$Target
)
$ErrorActionPreference = 'Stop'
if (-not $Target) {
    $devices = @(& $HdcPath list targets -v | ForEach-Object {
        if ($_ -match '^\s*(\S+)\s+(?:USB|TCP)\s+Connected\b') { $Matches[1] }
    })
    if ($devices.Count -eq 0) { throw '未发现已连接的 USB 或无线 HDC 平板。使用无线调试时，请先用 hdc tconn 连接平板显示的 IP:端口。' }
    if ($devices.Count -gt 1) { throw '存在多个 HDC 连接，请通过 -Target 指定平板的连接标识。' }
    $Target = $devices[0]
}
function Read-Tablet([string]$Command) {
    $output = @(& $HdcPath -t $Target shell $Command)
    if ($LASTEXITCODE -ne 0 -or $output -match '^\[Fail\]') { throw ($output -join ' ') }
    return $output
}
$rows = Read-Tablet "hidumper -s UsbService -a 'usb_host -a'"
if (-not ($rows -match 'Usb Host all device list info')) { throw '未取得 USB Host 状态。' }
$devices = @(foreach ($line in $rows) {
    if ($line -match '^usb host list info:\s*(\{.*\})') {
        $entry = $Matches[1] | ConvertFrom-Json
        [pscustomobject]@{
            bus = $entry.busNum
            address = $entry.devAddress
            vidPid = '{0:x4}:{1:x4}' -f [int]$entry.vendorId, [int]$entry.productId
            name = $entry.productName
            class = $entry.clazz
        }
    }
})
[pscustomobject]@{
    model = ([string](Read-Tablet 'param get const.product.model')).Trim()
    system = ([string](Read-Tablet 'param get const.ohos.fullname')).Trim()
    api = ([string](Read-Tablet 'param get const.ohos.apiversion')).Trim()
    usbFunction = (Read-Tablet "hidumper -s UsbService -a 'usb_device -f Q'" | Select-String '^current function:').Line
    usbDevices = $devices
} | ConvertTo-Json -Depth 4
