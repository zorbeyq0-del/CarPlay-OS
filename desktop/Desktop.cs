using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using Path = System.IO.Path;

[assembly: AssemblyTitle("CarPlay OS")]
[assembly: AssemblyProduct("CarPlay OS")]
[assembly: AssemblyVersion("2.4.0.0")]

class Desktop {
    readonly Window win;
    readonly string folder = AppDomain.CurrentDomain.BaseDirectory;
    readonly string settings = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"CarPlayOS","display.txt");
    readonly Queue<string> history = new Queue<string>();
    Process child;
    string ip, error;
    bool closing, stopping, restart, ready;
    int fps=45, quality=92, clients;
    readonly Brush pale = new SolidColorBrush(Color.FromRgb(100,116,139));
    readonly Brush green = new SolidColorBrush(Color.FromRgb(0,115,89));
    readonly Brush amber = new SolidColorBrush(Color.FromRgb(161,80,6));
    enum Stage { Route, West, Tablet, Truck }
    Stage shown, target;
    bool gameConnected,checkVisible;
    readonly DispatcherTimer holdLogo = new DispatcherTimer { Interval=TimeSpan.FromMilliseconds(800) };

    static void Reveal(FrameworkElement art,bool visible){
        bool animate=SystemParameters.ClientAreaAnimation;
        double end=visible?1:0;
        var fade=new DoubleAnimation(art.Opacity,end,TimeSpan.FromMilliseconds(visible?300:165));
        art.Opacity=end;
        art.BeginAnimation(UIElement.OpacityProperty,animate?fade:null);
        if(!visible || !animate)return;
        var scale=new ScaleTransform();
        var slide=new TranslateTransform();
        var transforms=new TransformGroup();
        transforms.Children.Add(scale);
        transforms.Children.Add(slide);
        art.RenderTransformOrigin=new Point(.5,.5);
        art.RenderTransform=transforms;
        var pop=new DoubleAnimation(.74,1,TimeSpan.FromMilliseconds(470)){
            EasingFunction=new BackEase { Amplitude=.45,EasingMode=EasingMode.EaseOut }
        };
        scale.BeginAnimation(ScaleTransform.ScaleXProperty,pop);
        scale.BeginAnimation(ScaleTransform.ScaleYProperty,pop);
        slide.BeginAnimation(TranslateTransform.YProperty,new DoubleAnimation(17,0,TimeSpan.FromMilliseconds(350)){
            EasingFunction=new CubicEase { EasingMode=EasingMode.EaseOut }
        });
    }
    void Artwork(Stage next,bool connected=false){
        target=next;
        gameConnected=connected;
        if(next==Stage.Route)holdLogo.Stop();
        else if(holdLogo.IsEnabled)return;
        if(shown!=next){
            Reveal(Ui<FrameworkElement>(shown+"Art"),false);
            Reveal(Ui<FrameworkElement>(next+"Art"),true);
            shown=next;
            if(next==Stage.West && SystemParameters.ClientAreaAnimation)holdLogo.Start();
        }
        bool complete=next==Stage.Truck && connected;
        if(checkVisible!=complete){
            checkVisible=complete;
            Reveal(Ui<Grid>("GameCheck"),complete);
        }
    }

    [STAThread]
    static void Main() {
        bool first;
        using(var gate=new Mutex(true,@"Local\CarPlayOS.Desktop",out first)) {
            if(!first){MessageBox.Show("CarPlay OS zaten açık. Görev çubuğundan pencereye dön.","CarPlay OS");return;}
            try {
                var app=new Application();
                var panel=new Desktop();
                app.Run(panel.win);
            }catch(Exception e){MessageBox.Show(e.GetBaseException().Message,"CarPlay OS");}
        }
    }
    T Ui<T>(string id) where T:class { return (T)win.FindName(id); }
    Button Btn(string id){return Ui<Button>(id);}
    TextBlock Txt(string id){return Ui<TextBlock>(id);}
    Slider S(string id){return Ui<Slider>(id);}
    Desktop(){
        var assembly=Assembly.GetExecutingAssembly();
        using(var stream=assembly.GetManifestResourceStream("Main.xaml")) win=(Window)XamlReader.Load(stream);
        using(var stream=assembly.GetManifestResourceStream("westplay.png"))
            Ui<Image>("WestLogo").Source=BitmapFrame.Create(stream,BitmapCreateOptions.None,BitmapCacheOption.OnLoad);
        holdLogo.Tick+=(s,e)=>{holdLogo.Stop();Artwork(target,gameConnected);};
        using(var stream=assembly.GetManifestResourceStream("logo.png")){
            var logo=BitmapFrame.Create(stream,BitmapCreateOptions.None,BitmapCacheOption.OnLoad);
            Ui<Image>("Logo").Source=logo;win.Icon=logo;
        }
        using(var stream=assembly.GetManifestResourceStream("trip.png"))
            Ui<Image>("ScreenImage").Source=BitmapFrame.Create(stream,BitmapCreateOptions.None,BitmapCacheOption.OnLoad);
        for(int i=0;i<pages.Length;i++){
            int tab=i;
            Btn("Nav"+i).Click+=(s,e)=>Navigate(tab);
        }
        Navigate(0);
        var layout=Ui<Grid>("Layout");
        var aurora=Ui<Grid>("Aurora");
        double w=layout.Width,h=layout.Height;
        var area=SystemParameters.WorkArea;
        double initial=Math.Min(1,Math.Min((area.Width-16)/w,(area.Height-16)/h));
        win.Width=w*initial;
        win.Height=h*initial;
        win.SizeChanged+=(sender,e)=>{
            double scale=Math.Min(e.NewSize.Width/w,e.NewSize.Height/h);
            if(scale<=0)return;
            layout.Width=e.NewSize.Width/scale;
            layout.Height=e.NewSize.Height/scale;
            aurora.Clip=new RectangleGeometry(new Rect(0,0,layout.Width,layout.Height),32,32);
        };
        Ui<Grid>("Header").MouseLeftButtonDown+=(a,b)=>{if(b.ButtonState==MouseButtonState.Pressed)win.DragMove();};
        Btn("Quit").Click+=(a,b)=>win.Close();
        Btn("Min").Click+=(a,b)=>win.WindowState=WindowState.Minimized;
        win.Closing+=(a,b)=>{closing=true;Stop(false);};
        win.PreviewKeyDown+=(a,b)=>{if(b.Key==Key.Escape)Drawer(false);};
        Btn("Logs").Click+=(a,b)=>Drawer(selected!=3);
        Btn("Back").Click+=(a,b)=>Drawer(false);
        Btn("Toggle").Click+=(a,b)=>{if(child==null)Start();else Stop(false);};
        Btn("Reset").Click+=(a,b)=>{S("Fps").Value=45;S("Quality").Value=92;};
        Btn("Apply").Click+=(a,b)=>{if(Save() && child!=null)Stop(true);};
        Btn("Copy").Click+=(a,b)=>{
            if(ip==null)return;
            try{Clipboard.SetText(ip);Txt("Port").Text="IP kopyalandı";}
            catch{Txt("Port").Text="Kopyalanamadı";}
            var timer=new DispatcherTimer{Interval=TimeSpan.FromSeconds(2)};
            timer.Tick+=(s,e)=>{timer.Stop();Txt("Port").Text=ip==null?"":"Port 8787";};timer.Start();
        };
        Btn("Apk").Click+=(a,b)=>{
            string path=Path.Combine(folder,"CarPlayOS.apk");
            if(!File.Exists(path)){MessageBox.Show("CarPlayOS.apk dosyasını uygulamayla aynı klasöre koy.","CarPlay OS");return;}
            try{Process.Start("explorer.exe","/select,\""+path+"\"");}catch(Exception e){Log(e.Message);}
        };
        if(File.Exists(settings)){
            try{
                string[] parts=File.ReadAllLines(settings);
                int f=int.Parse(parts[0]),q=int.Parse(parts[1]);
                if(f>=5 && f<=60 && f%5==0 && q>=30 && q<=95){fps=f;quality=q;}
            }catch{Log("Ayarlar okunamadı. Varsayılan değerler etkin.");}
        }
        S("Fps").Value=fps;S("Quality").Value=quality;
        S("Fps").ValueChanged+=(a,b)=>Refresh();
        S("Quality").ValueChanged+=(a,b)=>Refresh();
        Clear();State("Başlamaya hazır","WestPlay'i açtıktan sonra köprüyü başlat.",pale);Refresh();
        Log("CarPlay OS 2.4.0 Beta • Köprü hazır.");
    }
    readonly string[] pages={"Connect","Display","Setup","Drawer","About"};
    readonly string[] colors={"#781AC6EE","#877989FF","#790CD2AC","#69FAA663","#7AB381FE"};
    readonly string[] captions={"","Yol bilgisayarı önizlemesi","Tablet ve bilgisayar aynı ağda olmalı.","Son 120 kayıt","CarPlay OS  •  2.4.0 Beta"};
    int selected=-1,previous;
    void Drawer(bool show){
        if(show)Navigate(3);else if(selected==3)Navigate(previous);
    }
    void Navigate(int index){
        if(index==selected)return;
        bool motion=SystemParameters.ClientAreaAnimation && selected>=0;
        if(index==3)previous=selected;
        selected=index;
        var move=(TranslateTransform)Ui<Border>("Selection").RenderTransform;
        double start=move.Y;
        move.Y=index*58;
        move.BeginAnimation(TranslateTransform.YProperty,motion?new DoubleAnimation(start,index*58,TimeSpan.FromMilliseconds(360)){
            EasingFunction=new CubicEase{EasingMode=EasingMode.EaseInOut}
        }:null);
        var tint=(GradientStop)win.FindName("Tint");
        Color from=tint.Color;
        Color to=(Color)ColorConverter.ConvertFromString(colors[index]);
        tint.Color=to;
        tint.BeginAnimation(GradientStop.ColorProperty,motion?new ColorAnimation(from,to,TimeSpan.FromMilliseconds(540)):null);
        for(int i=0;i<pages.Length;i++){
            var b=Btn("Nav"+i);
            b.FontWeight=i==index?FontWeights.SemiBold:FontWeights.Normal;
            b.Foreground=i==index?Brushes.RoyalBlue:Ui<Grid>("Layout").TryFindResource("Ink") as Brush;
            var page=Ui<FrameworkElement>(pages[i]);
            bool active=i==index;
            page.IsHitTestVisible=active;
            page.IsEnabled=active;
            if(!active && page.Visibility!=Visibility.Visible)continue;
            if(active)page.Visibility=Visibility.Visible;
            double opacity=active?1:0;
            var fade=new DoubleAnimation(active?0:page.Opacity,opacity,TimeSpan.FromMilliseconds(active?330:145)){
                BeginTime=TimeSpan.FromMilliseconds(active?155:0)
            };
            int slot=i;
            if(!active)fade.Completed+=(s,e)=>{if(selected!=slot)page.Visibility=Visibility.Collapsed;};
            page.Opacity=motion?0:opacity;
            page.BeginAnimation(UIElement.OpacityProperty,motion?fade:null);
            if(!motion && !active)page.Visibility=Visibility.Collapsed;
            if(active && motion){
                var blur=new System.Windows.Media.Effects.BlurEffect{Radius=9};
                var host=Ui<Grid>("Pages");
                host.Effect=blur;
                var focus=new DoubleAnimation(9,0,TimeSpan.FromMilliseconds(400)){BeginTime=TimeSpan.FromMilliseconds(130)};
                focus.Completed+=(s,e)=>{if(host.Effect==blur)host.Effect=null;};
                blur.BeginAnimation(System.Windows.Media.Effects.BlurEffect.RadiusProperty,focus);
                var lift=new TranslateTransform();
                page.RenderTransform=lift;
                lift.BeginAnimation(TranslateTransform.YProperty,new DoubleAnimation(14,0,TimeSpan.FromMilliseconds(460)){
                    EasingFunction=new CubicEase{EasingMode=EasingMode.EaseOut}
                });
            }
        }
        if(index==3)RenderLog();
        Txt("Caption").Text=captions[index];
        Ui<Viewbox>("LiveArt").Visibility=index==0 || index==3?Visibility.Visible:Visibility.Collapsed;
        Ui<Border>("ScreenArt").Visibility=index==1 || index==2?Visibility.Visible:Visibility.Collapsed;
        Ui<Image>("MarkArt").Visibility=index==4?Visibility.Visible:Visibility.Collapsed;
        if(motion)Reveal(Ui<Grid>("Preview"),true);
    }
    void Log(string text){
        if(history.Count>=120)history.Dequeue();
        history.Enqueue(DateTime.Now.ToString("HH:mm:ss")+"   "+text);
        if(Ui<Border>("Drawer").Visibility==Visibility.Visible)RenderLog();
    }
    void RenderLog(){
        var l=Ui<TextBox>("LogText");
        l.Text=string.Join(Environment.NewLine,history);
        l.ScrollToEnd();
    }
    void State(string title,string detail,Brush color){
        Txt("TitleText").Text=title;Txt("Hint").Text=detail;Ui<Ellipse>("Beacon").Fill=color;
    }
    void Badge(string id,string text,bool live){
        Txt(id).Text=text;Txt(id).Foreground=live?green:pale;
    }
    void Clear(){
        Artwork(Stage.Route);
        clients=0;ip=null;ready=false;
        Btn("Copy").Content="—";Btn("Copy").IsEnabled=false;Txt("Port").Text="";
        foreach(var id in new[]{"Wp","Game","Tablet"})Badge(id,"—",false);
        Txt("Source").Text=Txt("Encoded").Text="—";
    }
    void Refresh(){
        int f=(int)S("Fps").Value,q=(int)S("Quality").Value;
        Txt("FpsText").Text=f+" FPS";Txt("QualityText").Text=q+" / 95";
        bool running=child!=null, dirty=f!=fps || q!=quality;
        Txt("BridgeLabel").Text=stopping?"Durduruluyor…":running?"Çalışıyor":"Hazır";
        Btn("Apply").IsEnabled=dirty && !stopping;
        Btn("Apply").Content=running?"Kaydet ve yeniden başlat":"Ayarları kaydet";
        Txt("Advice").Text=running && dirty?"Yeni ayarlar uygulanırken tablet kısa süreliğine yeniden bağlanır.":"Daha yüksek değerler ağ kullanımını artırır. JPEG kalitesi H.264 modunu etkilemez.";
        Btn("Toggle").IsEnabled=!stopping;
        Btn("Toggle").Content=stopping?"Durduruluyor…":running?"Köprüyü durdur":"Köprüyü başlat";
    }
    bool Save(){
        try{
            Directory.CreateDirectory(Path.GetDirectoryName(settings));
            File.WriteAllLines(settings,new[]{((int)S("Fps").Value).ToString(),((int)S("Quality").Value).ToString()});
            fps=(int)S("Fps").Value;quality=(int)S("Quality").Value;
            Refresh();return true;
        }catch(Exception e){MessageBox.Show(e.Message,"Ayarlar kaydedilemedi");return false;}
    }
    void Start(){
        if(child!=null || closing)return;
        if(!Save())return;
        string path=Path.Combine(folder,"carplay-os-bridge.exe");
        if(!File.Exists(path)){State("Köprü bulunamadı","ZIP’i tüm dosyalarıyla birlikte bir klasöre çıkar.",amber);return;}
        Clear();error=null;
        var p=new Process();
        p.StartInfo=new ProcessStartInfo(path,"--desktop --fps "+fps+" --quality "+quality){
            WorkingDirectory=folder,UseShellExecute=false,CreateNoWindow=true,
            RedirectStandardOutput=true,RedirectStandardError=true,RedirectStandardInput=true,
            StandardOutputEncoding=Encoding.UTF8,StandardErrorEncoding=Encoding.UTF8
        };
        DataReceivedEventHandler input=(s,e)=>{
            if(e.Data!=null && !closing)win.Dispatcher.BeginInvoke(new Action(()=>{if(child==p)Line(e.Data);}));
        };
        p.OutputDataReceived+=input;p.ErrorDataReceived+=input;
        try {
            child=p;p.Start();
            p.BeginOutputReadLine();p.BeginErrorReadLine();
            ThreadPool.QueueUserWorkItem(delegate{
                p.WaitForExit();
                if(!closing)win.Dispatcher.BeginInvoke(DispatcherPriority.Background,new Action(()=>Ended(p)));
            });
            Artwork(Stage.West);
            State("Başlatılıyor…","WestPlay bağlantısı kuruluyor.",amber);
        }catch(Exception e){
            try{p.StandardInput.Close();}catch{}
            child=null;p.Dispose();Log(e.Message);State("Başlatılamadı",e.Message,amber);
        }
        Refresh();
    }
    void Stop(bool again){
        if(child==null)return;
        restart=again;stopping=true;Refresh();
        try{child.StandardInput.Close();}catch(InvalidOperationException){}catch(IOException){}
    }
    void Ended(Process p){
        if(p!=child)return;
        bool expected=stopping;
        p.Dispose();child=null;Clear();stopping=false;Refresh();
        if(restart){restart=false;Start();return;}
        if(expected)State("Köprü durduruldu","Tekrar bağlanmak için köprüyü başlat.",pale);
        else State("Köprü kapandı",error??"Ayrıntılar için Günlük bölümünü aç.",amber);
    }
    void Line(string line){
        if(line.StartsWith("@status ")){
            var t=line.Split(' ');
            int count,source,encoded;
            if(t.Length!=6 || (t[1]!="0" && t[1]!="1") || (t[2]!="0" && t[2]!="1")
                || !int.TryParse(t[3],out count) || count<0
                || !int.TryParse(t[4],out source) || source<0
                || !int.TryParse(t[5],out encoded) || encoded<0)return;
            clients=count;
            bool host=t[1]=="1",game=t[2]=="1";
            Artwork(!host?Stage.West:clients>0?Stage.Truck:Stage.Tablet,game);
            Badge("Wp",host?"Çalışıyor":"Bekleniyor",host);
            Badge("Game",game?"Bağlı":"Bekleniyor",game);
            Badge("Tablet",clients>0?clients+" bağlantı":"Bekleniyor",clients>0);
            Txt("Source").Text=host?t[4]:"—";Txt("Encoded").Text=host && clients>0?t[5]:"—";
            if(!host)State("WestPlay bekleniyor","PC’de WestPlay’i aç. Köprü otomatik bağlanacak.",amber);
            else if(clients==0)State("Tablet bekleniyor","Aynı ağdaki tablette CarPlay OS’u aç veya USB ile bağlan.",amber);
            else State("Tablet bağlı",game?"Kabin ekranını tabletinden kontrol edebilirsin.":"WestPlay bağlı. Araç verileri için oyunu aç.",green);
            return;
        }
        if(line.StartsWith("[Bekleniyor]")){
            Artwork(Stage.West);
            if(Txt("TitleText").Text=="WestPlay bekleniyor")return;
            State("WestPlay bekleniyor","PC’de WestPlay’i aç. Köprü otomatik bağlanacak.",amber);
            Badge("Wp","Bekleniyor",false);
        }
        if(line.StartsWith("[Durum]"))return;
        Log(line);
        if(line.StartsWith("[HATA]"))error=line.Contains("Port ")?"8787 portu kullanımda. Eski köprü açıksa kapatıp yeniden dene.":line.Substring(6);
        if(line.StartsWith("[Ağ] Bilgisayar IP")){
            var m=Regex.Match(line,@"\d+\.\d+\.\d+\.\d+");
            if(m.Success){ip=m.Value;Btn("Copy").Content=ip;Btn("Copy").IsEnabled=true;Txt("Port").Text="Port 8787";}
        }
        if(line.StartsWith("[Hazır]") && !ready){ready=true;State("Tablet bekleniyor","Tabletinde CarPlay OS’u aç.",amber);}
    }
}
