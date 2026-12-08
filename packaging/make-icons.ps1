# Значки настольной версии из значка Google Play.
#
# Пишет packaging\icon-source.png (для плиток MSIX), app\src\main\resources\icon.png
# (окно и область уведомлений) и app\icon.ico (exe и ярлыки).
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$root = Split-Path -Parent $PSScriptRoot
$source = Join-Path $root '_android_backup\app\src\main\ic_launcher-playstore.png'
$original = [System.Drawing.Image]::FromFile($source)

# Скруглённые углы с прозрачностью: квадрат на панели задач выглядит чужим.
function New-Rounded([int]$size) {
    $big = $size * 4
    $bmp = New-Object System.Drawing.Bitmap($big, $big, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = 'HighQualityBicubic'
    $g.SmoothingMode = 'AntiAlias'
    $d = [int]($big * 0.44)
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    $path.AddArc(0, 0, $d, $d, 180, 90)
    $path.AddArc($big - $d, 0, $d, $d, 270, 90)
    $path.AddArc($big - $d, $big - $d, $d, $d, 0, 90)
    $path.AddArc(0, $big - $d, $d, $d, 90, 90)
    $path.CloseFigure()
    $scaled = New-Object System.Drawing.Bitmap($script:original, $big, $big)
    $brush = New-Object System.Drawing.TextureBrush($scaled)
    $g.FillPath($brush, $path)
    $brush.Dispose(); $scaled.Dispose(); $g.Dispose()

    $small = New-Object System.Drawing.Bitmap($size, $size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($small)
    $g.InterpolationMode = 'HighQualityBicubic'
    $g.PixelOffsetMode = 'HighQuality'
    $g.DrawImage($bmp, 0, 0, $size, $size)
    $g.Dispose(); $bmp.Dispose()
    return $small
}

function Get-Png([System.Drawing.Bitmap]$bmp) {
    $stream = New-Object System.IO.MemoryStream
    $bmp.Save($stream, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    return , $stream.ToArray()
}

[IO.File]::WriteAllBytes((Join-Path $PSScriptRoot 'icon-source.png'), (Get-Png (New-Rounded 512)))
$resources = Join-Path $root 'app\src\main\resources'
[IO.File]::WriteAllBytes((Join-Path $resources 'icon.png'), (Get-Png (New-Rounded 256)))

# ICO с PNG внутри: заголовок, таблица записей и сами картинки подряд.
$sizes = 16, 20, 24, 32, 40, 48, 64, 128, 256
$images = foreach ($s in $sizes) { , (Get-Png (New-Rounded $s)) }
$out = New-Object System.IO.MemoryStream
$writer = New-Object System.IO.BinaryWriter($out)
$writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $side = [byte]($sizes[$i] % 256)
    $writer.Write($side); $writer.Write($side); $writer.Write([byte]0); $writer.Write([byte]0)
    $writer.Write([uint16]1); $writer.Write([uint16]32)
    $writer.Write([uint32]$images[$i].Length); $writer.Write([uint32]$offset)
    $offset += $images[$i].Length
}
foreach ($image in $images) { $writer.Write([byte[]]$image) }
$writer.Flush()
[IO.File]::WriteAllBytes((Join-Path $root 'app\icon.ico'), $out.ToArray())
$original.Dispose()
'OK'
