# Kondice

## Účel
Přesnější měření pití z láhve LARQ Bottle PureVis 2 pro jednoho uživatele. Plná náhrada aplikace LARQ kromě aktualizace firmwaru.

## Prostředí
Pixel 10 Pro, Android 12+. Nativní obal v Kotlinu kvůli Bluetooth, obrazovky v HTML kvůli snadnému testování. Webová aplikace nestačí: prohlížeč vyžaduje předem známá UUID služeb.

## Data
Vstup: vzdálenost hladiny v mm z historie láhve přes Bluetooth, protokol v PROTOKOL.md. Uložení v telefonu v jednom souboru (`data.json`), zálohu dělá uživatel do souboru nebo telefon přes zálohování Google. Vlastní server ani účet aplikace nemá. Diagnostika se ukládá do souboru, nikam se neodesílá.

## První verze
- Připojení k láhvi a načtení historie měření, i z doby bez spojení.
- Kalibrace v 7 krocích se známým objemem.
- Záznam napití, rozpoznání doplnění, ruční zápis, denní cíl.
- Řízený sken: šest kroků (klid, náklon, víčko, ubrání, doplnění, čištění), každý se značkou v záznamu.
- Nastavení láhve: připomínání blikáním, četnost, barva, noční klid.
- Úrovně blikání podle skluzu za plánem (1 až 5), každá s vlastní barvou, jasem a četností.
- Péče o láhev: seřízení hodin, spuštění a zastavení čištění, sledování filtru, verze firmwaru.
- Přehled posledních 7 dní.
- Načítání na pozadí po 15, 30 nebo 60 minutách, ve výchozím stavu vypnuté.
- Načtení i ve chvíli, kdy se láhev sama ozve, nejvýš jednou za 10 minut.
- Kontrola kalibrace proti obvyklým hodnotám láhve 680 ml: upozornění při měření i u uložené kalibrace.
- Zkouška blikání: na chvíli nastaví připomínku po minutě ve zvolené barvě, sleduje hlášení láhve a vrátí původní nastavení.
- Widgety na ploše: pití (2×1, 2×2, 3×2, 4×1), kroky (2×1, 2×2), pití i kroky (2×1, 3×2, 4×1).
- Oznámení v telefonu: připomínka pití, slabá baterie, filtr. Platí noční klid. Při blikání podle plánu má každá úroveň vlastní četnost oznámení a volbu zvuku.
- Druhy nápojů u ručního zápisu.
- Pohyb: kroky ze senzoru telefonu nebo z Health Connect, aktivity z hodinek přes Health Connect, v osobním sestavení kroky a cvičení přímo ze Samsung Health, ruční zápis cvičení a váhy, denní cíle, cílová váha.
- Grafy pití, kroků, cvičení a váhy za 7 dní, 30 dní, 3 měsíce a rok.
- Záloha a obnova dat.
- Export diagnostiky.
- Aktualizace z GitHubu.

## Mimo rozsah
- Aktualizace firmwaru, proud a doba UV-C lampy, ochranné meze, tovární reset.
- Zápis do zdravotních aplikací, účet na serveru.

## Hotovo znamená
- [x] Výpočty prochází testy (`node --test`).
- [x] Celý průchod se simulovanou láhví (`nastroje/simulace.py`).
- [x] Rozbor simulovaného záznamu najde signál hladiny (`nastroje/rozbor.js`).
- [x] APK se sestaví v GitHub Actions (verze 1).
- [x] APK se nainstaluje do telefonu (verze 2).
- [x] Sken skutečné láhve je uložený a rozebraný.
- [x] Dotazy se shodují s oficiální knihovnou protobuf a definicí láhve.
- [x] Aplikace se připojí ke skutečné láhvi.
- [x] Zápis nastavení se shoduje s oficiální knihovnou protobuf, simulovaná láhev ho přijme a vrátí.
- [x] Úrovně se při simulovaném skluzu samy přepnou a zase vrátí.
- [ ] Osobní sestavení načte v telefonu kroky a cvičení ze Samsung Health, i se zavřenou aplikací.
- [ ] Widget jde přidat na plochu telefonu a mění se po načtení z láhve.
- [ ] Skutečná láhev přijme četnost, barvu a noční klid a chová se podle nich.
- [ ] Skutečná láhev odpoví na dotazy aplikace.
- [ ] Skutečná láhev přijme seřízení hodin a spustí i zastaví čištění.
- [x] Načtení na pozadí, oznámení, záloha a obnova projdou se simulovanou láhví.
- [ ] Načtení na pozadí funguje v telefonu i se zhasnutou obrazovkou a po restartu.
- [ ] Kalibrace projde na skutečné láhvi.
- [ ] Odchylka proti kuchyňské váze je do 30 ml ve 4 z 5 měření.

## Okrajové případy
- Vzdálenost při kalibraci neodpovídá objemům: hlášení s naměřenými hodnotami.
- Láhev neodpoví na okamžité měření: použije se měření po zavření víčka.
- Hodiny láhve jdou jinak než telefon: čas záznamů se přepočítá.
- Přerušené spojení během kroku skenu: krok se opakuje, rozbor ho vynechá.
- Čtení, které láhev odmítá: zapíše se chyba, po třech pokusech se do odpojení neopakuje.
- Láhev nastavení nepotvrdí: hlášení, uložené nastavení se nezmění.
- Nastavení přepíše aplikace LARQ nebo se změní čas na letní: při dalším připojení se obnoví.
- Láhev se vybije a ztratí čas: hodiny se seřídí, stará historie se nezapočítá znovu. Měření mezi vybitím a připojením se ztratí.
- Spojení se při zkoušce blikání přeruší: původní nastavení zůstane uložené a vrátí se při příštím připojení.
- Láhev spí nebo není v dosahu: po hledání aplikace čeká a připojí se, jakmile se láhev ozve.
- Vybrané zařízení není láhev: Kondice se odpojí před prvním čtením a zařízení zapomene.
- Telefon není v dosahu: láhev bliká podle poslední zapsané úrovně.
- Láhev není při načtení na pozadí v dosahu: připomínka to uvede.
- Oznámení nejsou povolená: volba zůstane vypnutá.
- Aplikace se otevře během načtení na pozadí: načtení se ukončí a převezme ho obrazovka.
- Soubor zálohy je poškozený nebo upravený: převezmou se jen platné hodnoty, jinak se odmítne.
- Čištění zablokuje pojistka: hlášení, aby bylo víčko na láhvi.
- Náklon nebo otevřené víčko: hodnota mimo rozsah se nepoužije.
- Kolísání: série měření se zahodí.
- Napití a doplnění mezi dvěma měřeními nejde rozlišit, doplní se ručně.

## Rozhodnutí
- 30. 12. 2026: osobní sestavení čte kroky a cvičení přímo ze Samsung Health přes Samsung Health Data SDK, protože Samsung Health do Health Connect v telefonu uživatele nic nezapisuje. SDK se nesmí šířit a bez partnerství funguje jen ve vývojářském režimu Samsung Health, veřejná verze proto zůstává bez něj. Osobní verzi sestavuje a vydává soukromé repo, aktualizuje se z něj pomocí přístupového tokenu uloženého jen v telefonu. Čísla verzí má od 1000, aby byla vyšší než veřejná.
- 25. 12. 2026: firmware se nemění, přepočet probíhá v telefonu.
- 25. 12. 2026: protokol je známý z definice v aplikaci LARQ. Aplikace posílá tři čtecí dotazy, hledání signálu v neznámých datech už nepoužívá.
- 28. 12. 2026: na přání uživatele aplikace mění připomínky a noční klid láhve. Dřívější omezení jen na čtení tím končí, ostatní zápisy zůstávají blokované.
- 28. 12. 2026: Kondice má aplikaci LARQ nahradit. Přebírá proto seřizování hodin, úsporný režim, čištění a filtr. Dřívější rozhodnutí hodiny nenastavovat a UV neovládat tím končí.
- 28. 12. 2026: hodiny se posouvají jen dopředu a až po stažení historie. Posun zpět by v historii míchal staré a nové záznamy.
- 28. 12. 2026: na pozadí běží stejná stránka jako na obrazovce, aby výpočty nebyly dvakrát. Data smí měnit vždy jen jedna, skrytá aplikace proto láhev uvolní.
- 28. 12. 2026: nealkoholické nápoje se do cíle počítají celé, alkohol vůbec. Koeficienty aplikace LARQ známé nejsou.
- 28. 12. 2026: do zálohy telefonu jde jen `data.json`, ne záznam komunikace.
- 28. 12. 2026: plán rozděluje denní cíl rovnoměrně na dobu mimo noční klid. Úrovně láhev nezná, přepisuje je telefon při načtení, a jen když se úroveň změní.
- 28. 12. 2026: widget ukazuje poslední načtené hodnoty s časem měření, sám se k láhvi nepřipojuje.
- 29. 12. 2026: láhev většinu času spí, pevný interval ji mine. Čekání na název běží v čipu Bluetooth, nápad z projektu albi005/bottle (kód bez licence se nepřebírá).
- 29. 12. 2026: v nočním klidu se na pozadí nenačítá kvůli baterii. Noční měření zůstávají v historii láhve a ráno se stáhnou i s časem.
- 29. 12. 2026: přepočet výrobce slouží jen ke kontrole kalibrace, objem se dál počítá z vlastních bodů.
- 30. 12. 2026: aplikace se jmenuje Kondice (dříve Hladina). Označení balíčku, jméno APK a formát zálohy zůstávají kvůli aktualizacím a starším zálohám.
- 30. 12. 2026: hodinky Samsung se čtou přes Samsung Health a Health Connect.
- 30. 12. 2026: diagnostika kroků (Nastavení → Zdroje pohybu) zapíše do textového souboru syrové záznamy kroků z Health Connect (čas, počet, zdrojová aplikace) a cvičení. Slouží k ověření, jak jemně hodinky přes Samsung Health zapisují, než se rozhodne o slučování dvou zdrojů. Vlastní aplikace v hodinkách by znamenala druhou instalaci a vyšší spotřebu, Samsung Health Data SDK vyžaduje schválení od Samsungu.
- 29. 12. 2026: kroky počítá i senzor telefonu přes Recording API (služby Google Play, první knihovna v aplikaci). Health Connect sám kroky u části telefonů neobsahuje. Vlastní služba by potřebovala stálé oznámení.
- 29. 12. 2026: kroky ve widgetu obnovuje budík po 5 minutách, který telefon nebudí, a jen se zapnutým displejem. Spuštění přesně při rozsvícení by vyžadovalo stále běžící službu. Pravidelná obnova widgetu od Androidu je vypnutá, telefon budila. Načtení po ozvání láhve má odstup 10 minut.
- 29. 12. 2026: kroky ve widgetu se se zavřenou aplikací čtou jen s povolením Androidu pro čtení na pozadí a mimo noční klid.
- 29. 12. 2026: kroky počítá telefon přes Health Connect (Android 14+), ne vlastní služba: funguje i bez běžící aplikace a nevybíjí baterii.
- 29. 12. 2026: výrobce uvádí připomínku jako bílé blikání. Barva zůstává jako pokus, po potvrzení bílé se volba skryje.
- 29. 12. 2026: Kalibrace je v záložce Láhev, v liště ji nahradily Pohyb a Grafy.
- 28. 12. 2026: uložená láhev se hledá podle názvu, ne podle adresy. Výpadek spojení otevřená aplikace obnoví sama.
- 28. 12. 2026: animace a kroužení nejsou, láhev pro ně nemá zprávu.
- 28. 12. 2026: firmware se dál neaktualizuje. Soubor vydává jen server výrobce pro přihlášený účet, volat ho jménem aplikace LARQ se nebude.
- 28. 12. 2026: do láhve se zapisuje, až když uživatel nastavení uloží. Do té doby se jen čte.
- 25. 12. 2026: záznam se průběžně ukládá do souboru v telefonu (nejvýš 20 MB), aby přežil restart a celou kalibraci. Cizí zařízení v okolí se nezaznamenávají.
- 25. 12. 2026: hodnoty, které v klidu stále rostou nebo klesají, se při kalibraci vyřazují. Dřív se asi v 8 % simulací za senzor považoval čas.

## Později
- Nahrání firmwaru ze souboru, pokud bude k dispozici oficiální soubor od výrobce.
- Rozpoznání chybných měření podle síly signálu, až budou data.
