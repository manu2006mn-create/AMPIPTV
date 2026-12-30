# AMPIPTV — aplicația nouă

Aplicație IPTV nouă, curată, pentru Android TV / Fire TV (și telefon/tabletă),
cu aceeași așezare ca aplicațiile IPTV moderne (referință SmartTV Club,
confirmată de Manu: „Aceeași așezare, dar albastru-argintiu”), adaptată
telecomenzii pe TV, cu branding propriu AMPIPTV. Paletă albastru-argintiu:
fundal aproape negru-albastru, suprafețe gri-albastru închis, accent
albastru deschis, argintiu; fără roz. Focus D-pad albastru cu contur
argintiu, clar vizibil. Nu are legătură cu
vechea aplicație AMPIPTV-Android, care rămâne doar rezervă.

Tehnologie: Kotlin nativ, o singură activitate, Media3 ExoPlayer (HLS). `applicationId`: `com.ampiptv.app`, minSdk 24, targetSdk 35,
landscape, navigare completă din telecomandă (D-pad, focus vizibil).

## Fluxul de activare (ca înainte)

1. **Prima pornire:** utilizatorul introduce adresa de e-mail în aplicație.
2. Aplicația își generează Device ID + cheie proprie și trimite cererea la
   serverul existent; cererea apare în **panoul administratorului**, cu
   e-mailul utilizatorului.
3. Aplicația arată „În așteptarea aprobării”, cu Device ID-ul, și verifică
   automat starea la fiecare 8 secunde.
4. **Administratorul aprobă din panou și pune lista (playlistul) din panou.**
5. Aplicația primește automat lista de pe server, o salvează local și intră
   direct în meniul principal. La fiecare pornire lista se reîmprospătează
   tăcut de pe server; din Setări se poate reîmprospăta și manual.
6. Dacă abonamentul e inactiv/expirat sau dispozitivul e dezactivat,
   aplicația arată clar mesajul. Activarea rămâne doar prin e-mail +
   panou administrator: nu există adăugare manuală de playlist, Xtream
   sau cod TV/QR în interfață.
7. **Expirare automată:** aplicația verifică abonamentul la pornire, la
   fiecare 15 minute în timpul folosirii și la revenirea în prim-plan.
   La expirare/dezactivare oprește redarea (inclusiv mini-playerul),
   șterge lista cache locală și arată ecranul „Abonament expirat” cu
   e-mailul și Device ID-ul, fără acces la canale. Serverul nu mai
   servește playlistul după expirare. La reînnoirea din panou (durată
   sau dată exactă de expirare, în secțiunea Clienți), accesul revine
   automat prin polling pe ecranul de blocare, fără reinstalare.

Serverul Cloudflare existent nu a trebuit modificat: înregistrarea cu
e-mail, panoul administratorului, starea de aprobare/abonament și lista
pusă din panou existau deja și sunt refolosite ca atare.

## Ce face aplicația

- **Meniu lateral cu pastile:** logo AMPIPTV sus, apoi Acasă, Catalog,
  buton **+ mare circular** („Cont și listă”: e-mail cont, număr
  canale/grupuri, Reîmprospătează lista, Ghid TV, Setări — nu adaugă
  playlist/Xtream/cod TV), Favorite, Căutare; separator; Ghid TV, Setări.
  Secțiunea activă e pastilă închisă evidențiată cu accent, focusul D-pad
  e albastru cu contur argintiu. Interfața e scalată după înălțimea
  ecranului, indiferent de densitatea raportată de stick.
- **Acasă (variantă Smart TV, 1.2.4):** titlu + pastilă plutitoare
  sus-dreapta cu acțiuni reale (reîmprospătare listă, setări, cont),
  pastilă lată „Lista: Lista din panou · N canale · M grupuri” (fără
  URL), hero mare cu ilustrație TV/play albastru-argintiu, titlul
  „Toate canalele tale preferate într-o singură aplicație”, subtitlu și
  buton mare „Începe vizionarea” spre Catalog. Dedesubt, vizibile fără
  scroll pe TV 1080p (inclusiv cu mini-playerul deschis): „Cele mai
  vizionate” / „Recomandate pentru tine” ca rând de carduri mari
  (filme/desene întâi, cu poster/logo când există) și „Grupuri” ca
  carduri mari orizontale. Cardurile se măresc ușor și au contur
  argintiu la focusul cu telecomanda. Înălțimile Acasă sunt fixe,
  calculate pentru înălțimea ecranului TV și overscan.
- **Player TV (1.2.4):** overlay compact și translucid sus (titlu,
  program pe o linie, chip grup + ÎN DIRECT/FILM, butoane mari
  Anterior/Următor/Pauză/±10s/Favorite/CC/Audio/Program), cu
  auto-ascundere după ~3,5 secunde; linia de ajutor cu tastele apare
  doar la prima deschidere a playerului.
- **Catalog:** titlu mare, tab „Canale” accent subliniat, câmp pastilă
  „Numele grupului”, grupuri ca rânduri plate: folder outline, nume,
  „N elemente” dedesubt, separator fin.
- **Lista de canale (grup):** antet cu buton înapoi focusabil, titlul
  grupului și pastilă cu acțiuni reale (reîmprospătare/setări). Rânduri
  plate mai înalte: logo pătrat rotunjit mare (sau inițiala), nume +
  insignă HD când numele conține HD, programul curent real din EPG, ore
  început–sfârșit + bară de progres accent (sau „Program indisponibil”,
  onest, fără program inventat) și stea de favorit în dreapta. OK =
  redare, OK lung sau tasta galbenă/F = favorite.
- **Ghid TV (EPG XMLTV real):** ecran propriu în meniul lateral, cu
  canalele live și ce se difuzează acum. Sursa: întâi antetul playlistului
  (`url-tvg`/`x-tvg-url`/`tvg-url` din `#EXTM3U`), altfel ghidul public
  gratuit pentru România de la epgshare01
  (`https://epgshare01.online/epgshare01/epg_ripper_RO1.xml.gz`, verificat
  2026-12-29; ghidurile gata făcute iptv-org nu mai sunt publicate din
  2023). Cache local, reîmprospătare la pornire dacă e mai vechi de ~6
  ore sau manual din Setări, parsare în fundal, potrivire după `tvg-id`
  cu fallback pe nume normalizat (fără diacritice/majuscule/sufixe HD).
  Orele XMLTV cu offset se convertesc corect în fusul local. Acoperirea
  depinde de ghid: canalele fără date arată „Program indisponibil”.
- **Favorite:** titlu, tab „Canale (N)” accent subliniat; gol =
  ilustrație folder+stea albastru-argintiu + text centrat; altfel rânduri
  plate ca în grup. **Căutare:** titlu mare, câmp pastilă „Canal sau grup
  de canale”, rezultate canale + grupuri (grupurile primele).
- **Istoric local:** fiecare redare se salvează local (SharedPreferences,
  număr de redări + ultima redare), alimentează „Cele mai vizionate” și se
  poate șterge din Setări. Nu pleacă nimic de pe dispozitiv.
- **Player funcțional, ca în referință adaptat TV:** overlay sus cu chip
  de grup + insignă „● ÎN DIRECT” la live (FILM/SERIAL la VOD), logo +
  nume mare, program curent cu ora, bară de acțiuni rotunjită cu butoane
  reale (Anterior/Următor, Pauză/Redă, -10s/+10s la VOD, Favorite ★,
  Subtitrări CC, Audio, Program; clickabile și dublate pe taste + MENU,
  ca să nu fure focusul controllerului). Controllerul Media3 arată
  redare/pauză, salt ±10s și bara de progres cu ore la VOD. Fără lacăt/
  control parental, fără cast fals. **Schema de taste:** Sus/Jos =
  canal anterior/următor; OK = overlay + comenzi; Play/Pauză = pauză/
  reluare; la filme/VOD Stânga/Dreapta = -10s/+10s; la live Dreapta =
  Program; tasta Ghid deschide/închide Programul oricând; MENU = meniu
  cu Program/Subtitrări/Audio/Favorite/Pauză/canale/(±10s la VOD); CC
  (sau C) = subtitrări; tasta galbenă/F = favorite; Back = listă cu
  mini-player. Overlay-ul dispare automat după ~4 secunde.
  **Panoul Program:** zile ca pastile (Ieri/Azi/Mâine/+2, azi
  evidențiat implicit), carduri EPG pe ore pentru ziua selectată,
  programul curent marcat „ACUM”; cu panoul deschis, Stânga/Dreapta
  schimbă ziua, Sus/Jos derulează, Back/Ghid închide. Filmele din
  catalog cu subtitrare externă în playlist (atributul
  `subtitles="..."` / `#EXTVLCOPT:sub-file=`, WebVTT protejat servit de
  server) pornesc automat cu traducerea română („Română” în meniul CC,
  oprită din „Fără subtitrare”).
- **Mini-player:** Back din fullscreen revine la lista din care ai pornit,
  cu redarea continuând în mini-playerul de jos (video mic, nume, program
  curent, Deschide/Pauză/Închide). O singură instanță ExoPlayer, mutată
  între fullscreen și mini. OK pe alt canal comută fullscreen, „Deschide”
  revine fullscreen pe canalul curent fără restart, „Închide” oprește și
  eliberează playerul. Mini-playerul nu fură focusul: ajungi la butoanele
  lui cu D-pad jos, după ultimul element; tasta Play/Pauză de pe
  telecomandă pune pauză/reia din listă.
- **Setări:** rânduri închise plate cu secțiuni (etichete mici gri) și
  chevron ›, doar reale: e-mail cont, canale/grupuri/versiune,
  reîmprospătare listă, verificare actualizări, starea EPG +
  reîmprospătare ghid, șterge istoric, șterge lista locală (cu
  confirmare), ajutor taste player. Fără Device ID pe ecranul principal
  de setări, fără URL, fără Premium/DNS/link M3U manual/cod TV.
- **Actualizare din aplicație:** verificare tăcută la pornire și manuală
  din Setări („Verifică actualizări”). Dacă există build mai nou, dialog
  „Actualizare disponibilă” cu Actualizează / Mai târziu (fără forțare,
  amânarea ține 24h pentru verificarea automată). Descarcă
  `AMPIPTV-universal.apk` din release-ul `test-aplicatie-noua` și pornește
  instalatorul Android (FileProvider + `REQUEST_INSTALL_PACKAGES`); dacă
  permisiunea de instalare din surse necunoscute lipsește, îndrumă în
  română spre setarea ei și continuă automat la revenire. Mecanism de
  versiune: `versionCode`/`versionName` din `app/build.gradle.kts` cresc
  împreună cu `version-android.json` din rădăcina repo-ului, în același
  commit; aplicația citește întâi `version-android.json` din release
  (dacă workflow-ul pregătit cu versionCode automat e instalat manual),
  altfel fișierul din repo.
- **Parser M3U robust:** atribute `tvg-id`/`tvg-name`/`tvg-logo`/`group-title`,
  nume cu virgule, `#EXTGRP`, `#EXTVLCOPT` (User-Agent/Referer), ordinea din
  playlist păstrată. Teste unitare în `app/src/test`, rulate în CI.

Fără playlisturi, canale sau credențiale reale în cod. Adresa listei nu se
loghează niciodată.

## Cum se compilează

Prin GitHub Actions (`.github/workflows/build-android.yml`): teste unitare,
apoi `assembleRelease` cu APK-uri separate pe arhitectură, publicate ca
artifact și ca release de test cu linkuri directe:

- `AMPIPTV-arm.apk` — stick Fire TV (32-bit, merge și pe 64-bit)
- `AMPIPTV-arm64.apk` — Fire TV / Android TV 64-bit
- `AMPIPTV-x86_64.apk` — emulator Android Studio
- `AMPIPTV-x86.apk` — emulator vechi

Local, cu Android Studio: deschide folderul proiectului și rulează pe
emulator. Din linie de comandă, cu Gradle 8.9 și Android SDK 35:
`gradle testDebugUnitTest assembleRelease`.

Semnarea de test folosește cheia debug din CI, care se poate schimba
între build-uri: actualizarea peste versiunea veche poate fi refuzată de
Android cu „semnătură incompatibilă”, caz în care trebuie dezinstalată
întâi versiunea veche (`adb uninstall com.ampiptv.app`) și apoi instalat
APK-ul nou. Pasul pentru semnare stabilă (de făcut manual, fără secrete
în repo): generează un keystore propriu, urcă-l ca secret base64 în
GitHub Actions (`Settings → Secrets and variables → Actions`, de ex.
`KEYSTORE_BASE64` + parolele ca secrete), decodează-l în workflow și
semnează release-ul cu el; din acel moment actualizările peste merg fără
dezinstalare. Nu genera/urca keystore-ul sau parolele în cod.

## Cum se instalează

**Emulator Android Studio:** pornește emulatorul, apoi
`adb install -r AMPIPTV-x86_64.apk` (sau trage APK-ul peste fereastra
emulatorului).

**Stick Fire TV:** pune linkul direct al `AMPIPTV-arm.apk` din release pe
AFTV, ia codul numeric și descarcă-l cu aplicația Downloader pe stick.
Permite instalarea din surse necunoscute pentru Downloader, dacă ți se cere.

## Ce mai lipsește

- Continuare vizionare (VOD) de unde ai rămas.
- Reconectare automată la căderea streamului.
- Keystore propriu de semnare pentru distribuție.
