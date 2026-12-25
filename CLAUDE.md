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
- Do láhve se zapisují jen tři čtecí dotazy z PROTOKOL.md, hlídá to `Ble.isQuestion`. Další lze přidat, jen když je význam doložený z kódu aplikace LARQ nebo ze záznamu komunikace. Nikdy nezkoušet zápisy naslepo: víčko řídí UV-C lampu.

# Na co pozor
- Protokol je popsaný v PROTOKOL.md, včetně toho, co na skutečné láhvi ověřené není.
- Láhev měří sama po zavření a měření ukládá do historie s časem. Aplikace historii dotahuje po připojení, měření na pozadí proto není potřeba.
- Čas v historii je v hodinách láhve. Posun se zjišťuje při každém připojení, `S.cursor` je v čase láhve.
- Měření se spouštěčem 0 vyvolala aplikace dotazem, do pití se nepočítají.
- `Core.signals` a `Core.rank` používá už jen `nastroje/rozbor.js`.
- Data se ukládají jen v telefonu. Změna podpisu APK znamená odinstalaci a ztrátu kalibrace.

# Diagnostika
`hladina-diagnostika.zip` (tlačítko Uložit diagnostiku) rozebere `nastroje/rozbor.js`. Obsah:
- `scan.jsonl` a `scan-starsi.jsonl`: jedna událost na řádek, `ts` je čas v ms. Typy `t`: `start`, `adv` (reklamní paket), `services`, `desc` (popisek), `mtu`, `notify`, `ask` (odeslaný dotaz), `value` (`hex`, `push` = oznámení), `err`, `state` (`bond` 12 = spárováno), `mark` (značky `krok … začátek/konec` a `kalibrace <ml> začátek/konec`).
- `zaznam.json`: `sluzby`, `kalibrace`, `rozpracovano`, `pozice` (kam je načtená historie), `posunHodin`.
- `larq/`: kód aplikace LARQ, jen k místnímu rozboru.

# Další krok
Ověřit na skutečné láhvi okamžité měření, hodiny a kalibraci, potom přesnost proti váze (SPEC.md, Hotovo znamená).
