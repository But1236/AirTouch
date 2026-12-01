# AirTouch 图标流水线：把 logo/*.svg 变成 Android mipmap、自适应图标图层、Windows .ico
# 用法：pwsh -File tools/make-icons.ps1
# 依赖：Microsoft Edge（headless 渲染 SVG）。所有输出都是可重复生成的，改 logo 后重跑即可。
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$logoDir = Join-Path $root 'logo'
$tmp = Join-Path $env:TEMP 'airtouch-icons'
New-Item -ItemType Directory -Force -Path $tmp | Out-Null

$edge = @(
  'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe',
  'C:\Program Files\Microsoft\Edge\Application\msedge.exe'
) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $edge) { throw 'Need Microsoft Edge for headless SVG rendering' }

function Render-Svg([string]$svgPath, [int]$size, [string]$outPng) {
  $html = Join-Path $tmp ("r{0}.html" -f [guid]::NewGuid().ToString('N'))
  $uri = ([uri](Resolve-Path $svgPath).Path).AbsoluteUri
  $doc = "<!doctype html><meta charset='utf-8'><style>html,body{margin:0;padding:0;background:transparent}img{display:block;width:${size}px;height:${size}px}</style><img src='$uri'>"
  Set-Content -Path $html -Value $doc -Encoding utf8
  & $edge --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=1 `
    --default-background-color=00000000 --window-size="$size,$size" `
    --screenshot="$outPng" ([uri]$html).AbsoluteUri 2>&1 | Out-Null
  Remove-Item $html -Force
  if (-not (Test-Path $outPng)) { throw "render failed: $outPng" }
  $len = (Get-Item $outPng).Length
  if ($len -lt 100) { throw "render produced tiny file: $outPng ($len bytes)" }
  "{0,-58} {1,5}px {2,7} B" -f (Split-Path $outPng -Leaf), $size, $len
}

# ---------- 1. 自适应图标前景：只有白色标志，画布 432，图形占 42.7%（= 可见区 72dp 的 64%）----------
$fgSvg = Join-Path $logoDir 'airtouch-foreground.svg'
@"
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 432 432" width="432" height="432" role="img" aria-label="AirTouch">
  <!--
    自适应图标前景层（透明底 + 白色标志），不要单独当图标用。
    Android 会把 108dp 画布裁到中心 72dp（66.7%）再套遮罩，所以图形按"占可见区 64%"反推：
      0.64 * 72 = 46.08dp  ->  46.08 / 108 = 42.7% 画布  ->  432px 画布上宽 184px
    即 scale = 184 / 212 ≈ 0.868（212 是标志在 400 坐标系里的宽度）
  -->
  <defs>
    <clipPath id="at-fg-trim">
      <rect x="0" y="0" width="400" height="195"/>
      <rect x="0" y="205" width="400" height="195"/>
    </clipPath>
  </defs>
  <g transform="translate(216 216) scale(0.868) translate(-200 -200)">
    <path fill="#FFFFFF" stroke="none" d="M 170 195.5 L 230 195.5 L 230 204.5 L 170 204.5 Z"/>
    <g fill="none" stroke="#FFFFFF" stroke-width="9" stroke-linecap="butt" stroke-linejoin="miter">
      <path d="M 200 139 V 261"/>
      <path d="M 94 199.8 L 200 261 V 139 L 306 200.2" clip-path="url(#at-fg-trim)"/>
    </g>
  </g>
</svg>
"@ | Set-Content -Path $fgSvg -Encoding utf8 -NoNewline
$xml = New-Object System.Xml.XmlDocument; $xml.Load($fgSvg)

# ---------- 2. 渲染 ----------
echo '--- Android 传统图标 (圆角超椭圆底板 + 白标志) ---'
$legacy = [ordered]@{ mdpi = 48; hdpi = 72; xhdpi = 96; xxhdpi = 144; xxxhdpi = 192 }
$res = Join-Path $root 'android\app\src\main\res'
foreach ($k in $legacy.Keys) {
  $dir = Join-Path $res "mipmap-$k"
  New-Item -ItemType Directory -Force -Path $dir | Out-Null
  Render-Svg (Join-Path $logoDir 'airtouch-icon.svg') $legacy[$k] (Join-Path $dir 'ic_launcher.png')
  Copy-Item (Join-Path $dir 'ic_launcher.png') (Join-Path $dir 'ic_launcher_round.png') -Force
}
echo '--- Android 自适应前景层 ---'
$fg = [ordered]@{ mdpi = 108; hdpi = 162; xhdpi = 216; xxhdpi = 324; xxxhdpi = 432 }
foreach ($k in $fg.Keys) {
  $dir = Join-Path $res "mipmap-$k"
  Render-Svg $fgSvg $fg[$k] (Join-Path $dir 'ic_launcher_foreground.png')
}
echo '--- 自适应图标 XML + 背景色 ---'
$vdir = Join-Path $res 'values'
Set-Content -Path (Join-Path $vdir 'ic_launcher_background.xml') -Encoding utf8 -Value @"
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <!-- 自适应图标背景层：与 logo 底板同色，遮罩形状由系统决定 -->
    <color name="ic_launcher_background">#FF0B0B0C</color>
</resources>
"@
$adir = Join-Path $res 'mipmap-anydpi-v26'
New-Item -ItemType Directory -Force -Path $adir | Out-Null
$adaptive = @"
<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background"/>
    <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
</adaptive-icon>
"@
Set-Content -Path (Join-Path $adir 'ic_launcher.xml') -Encoding utf8 -Value $adaptive
Set-Content -Path (Join-Path $adir 'ic_launcher_round.xml') -Encoding utf8 -Value $adaptive

# ---------- 3. Windows .ico（PNG 压缩条目，多尺寸）----------
echo '--- Windows ico ---'
$icoSizes = @(16, 20, 24, 32, 40, 48, 64, 96, 128, 256)
$pngs = @()
foreach ($s in $icoSizes) {
  $p = Join-Path $tmp "ico-$s.png"
  Render-Svg (Join-Path $logoDir 'airtouch-icon.svg') $s $p
  $pngs += $p
}
$icoPath = Join-Path $root 'server\AirTouch.Server\airtouch.ico'
$fs = [System.IO.File]::Create($icoPath)
$bw = New-Object System.IO.BinaryWriter($fs)
$bw.Write([uint16]0); $bw.Write([uint16]1); $bw.Write([uint16]$pngs.Count)
$offset = 6 + 16 * $pngs.Count
for ($i = 0; $i -lt $pngs.Count; $i++) {
  $bytes = [System.IO.File]::ReadAllBytes($pngs[$i])
  $dim = $icoSizes[$i]
  $b = if ($dim -ge 256) { 0 } else { $dim }
  $bw.Write([byte]$b); $bw.Write([byte]$b); $bw.Write([byte]0); $bw.Write([byte]0)
  $bw.Write([uint16]1); $bw.Write([uint16]32)
  $bw.Write([uint32]$bytes.Length); $bw.Write([uint32]$offset)
  $offset += $bytes.Length
}
for ($i = 0; $i -lt $pngs.Count; $i++) { $bw.Write([System.IO.File]::ReadAllBytes($pngs[$i])) }
$bw.Flush(); $bw.Close(); $fs.Close()
"airtouch.ico  {0} 个尺寸, {1} B" -f $pngs.Count, (Get-Item $icoPath).Length
echo '--- 输出清单 ---'
Get-ChildItem (Join-Path $res 'mipmap-*') -File | ForEach-Object { "  " + $_.FullName.Replace("$root\", '') + "  " + $_.Length + " B" }
