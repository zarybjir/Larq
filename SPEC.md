# Hladina

## Účel
Přesnější měření pití z láhve LARQ Bottle PureVis 2 pro jednoho uživatele.

## Prostředí
Pixel 10 Pro, Android 12+. Nativní obal v Kotlinu kvůli Bluetooth, obrazovky v HTML kvůli snadnému testování. Webová aplikace nestačí: prohlížeč vyžaduje předem známá UUID služeb.

## Data
Vstup: zprávy z láhve přes Bluetooth. Uložení jen v telefonu. Diagnostika se ukládá do souboru, nikam se neodesílá.

## První verze
- Připojení k láhvi a čtení všech údajů, které posílá sama.
- Kalibrace v 7 krocích se známým objemem, signál senzoru se hledá automaticky.
- Záznam napití, rozpoznání doplnění, ruční zápis, denní cíl.
- Export diagnostiky.
- Aktualizace z GitHubu.

## Mimo rozsah
- Změna firmwaru, zápisy do láhve, ovládání UV-C.

## Hotovo znamená
- [x] Výpočty prochází testy (`node --test`).
- [x] Celý průchod se simulovanou láhví (`nastroje/simulace.py`).
- [ ] APK se sestaví v GitHub Actions a nainstaluje.
- [ ] Aplikace se připojí ke skutečné láhvi.
- [ ] Kalibrace najde signál senzoru na skutečné láhvi.
- [ ] Odchylka proti kuchyňské váze je do 30 ml ve 4 z 5 měření.

## Okrajové případy
- Signál se nenajde: hlášení a export diagnostiky.
- Náklon nebo otevřené víčko: hodnota mimo rozsah se nepoužije.
- Kolísání: série měření se zahodí.
- Napití a doplnění mezi dvěma měřeními nejde rozlišit, doplní se ručně.

## Rozhodnutí
- 25. 12. 2026: firmware se nemění, přepočet probíhá v telefonu.
- 25. 12. 2026: první verze do láhve nezapisuje požadavky, protokol není známý.

## Později
- Požadavek na data podle zjištěného protokolu, případně historie z doby bez spojení.
- Měření na pozadí. Teď aplikace měří jen otevřená.
