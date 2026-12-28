$ErrorActionPreference='Stop'
Add-Type -AssemblyName PresentationFramework
$canvas=@'
<Grid xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" Width="256" Height="256">
 <Grid.Clip><RectangleGeometry Rect="0,0,256,256" RadiusX="58" RadiusY="58"/></Grid.Clip>
 <Grid.Background>
  <LinearGradientBrush StartPoint=".23,0" EndPoint=".72,1">
   <GradientStop Color="#79F974"/><GradientStop Color="#22D962" Offset=".42"/><GradientStop Color="#00B969" Offset=".78"/><GradientStop Color="#00A879" Offset="1"/>
  </LinearGradientBrush>
 </Grid.Background>
 <Path Data="M0 0 H256 V60 Q205 152 0 145Z">
  <Path.Fill><LinearGradientBrush StartPoint="0,0" EndPoint=".45,1"><GradientStop Color="#45FFFFFF"/><GradientStop Color="#09FFFFFF" Offset="1"/></LinearGradientBrush></Path.Fill>
 </Path>
 <Border Name="Rim" CornerRadius="58" BorderThickness="3" BorderBrush="#3CFFFFFF"/>
 <Canvas Name="Mark" RenderTransformOrigin=".5,.5">
  <Canvas.Effect><DropShadowEffect Color="#00754D" Direction="270" ShadowDepth="4" BlurRadius="7" Opacity=".24"/></Canvas.Effect>
  <Path Data="M188 72 A82 82 0 1 0 188 184" Stroke="White" StrokeThickness="23" StrokeStartLineCap="Round" StrokeEndLineCap="Round"/>
  <Path Data="M104 88 Q101 78 111 82 L204 122 Q217 128 204 134 L111 174 Q101 178 104 168 L118 128Z" Fill="White"/>
 </Canvas>
</Grid>
'@
$art=[Windows.Markup.XamlReader]::Parse($canvas)
function Export-CarPlayMark([string]$file,[int]$size){
 $art.Measure([Windows.Size]::new(256,256))
 $art.Arrange([Windows.Rect]::new(0,0,256,256))
 $art.UpdateLayout()
 $bmp=[Windows.Media.Imaging.RenderTargetBitmap]::new($size,$size,96*$size/256,96*$size/256,[Windows.Media.PixelFormats]::Pbgra32)
 $bmp.Render($art)
 $enc=[Windows.Media.Imaging.PngBitmapEncoder]::new()
 $enc.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bmp))
 $stream=[IO.File]::Create((Join-Path $PSScriptRoot $file))
 try{$enc.Save($stream)}finally{$stream.Dispose()}
}
Export-CarPlayMark 'logo.png' 1024
Export-CarPlayMark '../android/res/drawable-nodpi/carplay_logo.png' 256
$art.Clip=$null
$art.FindName("Rim").Visibility='Collapsed'
$art.FindName("Mark").RenderTransform=[Windows.Media.ScaleTransform]::new(.78,.78)
Export-CarPlayMark '../android/res/drawable-nodpi/carplay_adaptive.png' 432
