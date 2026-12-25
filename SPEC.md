# Hladina

## Účel
Přesnější měření pití z láhve LARQ Bottle PureVis 2 pro jednoho uživatele.

## Prostředí
Pixel 10 Pro, Android 12+. Nativní obal v Kotlinu kvůli Bluetooth, obrazovky v HTML kvůli snadnému testování. Webová aplikace nestačí: prohlížeč vyžaduje předem známá UUID služeb.

## Data
Vstup: vzdálenost hladiny v mm z historie láhve přes Bluetooth, protokol v PROTOKOL.md. Uložení jen v telefonu. Diagnostika se ukládá do souboru, nikam se neodesílá.

## První verze
- Připojení k láhvi a načtení historie měření, i z doby bez spojení.
- Kalibrace v 7 krocích se známým objemem.
- Záznam napití, rozpoznání doplnění, ruční zápis, denní cíl.
- Řízený sken: šest kroků (klid, náklon, víčko, ubrání, doplnění, čištění), každý se značkou v záznamu.
- Export diagnostiky.
- Aktualizace z GitHubu.

## Mimo rozsah
- Změna firmwaru a nastavení láhve, ovládání UV-C. Do láhve jdou jen čtecí dotazy.

## Hotovo znamená
- [x] Výpočty prochází testy (`node --test`).
- [x] Celý průchod se simulovanou láhví (`nastroje/simulace.py`).
- [x] Rozbor simulovaného záznamu najde signál hladiny (`nastroje/rozbor.js`).
- [x] APK se sestaví v GitHub Actions (verze 1).
- [x] APK se nainstaluje do telefonu (verze 2).
- [x] Sken skutečné láhve je uložený a rozebraný.
- [x] Dotazy se shodují s oficiální knihovnou protobuf a definicí láhve.
- [x] Aplikace se připojí ke skutečné láhvi.
- [ ] Skutečná láhev odpoví na dotazy aplikace.
- [ ] Kalibrace projde na skutečné láhvi.
- [ ] Odchylka proti kuchyňské váze je do 30 ml ve 4 z 5 měření.

## Okrajové případy
- Vzdálenost při kalibraci neodpovídá objemům: hlášení s naměřenými hodnotami.
- Láhev neodpoví na okamžité měření: použije se měření po zavření víčka.
- Hodiny láhve jdou jinak než telefon: čas záznamů se přepočítá.
- Přerušené spojení během kroku skenu: krok se opakuje, rozbor ho vynechá.
- Čtení, které láhev odmítá: zapíše se chyba, po třech pokusech se do odpojení neopakuje.
- Náklon nebo otevřené víčko: hodnota mimo rozsah se nepoužije.
- Kolísání: série měření se zahodí.
- Napití a doplnění mezi dvěma měřeními nejde rozlišit, doplní se ručně.

## Rozhodnutí
- 25. 12. 2026: firmware se nemění, přepočet probíhá v telefonu.
- 25. 12. 2026: protokol je známý z definice v aplikaci LARQ. Aplikace posílá tři čtecí dotazy, hledání signálu v neznámých datech už nepoužívá.
- 25. 12. 2026: hodiny láhve se nenastavují, jen se zjistí jejich posun.
- 25. 12. 2026: záznam se průběžně ukládá do souboru v telefonu (nejvýš 20 MB), aby přežil restart a celou kalibraci. Cizí zařízení v okolí se nezaznamenávají.
- 25. 12. 2026: hodnoty, které v klidu stále rostou nebo klesají, se při kalibraci vyřazují. Dřív se asi v 8 % simulací za senzor považoval čas.

## Později
- Automatické načtení na pozadí. Teď se historie načte po otevření aplikace, měření se tím neztratí.
- Rozpoznání chybných měření podle síly signálu, až budou data.
