# Renders the Google Play store graphics from the launcher icon's shapes
# (app/src/main/res/drawable/ic_launcher_foreground.xml) into play-store/:
#   icon-512.png             512 x 512, the Play Store app icon
#   feature-graphic.png      1024 x 500, the banner at the top of the store listing
# Run from anywhere:  powershell -ExecutionPolicy Bypass -File scripts\make-store-graphics.ps1
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$root = Split-Path -Parent $PSScriptRoot
$out = Join-Path $root 'play-store'
New-Item -ItemType Directory -Force $out | Out-Null

$green = [Drawing.Color]::FromArgb(255, 0x2E, 0x7D, 0x32)   # icon_background
$pale = [Drawing.Color]::FromArgb(255, 0xC8, 0xE6, 0xC9)    # the block
$white = [Drawing.Color]::White

# The launcher artwork on its 108 x 108 canvas, drawn at scale $s with its origin at ($ox, $oy).
function Draw-Artwork([Drawing.Graphics]$g, [single]$s, [single]$ox, [single]$oy) {
    $w = New-Object Drawing.SolidBrush $white
    $p = New-Object Drawing.SolidBrush $pale
    function Get-Rect([single]$x, [single]$y, [single]$rw, [single]$rh) {
        New-Object Drawing.RectangleF ($ox + $x * $s), ($oy + $y * $s), ($rw * $s), ($rh * $s)
    }
    function Get-Pt([single]$x, [single]$y) { New-Object Drawing.PointF ($ox + $x * $s), ($oy + $y * $s) }

    # Deck, both pillars and the arch between them (M40,52 h28 v3 c0,0 -5,9 -14,9 c-9,0 -14,-9 -14,-9 z)
    # as one outline, so no anti-aliased seams show where the shapes meet.
    $bridge = New-Object Drawing.Drawing2D.GraphicsPath
    $bridge.AddLines([Drawing.PointF[]]@(
        (Get-Pt 26 44), (Get-Pt 82 44), (Get-Pt 82 52), (Get-Pt 78 52), (Get-Pt 78 76), (Get-Pt 68 76), (Get-Pt 68 55)))
    $bridge.AddBezier((Get-Pt 68 55), (Get-Pt 68 55), (Get-Pt 63 64), (Get-Pt 54 64))
    $bridge.AddBezier((Get-Pt 54 64), (Get-Pt 45 64), (Get-Pt 40 55), (Get-Pt 40 55))
    $bridge.AddLines([Drawing.PointF[]]@(
        (Get-Pt 40 55), (Get-Pt 40 76), (Get-Pt 30 76), (Get-Pt 30 52), (Get-Pt 26 52)))
    $bridge.CloseFigure()
    $g.FillPath($w, $bridge)
    $g.FillRectangle($p, (Get-Rect 46 28 16 16))   # the block
}

function New-Canvas([int]$w, [int]$h, [Drawing.Imaging.PixelFormat]$format = [Drawing.Imaging.PixelFormat]::Format32bppArgb) {
    $bmp = New-Object Drawing.Bitmap $w, $h, $format
    $g = [Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::HighQuality
    $g.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $g.TextRenderingHint = [Drawing.Text.TextRenderingHint]::AntiAliasGridFit
    $g.Clear($green)
    return $bmp, $g
}

# --- 512 x 512 icon: the adaptive icon's full 108-unit canvas, square. Play rounds the corners. ---
$bmp, $g = New-Canvas 512 512
Draw-Artwork $g (512 / 108) 0 0
$g.Dispose()
$bmp.Save((Join-Path $out 'icon-512.png'), [Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()

# --- 1024 x 500 feature graphic: artwork on the left, name and tagline on the right. ---
# Play wants the feature graphic as JPEG or 24-bit PNG (no alpha channel).
$bmp, $g = New-Canvas 1024 500 ([Drawing.Imaging.PixelFormat]::Format24bppRgb)
# A slightly darker band behind the artwork.
$band = New-Object Drawing.SolidBrush ([Drawing.Color]::FromArgb(255, 0x25, 0x6B, 0x29))
$g.FillEllipse($band, 60, 60, 380, 380)
# The artwork spans x 26..82 and y 28..76; centre it on the band (250, 250).
$s = 4.4
Draw-Artwork $g $s (250 - 54 * $s) (250 - 52 * $s)

$textLeft = 480
$textWidth = 1024 - $textLeft - 56
$family = New-Object Drawing.FontFamily 'Segoe UI Semibold'
$size = 96
do {
    $title = New-Object Drawing.Font $family, $size, ([Drawing.FontStyle]::Regular), ([Drawing.GraphicsUnit]::Pixel)
    $titleSize = $g.MeasureString('Block Bridge', $title)
    $size -= 2
} while ($titleSize.Width -gt $textWidth)
$tagFont = New-Object Drawing.Font 'Segoe UI', 32, ([Drawing.FontStyle]::Regular), ([Drawing.GraphicsUnit]::Pixel)
# Line breaks set by hand so "Wi-Fi" never splits at its hyphen.
$tagline = "Your Bedrock server in the`nconsole Worlds list, over Wi-Fi"
$noWrap = New-Object Drawing.StringFormat ([Drawing.StringFormatFlags]::NoWrap)
$tagSize = $g.MeasureString($tagline, $tagFont, (New-Object Drawing.PointF 0, 0), $noWrap)
if ($tagSize.Width -gt $textWidth) { throw "Tagline is $($tagSize.Width) px wide; only $textWidth px fit" }

$gap = 14
$top = (500 - ($titleSize.Height + $gap + $tagSize.Height)) / 2
$g.DrawString('Block Bridge', $title, (New-Object Drawing.SolidBrush $white), ($textLeft - 6), $top)
$g.DrawString($tagline, $tagFont, (New-Object Drawing.SolidBrush $pale),
    (New-Object Drawing.PointF $textLeft, ($top + $titleSize.Height + $gap)), $noWrap)
$g.Dispose()
$bmp.Save((Join-Path $out 'feature-graphic.png'), [Drawing.Imaging.ImageFormat]::Png)
$bmp.Dispose()

Get-ChildItem $out -Filter *.png | ForEach-Object { '{0}  {1:N0} bytes' -f $_.FullName, $_.Length }
