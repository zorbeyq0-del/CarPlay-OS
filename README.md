<div align="center">
  <img src="docs/logo.png" width="148" alt="CarPlay OS logosu">
  <h1>CarPlay OS</h1>
  <p>ETS2 kabinindeki WestPlay ekranını Android tabletinden kontrol et.</p>
  <p><strong>Requires <a href="https://github.com/enes-less/WestPlay">WestPlay</a> by <a href="https://github.com/enes-less">enes-less</a> on your PC.</strong></p>
  <p><strong>Windows 2.3 Beta · Android 2.3</strong> · Windows x64 · Android 8+ · Wi-Fi / USB</p>
</div>

**CarPlay OS’un çalışması için bilgisayarında [enes-less tarafından geliştirilen WestPlay](https://github.com/enes-less/WestPlay) kurulu ve açık olmalı.** WestPlay pakete dahil değildir.

Kabin arayüzünü ve oyun içi haritayı WestPlay sağlar. CarPlay OS bu ekranı Android tabletine aktarır ve dokunuşlarını WestPlay’e iletir. Haritayı iki parmakla yakınlaştırabilir, müziği tabletin ses tuşlarıyla kontrol edebilir ve araç göstergelerine geçebilirsin.

CarPlay OS bağımsız bir topluluk projesidir. Apple veya WestPlay ekibiyle resmî bağlantısı yoktur.

![CarPlay OS 2.2 Beta Windows paneli](docs/panel.png)

## Kurulum

1. [CarPlay-OS-2.3-Beta.zip](https://github.com/zorbeyq0-del/CarPlay-OS/releases/download/v2.3.0-beta/CarPlay-OS-2.3-Beta.zip) paketinin tamamını bilgisayarında yeni bir klasöre çıkar.
2. WestPlay ve ETS2'yi aç. Kabindeki ekranın çalıştığından emin ol. Geliştirmede WestPlay 3.1.0 kullanıldı.
3. Eski köprüyü kapat. PC'de `CarPlayOS.exe` dosyasını açıp **Köprüyü başlat** düğmesine bas. `carplay-os-bridge.exe` aynı klasörde kalmalı. Yol bilgisayarı için PC köprüsünü ve APK dosyasını birlikte güncelle.
4. Tabletine [CarPlayOS.apk](https://github.com/zorbeyq0-del/CarPlay-OS/releases/download/v2.3.0-beta/CarPlayOS.apk) dosyasını kur ve aynı ev ağında **CarPlay OS** uygulamasını aç. Otomatik bağlantı kurulamazsa **IP / USB Ayarla** üzerinden paneldeki PC adresini gir.

Windows panelinde **Kaynak FPS** WestPlay'in kare sayacını, **Kodlanan FPS** ise köprünün işlediği kareleri gösterir. Tabletin çizim hızını uygulamanın FPS göstergesinden izleyebilirsin. Ayar değişiklikleri çalışırken kaydedilirse köprü yeniden başlar. Pencereyi küçültünce aktarım sürer, kapatınca durur.

USB için Android Platform Tools ve USB hata ayıklama gerekir. PC'de `usb-baglan.bat` çalıştırıp tablette USB modunu seç.

> **Beta ağ erişimi**  
> Köprü şifreleme veya PIN kullanmaz. Aynı ağdaki cihazlar ekranı görebilir ve kontrol edebilir. Yalnızca güvendiğin bir ağda kullan. TCP 8787 ve UDP 8786 portlarını internete açma. İşin bitince `durdur.bat` ile köprüyü kapat.

## Dokunmatik kontroller

| Hareket | İşlev |
| --- | --- |
| Sol kenardan sağa kaydır | Yol bilgisayarı · Özet, Yolculuk, Araç, Geçmiş |
| Gösterge ekranında sola kaydır | Kabin ekranına dön |
| Üç parmakla dokun | Hızlı ayarlar |
| İki parmağını aç veya kapat | Haritayı yakınlaştır veya uzaklaştır |
| Ses tuşuna uzun bas | Ayarlardan etkinleştirildiğinde şarkı değiştir |

## Yol bilgisayarı

![Emülatörde örnek sefer](docs/trip.png)

Sol kenardan sağa kaydırarak aç, sola kaydırarak kapat. Üç parmakla hızlı ayarlara ulaşabilirsin.
Yük, rota şehirleri, parça aşınması, mola ve teslimat bilgileri için PC’de [SCS SDK Plugin v12](https://github.com/truckermudgeon/scs-sdk-plugin) gerekir. Eklenti pakete dahil değildir. Temel veriler modunda yalnızca WestPlay'in verdiği bilgiler görünür.
İlerleme ve varış tahminidir. Tır görseli temsilidir. Grafik, oyun tarafından bildirilen ortalama tüketimi iki saniye aralıklarla örnekler.
Bağlıyken alınan son 50 teslimat bu tablette tutulur. Özet sekmesinde teslimat sonucu 15 saniye görüntülenir.

## Görüntü ve telemetri

- Varsayılan aktarım adaptif JPEG'dir. Keskinleştirme ve gece parlaklığı hızlı ayarlardan yönetilir. Görüntünün ayrıntı düzeyini WestPlay'in paylaştığı kaynak belirler.
- İsteğe bağlı H.264 aktarımı 1280×720 kaynak, tek tablet, NVIDIA NVENC ve bilgisayarda PATH üzerinden erişilebilen FFmpeg gerektirir.
- Bazı araçlarda devir, yakıt ve menzil için [SCS SDK Plugin](https://github.com/truckermudgeon/scs-sdk-plugin) v12 gerekir. Köprü desteklenen telemetri alanlarını salt okunur kullanır.
- **PC’den güncelleme denetle** düğmesi köprünün yanındaki `CarPlayOS.apk` dosyasını kontrol eder. Yeni sürüm indirdiğinde PC'deki dosyaları da güncelle.

## Kaynaktan derleme

Windows'ta Rust MSVC ve Visual Studio C++ araçlarıyla depo kökünden çalıştır.

```powershell
cargo build --manifest-path pc-bridge/Cargo.toml --release --locked
Copy-Item pc-bridge/target/release/carplay-os-bridge.exe .
./desktop/build.ps1
./android/build-apk.ps1
```

Android betiği JDK 17+, Android SDK Build Tools 36.0.0 ve android-37.0 platformunu kullanır. Yerel SDK yollarını gerekirse betikte düzenle. İlk derlemede yerel bir geliştirme anahtarı oluşturulur. Başka bir imzayla kurulu bir APK bu anahtarla güncellenemez.

## Katkılar ve lisans

Bağlantı animasyonundaki WestPlay logosu, WestPlay 2.4.1 projesinin `ui/public/westplay.png` dosyasından alınmıştır. [WestPlay lisansı](desktop/WestPlay-LICENSE.txt).

Kabin arayüzü ve oyun entegrasyonu [enes-less/WestPlay](https://github.com/enes-less/WestPlay) projesine aittir. PC köprüsündeki bellek düzeni ve imleç hesapları WestPlay 2.4.1 kaynaklarından uyarlanmıştır. WestPlay ve bu koddan türetilen köprü [GPL-3.0-or-later](LICENSE) kapsamındadır. Bağımlılıkların lisansları dağıtım paketindeki `Lisanslar` klasöründedir.

Sorun bildirirken tablet modelini, Android ve WestPlay sürümlerini, bağlantı türünü ve kullandığın görüntü modunu ekle.
