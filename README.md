# AMPIPTV — aplicația nouă

Aplicație IPTV nouă, curată, pentru Android TV / Fire TV (și telefon/tabletă),
asemănătoare ca funcții și interfață cu SmartTV Club. Nu are legătură cu vechea
aplicație AMPIPTV-Android, care rămâne doar rezervă.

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

- **Ecran principal:** meniu mare — TV în direct, Filme, Seriale, Favorite,
  Căutare, Setări. Categorii din `group-title`, listă de canale cu logo,
  OK = redare fullscreen.
- **Separare Live/Filme/Seriale** după grup (filme/movies/vod/seriale/series),
  tiparul de episod `S01E03` și extensia fișierului (.mp4/.mkv etc.).
- **Player:** fullscreen ExoPlayer, Sus/Jos schimbă canalul, Back revine la
  listă, tasta galbenă sau F adaugă/scoate de la favorite.
- **Căutare** după nume, **favorite** salvate local, playlist salvat local.
- **Cod TV + QR (secundar, din Setări):** cod de 6 cifre, QR spre pagina
  mobilă, lista trimisă de pe telefon se încarcă automat.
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
- Mai multe playlisturi, istoric/continuare vizionare, control parental.
- Alegere pistă audio/subtitrare în player, reconectare automată la căderea
  streamului.
- Keystore propriu de semnare pentru distribuție.
