param(
    [string]$Port = "COM6",
    [int]$Baud = 460800,
    [string]$BinDir = ".",
    [string]$EsptoolPath = "esptool.exe",
    [switch]$IncludeAssets
)

$ErrorActionPreference = "Stop"

$bootloader = Join-Path $BinDir "bootloader.bin"
$partTable  = Join-Path $BinDir "partition-table.bin"
$otaData    = Join-Path $BinDir "ota_data_initial.bin"
$appBin     = Join-Path $BinDir "xiaozhi.bin"
$assetsBin  = Join-Path $BinDir "generated_assets.bin"

foreach ($f in @($bootloader, $partTable, $otaData, $appBin)) {
    if (-not (Test-Path $f)) {
        throw "Missing required firmware binary: $f"
    }
}

$argsList = @(
    "--chip", "esp32s3",
    "--port", $Port,
    "--baud", "$Baud",
    "--before", "default-reset",
    "--after", "hard-reset",
    "write-flash",
    "--flash-mode", "dio",
    "--flash-freq", "80m",
    "--flash-size", "16MB",
    "0x0", $bootloader,
    "0x8000", $partTable,
    "0xd000", $otaData,
    "0x20000", $appBin
)

if ($IncludeAssets) {
    if (-not (Test-Path $assetsBin)) {
        throw "Missing assets binary: $assetsBin"
    }
    Write-Host "Flashing APP + DEFAULT ASSETS (NVS/Wi-Fi preserved) on $Port..." -ForegroundColor Cyan
    $argsList += @("0x800000", $assetsBin)
} else {
    Write-Host "Flashing APP ONLY (NVS/Wi-Fi and current character assets preserved) on $Port..." -ForegroundColor Cyan
}

& $EsptoolPath @argsList
if ($LASTEXITCODE -ne 0) {
    throw "esptool exited with code $LASTEXITCODE"
}
Write-Host "Flash completed successfully." -ForegroundColor Green
