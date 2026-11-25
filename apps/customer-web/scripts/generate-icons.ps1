# Regenerates public/icons/*.png: the QuickDish "Q" mark (mango tile, bottle-green Q) on bottle green.
# Provenance: drawn by this script with System.Drawing and Familjen Grotesk Bold (src/app/fonts, SIL OFL).
# No third-party artwork is used. Run from apps/customer-web: pwsh scripts/generate-icons.ps1
Add-Type -AssemblyName System.Drawing

$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $root "public/icons"
New-Item -ItemType Directory -Force $out | Out-Null

$fonts = New-Object System.Drawing.Text.PrivateFontCollection
$fonts.AddFontFile((Join-Path $root "src/app/fonts/familjen-700.ttf"))
$family = $fonts.Families[0]

$green = [System.Drawing.ColorTranslator]::FromHtml("#0d4b3a")
$mango = [System.Drawing.ColorTranslator]::FromHtml("#f7c948")

function New-RoundedPath([single]$x, [single]$y, [single]$w, [single]$h, [single]$r) {
  $path = New-Object System.Drawing.Drawing2D.GraphicsPath
  $d = $r * 2
  $path.AddArc($x, $y, $d, $d, 180, 90)
  $path.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
  $path.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
  $path.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
  $path.CloseFigure()
  return $path
}

function Write-Icon([string]$name, [int]$size, [bool]$fullBleed, [single]$tileRatio) {
  $bitmap = New-Object System.Drawing.Bitmap $size, $size
  $g = [System.Drawing.Graphics]::FromImage($bitmap)
  $g.SmoothingMode = "AntiAlias"
  $g.TextRenderingHint = "AntiAliasGridFit"
  $g.Clear([System.Drawing.Color]::Transparent)
  if ($fullBleed) { $g.Clear($green) } else { $g.FillPath((New-Object System.Drawing.SolidBrush $green), (New-RoundedPath 0 0 $size $size ($size * 0.22))) }
  $tile = $size * $tileRatio
  $offset = ($size - $tile) / 2
  $tilePath = New-RoundedPath $offset $offset $tile $tile ($tile * 0.24)
  $g.FillPath((New-Object System.Drawing.SolidBrush $mango), $tilePath)
  $font = New-Object System.Drawing.Font $family, ($tile * 0.62), ([System.Drawing.FontStyle]::Regular), ([System.Drawing.GraphicsUnit]::Pixel)
  $format = New-Object System.Drawing.StringFormat
  $format.Alignment = "Center"
  $format.LineAlignment = "Center"
  $box = New-Object System.Drawing.RectangleF $offset, ($offset + $tile * 0.02), $tile, $tile
  $g.DrawString("Q", $font, (New-Object System.Drawing.SolidBrush $green), $box, $format)
  $g.Dispose()
  $bitmap.Save((Join-Path $out $name), [System.Drawing.Imaging.ImageFormat]::Png)
  $bitmap.Dispose()
}

Write-Icon "icon-192.png" 192 $false 0.52
Write-Icon "icon-512.png" 512 $false 0.52
Write-Icon "icon-maskable-512.png" 512 $true 0.42
Write-Icon "apple-touch-icon.png" 180 $true 0.52
