# AMPIPTV pentru iPhone (iOS)

Aplicația AMPIPTV pentru iPhone, în SwiftUI, cu același flux ca aplicația
Android: bagi e-mailul, cererea ajunge în panoul administratorului, Manu
aprobă și pune lista din panou, iar aplicația primește lista automat.

## Ce face

- Ecran de activare cu e-mail la prima pornire
- Ecran „În așteptarea aprobării” cu Device ID, verificare automată la
  8 secunde și buton „Verifică acum”
- După aprobare, lista pusă din panou se descarcă automat
- Design albastru profund + argintiu: splash cu logo AMPIPTV centrat,
  bară jos plutitoare rotunjită (Acasă, Catalog, buton + mare în mijloc,
  Ghid TV, Favorite, Căutare), carduri albastre cu colțuri rotunjite
- Ghid TV (EPG XMLTV real): tab propriu cu canalele live, programul
  curent, bară de progres și ora de final; rândurile de canal din toate
  listele arată același program (sau „Program indisponibil”, onest).
  Sursa: întâi antetul playlistului (`url-tvg`/`x-tvg-url`/`tvg-url`),
  altfel ghidul public gratuit pentru România de la epgshare01
  (`https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz`, verificat
  2026-12-29; ghidurile gata făcute iptv-org nu mai sunt publicate din
  2023). Cache local, reîmprospătare la pornire dacă e mai vechi de ~6
  ore, manual din Setări sau prin tragere în jos în Ghid; potrivire după
  `tvg-id` cu fallback pe nume normalizat; ore convertite corect în
  fusul local. Acoperirea depinde de ghid.
- Acasă: logo mic + selector playlist (lista din panou / cont, sau
  playlistul personalizat) + setări/cont, „Cele mai vizionate” cu carduri
  orizontale și „Vezi tot” (istoric local: număr de redări + ultima dată;
  fără istoric se arată „Recomandate”), „Grupuri de canale” cu număr de
  elemente
- Catalog: tab-uri Canale / Filme / Seriale (cel selectat subliniat),
  căutare după numele grupului, lista grupurilor cu număr de elemente
- Butonul +: „Adaugă playlist” M3U după URL, ca opțiune secundară după
  aprobare; nu înlocuiește lista din panou (fișier separat, comutare din
  selectorul de pe Acasă)
- Favorite: „Canale (n)”, stare goală cu ilustrație SF Symbol;
  Căutare: canale + grupuri după nume
- Lista canalelor unui grup: rânduri albastre, logo pătrat rotunjit,
  stea de favorit (toggle)
- Player AVPlayer pentru HLS, cu antete User-Agent/Referer din playlist:
  video sus, controale, grup + logo + nume, buton de favorit, butoane
  Subtitrări/Audio cu pistele reale din stream (inclusiv „Fără
  subtitrare”; fără piste, butonul spune „Fără subtitrări disponibile”),
  secțiune „Program” cu acum/urmează și lista zilei din EPG, overlay cu
  numele canalului + programul curent care dispare după ~4 secunde,
  mini-player jos la revenirea în listă (redarea continuă, programul
  curent afișat, atingerea redeschide playerul)
- Actualizare: verificare tăcută la pornire și manuală din Setări; dacă
  există build mai nou, anunț cu îndrumare spre AltStore/SideStore și
  link spre release-ul `ios-test` (instalare directă nu e posibilă pe
  iOS fără App Store/TestFlight). Mecanism: numărul de build
  (`CURRENT_PROJECT_VERSION`) și versiunea din `project.yml` cresc
  împreună cu `ios/version-ios.json`, în același commit; aplicația
  citește întâi `version-ios.json` din release (workflow pregătit cu
  build automat), altfel fișierul din repo
- Redare în fundal ca la YouTube: ieșirea din aplicație în timpul
  redării pornește automat Picture in Picture (fereastră mică
  plutitoare, buton PiP în player, fullscreen și mini-player);
  cu ecranul stins sau PiP oprit din Setările iOS, sunetul continuă
  în fundal. Ecranul de blocare / centrul de control arată canalul,
  programul curent și logo-ul, cu play/pauză. Apelurile telefonice
  pun pauză și redarea reia singură după, dacă iOS permite.
  Verificare: pornește un canal, apasă butonul PiP sau ieși din
  aplicație (fereastra mică trebuie să rămână), stinge ecranul
  (sunetul continuă), răspunde la un mesaj (video-ul rămâne mic).
- Setări: cont + Device ID, reîmprospătare listă de pe server,
  schimbare e-mail, resetare activare
- Mesaje clare: abonament inactiv/expirat, dispozitiv dezactivat,
  aprobat dar fără listă încă, erori de rețea
- Expirare automată: verificare la pornire, la fiecare 15 minute și la
  revenirea în prim-plan; la expirare/dezactivare redarea se oprește
  (inclusiv mini-playerul), lista cache locală se șterge și apare
  ecranul „Abonament expirat” cu e-mail + Device ID, fără canale.
  Serverul nu mai servește playlistul după expirare; la reînnoirea din
  panou (durată sau dată exactă, secțiunea Clienți) accesul revine
  automat prin polling, fără reinstalare

Cheia dispozitivului stă în Keychain; e-mailul, aprobarea, favoritele și
istoricul „Cele mai vizionate” în UserDefaults; playlistul din panou și
cel personalizat în fișiere private separate ale aplicației.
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
- Fără Xtream sau control parental deocamdată. EPG-ul acoperă doar
  canalele prezente în ghidul public/din playlist; restul arată onest
  „Program indisponibil”. Singurul playlist în plus față
  de lista din panou e cel M3U adăugat manual cu butonul +, după aprobare.
- Unele streamuri cu codecuri neacceptate de AVPlayer (de ex. anumite
  MKV/HEVC) pot să nu pornească pe iPhone, chiar dacă merg pe Android.
