# AMPIPTV pentru iPhone (iOS)

Aplicația AMPIPTV pentru iPhone, în SwiftUI, cu același flux ca aplicația
Android: bagi e-mailul, cererea ajunge în panoul administratorului, Manu
aprobă și pune lista din panou, iar aplicația primește lista automat.

## Ce face

- Ecran de activare cu e-mail la prima pornire
- Ecran „În așteptarea aprobării” cu Device ID, verificare automată la
  8 secunde și buton „Verifică acum”
- După aprobare, lista pusă din panou se descarcă automat
- Meniuri: TV în direct, Filme, Seriale, Favorite, Căutare, Setări
- Categorii din `group-title`, canale cu logo, căutare, favorite
- Player AVPlayer fullscreen pentru HLS, cu antete User-Agent/Referer
  din playlist
- Setări: cont + Device ID, reîmprospătare listă de pe server,
  schimbare e-mail, resetare activare
- Mesaje clare: abonament inactiv/expirat, dispozitiv dezactivat,
  aprobat dar fără listă încă, erori de rețea

Cheia dispozitivului stă în Keychain; e-mailul, aprobarea și favoritele
în UserDefaults; playlistul într-un fișier privat al aplicației.
Streamurile IPTV sunt adesea `http`, de aceea aplicația are excepția
ATS `NSAllowsArbitraryLoads` — fără ea AVPlayer refuză canalele http.

## Cum testezi pe iPhone (AltStore / SideStore)

Pe iOS nu există APK/Downloader. Varianta de test fără cont plătit:

1. Instalează **AltStore** (altstore.io) sau **SideStore** pe PC și pe iPhone,
   cu Apple ID-ul tău gratuit.
2. Descarcă `AMPIPTV.ipa` din release-ul `ios-test` de pe GitHub:
   `https://github.com/manu2006mn-create/AMPIPTV/releases/download/ios-test/AMPIPTV.ipa`
3. Deschide IPA-ul cu AltStore/SideStore și instalează-l pe iPhone.
4. Pe iPhone: Setări → General → VPN și gestionare dispozitive →
   ai încredere în certificatul tău de dezvoltator.
5. Deschide AMPIPTV, bagă e-mailul, aprobă cererea din panou și pune lista.

**Important:** cu Apple ID gratuit, aplicația expiră după **7 zile**.
AltStore o reîmprospătează automat când iPhone-ul și PC-ul sunt pe
același Wi-Fi și AltServer rulează; altfel o reinstalezi din AltStore
(fără să pierzi activarea, dacă nu ștergi aplicația).

Alternativa fără expirare: cont **Apple Developer** (99 USD/an) +
**TestFlight** — atunci IPA-ul se semnează cu certificatul tău și se
distribuie prin TestFlight, fără limită de 7 zile. Pentru App Store,
aplicațiile IPTV sunt verificate strict de Apple.

## Compilare

Proiectul se generează cu **XcodeGen** din `project.yml`
(iOS 16+, SwiftUI, fără dependențe externe):

```bash
brew install xcodegen
xcodegen generate
open AMPIPTV.xcodeproj
```

În repo-ul GitHub AMPIPTV, proiectul stă în subfolderul `ios/`, iar
workflow-ul `.github/workflows/build-ios.yml` (adăugat manual de Manu,
ca la Android) rulează testele parserului, compilează fără semnare și
publică `AMPIPTV.ipa` în release-ul `ios-test`, cu link direct.

## Limitări oneste

- Aici nu există Mac/Xcode local: compilarea reală și testele rulează
  în CI (GitHub Actions, macOS) la primul push.
- IPA-ul din CI e **nesemnat**; AltStore/SideStore îl semnează cu
  Apple ID-ul tău la instalare.
- Fără EPG, Xtream, playlisturi multiple sau control parental deocamdată,
  ca la aplicația Android.
- Unele streamuri cu codecuri neacceptate de AVPlayer (de ex. anumite
  MKV/HEVC) pot să nu pornească pe iPhone, chiar dacă merg pe Android.
