# Hladina
Aplikace pro Android, která měří pití z láhve LARQ PureVis 2 vlastní kalibrací místo výpočtu v aplikaci LARQ. Zadání a stav: SPEC.md.

# Příkazy
- Testy výpočtů: `node --test`
- Jeden test: `node --test --test-name-pattern="křivka"`
- Obrazovky se simulovanou láhví: `python3 nastroje/simulace.py` (Playwright a Chrome, snímky v /tmp)
- Rozbor diagnostiky z telefonu: `node nastroje/rozbor.js hladina-diagnostika.zip`
- APK: sestaví GitHub Actions po pushi do main a vydá ho jako Release. Místně `gradle assembleDebug`, jen pokud je k dispozici Android SDK.

# Struktura
- `app/src/main/assets/core.js`: všechny výpočty, bez závislosti na telefonu. Každá změna má mít test.
- `app/src/main/assets/index.html`: obrazovky a stav (localStorage, klíč `hladina`).
- `Record.kt`: průběžný záznam do souboru `scan.jsonl`.
- `nastroje/rozbor.js`: rozbor záznamu, výpočty bere z `core.js`.
- `Ble.kt`: Bluetooth. `MainActivity.kt`: most `Android.*` a události `event_()`. `Updater.kt`: aktualizace z Releases.

# Pravidla
- Texty v aplikaci česky, neutrální tón.
- Commit a push jen na pokyn. Push do main rovnou vydá novou verzi.
- Při změně rozhodnutí upravit SPEC.md.
- Repozitář je veřejný. Nepatří do něj klíče, `podpis*`, diagnostika z láhve ani části aplikace LARQ.
- Firmware láhve se nemění. Služby pro nahrání firmwaru (`Ble.isFirmware`) zůstávají vynechané.
- Do láhve se zapisuje jen požadavek na data, jehož význam je doložený z kódu aplikace LARQ nebo ze záznamu komunikace. Nikdy nezkoušet zápisy naslepo: víčko řídí UV-C lampu.

# Na co pozor
- Protokol láhve NENÍ ověřený. Jediný zdroj je příspěvek na fóru Home Assistant (vlákno 1009801): protobuf, bez přihlášení, data time-of-flight posílá láhev NA VYŽÁDÁNÍ, definice jsou v APK. UUID ani názvy zpráv nejsou známé. Nevymýšlet je.
- Pořadí kalibrace (prázdná, plná, odlévání) je záměrné: vyřadí čas a čítače, které jinak vypadají jako signál.
- U opakovaných polí v protobufu se bere poslední výskyt. Když láhev pošle celou historii, je nutné ověřit pořadí.
- Data se ukládají jen v telefonu. Změna podpisu APK znamená odinstalaci a ztrátu kalibrace.

# Další krok
Uživatel dodá `hladina-diagnostika.zip` (tlačítko Uložit diagnostiku). Obsah:
- `scan.jsonl` a `scan-starsi.jsonl`: jedna událost na řádek, `ts` je čas v ms. Typy `t`: `start`, `adv` (reklamní paket), `services`, `desc` (popisek), `mtu`, `notify`, `value` (`hex`, `push` = oznámení), `err`, `state` (`bond` 12 = spárováno), `mark` (značky `krok … začátek/konec` a `kalibrace <ml> začátek/konec`).
- `zaznam.json`: `sluzby`, `kalibrace`, `rozpracovano` (hodnoty podle známých objemů).
- `larq/`: dex nebo jiný kód aplikace LARQ. Hledat UUID, třídy zpráv protobuf a sestavení požadavku na data.

Nejdřív spustit `nastroje/rozbor.js`. Podle výsledku:
1. Když kalibrace signál našla sama, ověřit ho proti `scan.jsonl` a nic nepřidávat.
2. Jinak popsat protokol v `PROTOKOL.md` s odkazem na doklad, doplnit požadavek do `Ble.kt` a přidat test s reálnou zprávou do `test/`.
3. Když LARQ v telefonu není nebo je kód nečitelný, použít záznam Bluetooth z Androidu (Možnosti pro vývojáře, protokol HCI snoop).
