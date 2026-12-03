# 下载 PP-OCRv6 small 模型到 assets/ocr
# 用法：powershell -ExecutionPolicy Bypass -File .\download_ocr_models.ps1
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$dir = Join-Path $PSScriptRoot '..\app\src\main\assets\ocr'
New-Item -ItemType Directory -Path $dir -Force | Out-Null

$base = 'https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/master'
$files = @(
    @('onnx/PP-OCRv6/det/PP-OCRv6_det_small.onnx', 'det.onnx'),
    @('onnx/PP-OCRv6/rec/PP-OCRv6_rec_small.onnx', 'rec.onnx'),
    @('paddle/PP-OCRv6/rec/PP-OCRv6_rec_small/ppocrv6_dict.txt', 'keys.txt')
)

foreach ($f in $files) {
    $url = "$base/$($f[0])"
    $out = Join-Path $dir $f[1]
    Write-Host "下载 $($f[1]) ..."
    curl.exe -sL --connect-timeout 10 --max-time 400 -o $out $url
    if (-not (Test-Path $out)) {
        throw "下载失败: $url"
    }
    $size = (Get-Item $out).Length / 1MB
    Write-Host ("  {0} -> {1:N2} MB" -f $f[1], $size)
}

Write-Host "完成，模型已放到 $dir"
