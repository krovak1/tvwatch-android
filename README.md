# TV Watch pro Android (telefon + tablet)

Nativní aplikace v Kotlinu (Jetpack Compose + Media3/ExoPlayer). Funkce: více zdrojů playlistů
(Free-TV, iptv-org země/jazyky/kategorie, vlastní URL), kontrola funkčnosti kanálů při každém spuštění,
filtry, řazení, oblíbené, vlastní seznamy, EPG teď/dál, přepínání kanálů, zvuk/titulky, celá obrazovka.
Nahrávání v této verzi není.

## Sestavení na Linuxu (Fedora/Ubuntu)

```bash
# Java se v případě potřeby stáhne sám (JDK 21 do ~/.local); stačí mít unzip a curl
scripts/build-apk.sh
```
Skript sám stáhne Android SDK (~1 GB do `~/Android/Sdk`) a Gradle, pak vytvoří `dist/app-debug.apk`.
První build trvá několik minut.

Instalace: zkopíruj APK do telefonu, nebo `adb install -r dist/app-debug.apk`
(v telefonu povol „Instalovat z neznámých zdrojů").

Alternativa: otevři složku v Android Studiu a spusť ▶.

## Ovládání
- klepnutí na kanál = přehrát, dlouhý stisk = oblíbené / seznamy
- klepnutí na video = zobrazit/skrýt ovládání
- ikony nahoře: řazení, filtry, zdroje a nastavení

Poznámka: kód vznikl bez možnosti kompilace v sandboxu – při chybě buildu pošli výpis a opravím.

## Vydání (GitHub Actions)
`git tag v3.2 && git push --tags` → workflow sestaví APK a přiloží ho k Release.
Pozn.: release APK je zatím podepsané ladicím klíčem; pro obchody (Play, F-Droid) je potřeba vlastní klíč.
Desktop verze (Linux/Windows): repozitář `tvwatch-desktop`. Licence: MIT.
