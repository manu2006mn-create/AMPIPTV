# AMPIPTV — aplicația nouă

Aplicație IPTV nouă, curată, pentru Android TV / Fire TV (și telefon/tabletă),
asemănătoare ca funcții și interfață cu SmartTV Club. Nu are legătură cu vechea
aplicație AMPIPTV-Android, care rămâne doar rezervă.

Tehnologie: Kotlin nativ, o singură activitate, Media3 ExoPlayer (HLS),
ZXing pentru QR. `applicationId`: `com.ampiptv.app`, minSdk 24, targetSdk 35,
landscape, navigare completă din telecomandă (D-pad, focus vizibil).

## Ce face prima versiune

- **Prima pornire, fără playlist:** ecran de asociere cu cod TV mare de 6 cifre,
  QR și instrucțiuni în română („Scanează cu telefonul și adaugă lista ta”),
  plus adăugare manuală a linkului M3U din telecomandă/tastatură.
- **Asociere prin telefon:** codul se cere de la serverul Cloudflare existent
  (Worker-ul cu rutele `/api/pairings` și pagina mobilă `/adauga`), QR-ul duce
  la pagina mobilă cu codul precompletat, aplicația așteaptă lista prin
  polling (3 secunde, maximum 10 minute) și o încarcă automat.
- **Ecran principal:** meniu mare — TV în direct, Filme, Seriale, Favorite,
  Căutare, Setări. Categorii din `group-title`, listă de canale cu logo,
  OK = redare fullscreen.
- **Separare Live/Filme/Seriale** după grup (filme/movies/vod/seriale/series),
  tiparul de episod `S01E03` și extensia fișierului (.mp4/.mkv etc.).
- **Player:** fullscreen ExoPlayer, Sus/Jos schimbă canalul, Back revine la
  listă, tasta galbenă sau F adaugă/scoate de la favorite.
- **Căutare** după nume, **favorite** salvate local, playlist salvat local,
  reîmprospătare / schimbare / ștergere listă și cod TV nou din Setări.
- **Parser M3U robust:** atribute `tvg-id`/`tvg-name`/`tvg-logo`/`group-title`,
  nume cu virgule, `#EXTGRP`, `#EXTVLCOPT` (User-Agent/Referer), ordinea din
  playlist păstrată. Teste unitare în `app/src/test`, rulate în CI.

Fără playlisturi, canale sau credențiale reale în cod. Adresa listei nu se
loghează niciodată.

## ⚠️ Ajustarea de server care mai trebuie (pas separat)

Contractul actual al serverului acceptă crearea codului doar pentru
**dispozitive aprobate din vechiul sistem de activare** (verifică
`X-Device-Id`/`X-Device-Secret` față de utilizatorii existenți, cu abonament
activ). Aplicația nouă își generează propria identitate (`amp-<uuid>` +
secret aleatoriu, salvate local) și o trimite la fel, dar serverul o va
respinge până la ajustare.

Ce trebuie schimbat în Worker, într-un pas separat, aprobat de Manu:

1. La `POST /api/pairings` și `GET /api/pairings/:code/playlist`, acceptă și
   dispozitive necunoscute ale aplicației noi: dacă `X-Device-Id` începe cu
   `amp-` și secretul are format valid, înregistrează dispozitivul la prima
   cerere (păstrează hash-ul secretului, ca la dispozitivele existente) și
   leagă codul de el. Rate-limit pe IP/dispozitiv rămâne obligatoriu.
2. Alternativ, o rută nouă de înregistrare pentru aplicația nouă, cu aceleași
   reguli (cod 6 cifre, expirare 10 minute, preluare o singură dată, fără
   logarea URL-ului listei).

Până atunci, dacă serverul respinge dispozitivul, aplicația arată clar
mesajul și oferă adăugarea manuală a linkului M3U, care merge fără server.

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

- Ajustarea de server pentru dispozitivele aplicației noi (mai sus).
- EPG / ghid TV (XMLTV), cu program curent și următor.
- Cont Xtream adăugat manual (utilizator/parolă/server), pe lângă M3U.
- Mai multe playlisturi, istoric/continuare vizionare, control parental.
- Alegere pistă audio/subtitrare în player, reconectare automată la căderea
  streamului.
- Keystore propriu de semnare pentru distribuție.
