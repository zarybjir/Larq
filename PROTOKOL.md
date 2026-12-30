# Protokol láhve LARQ Bottle PureVis 2

Zjištěno 25. 12. 2026 z diagnostiky skutečné láhve (firmware 1.040, hardware 101) a z definice zpráv v aplikaci LARQ 1.11.3 (`cap_ble.proto`, verze 1.13). Sama definice do veřejného repozitáře nepatří.

## Spojení
- Název v reklamním paketu začíná `LARQ_`. Párování není potřeba (stav 10 = nespárováno, data přesto chodí). Aplikace LARQ přes systém páruje jen džbán, láhev nikdy.
- Údaj výrobce v reklamním paketu: `0x59` s textem `CAP`. Podle něj nebo podle názvu Kondice láhev pozná.
- Aplikace LARQ a Kondice mohou být ve stejném telefonu připojené současně. Odpovědi pak dostávají obě, rozlišují se číslem dotazu.
- Služba `6e400001-b5a3-f393-e0a9-e50e24dcca9e`: dotazy se zapisují do `6e400002…` (zápis s potvrzením), odpovědi chodí jako oznámení z `6e400003…`.
- Aplikace LARQ poznává svou láhev podle názvu (je v něm její číslo), adresu bere vždy z nového hledání. Kondice hledá stejně, adresa se může změnit. Dne 29. 12. 2026 na nabíječce hledání s filtrem podle názvu láhev nepřipojilo, seznam bez filtru ji našel. Otevřená aplikace proto filtr nepoužívá.
- Láhev může spát a neozývat se. Podpora LARQ radí probudit ji nabíječkou, uživatelé uvádějí i stisk tlačítka. Projekt larq-tui uvádí spánek asi po 15 sekundách klidu a probuzení klepnutím nebo nakloněním, ověřeno není.
- Baterie: standardní `2a19`, v procentech.

## Zprávy
Holý protobuf bez rámce a kontrolního součtu, nejvýš 182 bajtů.
- Dotaz: 1 = číslo dotazu (fixed32), 2 = `Any` s typem `type.googleapis.com/<název>`.
- Odpověď: 1 = číslo dotazu, 2 = kód (0 chyba, 1 v pořádku, 2 nepodporováno), 3 = `Any`. Prázdná historie přijde bez pole 3.

## Zprávy, které aplikace posílá
| Dotaz | Obsah | Odpověď |
|---|---|---|
| `RequestGetCapTofLog` | 1 = { 1 = od času v s, bez něj (varint), 2 = nejvýš položek (fixed32), 3 = způsob hledání, 0 = podle času } | opakované 1 = { 1 = čas v s, 2 = spouštěč, 3 = vzdálenost v mm (fixed32), 4 = síla signálu (fixed32), 5 = odpor čidla teploty (float) } |
| `RequestGetCapTofState` | prázdný, láhev změří hned | 1 = { 1 = vzdálenost v mm, 2 = síla signálu } |
| `RequestGetCapTimeSettings` | prázdný | 1 = { 1 = čas láhve v ms } |
| `RequestGetCapHydroReminderSettings` | prázdný | 1 = nastavení připomínek |
| `RequestSetCapHydroReminderSettings` | 1 = nastavení připomínek | jen kód |
| `RequestGetCapDoNotDisturbSettings` | prázdný | 1 = nastavení nočního klidu |
| `RequestSetCapDoNotDisturbSettings` | 1 = nastavení nočního klidu | jen kód |
| `RequestGetCapUiState` | prázdný | 1 = stav, 2 = úsporný režim (0 zapnutý, 1 vypnutý) |
| `RequestSetCapTimeSettings` | 1 = { 1 = čas v ms (varint) } | jen kód |
| `RequestSetCapPowerSavingMode` | 1 = 1 (vypnout) | jen kód |
| `RequestSetCapUvActivate` | 1 = 1 běžné, 2 důkladné, 3 zastavit | jen kód |

Spouštěč: 0 dotaz, 1 interval, 2 víčko, 3 zavření krytky, 4 zavření krytky po otevřeném pití.

Stav: 0 zapnuto, 1 závada, 2 až 4 čištění (údržba, běžné, důkladné), 5 spárováno, 6 připomínka, 7 slabá baterie, 8 nabíjení, 9 nabito, 10 pojistka UV, 11 kalibrace, 12 měření, 13 vypínání, 14 tovární reset, 15 vše zhasnuté, 16 zamčeno.

Další zprávy láhev umí, ale aplikace je neposílá. Část z nich mění proud UV-C lampy a ochranné meze, spouští tovární reset nebo režim firmwaru. `Ble.isAllowed` propustí jen zprávy z tabulky.

## Nastavení
- Připomínky: 1 = stav (0 vypnuto, 1 pevný interval, 2 přizpůsobený interval), 2 = začátek, 3 = konec, 4 = interval v s (vše fixed32), 5 = barva { 1 červená, 2 zelená, 3 modrá, 4 průhlednost } (float, 0 až 1).
- Noční klid: 1 = stav (0 vypnuto, 1 stále, 2 podle času), 2 = začátek, 3 = konec, 4 = odklad v minutách (fixed32).
- Světlo jde nastavit jen jako celek: jedna barva, jeden interval. Zpráva pro jednotlivé diody, vzor blikání, animaci ani okamžité rozsvícení v definici není. Průběh blikání (dýchání, pulzování) je pevně ve firmwaru.
- Výrobce uvádí připomínku jako rychlé bílé blikání a měření jako pozvolné bílé (support.livelarq.com, Light Ring behaviors). Barvu ve zprávě firmware možná nepoužívá.
- Jas Kondice mění ztmavením složek barvy, význam čtvrté složky (průhlednost) není ověřený.
- Začátek a konec jsou sekundy dne v UTC, 1 až 86400, půlnoc je 86400. Při změně letního času nebo pásma se musí zapsat znovu.
- Aplikace LARQ nabízí intervaly 30, 60, 90, 120 a 180 minut a zapisuje stav 2. Připomínky omezuje na dobu bdění, noční klid nastavuje na její doplněk.
- Aplikace LARQ při synchronizaci přepisuje časy, interval i stav podle účtu. Barvu ani odklad nemění, v jejím kódu se barva nikde nenastavuje.
- Kondice zapisuje celou zprávu: nejdřív nastavení přečte, změní známá pole, zapíše a čtením ověří.

## Co LARQ dělá při připojení
Seřídí hodiny podle telefonu, vypne úsporný režim, když je zapnutý, a zapíše nastavení z účtu. Kondice dělá totéž, hodiny ale posouvá jen dopředu.

## Firmware
- Láhev má standardní Nordic Secure DFU bez párování: služba `fe59`, charakteristika `8ec90003…`. Zavaděč tohoto typu přijímá jen soubor podepsaný výrobcem.
- Aplikace LARQ zjistí verzi pro daný účet v databázi výrobce, stáhne odtud soubor, ověří kontrolní součet a nahraje ho knihovnou Nordic DFU. Po některých aktualizacích láhev uvede do továrního nastavení.
- Veřejný zdroj souboru není známý.

## Doloženo na skutečné láhvi
- Historie: po zavření přišla měření 173 mm a 170 mm se spouštěčem 3, voda se mezi nimi neměnila. Opakovatelnost je tedy v jednotkách milimetrů.
- Dotazy na prázdnou historii vracejí odpověď bez těla.
- Vlastní kalibrace láhve (stav 11) se v záznamu z 25. 12. 2026 neobjevila. Zpráva pro její spuštění v definici je, aplikace LARQ ji ale neposílá. S kalibrací hladiny v Hladině nesouvisí.
- Čištění hlásí stav 3, probíhající měření stav 12.

## Zatím neověřeno
- `RequestGetCapTofState`: v definici je, ale aplikace LARQ ho neposílá. Když láhev neodpoví, kalibrace použije měření po zavření víčka.
- `RequestGetCapTimeSettings`: odpověď skutečné láhve zatím není zachycená. Bez ní se počítá s nulovým posunem hodin.
- Zápis nastavení: přijetí láhví, skutečná barva, rozdíl mezi pevným a přizpůsobeným intervalem. Význam je jen z definice a z kódu aplikace LARQ.
- Seřízení hodin, vypnutí úsporného režimu a spuštění čištění z Kondice.
- Zkouška blikání: jestli láhev přijme interval 60 s a při bliknutí hlásí stav 6.
- Intervaly kratší než 30 minut a změna jasu.
- Zda noční klid zhasne i světlo při automatickém čištění (každé 2 hodiny, 10 s) a při měření po zavření.

## Proč LARQ měří nepřesně
Vzdálenost převádí na objem jedním obecným polynomem 4. stupně pro danou velikost láhve, bez kalibrace konkrétního kusu.
