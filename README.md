# AMPIPTV — aplicația nouă

Aplicație IPTV pentru Android TV / Fire TV (și telefon/tabletă), în
**varianta clasică Smart TV (1.2.9)**, modelul cerut de Manu din video:
imaginea canalului e fullscreen în fundal tot timpul, fără ecran Acasă
cu hero/carduri. Lista de canale, grupurile și setările sunt panouri
semi-transparente închise peste imagine, în stânga. Branding propriu
AMPIPTV, paletă albastru-argintiu, texte în română. Nu are legătură cu
vechea aplicație AMPIPTV-Android, care rămâne doar rezervă.

## Fluxul de activare (ca înainte)

1. **Prima pornire:** utilizatorul introduce adresa de e-mail în aplicație.
2. Aplicația își generează Device ID + cheie proprie și trimite cererea la
   serverul existent; cererea apare în **panoul administratorului**, cu
   e-mailul utilizatorului.
3. Aplicația arată „În așteptarea aprobării”, cu Device ID-ul, și verifică
   automat starea la fiecare 8 secunde.
4. **Administratorul aprobă din panou și pune lista (playlistul) din panou.**
5. Aplicația primește automat lista de pe server, o salvează local și intră
   direct pe ultimul canal (varianta clasică). La fiecare pornire lista se reîmprospătează
   tăcut de pe server; din Setări se poate reîmprospăta și manual.
6. Dacă abonamentul e inactiv/expirat sau dispozitivul e dezactivat,
   aplicația arată clar mesajul. Activarea rămâne doar prin e-mail +
   panou administrator: nu există adăugare manuală de playlist, Xtream
   sau cod TV/QR în interfață.
7. **Expirare automată:** aplicația verifică abonamentul la pornire, la
   fiecare 15 minute în timpul folosirii și la revenirea în prim-plan.
   La expirare/dezactivare oprește redarea,
   șterge lista cache locală și arată ecranul „Abonament expirat” cu
   e-mailul și Device ID-ul, fără acces la canale. Serverul nu mai
   servește playlistul după expirare. La reînnoirea din panou (durată
   sau dată exactă de expirare, în secțiunea Clienți), accesul revine
   automat prin polling pe ecranul de blocare, fără reinstalare.

Serverul Cloudflare existent nu a trebuit modificat: înregistrarea cu
e-mail, panoul administratorului, starea de aprobare/abonament și lista
pusă din panou existau deja și sunt refolosite ca atare.

## Ce face aplicația (varianta clasică, 1.2.9)

- **Pornire direct pe canal:** după activare pornește ultimul canal
  memorat, fullscreen; dacă nu există, se deschide lista de canale peste
  fundalul cu logo. Fără ecran Acasă.
- **Disc mic circular de setări (1.2.9):** OK scurt în redare =
  lista clasică; **apăsare lungă pe OK în redare = discul mic
  circular** din referința lui Manu, centrat peste imagine:
  Format/aspect sus, Program/ceas dreapta, Play-Pauză jos,
  Audio/muzică stânga, Setări/cheie în centru (selectat inițial, inel
  deschis). Toate funcționează real; Format și Play-Pauză rămân pe
  disc cu efect imediat. Canale/Grupuri/Ghid/Favorite/Căutare/
  Subtitrări sunt în panoul Setări (nivelul doi). D-pad geometric,
  Back închide fără oprirea redării. În listă, apăsarea lungă pe OK
  rămâne acțiunile canalului.
- **Pornire/schimbare canal mai rapidă (1.2.9):** buffer implicit
  „Mediu · 500 ms” (reluare 1000 ms), timeout-uri HTTP 4s/10s,
  pornire adaptivă live cel mult HD apoi urcare automată la Full HD,
  preîncărcare sigură a vecinilor HLS (manifest + segment, fără
  player secundar/audio dublu) și log „Prima imagine după X ms”.
  Canalele virtuale/auto-advance nu sunt plafonate sau preîncărcate.
- **Lista de canale:** panou semi-transparent închis peste imagine, în
  stânga (~jumătate de ecran), antet cu stea + grupul curent + ceas,
  rânduri numerotate continuu (număr, stea, nume, insignă HD/fHD/SD/4K
  dedusă din nume), programul EPG curent cu text albastru deschis în
  dreapta numelui, selectat marcat cu linii albastre sus/jos, ~15
  vizibile. Subsecțiunile reale din listă (ex. grupuri „România -
  Sport”) apar ca rânduri-antet în listă (Generale, Sport, Documentare,
  Copii, Muzică, Regionale…), fără date inventate. Jos: butoane
  vizibile Meniu / TV Grupuri / ⚙ Setări / Căutare + indicii Thomson
  (OK listă, ține OK în redare = disc circular, în listă = acțiuni, Back închide, ◀ ▶ schimbă grupul,
  CH▲▼ canal), fără taste colorate/cifre. Titlurile din catalog se
  afișează curat, fără sufixe brute de URL/token, cu durata separat
  în dreapta când există în nume.
- **Grupuri:** panou semi-transparent, grupuri numerotate cu stea și
  „N canale” în dreapta, selectat cu linii albastre, în ordinea din
  lista din panou: țări (România, Germania, USA… cu sute/mii de canale),
  categorii de filme (Filme 2026/2025/2024, Crăciun, Dramă, Horror,
  Comedie, Acțiune, Documentare, 4K, Thriller, Science Fiction…),
  **Favorite la final** și jos, fix, „Toate canalele”. Filmele/Desenele
  din catalogul lui Manu sunt grupuri ca oricare altele. O eventuală
  categorie de adulți (XXX) din listă e filtrată din interfață; nu există
  control parental.
- **Liste mari, fără blocaje:** parsarea listei (mii de canale) se face
  în fundal; listele sunt RecyclerView virtualizate cu bind ieftin
  (fără logo-uri în rânduri), selecția e un index (nu focus per rând),
  derulare rapidă, salt pe pagini (◀ ▶ / PgUp / PgDn), salt la număr de
  canal din meniu cu tastatura pe ecran, căutare în fundal cu
  debounce și fără diacritice, sortare A-Z. EPG-ul are cache de
  potrivire încălzit în fundal + căutare binară, deci navigarea nu e
  încetinită de ghid.
- **Schimbare canal:** bară subțire jos cu număr + nume (+ insignă,
  stea) și programul EPG, ceas sus-stânga, spinner centrat la încărcare;
  overlay-ul compact translucid dispare singur după ~4 secunde. Redarea
  continuă în fundal sub toate panourile (fără mini-player).
- **Taste (telecomanda reală Thomson a lui Manu, fără taste colorate,
  cifre, MENU sau CC):** OK (central) = lista de canale / redă canalul
  selectat; **apăsare lungă pe OK în redare = disc circular de
  setări**, iar pe un canal din listă = meniu de acțiuni
  navigabil cu D-pad (Favorite, Program EPG, Info, Grupuri, A-Z,
  Căutare, salt la număr cu tastatura pe ecran, Subtitrări,
  Sincronizare traducere, Audio, Setări). Back = închide panoul fără
  oprirea redării (în imagine, dialog de ieșire). Sus/Jos în listă =
  navigare, în imagine apăsare scurtă = canal anterior/următor, iar
  **Sus/Jos ținut apăsat în imagine = volum sus/jos**, cu bară
  verticală în stânga ecranului ca în clasic (tastele VOL +/− și
  mute la fel); ◀ ▶ în listă =
  pagină întreagă, la filme = −10s/+10s. **CH▲/CH▼ = canalul
  următor/anterior oriunde**, fără să închidă panoul. **Butonul TV =
  Grupuri** (GUIDE/TV/TV_CONTENTS_MENU, cum îl livrează firmware-ul).
  **Rotița ⚙ = Setări clasice** dacă sistemul o livrează aplicației
  (KEYCODE_SETTINGS); altfel Setările sunt în centrul discului de la
  apăsarea lungă pe OK. Căutarea și saltul la număr folosesc tastatura pe
  ecran, din meniu. Telecomenzile altor clienți cu taste
  colorate/cifre/MENU/CC rămân echivalente (roșu Info, galben
  Favorite, verde Program, albastru Grupuri, cifre = salt la număr),
  dar indiciile de pe ecran sunt pentru Thomson. Maparea e în
  `RemoteLogic.kt`, testată unitar (`RemoteLogicTest`).
- **Pornire fără blocaj:** dacă un film/canal nu pornește în 25 de
  secunde sau dă eroare, aplicația reîncearcă automat o dată, apoi
  arată mesaj clar cu Reîncearcă / Lista de canale, fără spinner la
  nesfârșit.
- **Setări clasice, doar reale:** dreptunghi semitransparent centrat
  peste imagine, etichetă stânga / valoare deschisă dreapta cu ◀ ▶,
  selectat subliniat sus/jos: mărime buffer în ms aplicată real în
  Media3, tip schimbare canal, format imagine, rată de
  reîmprospătare afișaj Auto, pistă audio, subtitrări, **Butoane
  Stânga/Dreapta în listă = Schimbă grupul** (implicit),
  **Reîncărcare listă la pornire = Auto** (la pornire + periodic +
  la trezire, fără întreruperea redării; manual rămâne „Reîncarcă
  lista acum” cu data ultimei reîncărcări), pornire automată la
  boot/trezire, culoare temă, culoare text EPG, Ghid TV, navigare
  Canale/Grupuri/Favorite/Căutare, sincronizare traducere, cont,
  informații dispozitiv/versiune reală, actualizări, ajutor taste.
  Fără setări decorative (tunneled/audio decoder fix/Lock Device ID
  omise intenționat), fără setări moarte,
  fără Lock MAC,
  fără adăugare playlist/Xtream/cod TV/Premium.
- **Ghid TV (EPG XMLTV real):** sursa e întâi antetul playlistului
  (`url-tvg`/`x-tvg-url`/`tvg-url` din `#EXTM3U`), altfel ghidul public
  gratuit pentru România de la epgshare01. Cache local, reîmprospătare
  la pornire dacă e mai vechi de ~6 ore sau manual din Setări, parsare
  în fundal, potrivire după `tvg-id` cu fallback pe nume normalizat.
  Canalele fără date arată „Program indisponibil”, onest. Panoul Program
  arată zilele (Ieri/Azi/Mâine/+2) cu carduri pe ore, programul curent
  marcat „ACUM”.
- **Subtitrări:** filmele din catalog cu subtitrare externă în playlist
  pornesc cu traducerea română („Română” în meniul Subtitrări, oprită din „Fără
  subtitrare”). **Sincronizare traducere:** mai devreme +0,5s / mai
  târziu −0,5s, interval −10s…+10s, resetare, memorat per titlu (timpii
  WebVTT sunt deplasați și fișierul e servit local, Media3 neavând
  offset direct). Disponibilă din meniul de la apăsarea lungă pe OK și din Setări.
- **Actualizare din aplicație:** verificare tăcută la pornire și manuală
  din Setări („Verifică actualizări”), dialog fără forțare (amânarea
  ține 24h), descărcare `AMPIPTV-universal.apk` din release-ul
  `test-aplicatie-noua` și pornirea instalatorului Android. Mecanism de
  versiune: `versionCode`/`versionName` din `app/build.gradle.kts` cresc
  împreună cu `version-android.json`, în același commit.
- **Parser M3U robust:** atribute `tvg-id`/`tvg-name`/`tvg-logo`/
  `group-title`/`subtitles`, nume cu virgule, `#EXTGRP`, `#EXTVLCOPT`
  (User-Agent/Referer/sub-file), ordinea din playlist păstrată. Teste
  unitare în `app/src/test` (inclusiv logica clasică: grupuri-părinte,
  antete, insignă calitate, salt pe pagini/număr, căutare, filtrare
  categorie adulți), rulate în CI.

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

<!-- rebuild 1.2.9 semnare stabila: 2026-12-31 dupa verificarea aliasului si parolelor -->
<!-- rebuild 1.2.9 semnare noua: 2026-12-31 dupa copierea secretelor noi -->

<!-- rebuild verificare semnare stabila 1.2.9 -->
