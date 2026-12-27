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
`git tag v3.5 && git push --tags` → workflow sestaví APK a přiloží ho k Release.
Pozn.: release APK je zatím podepsané ladicím klíčem; pro obchody (Play, F-Droid) je potřeba vlastní klíč.
Desktop verze (Linux/Windows): repozitář `tvwatch-desktop`. Licence: MIT.

## Ovládání PC, Android TV a přehrání na TV (verze 3.4)
- **Ovládání PC verze:** ikona počítače v horní liště → vyber PC (najde se sám) nebo zadej IP, opiš PIN z PC (Nastavení → Vzdálené ovládání). Pak ovládáš kanály, pauzu, hlasitost, celou obrazovku. Přepínač „Kanály z telefonu přehrávat na PC“ pošle na PC adresu streamu.
- **Přehrát na TV (DLNA):** dlouhý stisk na kanálu → „Přehrát na TV…“ → vyber televizi. TV musí být na stejné Wi-Fi a mít zapnuté DLNA / Media Renderer.
- **Android TV:** aplikace se objeví v nabídce TV, ovládá se dálkovým ovladačem (nahoru/dolů = kanál, OK = pauza).

## Tablet a telefon (3.5)
- Tablet na výšku: přehrávač nahoře, kanály pod ním ve více sloupcích; tablet/široká obrazovka na šířku: seznam vedle přehrávače (šířka se přizpůsobí).
- Telefon: otočení na šířku při přehrávání = celá obrazovka, otočení zpět = seznam.

## Vzhled (4.0)
Stejný designový jazyk jako Stahovač, Strážce, Čistič a TV Watch pro PC: motivy **Tmavý, Světlý, Mušle**
(tlačítko palety v horní liště seznamu, nebo Nastavení → Vzhled), zaoblené karty kanálů, tyrkysový akcent.

## Novinky v 4.1
- **Pády a záseky:** aplikace už nestahuje EPG celého světa z hlavičky Free-TV, nezůstávají v paměti staré přehrávače,
  kontrola kanálů se při sledování omezí a na pozadí zastaví. Zaseknutý stream se sám obnoví nebo přejde na záložní adresu.
- **Program česky:** přednost má český program, potom slovenský. Přesné párování názvů, stanice se nemíchají.
- Po pádu jde v Nastavení zkopírovat záznam chyby.

## Novinky v 5.0
- Vzhled jako AudioForge a NewsForge: společná horní lišta, kanály a program jako karty s průběhem pořadu, barevné dlaždice
  místo chybějících log, Nastavení jako samostatná obrazovka a nová ikona.
- Motivy Tmavý, Světlý, Mušle, Retro, Jantar, Neon nebo podle telefonu.

## Novinky v 6.0
- **Domů** s řadami Právě běží, Oblíbené, Večer v televizi, Filmy, Sport, Začíná za chvíli, Naposledy sledované a Nahrávky ze serveru.
- **Nahrávky:** v programu klepni na pořad a „Nahrát na serveru“. Nahraje ho počítač s TV Watch označený jako server.
  Doma se přehrává přímo ze serveru, jinde z cloudu, kam nahrávku pošleš klepnutím.
- **Synchronizace** s PC verzí přes pCloud nebo OneDrive (Nastavení → Cloud a server).

## Novinky v 6.1
- Kontrola kanálů zkouší i samotné video, Domů ukazuje jen ověřené kanály a kanál, který se seká, tři dny nenabízí.
- Nové řady na Domů: Pozdě večer, Seriály, Pro děti, Dokumenty, Zprávy, Hudba a Naplánované nahrávky.
- APK má trvalý podpis, další verze se nainstalují přes starou.

## Podpisový klíč
Android nainstaluje novou verzi přes starou, jen když mají stejný podpis. Trvalý klíč vytvoří `KLIC-ANDROID.sh` z balíčku,
uloží ho do `~/.config/tvwatch-klic` a na GitHub jako tajnou proměnnou `TVWATCH_KLIC`. Složku si zálohujte, do repozitáře nepatří.
