# Kondice
Aplikace pro Android, která měří pití z láhve LARQ PureVis 2 vlastní kalibrací místo výpočtu v aplikaci LARQ. Zadání a stav: SPEC.md.

# Příkazy
- Testy výpočtů: `node --test`
- Jeden test: `node --test --test-name-pattern="křivka"`
- Obrazovky se simulovanou láhví: `python3 nastroje/simulace.py` (Playwright a Chrome, snímky v /tmp)
- Pohyb, váha a grafy: `python3 nastroje/pohyb.py`
- Rozbor diagnostiky z telefonu: `node nastroje/rozbor.js kondice-diagnostika.zip`
- Osobní APK se SDK: sestaví a vydá soukromé repo `Kondice-osobni` z větve uvedené v jeho workflow. Číslo verze určuje `VERZE`.
- Zkušební APK vedle běžné aplikace: `ZKUSEBNI=1 gradle assembleDebug`. Veřejná podoba při přítomném SDK: `BEZ_SAMSUNG=1`.
- APK: sestaví GitHub Actions po pushi do main a vydá ho jako Release. Místně `gradle assembleDebug`, jen pokud je k dispozici Android SDK.

# Struktura
- `app/src/main/assets/core.js`: všechny výpočty, bez závislosti na telefonu. Každá změna má mít test.
- `app/src/main/assets/index.html`: obrazovky a stav `S`. V telefonu se ukládá do `data.json` (`Android.load/store`), v prohlížeči do localStorage.
- `Presence.kt`: čekání na láhev se zavřenou aplikací (hledání podle názvu v čipu Bluetooth), při nálezu spustí `SyncJob.now`. Po načtení má odstup `GAP` 10 minut, po nezdaru 5 minut. Při otevřené aplikaci čekání stojí, hledá `Ble.waitFor`. V nočním klidu stojí hledání i `SyncJob` (`Presence.rest`).
- `Counter.kt`: kroky ze senzoru přes Recording API. Přihlášení (`subscribe`) může zahodit starší údaje, proto se čte jen od `since` a přičítá k `base`.
- `Steps.kt`: slučuje senzor, Samsung Health a Health Connect, pro den platí vyšší číslo. Health Connect se jen čte, se zavřenou aplikací jen s povolením `BACKGROUND` (Android 15, část čtrnáctek).
- `Samsung.kt` je dvakrát se stejnými funkcemi: `app/src/samsung` čte ze Samsung Health přes SDK, `app/src/bezsamsung` je prázdná náhrada. Vybírá `app/build.gradle.kts` podle toho, zda existuje `app/libs/samsung-health-data-api-1.1.0.aar`.
- `Record.kt`: průběžný záznam do souboru `scan.jsonl`.
- `nastroje/rozbor.js`: rozbor záznamu, výpočty bere z `core.js`.
- `Ble.kt`: Bluetooth. `Bridge.kt`: společný most `Android.*`, uložení dat a oznámení. `MainActivity.kt`: obrazovka. `SyncJob.kt`: tatáž stránka na pozadí (`BG`), končí voláním `finish`. Události z telefonu jdou do `event_()`. `Updater.kt`: aktualizace z Releases.

# Pravidla
- Texty v aplikaci česky, neutrální tón.
- Commit a push jen na pokyn. Push do main rovnou vydá novou verzi.
- Při změně rozhodnutí upravit SPEC.md.
- Repozitář je veřejný. Nepatří do něj klíče, `podpis*`, diagnostika z láhve ani části aplikace LARQ.
- Soubor Samsung Health Data SDK (`*.aar`) ani APK, které ho obsahuje, nepatří do repozitáře ani do Releases, licence zakazuje šíření.
- Firmware láhve se nemění. Služby pro nahrání firmwaru (`Ble.isFirmware`) zůstávají vynechané.
- Do láhve se zapisují jen zprávy z tabulky v PROTOKOL.md (dotazy, připomínky, noční klid, hodiny, úsporný režim, spuštění a zastavení čištění), hlídá to `Ble.isAllowed`. Další lze přidat, jen když je význam doložený z kódu aplikace LARQ nebo ze záznamu komunikace. Nikdy nezkoušet zápisy naslepo: víčko řídí UV-C lampu.

# Na co pozor
- Protokol je popsaný v PROTOKOL.md, včetně toho, co na skutečné láhvi ověřené není.
- Láhev měří sama po zavření a měření ukládá do historie s časem. Aplikace historii dotahuje po připojení, měření na pozadí proto není potřeba.
- Čas v historii je v hodinách láhve. Posun se zjišťuje při každém připojení, hodiny se seřizují až po stažení historie (`prepare`), `S.cursor` je v čase láhve.
- Časy v nastavení láhve jsou v UTC. Převádí je `Core.wanted` a `Core.current`, při každém připojení se nastavení porovná a případně obnoví (`apply`).
- Měření se spouštěčem 0 vyvolala aplikace dotazem, do pití se nepočítají.
- `Core.signals` a `Core.rank` používá už jen `nastroje/rozbor.js`.
- Úrovně podle plánu: `S.cfg` drží přání s úrovněmi, do láhve jde vždy jen `Core.effective` pro aktuální skluz.
- Widget (`Widget.kt`) nic nepočítá, pití mu při uložení předá `Core.summary`, kroky `Steps`. Druh určuje `Widget.kind`, ukázky v nabídce jsou `widget_nahled*.xml`. Sám řeší jen půlnoc.
- Nové pole v `S` patří i do `Core.restore`, jinak se při obnově ze zálohy ztratí.
- Dny bez údaje mají v `Core.series` hodnotu null, ne 0. Do průměrů se nepočítají, stejně jako neuzavřený dnešek.
- `Core.usual` je jen kontrola kalibrace (láhev 680 ml), do výpočtu objemu nevstupuje. `S.cal.kept` = uživatel odlišné body přijal.
- `S.white` = uživatel při zkoušce potvrdil bílé bliknutí, volba barvy a jasu se skrývá.
- Změna podpisu APK znamená odinstalaci, předtím je potřeba uložit zálohu.

# Diagnostika
`kondice-diagnostika.zip` (tlačítko Uložit diagnostiku) rozebere `nastroje/rozbor.js`. Obsah:
- `scan.jsonl` a `scan-starsi.jsonl`: jedna událost na řádek, `ts` je čas v ms. Typy `t`: `start`, `adv` (reklamní paket), `services`, `desc` (popisek), `mtu`, `notify`, `ask` (odeslaný dotaz), `value` (`hex`, `push` = oznámení), `err`, `state` (`bond` 12 = spárováno), `seek` (začátek hledání láhve podle názvu), `wake` (láhev se ozvala se zavřenou aplikací), `mark` (značky `krok … začátek/konec` a `kalibrace <ml> začátek/konec`).
- `zaznam.json`: `sluzby`, `kalibrace`, `rozpracovano`, `pozice` (kam je načtená historie), `posunHodin`, `nastaveni` (přání uživatele), `nastaveniLahve` (přečtené z láhve).
- `larq/`: kód aplikace LARQ, jen k místnímu rozboru.

# Další krok
Ověřit na skutečné láhvi okamžité měření, hodiny, kalibraci, načtení na pozadí a nastavení (barva, četnost, noční klid), potom přesnost proti váze (SPEC.md, Hotovo znamená).
