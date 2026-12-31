# AMPIPTV pentru iPhone (iOS)

Aplicația AMPIPTV pentru iPhone, în SwiftUI, cu același flux ca aplicația
Android: bagi e-mailul, cererea ajunge în panoul administratorului, Manu
aprobă și pune lista din panou, iar aplicația primește lista automat.

## Ce face

- Ecran de activare cu e-mail la prima pornire
- Ecran „În așteptarea aprobării” cu Device ID, verificare automată la
  8 secunde și buton „Verifică acum”
- După aprobare, lista pusă din panou se descarcă automat
- Design ca în pozele SmartTV Club, dar albastru-argintiu (fără roz):
  fundal foarte închis albastru-negru, suprafețe gri-albastru închis,
  accent albastru deschis. Splash cu logo AMPIPTV centrat; sus pe
  ecranele principale logo mic + pastilă plutitoare închisă
  (reîmprospătare listă, setări, profil/cont — acțiuni reale); jos bară
  plutitoare pastilă închisă cu exact Acasă, Catalog, + mare circular
  central, Favorite, Căutare (activul evidențiat). Ghidul TV nu mai e
  tab: se deschide din foaia + „Cont și listă” (e-mail cont, numele
  listei, număr canale, reîmprospătare, Ghid TV, Setări) și din Setări.
  Fără adăugare playlist/Xtream/cod TV/Premium/control parental;
  activarea rămâne doar prin e-mail, ca înainte
- Ghid TV (EPG XMLTV real): ecran propriu (din + sau Setări) cu canalele
  live, programul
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
- Acasă: pastilă lată „Lista: Lista din panou” (fără URL brut; meniul
  are doar comutarea la un playlist personalizat deja salvat și
  revenirea la panou, fără „Adaugă playlist”), ilustrație mare TV cu
  play în gradient albastru-argintiu + logo, titlul „Toate canalele
  tale preferate într-o singură aplicație”, subtitlu, buton mare
  „Începe vizionarea” (duce la Catalog), spațiu generos; dedesubt, la
  scroll, „Cele mai vizionate” cu carduri orizontale și „Vezi tot”
  (istoric local; fără istoric „Recomandate”) + „Grupuri de canale”
- Catalog: titlu mare, tab „Canale” accent subliniat (Filme/Seriale
  rămân tab-uri), câmp pastilă „Numele grupului”, grupuri rânduri
  simple plate (folder outline argintiu, nume, „N elemente”,
  separator fin, fără carduri/chevron)
- Favorite: „Canale (N)” accent subliniat; gol = ilustrație mare folder
  gradient albastru-argintiu cu stea albă + text centrat; cu favorite
  rânduri plate. Căutare: câmp pastilă „Canal sau grup de canale”,
  gol inițial spațiu gol (fără ilustrație mare), rezultate grupuri +
  canale rânduri plate
- Lista canalelor unui grup: antet propriu (înapoi circular, titlu
  centrat, pastilă reîmprospătare + setări), căutare pastilă, rânduri
  înalte plate: logo pătrat rotunjit ~64, nume, insignă „HD”, program
  curent + ore început–sfârșit + bară progres EPG subțire, stea dreapta
- Player AVPlayer pentru HLS, cu antete User-Agent/Referer din playlist,
  așezare ca în poze: video sus pe toată lățimea (margini 0), controale
  suprapuse reale — minimizare/înapoi la listă (mini-playerul continuă),
  canal anterior/următor din același grup/listă la live (schimbare în
  același ecran), -10s/+10s la filme/VOD, pauză/redare mare central,
  PiP + fullscreen dreapta jos, bară de progres cu ore (programul
  curent la live, timpul filmului la VOD), etichetă „ÎN DIRECT” la
  live. Sub video: etichetă grup, logo + numele canalului mare,
  „HH:mm Titlu program curent”, bară de acțiuni rotunjită închisă cu
  favorite / subtitrări (CC) / audio (meniurile reale cu pistele din
  stream, inclusiv „Fără subtitrare”). Apoi „Program” mare, zile ca
  pastile pătrate rotunjite (azi evidențiat; ziua aleasă arată
  programele ei din EPG sau mesaj onest), carduri EPG închise pe ore.
  Filmele din catalog cu subtitrare externă în playlist (`subtitles="..."`
  / `#EXTVLCOPT:sub-file=`) pornesc automat cu traducerea română,
  afișată ca overlay sincronizat (AVPlayer nu încarcă singur VTT extern
  la MP4); se oprește/pornește din meniul Subtitrări („Română” /
  „Fără subtitrare”), inclusiv în fullscreen. Butonul „Sincronizare”
  din bara de acțiuni (pictograma timer în fullscreen) deschide
  „Sincronizare traducere” pentru filmele cu subtitrare externă.
  În fereastra PiP iOS
  arată doar imaginea, fără overlay-ul de subtitrare.
  Controalele suprapuse dispar după ~4 secunde și revin la atingere;
  dublu-tap = fullscreen; volum integrat cu slider + mute sub video
  și în fullscreen (memorat, separat de tastele fizice); mini-player
  jos la revenirea în listă
  (redarea continuă, programul curent afișat, atingerea redeschide
  playerul)
- Actualizare: verificare tăcută la pornire și manuală din Setări; dacă
  există build mai nou, anunț cu îndrumare spre iloader (Import IPA) și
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
- Setări: antet înapoi + titlu centrat, rânduri închise plate cu
  secțiuni etichetate mic gri și chevron; doar setări reale — cont
  e-mail, listă afișată, canale, format 24 de ore (schimbă chiar
  afișarea orelor EPG), subtitrări automate la filme (legat real de
  pornirea traducerii române), limbă Română (informativ),
  reîmprospătare listă, Ghid TV/EPG, verificare actualizări + versiune,
  schimbă e-mail, resetare activare cu confirmare. Fără Device ID pe
  ecranul principal de setări, fără URL playlist, fără Premium/DNS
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

## Cum testezi pe iPhone (iloader)

Pe iOS nu există APK/Downloader. Manu instalează prin **iloader** de pe
PC (AltStore nu i-a mers la login):

1. Descarcă `AMPIPTV.ipa` din release-ul `ios-test` de pe GitHub:
   `https://github.com/manu2006mn-create/AMPIPTV/releases/download/ios-test/AMPIPTV.ipa`
2. În iloader, cu iPhone-ul conectat la PC: **Import IPA** și alege
   `AMPIPTV.ipa`; așteaptă instalarea.
3. Pe iPhone: Setări → General → VPN și gestionare dispozitive →
   ai încredere în certificatul tău de dezvoltator.
4. Deschide AMPIPTV, bagă e-mailul, aprobă cererea din panou și pune lista.
5. La actualizare repeți pașii 1–2 cu IPA-ul nou (fără să ștergi
   aplicația, ca să nu pierzi activarea).

**Important:** cu Apple ID gratuit, aplicația expiră după **7 zile**;
o reinstalezi din iloader (Import IPA) peste cea existentă. AltStore /
SideStore rămân alternative, dar nu sunt calea folosită de Manu.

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
- IPA-ul din CI e **nesemnat**; iloader îl semnează cu Apple ID-ul tău
  la instalare (Import IPA).
- Fără Xtream sau control parental deocamdată. EPG-ul acoperă doar
  canalele prezente în ghidul public/din playlist; restul arată onest
  „Program indisponibil”. Singurul playlist în plus față
  de lista din panou e un playlist personalizat deja salvat pe
  dispozitiv din versiuni vechi (doar comutare/întoarcere; nu se mai
  adaugă playlisturi noi din interfață).
- Unele streamuri cu codecuri neacceptate de AVPlayer (de ex. anumite
  MKV/HEVC) pot să nu pornească pe iPhone, chiar dacă merg pe Android.

- **Pornire mai rapidă (1.2.7):** `preferredForwardBufferDuration`
  2s la canale live și 5s la filme/VOD (înainte 8s pentru tot);
  pornirea imediată, PiP, fullscreen și subtitrările externe rămân
  neschimbate. Structura meniului iOS nu se schimbă.
- **Fullscreen ca inline (1.2.6):** controale mari centrate
  (−10s/pauză/+10s), subtitrări/sincronizare/PiP/ieșire jos-sus,
  straturile de text/gradient nu mai blochează atingerile.
- **Recuperare player (1.2.6):** la revenirea în prim-plan/PiP/
  mini-player imaginea se reatașează, sesiunea audio se reactivează,
  iar un player mort/blocat se reîncarcă automat păstrând timpul;
  încărcare vizibilă, eroare cu „Reîncearcă”/„Înapoi”, fără secțiune
  Program la filmele din catalog.
- **Semn sincronizare corectat (1.2.6):** „mai devreme” crește
  offset-ul (5 apăsări din 0 → +2,5s, replica apare mai devreme),
  „mai târziu” îl scade; valorile deja salvate corect afișate
  (+2 = mai devreme) se păstrează la migrare, fără inversare. Fullscreen: cover prezentat întâi,
  rotația cerută din ecranul fullscreen, revenire portrait la ieșire.
- **Player mai ușor (1.2.6):** butoane mari (gestul de atingere nu
  mai concurează cu ele), ±10s funcțional și la apăsări repetate
  (țintă acumulată, salt reținut până item-ul e pregătit, subtitrare
  resincronizată), pornire film din prima: item proaspăt dacă cel
  vechi e picat/nepregătit, indicator de încărcare, o reîncercare
  automată la eșec/timeout, apoi eroare clară cu „Reîncearcă”.
- **Versiune afișată (1.2.6):** Info.plist primește
  `CFBundleShortVersionString`/`CFBundleVersion` din
  `MARKETING_VERSION`/`CURRENT_PROJECT_VERSION`, deci Setările arată
  versiunea reală (ex. „1.2.6 (9)”) și verificatorul nu mai oferă
  aceeași versiune ca actualizare.
- **Sincronizare traducere (1.2.5):** la filmele cu subtitrare
  externă (de ex. Herbie, unde traducerea venea cu ~2–3s în urmă),
  butonul „Sincronizare” din bara de acțiuni a playerului — în
  fullscreen pictograma timer — deschide foaia „Sincronizare
  traducere”: valoarea curentă („Traducerea acum: +2,5 s (mai
  devreme)”), replica de acum, „◀ Traducere mai devreme (+0,5s)”,
  „Traducere mai târziu (−0,5s) ▶” și „Resetare la 0”. Pași de
  0,5s, interval −10s…+10s, aplicat imediat pe overlay-ul WebVTT,
  memorat per titlu (implicit 0); foaia rămâne deschisă la fiecare
  apăsare. Pentru Herbie: 5 apăsări pe „mai devreme” = +2,5s.
  Reglajul e doar pentru subtitrarea externă română; în fereastra
  PiP iOS nu arată overlay-ul de subtitrare.
