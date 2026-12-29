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
  stânga (sau inițiala canalului), nume, „Program indisponibil” (nu există
  EPG încă, nu se inventează program) și stea de favorit în dreapta
  (☆/★ albastru deschis). OK = redare, OK lung sau tasta galbenă/F =
  adaugă/scoate de la favorite.
- **Favorite:** listă proprie, cu stare goală prietenoasă și scurtătură spre
  Catalog. **Căutare:** canale și grupuri după nume, grupurile primele.
- **Istoric local:** fiecare redare se salvează local (SharedPreferences,
  număr de redări + ultima redare), alimentează „Cele mai vizionate” și se
  poate șterge din Setări. Nu pleacă nimic de pe dispozitiv.
- **Player:** fullscreen ExoPlayer, Sus/Jos schimbă canalul, Back revine la
  lista din care ai pornit (pe canalul redat), tasta galbenă sau F adaugă/
  scoate de la favorite, titlu cu nume și „Program indisponibil”.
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

Semnarea de test folosește cheia debug din CI, deci între două compilări
trebuie dezinstalată versiunea anterioară
(`adb uninstall com.ampiptv.app`), altfel apare eroarea de semnătură
incompatibilă. Pentru distribuție publică se face un keystore propriu.

## Cum se instalează

**Emulator Android Studio:** pornește emulatorul, apoi
`adb install -r AMPIPTV-x86_64.apk` (sau trage APK-ul peste fereastra
emulatorului).

**Stick Fire TV:** pune linkul direct al `AMPIPTV-arm.apk` din release pe
AFTV, ia codul numeric și descarcă-l cu aplicația Downloader pe stick.
Permite instalarea din surse necunoscute pentru Downloader, dacă ți se cere.

## Ce mai lipsește

- EPG / ghid TV (XMLTV), cu program curent și următor.
- Cont Xtream adăugat manual (utilizator/parolă/server), pe lângă M3U.
- Mai multe playlisturi, continuare vizionare (VOD), control parental.
- Alegere pistă audio/subtitrare în player, reconectare automată la căderea
  streamului.
- Keystore propriu de semnare pentru distribuție.
