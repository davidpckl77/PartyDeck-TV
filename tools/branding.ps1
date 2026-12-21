# Regenerate the two Android launcher resources with Windows GDI+.
using namespace System.Drawing
using namespace System.Drawing.Drawing2D

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$output = Join-Path (Split-Path -Parent $PSScriptRoot) 'app\src\main\res\drawable-xhdpi'
New-Item -ItemType Directory -Force -Path $output | Out-Null

function New-RoundedPath([float]$X, [float]$Y, [float]$W, [float]$H, [float]$Radius) {
    $shape = [GraphicsPath]::new()
    $d = 2 * $Radius
    $shape.AddArc($X, $Y, $d, $d, 180, 90)
    $shape.AddArc($X + $W - $d, $Y, $d, $d, 270, 90)
    $shape.AddArc($X + $W - $d, $Y + $H - $d, $d, $d, 0, 90)
    $shape.AddArc($X, $Y + $H - $d, $d, $d, 90, 90)
    $shape.CloseFigure()
    return $shape
}

function Write-LauncherArt([string]$Name, [int]$Width, [int]$Height) {
    $banner = $Name -eq 'banner'
    $bitmap = [Bitmap]::new($Width, $Height)
    $g = [Graphics]::FromImage($bitmap)
    $g.SmoothingMode = [SmoothingMode]::AntiAlias
    $base = [LinearGradientBrush]::new(
        [Rectangle]::new(0, 0, $Width, $Height),
        [ColorTranslator]::FromHtml('#162340'), [ColorTranslator]::FromHtml('#352456'), [single]32)
    $base.InterpolationColors = [ColorBlend]@{
        Positions = [single[]]@(0, 0.46, 1)
        Colors = [Color[]]@($base.LinearColors[0], [ColorTranslator]::FromHtml('#0D1127'), $base.LinearColors[1])
    }
    $mint = [SolidBrush]::new([ColorTranslator]::FromHtml('#65F5C5'))
    try {
        if ($banner) {
            $g.FillRectangle($base, 0, 0, $Width, $Height)
            $centerY, $tallest, $step, $barWidth = 59, 62, 14, 9
        } else {
            $tile = New-RoundedPath 0 0 $Width $Height 40
            $g.FillPath($base, $tile)
            $tile.Dispose()
            $centerY, $tallest, $step, $barWidth = 96, 122, 26, 17
        }

        $ratios = @(0.34, 0.72, 1.0, 0.58, 0.38)
        for ($i = 0; $i -lt $ratios.Length; $i++) {
            $h = $ratios[$i] * $tallest
            $x = $Width / 2 + ($i - 2) * $step - $barWidth / 2
            $pill = New-RoundedPath $x ($centerY - $h / 2) $barWidth $h ($barWidth / 2)
            $g.FillPath($mint, $pill)
            $pill.Dispose()
        }

        if ($banner) {
            $font = [FontFamily]::new('Segoe UI')
            $type = [GraphicsPath]::new()
            $type.AddString('PartyDeck', $font, [int][FontStyle]::Bold, 42,
                [PointF]::Empty, [StringFormat]::GenericTypographic)
            $bounds = $type.GetBounds()
            $g.TranslateTransform(($Width / 2 - $bounds.Width / 2 - $bounds.X), (109 - $bounds.Y))
            $g.FillPath([Brushes]::White, $type)
            $type.Dispose()
            $font.Dispose()
        }
        $bitmap.Save((Join-Path $output "$Name.png"), [Imaging.ImageFormat]::Png)
    } finally {
        $mint.Dispose()
        $base.Dispose()
        $g.Dispose()
        $bitmap.Dispose()
    }
}

Write-LauncherArt banner 320 180
Write-LauncherArt icon 192 192
