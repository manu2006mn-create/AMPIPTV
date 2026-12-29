# AMPIPTV — aplicația nouă

Aplicație IPTV nouă, curată, pentru Android TV / Fire TV (și telefon/tabletă),
cu structură de ecrane echivalentă aplicațiilor IPTV moderne (tip SmartTV
Club), adaptată telecomenzii, dar cu branding propriu AMPIPTV. Temă albastru
profund cu argintiu: fundal albastru închis, carduri albastre, text secundar
argintiu, focus D-pad albastru deschis cu contur argintiu. Nu are legătură cu
vechea aplicație AMPIPTV-Android, care rămâne doar rezervă.

Tehnologie: Kotlin nativ, o singură activitate, Media3 ExoPlayer (HLS),
ZXing pentru QR. `applicationId`: `com.ampiptv.app`, minSdk 24, targetSdk 35,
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
   aplicația arată clar mesajul. Adăugarea manuală a listei și codul TV/QR
   rămân doar opțiuni secundare în Setări, după aprobare — nu ocolesc
   activarea.
7. **Expirare automată:** aplicația verifică abonamentul la pornire, la
   fiecare 15 minute în timpul folosirii și la revenirea în prim-plan.
   La expirare/dezactivare oprește redarea (inclusiv mini-playerul),
   șterge lista cache locală și arată ecranul „Abonament expirat” cu
   e-mailul și Device ID-ul, fără acces la canale. Serverul nu mai
   servește playlistul după expirare. La reînnoirea din panou (durată
   sau dată exactă de expirare, în secțiunea Clienți), accesul revine
   automat prin polling pe ecranul de blocare, fără reinstalare.

Serverul Cloudflare existent nu a trebuit modificat: înregistrarea cu
e-mail, panoul administratorului, starea de aprobare/abonament, lista pusă
din panou și rutele de cod TV existau deja și sunt refolosite ca atare.

## Ce face aplicația

- **Meniu lateral îngust:** Acasă, Catalog, Favorite, Căutare, Setări, cu
  iconițe și indicator de secțiune; navigare completă din telecomandă
  (D-pad), focus albastru deschis cu contur argintiu, clar vizibil.
  Interfața e scalată după înălțimea ecranului: 10-12 canale vizibile pe
  1080p, indiferent de densitatea raportată de stick.
- **Acasă:** logo AMPIPTV, „Cele mai vizionate” — rând orizontal de carduri
  (logo + nume + număr de vizionări) din istoricul local de redare; fără
  istoric, „Recomandate pentru tine” din listă. Apoi „Grupuri de canale”,
  fiecare cu iconiță, nume și număr de elemente.
- **Catalog:** toate grupurile cu număr de elemente și căutare de grup;
  deschiderea unui grup arată canalele lui.
- **Lista de canale:** rânduri închise compacte, logo pătrat rotunjit în
  stânga (sau inițiala canalului), nume, programul curent real din EPG cu
  bară de progres și ora de final (sau „Program indisponibil”, onest,
  fără program inventat) și stea de favorit în dreapta (☆/★ albastru
  deschis). OK = redare, OK lung sau tasta galbenă/F = adaugă/scoate de
  la favorite.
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
- **Favorite:** listă proprie, cu stare goală prietenoasă și scurtătură spre
  Catalog. **Căutare:** canale și grupuri după nume, grupurile primele.
- **Istoric local:** fiecare redare se salvează local (SharedPreferences,
  număr de redări + ultima redare), alimentează „Cele mai vizionate” și se
  poate șterge din Setări. Nu pleacă nimic de pe dispozitiv.
- **Player:** fullscreen ExoPlayer, Sus/Jos schimbă canalul, tasta
  galbenă sau F adaugă/scoate de la favorite. Overlay-ul cu numele
  canalului și programul curent real (cu „Urmează”) dispare automat după
  ~4 secunde și reapare la OK/Info/schimbarea canalului. Dreapta sau
  tasta Ghid deschide panoul „Program” (acum/urmează + lista zilei,
  derulabil cu Sus/Jos, Back închide). MENU deschide meniul cu Program /
  Subtitrări / Audio / Favorite; tasta CC (sau C) alege subtitrarea din
  pistele streamului (inclusiv „Fără subtitrare”; fără piste, mesajul
  „Fără subtitrări disponibile”), la fel pistele audio alternative.
- **Mini-player:** Back din fullscreen revine la lista din care ai pornit,
  cu redarea continuând în mini-playerul de jos (video mic, nume, program
  curent, Deschide/Pauză/Închide). O singură instanță ExoPlayer, mutată
  între fullscreen și mini. OK pe alt canal comută fullscreen, „Deschide”
  revine fullscreen pe canalul curent fără restart, „Închide” oprește și
  eliberează playerul. Mini-playerul nu fură focusul: ajungi la butoanele
  lui cu D-pad jos, după ultimul element; tasta Play/Pauză de pe
  telecomandă pune pauză/reia din listă.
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
- **Cod TV + QR și link M3U manual (secundar, din Setări):** cod de 6 cifre,
  QR spre pagina mobilă, lista trimisă de pe telefon se încarcă automat.
  Nu ocolesc activarea cu e-mail.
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

- Cont Xtream adăugat manual (utilizator/parolă/server), pe lângă M3U.
- Mai multe playlisturi, continuare vizionare (VOD), control parental.
- Reconectare automată la căderea streamului.
- Keystore propriu de semnare pentru distribuție.
