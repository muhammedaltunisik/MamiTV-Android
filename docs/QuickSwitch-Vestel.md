# QuickSwitch · Vestel 50UA9530 kabul kontrolü

## Sonraki derlemede kontrol edilecekler

- Debug sürümünde emülatör penceresine odaklanıp Q ile menüyü açın ve kapatın. F8 yalnızca tuşu Android'e ileten klavyelerde çalışır. İki uygulamayı da açtıktan sonra uzun basış son uygulamaya bir kez geçmeli. Tuşu bırakınca menü tekrar açılmamalı. Release sürümünde yalnız mavi tuş bu işlevi görür.
- Arama kutusuna odaklanın. Q yazılmalı ve panel açılmamalı. Klavyeyi kapatıp metin alanından çıkınca Q tekrar çalışmalı. Kontrol sırasında ADB ile arayüz ağacını okumak erişilebilirlik hizmetini geçici olarak durdurabildiği için görünür emülatör penceresinden kontrol edin.
- Aynı cihazda soğuk açılışta, menüyü on kez açıp kapattıktan sonra ve ayarlardan döndükten 60 saniye sonra `:quick_switch` PSS değerini kaydedin. Ana süreçle toplamı da kontrol edin. 20 MB altı hedefi ölçüm bekliyor.
- Ayarlarda seçilen uygulamalar ve süreler servis yeniden bağlandığında korunmalı. Ayarlar kapalıyken ayar bağlantısı açık kalmamalı.

**Durum — gerçek TV testi bekliyor.** QuickSwitch öncesi kaynak yedeği [v1.0.3](https://github.com/muhammedaltunisik/MamiTV-Android/tree/v1.0.3). Yeni sürüm etiketini bu kontrollerden sonra seçin. Eski deneme servisiyle görülen başarıları MamiTV sonucu olarak işaretlemeyin.

## İlk kurulum

1. Kullanıcının onayıyla doğru televizyona bağlanın. Test APK'sının paket adını ve imzasını kontrol edin. Aynı imza ile güncelleyin. Kayıtlı ayarları ve GitHub erişim anahtarını koruyun.
2. MamiTV içinde Canlı TV ayarları veya Gelişmiş → QuickSwitch ekranını açın. Bu yetki kumanda olaylarını uygulamalardan önce alır ve ön plandaki uygulama paketini belirlemek için pencere değişimlerini dinler. Ekran içeriği okuma yetkisi istenmez. Tuşlar ve uygulama geçmişi diske yazılmaz.
3. Sistem erişilebilirlik menüsünde MamiTV QuickSwitch'i etkinleştirin. Bu Vestel'in önceki raporunda hizmet listesi görünmüyordu. Menü boşsa güvenilen bir bilgisayardan ADB ile erişilebilirlik ayarını kontrol edin. Sistem izni uygulama içinden otomatik verilemez.

### ADB ile elle kurulum

Aşağıdakiler Windows PowerShell içindir. Yalnızca tek hedef bağlıyken ve rapordaki üretim paket adı doğrulandıysa kullanın. Debug paketi farklıysa bileşenin eğik çizgiden önceki kısmını güncelleyin. Birden çok cihaz bağlıysa her ADB çağrısında doğru seri numarasını belirtin.

```powershell
adb devices
adb shell pm path com.nuvio.tv
adb shell dumpsys package com.nuvio.tv | Select-String 'QuickSwitchService'
adb shell settings --user current get secure enabled_accessibility_services
adb shell settings --user current get secure accessibility_enabled
```

İki ayarın önceki değerini yerel olarak saklayın. Paket, kullanıcı veya bağlantı belirsizse durun. Hizmet kimliği `com.nuvio.tv/com.nuvio.tv.quick.QuickSwitchService`. Mevcut erişilebilirlik servislerini silmeyin. Değer `null` ise yalnızca bu kimliği kullanın. Liste varsa eksik olan kimliği iki nokta ile sonuna ekleyin. Aynı hizmetin kısa ve uzun adını iki kez yazmayın.

```powershell
# Yalnızca doğru hedef ve birleşik liste kontrol edildikten sonra çalıştırın.
$liste = Read-Host "Korunacak servislerle birlikte tam liste"
if ($liste -match '^[A-Za-z0-9_./:$]+$' -and ($liste.Split(':') -contains 'com.nuvio.tv/com.nuvio.tv.quick.QuickSwitchService')) {
    adb shell settings --user current put secure enabled_accessibility_services $liste
    if ($LASTEXITCODE -eq 0) {
        adb shell settings --user current put secure accessibility_enabled 1
    }
}
adb shell dumpsys accessibility | Select-String 'QuickSwitchService'
```

Uygulamada “QuickSwitch · Açık” durumunu ve YouTube üzerinde mavi tuşu ayrı ayrı doğrulayın. Bağlı olması tuş filtrelemenin kazanıldığını kanıtlamaz. Test sonunda gerekmiyorsa kablosuz hata ayıklamayı kapatın.

Günlük açma ve kapatma için QuickSwitch ekranında ilk satırda OK tuşuna basın. Kapalıyken sistem bağlantısı korunur. Mavi tuş ve pencere takibi durur, uygulama geçmişi temizlenir. Uygulama sırası ve süreler korunur. Android izinli servisi bellekte tutabilir.

Yalnızca sistem yetkisini geri almak için “Gelişmiş · Sistem iznini kaldır” işlemini onaylayın. Bu durumda tekrar ADB gerekebilir. Geri almada mevcut listeden yalnızca QuickSwitch'i çıkarın. Diğer servisler etkinken genel erişilebilirliği kapatmayın. Yeni servis eklenmediyse önceki değerleri doğrulayın. QuickSwitch içermeyen eski sürümü yüklemeden önce sistem iznini kaldırın.

## Gerçek TV kontrol listesi

Her satıra tarih, APK sürümü, geçti/kaldı, beklenen ve görülen sonucu yazın. Özel yayın adreslerini, anahtarları ve tam günlükleri public depoya koymayın.

- [ ] **İzin korunarak aç/kapat** — ADB bağlantısını kesin. İlk satırda OK ile 5 kez kapatıp açın. Kapalıyken YouTube üzerinde mavi tuşu QuickSwitch yakalamamalı, sol menü eski iki bölümü açmalı. Yeni uygulama geçişleri izlenmemeli. Tekrar açıldığında ikinci bir uygulama gözlenene kadar uzun mavi menüyü açmalı. Uygulama sırası ve süreleri değişmemeli.
- [ ] **Kapalı ayarın kalıcılığı** — kapalıyken TV'yi yeniden başlatın. Yetki yerinde, QuickSwitch kapalı olmalı. ADB olmadan OK ile yeniden açmayı deneyin. Açık, izinli ama kapalı ve izin kaldırılmış durumların PSS ve CPU ölçümlerini ayrı kaydedin.
- [ ] **İzni kaldırma** — en son deneyin. Önce onaydan vazgeçin, durum değişmemeli. Sonra onaylayın ve diğer erişilebilirlik servislerinin korunduğunu doğrulayın. Gerekirse yeniden yetkilendirin.

- [ ] **Soğuk açılış** — TV'yi tamamen yeniden başlatın. MamiTV'yi açmadan YouTube'da kısa maviye basın. Yetkinin ve servis bağlantısının korunduğunu kontrol edin. MamiTV kendiliğinden ekrana gelmemeli.
- [ ] **Bekleme** — üç uyku/uyanma turu, biri açık menüyle. Takılı kalan menü veya tuş olmamalı. İzin kaybolursa sistem ayarı ile servis bağlantısını ayrı kaydedin.
- [ ] **Tuşlar** — Bluetooth ve kızılötesinde KEYCODE_PROG_BLUE 186. 20 kısa ve 20 uzun basış, 650 ms sınırı, 5 saniye tutma, hızlı tekrar, iptal ve tuş bırakma. Her basış tek işlem yapmalı. YouTube ve Canlı TV alttan işlem yapmamalı. Uyku zamanlayıcısı yalnızca menüden veya diğer kullanıcı atamasından açılmalı.
- [ ] **Menü** — ilk kullanımda geçmiş yokken uzun mavi menü açmalı. Yukarı/aşağı, OK/Enter, sağ/sol, geri ve zaman aşımı. OK bırakılınca alttaki kanal seçim menüsü açılmamalı. MamiTV'deki sol geçiş menüsü servis bağlıyken aynı paneli, kapalıyken eski iki bölümü açmalı.
- [ ] **Geçmiş** — Canlı TV ↔ YouTube, Film & Dizi ↔ YouTube ve üçüncü uygulama ile 20 tur. Bir uygulamanın iç ekranlarının veya sistem pencerelerinin geçmişi bozmamasını doğrulayın. MamiTV'nin iki bölümü aynı uygulamadır. Servis yeniden kurulunca geçmiş boş olmalı.
- [ ] **Oynatma** — geçişte çift ses, siyah görüntü, donmuş kare, decoder çakışması ve baştan başlayan video kontrolü. Seçili kanal, kaynak kilidi, film konumu ve geri yığını. Soğuk dönüşte üç başlangıç ayarını ve harici içerik bağlantılarını deneyin.
- [ ] **Uygulamalar** — YouTube, Netflix ve varsa DRM korumalı bir video üzerinde panel görünürlüğü, seçim ve geri dönüş. Engellenen uygulamaları ayrı listeleyin. Uygulama ekle/çıkar/sırala, kur/kaldır ve yeniden başlat. Kaldırılan hedefe geçiş çökmemeli.
- [ ] **Çakışmalar** — başka bir kumanda filtreleme servisi varken mavi ve normal tuşları denetleyin. İzin olmadan ve devre dışı bırakınca eski yön tuşu menüsünü doğrulayın.
- [ ] **Bellek baskısı** — ana süreç Android tarafından geri alındığında servis çalışıyor mu, dönüş nasıl? Paket düzeyinde zorla durdurma ayrı testtir, iki süreci de durdurabilir. Yeni uygulama açılışından sonra hizmeti tekrar kontrol edin.
- [ ] **Güncelleme** — aynı imzayla uygulama güncellemesi sonrası servis izni, seçilen uygulamalar, sıra, süreler, tema ve ikonlar korunuyor mu? Kaldırıp yeniden kurmakla karıştırmayın.
- [ ] **Performans** — servis kapalı ve açıkken aynı yayınla karşılaştırın. Boşta 60 saniye, panel açık, 20 geçiş sonrası ve 30 dakika YouTube sonrası ana süreç ve servis PSS/CPU ayrı ölçülmeli. Serviste boşta 20 MB altı ve %0'a yakın CPU birer hedef, garanti değil. Tek örnekle karar vermeyin.

```powershell
adb shell dumpsys meminfo com.nuvio.tv:quick_switch
adb shell dumpsys meminfo com.nuvio.tv
adb shell dumpsys cpuinfo | Select-String 'com.nuvio.tv'
adb shell dumpsys accessibility | Select-String 'QuickSwitchService'
```

## Android TV 11 emülatör sonucu · 29 Aralık 2026

Bu sonuçlar x86 FullDebug paketine aittir. Yukarıdaki Vestel maddeleri gerçek cihaz testi için açık kalır.

- 12/12 birim testi geçti. QuickSwitch için 5, açılış yönlendirmeleri için 5 ve görsel önbellek bütçesi için 2 test çalıştı.
- Normal MainActivity başlangıcı bölüm seçimine gitti. Doğrudan ADB keyevent 186 paneli açmadı. Android'in tuş filtresini gerçek kumandaya daha yakın şekilde denemek için emülatöre sanal USB HID kumanda bağlandı. Kısa maviyle menü açıldı, seçimle YouTube'a geçildi. 950 ms basışla Canlı TV ekranına ve 900 ms basışla YouTube'a dönüldü. YouTube üzerinde panel ve otomatik kapanma görüldü. Video oynatma veya decoder testi yapılmadı.
- Gelişmiş ayarlardan iki kez kapatıp açıldı. Kapalıyken pencere olayları boştu, mavi menü açmadı, Android yetkisi korundu. Yeniden açınca menü çalıştı.
- Emülatör yeniden başlatılınca ilk sorguda izin vardı ancak servis henüz bağlı değildi. Sonraki kontrolde servis bağlandı. MamiTV ana süreci çalışmadan Android TV ana ekranında mavi tuş menüyü açtı. Test sonunda yetki ve özellik açık bırakıldı.
- Servis PSS örnekleri ilk panelden önce 17,9 MiB, panelden sonra yaklaşık 31 MiB, ayar ekranı kapandıktan sonra 34,7 MiB ve yeniden başlatma sonrasında ana ekranda panel kapandıktan sonra 32,2 MiB. Boşta 20 MiB hedefi sürekli sağlanmadı. CPU anlık örneklerde %0 göründü. Uzun süreli yük ve Vestel ölçümü bekliyor.

## Sürüm kararı

Tuş çakışması, kapanmayan panel, açılışta yetki kaybı, çökme veya kalıcı kaynak artışı varsa önce yeniden üretip düzeltin. TV sonuçlarını ve düzeltme gerektiren maddeleri burada güncelleyin. Ardından yeni sürüm kararını kullanıcıyla birlikte verin.
