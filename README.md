<div align="center">
  <img src="docs/logo.png" width="148" alt="CarPlay OS">
  <h1>CarPlay OS</h1>
  <p><a href="#türkçe">🇹🇷 Türkçe</a> · <a href="#english">🇬🇧 English</a></p>
  <p>ETS2 kabinindeki WestPlay ekranını Android tabletinden kontrol et.<br>
  Control the WestPlay dashboard in Euro Truck Simulator 2 from your Android tablet.</p>
  <p><strong>Windows 2.4.0 Beta · Android 2.4.0</strong> · Windows x64 · Android 8+ · Wi-Fi / USB</p>
  <p><a href="https://github.com/zorbeyq0-del/CarPlay-OS/releases/tag/v2.4.0-beta">İndir / Download</a> · <a href="https://github.com/enes-less/WestPlay">WestPlay by enes-less</a></p>
</div>

## Türkçe

**CarPlay OS’un çalışması için bilgisayarında [enes-less tarafından geliştirilen WestPlay](https://github.com/enes-less/WestPlay) kurulu ve açık olmalı.** WestPlay pakete dahil değildir.

Kabin arayüzünü ve oyun içi haritayı WestPlay sağlar. CarPlay OS bu ekranı Android tabletine aktarır ve dokunuşlarını WestPlay’e iletir. Haritayı iki parmakla yakınlaştırabilir, müziği tabletin ses tuşlarıyla kontrol edebilir ve araç göstergelerine geçebilirsin.

CarPlay OS bağımsız bir topluluk projesidir. Apple veya WestPlay ekibiyle resmî bağlantısı yoktur.

![CarPlay OS 2.2 Beta Windows paneli](docs/panel.png)

### Kurulum

1. [CarPlay-OS-2.4.0-Beta.zip](https://github.com/zorbeyq0-del/CarPlay-OS/releases/download/v2.4.0-beta/CarPlay-OS-2.4.0-Beta.zip) paketinin tamamını bilgisayarında yeni bir klasöre çıkar.
2. WestPlay ve ETS2'yi aç. Kabindeki ekranın çalıştığından emin ol. Geliştirmede WestPlay 3.1.0 kullanıldı.
3. Eski köprüyü kapat. PC'de `CarPlayOS.exe` dosyasını açıp **Köprüyü başlat** düğmesine bas. `carplay-os-bridge.exe` aynı klasörde kalmalı. Yol bilgisayarı için PC köprüsünü ve APK dosyasını birlikte güncelle.
4. Tabletine paketteki `CarPlayOS.apk` dosyasını kur ve aynı ev ağında **CarPlay OS** uygulamasını aç. Otomatik bağlantı kurulamazsa **IP ile bağlan** üzerinden paneldeki PC adresini gir.

Windows panelinde **Kaynak FPS** WestPlay'in kare sayacını, **Kodlanan FPS** ise köprünün işlediği kareleri gösterir. Tabletin çizim hızını uygulamanın FPS göstergesinden izleyebilirsin. Ayar değişiklikleri çalışırken kaydedilirse köprü yeniden başlar. Pencereyi küçültünce aktarım sürer, kapatınca durur.

USB için Android Platform Tools ve USB hata ayıklama gerekir. PC'de `usb-baglan.bat` çalıştırıp tablette USB modunu seç.

> **Beta ağ erişimi**
>
> Köprü şifreleme veya PIN kullanmaz. Aynı ağdaki cihazlar ekranı görebilir ve kontrol edebilir. Yalnızca güvendiğin bir ağda kullan. TCP 8787 ve UDP 8786 portlarını internete açma. İşin bitince `durdur.bat` ile köprüyü kapat.

### Dokunmatik kontroller

| Hareket | İşlev |
| --- | --- |
| Sol kenardan sağa kaydır | Yol bilgisayarı · Özet, Yolculuk, Araç, Geçmiş |
| Gösterge ekranında sola kaydır | Kabin ekranına dön |
| Üç parmakla dokun | Hızlı ayarlar |
| İki parmağını aç veya kapat | Haritayı yakınlaştır veya uzaklaştır |
| Ses tuşuna uzun bas | Ayarlardan etkinleştirildiğinde şarkı değiştir |

### Yol bilgisayarı

![Emülatörde örnek sefer](docs/trip.png)

Sol kenardan sağa kaydırarak aç, sola kaydırarak kapat. Üç parmakla hızlı ayarlara ulaşabilirsin.
Yük, rota şehirleri, parça aşınması, mola ve teslimat bilgileri için PC’de [SCS SDK Plugin v12](https://github.com/truckermudgeon/scs-sdk-plugin) gerekir. Eklenti pakete dahil değildir. Temel veriler modunda yalnızca WestPlay'in verdiği bilgiler görünür.
İlerleme ve varış tahminidir. Tır görseli temsilidir. Grafik, oyun tarafından bildirilen ortalama tüketimi iki saniye aralıklarla örnekler.
Bağlıyken alınan son 50 teslimat bu tablette tutulur. Özet sekmesinde teslimat sonucu 15 saniye görüntülenir.

### Görüntü ve telemetri

- Varsayılan aktarım adaptif JPEG'dir. Keskinleştirme ve gece parlaklığı hızlı ayarlardan yönetilir. Görüntünün ayrıntı düzeyini WestPlay'in paylaştığı kaynak belirler.
- İsteğe bağlı H.264 aktarımı 1280×720 kaynak, tek tablet, NVIDIA NVENC ve bilgisayarda PATH üzerinden erişilebilen FFmpeg gerektirir.
- Bazı araçlarda devir, yakıt ve menzil için [SCS SDK Plugin](https://github.com/truckermudgeon/scs-sdk-plugin) v12 gerekir. Köprü desteklenen telemetri alanlarını salt okunur kullanır.
- **Hakkında → PC’den güncelleme denetle** düğmesi köprünün yanındaki `CarPlayOS.apk` dosyasını kontrol eder. Yeni sürüm indirdiğinde PC'deki dosyaları da güncelle.

### Kaynaktan derleme

Windows'ta Rust MSVC ve Visual Studio C++ araçlarıyla depo kökünden çalıştır.

```powershell
cargo build --manifest-path pc-bridge/Cargo.toml --release --locked
Copy-Item pc-bridge/target/release/carplay-os-bridge.exe .
./desktop/build.ps1
./android/build-apk.ps1
```

Android betiği JDK 17+, Android SDK Build Tools 36.0.0 ve android-37.0 platformunu kullanır. Yerel SDK yollarını gerekirse betikte düzenle. İlk derlemede yerel bir geliştirme anahtarı oluşturulur. Başka bir imzayla kurulu bir APK bu anahtarla güncellenemez.

### Katkılar ve lisans

Bağlantı animasyonundaki WestPlay logosu, WestPlay 2.4.1 projesinin `ui/public/westplay.png` dosyasından alınmıştır. [WestPlay lisansı](desktop/WestPlay-LICENSE.txt).

Kabin arayüzü ve oyun entegrasyonu [enes-less/WestPlay](https://github.com/enes-less/WestPlay) projesine aittir. PC köprüsündeki bellek düzeni ve imleç hesapları WestPlay 2.4.1 kaynaklarından uyarlanmıştır. WestPlay ve bu koddan türetilen köprü [GPL-3.0-or-later](LICENSE) kapsamındadır. Bağımlılıkların lisansları dağıtım paketindeki `Lisanslar` klasöründedir.

Sorun bildirirken tablet modelini, Android ve WestPlay sürümlerini, bağlantı türünü ve kullandığın görüntü modunu ekle.

---

## English

**Install and run [WestPlay by enes-less](https://github.com/enes-less/WestPlay) on your PC before you start.** WestPlay is distributed separately.

WestPlay provides the in-cab interface and the in-game map. CarPlay OS streams that screen to your Android tablet and sends touch input back to WestPlay. Pinch to zoom, control music with the tablet’s volume buttons, or switch to the trip computer.

CarPlay OS is an independent community project with no official affiliation with Apple or the WestPlay team.

![CarPlay OS 2.2 Beta Windows panel](docs/panel.png)

### Setup

1. Download [CarPlay-OS-2.4.0-Beta.zip](https://github.com/zorbeyq0-del/CarPlay-OS/releases/download/v2.4.0-beta/CarPlay-OS-2.4.0-Beta.zip) and extract the entire archive into a new folder on your PC.
2. Start WestPlay and ETS2. Check that the in-cab display works. Development used WestPlay 3.1.0.
3. Stop any previous bridge. Open `CarPlayOS.exe` and click **Köprüyü başlat** (Start bridge). Keep `carplay-os-bridge.exe` in the same folder. For the trip computer, update the PC bridge and Android app together.
4. Install `CarPlayOS.apk` from the package on your tablet. Connect both devices to the same local network and open CarPlay OS. If **Otomatik bul** (Auto-detect) fails, choose **IP ile bağlan** (Connect by IP) and enter the address shown in the Windows panel.

On Windows, **Kaynak FPS** shows the WestPlay source frame rate. **Kodlanan FPS** shows how many frames the bridge processes per second. Use the tablet’s FPS indicator to check its display rate. Saving changes while streaming restarts the bridge. Minimizing the window keeps the stream running. Closing it stops the stream.

For USB, install Android SDK Platform Tools and enable USB debugging on the tablet. Run `usb-baglan.bat` on the PC and choose **USB modu** (USB mode) on the tablet.

> **Network access in this beta**
>
> The bridge uses no encryption or PIN. Other devices on the same network can view and control the screen. Use a trusted network only. Keep TCP 8787 and UDP 8786 closed to the internet. Run `durdur.bat` to stop the bridge when you finish.

### Touch controls

| Gesture | Action |
| --- | --- |
| Swipe right from the left edge | Open the trip computer with Summary, Trip, Vehicle and History tabs |
| Swipe left on the trip computer | Return to the in-cab screen |
| Tap with three fingers | Open quick settings |
| Pinch or spread two fingers | Zoom out or in on the map |
| Hold a volume button | Change tracks when enabled in settings |

### Trip computer

![Sample trip on the Android emulator](docs/trip.png)

Swipe right from the left edge to open the trip computer. Swipe left to close it. Tap with three fingers for quick settings.

For cargo, route cities, component wear, rest breaks and delivery details, install [SCS SDK Plugin v12](https://github.com/truckermudgeon/scs-sdk-plugin) on the PC. The plugin is distributed separately. Basic mode displays only the data WestPlay provides.

Progress and arrival times are estimates. The truck illustration is representative. The graph samples the game’s reported average fuel consumption every two seconds.

The tablet stores the last 50 deliveries received while connected. The Summary tab shows each delivery result for 15 seconds.

### Video and telemetry

- Adaptive JPEG is the default. Quick settings include sharpening and night brightness. The source image shared by WestPlay determines how much detail is available.
- Optional H.264 streaming requires a 1280×720 source, one tablet, NVIDIA NVENC and FFmpeg available on the PC’s PATH.
- Some vehicles require [SCS SDK Plugin v12](https://github.com/truckermudgeon/scs-sdk-plugin) for RPM, fuel level and range. The bridge reads supported telemetry fields without modifying them.
- **Hakkında → PC’den güncelleme denetle** (About → Check for updates from PC) checks the `CarPlayOS.apk` file next to the bridge executable. Update the files on the PC when you download a new release.

### Build from source

On Windows, install the Rust MSVC toolchain and Visual Studio C++ build tools. Run these commands from the repository root.

```powershell
cargo build --manifest-path pc-bridge/Cargo.toml --release --locked
Copy-Item pc-bridge/target/release/carplay-os-bridge.exe .
./desktop/build.ps1
./android/build-apk.ps1
```

The Android script uses JDK 17+, Android SDK Build Tools 36.0.0 and the android-37.0 platform. Adjust the SDK paths in the script if needed. The first build creates a local development key. An APK signed with a different key cannot update an existing installation in place.

### Credits and license

The WestPlay logo in the connection animation comes from `ui/public/westplay.png` in WestPlay 2.4.1. See the [WestPlay license](desktop/WestPlay-LICENSE.txt).

[enes-less/WestPlay](https://github.com/enes-less/WestPlay) provides the in-cab interface and game integration. The PC bridge adapts the memory layout and pointer calculations from WestPlay 2.4.1. WestPlay and the bridge derived from it are covered by [GPL-3.0-or-later](LICENSE). The release package includes dependency licenses in the `Lisanslar` folder.

When reporting an issue, include your tablet model, Android and WestPlay versions, connection type and video mode.
