# Protokol láhve LARQ Bottle PureVis 2

Zjištěno 25. 12. 2026 z diagnostiky skutečné láhve (firmware 1.040, hardware 101) a z definice zpráv v aplikaci LARQ 1.11.3 (`cap_ble.proto`, verze 1.13). Sama definice do veřejného repozitáře nepatří.

## Spojení
- Název v reklamním paketu začíná `LARQ_`. Párování není potřeba (stav 10 = nespárováno, data přesto chodí).
- Aplikace LARQ a Hladina mohou být ve stejném telefonu připojené současně. Odpovědi pak dostávají obě, rozlišují se číslem dotazu.
- Služba `6e400001-b5a3-f393-e0a9-e50e24dcca9e`: dotazy se zapisují do `6e400002…` (zápis s potvrzením), odpovědi chodí jako oznámení z `6e400003…`.
- Baterie: standardní `2a19`, v procentech.

## Zprávy
Holý protobuf bez rámce a kontrolního součtu, nejvýš 182 bajtů.
- Dotaz: 1 = číslo dotazu (fixed32), 2 = `Any` s typem `type.googleapis.com/<název>`.
- Odpověď: 1 = číslo dotazu, 2 = kód (0 chyba, 1 v pořádku, 2 nepodporováno), 3 = `Any`. Prázdná historie přijde bez pole 3.

## Dotazy, které aplikace posílá
| Dotaz | Obsah | Odpověď |
|---|---|---|
| `RequestGetCapTofLog` | 1 = { 1 = od času v s, bez něj (varint), 2 = nejvýš položek (fixed32), 3 = způsob hledání, 0 = podle času } | opakované 1 = { 1 = čas v s, 2 = spouštěč, 3 = vzdálenost v mm (fixed32), 4 = síla signálu (fixed32), 5 = odpor čidla teploty (float) } |
| `RequestGetCapTofState` | prázdný, láhev změří hned | 1 = { 1 = vzdálenost v mm, 2 = síla signálu } |
| `RequestGetCapTimeSettings` | prázdný | 1 = { 1 = čas láhve v ms } |

Spouštěč: 0 dotaz, 1 interval, 2 víčko, 3 zavření krytky, 4 zavření krytky po otevřeném pití.

Další zprávy láhev umí, ale aplikace je neposílá. Část z nich mění nastavení, spouští UV-C lampu, tovární reset nebo režim firmwaru. `Ble.isQuestion` propustí jen tři dotazy z tabulky.

## Doloženo na skutečné láhvi
- Historie: po zavření přišla měření 173 mm a 170 mm se spouštěčem 3, voda se mezi nimi neměnila. Opakovatelnost je tedy v jednotkách milimetrů.
- Dotazy na prázdnou historii vracejí odpověď bez těla.
- Čištění hlásí stav 3, probíhající měření stav 12.

## Zatím neověřeno
- `RequestGetCapTofState`: v definici je, ale aplikace LARQ ho neposílá. Když láhev neodpoví, kalibrace použije měření po zavření víčka.
- `RequestGetCapTimeSettings`: odpověď skutečné láhve zatím není zachycená. Bez ní se počítá s nulovým posunem hodin.

## Proč LARQ měří nepřesně
Vzdálenost převádí na objem jedním obecným polynomem 4. stupně pro danou velikost láhve, bez kalibrace konkrétního kusu.
