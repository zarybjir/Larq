"""Simulovaná láhev se skutečným protokolem: připojení, kalibrace, neúspěšná kalibrace, pití se spojením
i bez něj, řízený sken. Snímky a záznam do /tmp."""
import os, sys, json, zipfile
from playwright.sync_api import sync_playwright
ROOT=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOCK='''
const RX='6e400003-b5a3-f393-e0a9-e50e24dcca9e';
window.W={rec:[],asked:{},ml:0,on:false,blind:false,noTof:false,sets:[],ignore:false,log:[],saved:null,n:0};
const log=o=>W.rec.push({ts:Date.now(),...o});
document.addEventListener('DOMContentLoaded',()=>{const f=window.event_;window.event_=o=>{if(o.t!='found')log(o);f(o)}});
const E=o=>setTimeout(()=>window.event_(o),50);
const vi=n=>{const o=[];do{o.push(n%128+(n>=128?128:0));n=Math.floor(n/128)}while(n);return o};
const u4=n=>[n&255,n>>>8&255,n>>>16&255,n>>>24], sub=(f,b)=>[f*8+2,...vi(b.length),...b], tx=s=>[...s].map(c=>c.charCodeAt(0));
W.skew=90000;W.ui=0;W.saving=0;W.open=false;const clock=()=>Date.now()-W.skew; // hodiny láhve jdou o 90 s pozadu
const mm=()=>W.blind?90:Math.round(Core.usual(W.ml,680))+(W.off||0)+[0,1,-1,2][W.n++%4];
window.lid=ml=>{W.ml=ml;W.log.push({ts:Math.floor(clock()/1000),k:3,mm:mm()})}; // zavření víčka = láhev změří sama
const send=(id,name,body)=>{const a=name?sub(3,[...sub(1,tx('type.googleapis.com/ResponseGetCap'+name)),...sub(2,body)]):[];
 if(a.length>175)throw Error('odpoved delsi nez 182 B');
 E({t:'value',uuid:RX,hex:[13,...u4(id),16,1,...a].map(x=>x.toString(16).padStart(2,'0')).join(''),push:true,ts:Date.now()})};
function ask(hex){const f=Core.fields(Core.bytes(hex)),id=f[0].value,any=Core.fields(f[1].value),type=String.fromCharCode(...any[0].value).split('/Request')[1],name=type.slice(6);
 W.asked[type]=(W.asked[type]||0)+1; log({t:'ask',hex}); if(!W.on)return;
 if(type[0]=='S'){const ok=()=>E({t:'value',uuid:RX,hex:[13,...u4(id),16,1].map(x=>x.toString(16).padStart(2,'0')).join(''),push:true,ts:Date.now()}),b=[...any[1].value];
  if(name=='TimeSettings'){W.skew=Date.now()-Core.fields(Core.fields(new Uint8Array(b))[0].value)[0].value;return ok()}
  if(name=='PowerSavingMode'){W.saving=b[1];return ok()}
  if(name=='UvActivate'){clearTimeout(W.uv);W.ui=b[1]==3?0:W.open?10:b[1]+2;if(W.ui>2)W.uv=setTimeout(()=>W.ui=0,b[1]==2?60000:20000);return ok()}
  W.sets.push(name);W.setAt=Date.now();if(!W.ignore){let v=[...any[1].value];if(W.noColor&&name[0]=='H')v=sub(1,v.slice(2,v.indexOf(42,18)));W.set[name]=v}return E({t:'value',uuid:RX,hex:[13,...u4(id),16,1].map(x=>x.toString(16).padStart(2,'0')).join(''),push:true,ts:Date.now()})}
 if(W.set[name])send(id,name,W.set[name]);
 if(name=='UiState'&&W.ui%6==0){const r=Core.response(Core_hex('HydroReminderSettings')).set,d=Date.now()-W.setAt;W.ui=!W.mute&&r.state==1&&r.interval==60&&d>=60000&&d%60000<3000?6:0}
 if(name=='UiState')send(id,name,[...(W.ui?[8,W.ui]:[]),...(W.saving?[16,1]:[])]);
 if(name=='TimeSettings')send(id,name,sub(1,[8,...vi(clock())]));
 if(name=='TofState'&&!W.noTof){const d=mm();W.log.push({ts:Math.floor(clock()/1000),k:0,mm:d});send(id,name,sub(1,[13,...u4(d),21,...u4(300)]))}
 if(name=='TofLog'){const q=Core.fields(Core.fields(any[1].value)[0].value),g=n=>(q.find(x=>x.field==n)||{value:0}).value;
  const it=W.log.filter(x=>x.ts>g(1)).slice(0,g(2));
  it.length?send(id,name,it.flatMap(x=>sub(1,[8,...vi(x.ts),...(x.k?[16,x.k]:[]),29,...u4(x.mm),37,...u4(222),45,0,0,64,70]))):send(id)}}
// nastavení, jaké zapisuje LARQ: přizpůsobený interval 2 h, bdění 6:00 až 23:00 v Praze (UTC+1), barva nevyplněná
W.set={HydroReminderSettings:sub(1,[8,2,21,...u4(5*3600),29,...u4(22*3600),37,...u4(7200)]),DoNotDisturbSettings:sub(1,[21,...u4(22*3600),29,...u4(5*3600),37,...u4(15)])};
window.larq=()=>{W.set.HydroReminderSettings=sub(1,[8,2,21,...u4(18000),29,...u4(79200),37,...u4(1800)])};
window.Core_hex=n=>{const a=sub(3,[...sub(1,tx('type.googleapis.com/ResponseGetCap'+n)),...sub(2,W.set[n])]);return [13,1,0,0,0,16,1,...a].map(x=>x.toString(16).padStart(2,'0')).join('')};
window.Android={version:()=>'1',widget(t){W.widget=JSON.parse(t)},pinWidget(n){W.pinned=n},ask,mark(text){log({t:'mark',text})},
 waitFor(a,n){W.waits=[a,n];E({t:'state',s:'connecting'});clearInterval(W.seek);W.seek=setInterval(()=>{if(W.asleep)return;clearInterval(W.seek);if(W.moved)event_({t:'addr',addr:W.moved,changed:true});this.connect(a)},200)},
 scan(){E({t:'scan',on:true});E({t:'found',addr:'AA',name:'LARQ_test',rssi:-50});E({t:'found',addr:'BB',name:'LARQ_jina',rssi:-60})},
 stopScan(){},connect(){E({t:'scan',on:false});E({t:'state',s:'connecting'});setTimeout(()=>{if(W.asleep)return;W.on=true;event_({t:'state',s:'on'});event_({t:'value',uuid:'00002a19-0000-1000-8000-00805f9b34fb',hex:'57',ts:Date.now()});event_({t:'value',uuid:'00002a28-0000-1000-8000-00805f9b34fb',hex:'312e303430',ts:Date.now()})},300)},
 disconnect(){W.on=false;clearInterval(W.seek);E({t:'state',s:'off'})},update(){},save(t){W.saved=t},
 load:()=>localStorage.telefon||'',store:t=>{localStorage.telefon=t;return true},schedule(m,n,from,to){W.minutes=m;W.name=n;W.quiet=[from,to];W.plans=(W.plans||0)+1},background:()=>!!window.POZADI,notes:[],
 notify(...a){this.notes.push(a)},done(ok){W.done=true;W.ok=ok;W.on=false},allowNotices(){E({t:'notices',on:!W.deny})},saveData(t,n){W.backup=[t,n]},openData(){E({t:'restore',text:W.file})}};
'''
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    for scheme in sys.argv[1:] or ('light','dark'):
        c=b.new_context(viewport={'width':410,'height':890},color_scheme=scheme,device_scale_factor=1,timezone_id='Europe/Prague')
        pg=c.new_page(); errs=[]; pg.set_default_timeout(5000); pg.on('pageerror',lambda e:errs.append(str(e)))
        pg.clock.install(time='2026-12-28T10:00:00Z'); pg.add_init_script(MOCK)
        pg.goto('file://'+ROOT+'/app/src/main/assets/index.html')
        shot=lambda n:pg.screenshot(path=f'/tmp/{scheme}-{n}.png')
        def tick(ms):
            for _ in range(0,ms,500): pg.clock.run_for(500)
        def cal():
            pg.click('nav >> text=Láhev'); pg.click('[data-v=kal]'); pg.click('text=Začít')
            for ml in pg.evaluate('Core.plan(S.capacity)'):
                pg.evaluate(f'lid({ml})'); tick(6000)
                if ml==460: shot('krok')
                pg.click('button:has-text("Změřit")'); tick(16000)
                if pg.is_visible('text=Použít přesto'):
                    assert pg.evaluate('W.blind'), 'správné měření se nesmí označit jako odlišné'
                    if ml==0: shot('odlisny')
                    pg.click('text=Použít přesto')
        # cizí zařízení se zapomene
        pg.evaluate("S.bottle={addr:'CC',name:'TV'};event_({t:'state',s:'off',other:true,error:'x'})"); assert pg.evaluate('S.bottle')is None
        pg.click('text=Hledat láhev'); tick(500); shot('vyber'); pg.click('ul button >> nth=0'); tick(1000)
        # světlý režim: měření na dotaz, tmavý: nejdřív neúspěch, potom jen měření po zavření víčka
        if scheme=='dark':
            pg.evaluate('W.blind=true'); cal(); shot('nenalezeno'); pg.evaluate('W.blind=false;W.noTof=true'); pg.click('text=Ukončit'); tick(2000)
        # chybné měření: upozorní, po opakování pokračuje bez označení
        if scheme=='light':
            pg.click('nav >> text=Láhev'); pg.click('[data-v=kal]'); pg.click('text=Začít'); pg.evaluate('W.off=-60;lid(0)'); tick(6000); pg.click('button:has-text("Změřit")'); tick(16000)
            assert pg.is_visible('text=obvykle je to asi 211 mm') and pg.evaluate('draft.i')==0; pg.evaluate('W.off=0'); pg.click('text=Změřit znovu'); tick(16000); assert pg.evaluate('draft.i')==1; pg.click('text=Zrušit')
        cal(); shot('kalibrace'); assert pg.evaluate('S.cal.kept')is None and not pg.is_visible('text=obvykle')
        pg.evaluate('S.cal.points[2].raw+=30;draw()'); assert pg.is_visible('text=Označené body'); shot('kalibrace-odlisna'); pg.click('nav >> text=Dnes'); assert pg.is_visible('text=vypadá nepřesně')
        pg.click('text=Zkontrolovat kalibraci'); pg.click('text=Ponechat bez upozornění'); pg.click('nav >> text=Dnes'); assert not pg.is_visible('text=vypadá nepřesně'); pg.evaluate('S.cal.points[2].raw-=30;delete S.cal.kept;draw()')
        print(scheme,'kalibrace',pg.evaluate('S.cal&&[S.cal.points.map(p=>p.raw),S.cal.error,S.level]'))
        pg.click('nav >> text=Dnes'); tick(6000)
        assert pg.evaluate('S.log.length')==0, 'odlévání při kalibraci se nesmí počítat'
        for ml in(680,665,655,400,400): pg.evaluate(f'lid({ml})'); tick(7000)
        pg.click('nav >> text=Nastavení'); pg.click('text=Odpojit láhev'); tick(500)
        for ml in(680,500,380,250,240,680,480): pg.evaluate(f'lid({ml})'); tick(60000)
        pg.click('nav >> text=Dnes'); pg.click('text=Připojit'); tick(16000)
        drunk=pg.evaluate('S.log.map(x=>x.ml)'); real=25+255+180+120+130+10+200
        print('zaznamy',drunk,'soucet',sum(drunk),'skutecne',real,'zpozdeni zapisu s',pg.evaluate('Math.round((Date.now()-S.log.at(-1).ts)/1000)')); shot('dnes')
        assert abs(sum(drunk)-real)<80
        # nastavení láhve: načtení, změna, uložení, obnova po přepsání, nepotvrzený zápis
        pg.click('nav >> text=Láhev'); shot('lahev-nacteno')
        cfg=lambda:pg.evaluate("({c:Core.current({rem:Core.response(Core_hex('HydroReminderSettings')).set,dnd:Core.response(Core_hex('DoNotDisturbSettings')).set},3600),n:W.sets.length})")
        assert pg.input_value('[data-cfg=every]')=='120' and pg.evaluate('W.sets.length')==0, 'zobrazí se nastavení z láhve, nic se nezapisuje'
        pg.select_option('[data-cfg=every]','90'); pg.click('[aria-label=Zelená]'); pg.click('[data-v="cfg|night|auto"]')
        pg.fill('[data-cfg=from]','22:30'); pg.fill('[data-cfg=to]','07:15')
        pg.click('text=Uložit do láhve'); tick(2000); shot('lahev-ulozeno')
        want={'remind':True,'every':90,'mode':2,'color':[0,1,0],'night':'auto','from':81000,'to':26100}
        got=cfg(); print('nastaveni',got); assert got['c']==want and got['n']==2
        assert pg.evaluate("Core.response(Core_hex('DoNotDisturbSettings')).set.snooze")==15, 'neznámé pole zůstává'
        pg.evaluate("larq()")  # přepsala LARQ
        pg.evaluate('act.disconnect()'); tick(500); pg.click('text=Připojit'); tick(8000); got=cfg(); assert got['c']==want and got['n']==3, got
        pg.evaluate('act.disconnect()'); tick(500); pg.click('text=Připojit'); tick(8000); assert cfg()['n']==3, 'beze změny se nezapisuje'
        pg.evaluate('W.ignore=true'); pg.click('[aria-label=Červená]'); pg.click('text=Uložit do láhve'); tick(2000)
        assert pg.evaluate('S.cfg.color')==[0,1,0] and pg.is_visible('text=nepřijala barvu')
        pg.select_option('[data-cfg=every]','30'); pg.click('text=Uložit do láhve'); tick(2000); shot('lahev-chyba')
        assert pg.evaluate('S.cfg.every')==90 and pg.is_visible('text=nepotvrdila'); pg.evaluate('W.ignore=false;W.noColor=true')
        pg.select_option('[data-cfg=every]','60'); pg.click('text=Uložit do láhve'); tick(2000); shot('lahev-bez-barvy')
        assert pg.is_visible('text=nepřijala barvu') and pg.evaluate('[S.cfg.every,S.cfg.color]')==[60,None] and cfg()['c']['every']==60
        n=cfg()['n']; pg.evaluate('act.disconnect()'); tick(500); pg.click('text=Připojit'); tick(8000); assert cfg()['n']==n
        # úrovně podle plánu: v Praze je po 11. hodině, plán od 7:15 do 22:30
        pg.evaluate('W.noColor=false'); rem=lambda:pg.evaluate("(x=>[x.state,x.interval/60,x.color.slice(0,3).map(v=>Math.round(v*100)/100)])(Core.response(Core_hex('HydroReminderSettings')).set)")
        pg.click('[data-v="cfg|style|plan"]'); late=pg.evaluate('behind(shown())'); print('pozadu',round(late)); assert late<0
        pg.click('text=Uložit do láhve'); tick(2000); assert rem()==[1,120,[0,0,.5]], rem()
        pg.click('text=Přidat úroveň'); assert pg.locator('.level').count()==4
        pg.click('text=Odebrat úroveň'); pg.click('[data-a=openLevel][data-v="2"]'); pg.click('[aria-label=Fialová]'); pg.click('[data-v="level|2|bright|0.5"]'); pg.select_option('[data-level="2:every"]','10')
        pg.click('[data-a=openLevel][data-v="1"]'); pg.fill('[data-level="1:behind"]','500'); pg.dispatch_event('[data-level="1:behind"]','change'); pg.click('text=Uložit do láhve'); tick(500); assert pg.is_visible('text=jiný skluz')
        pg.fill('[data-level="1:behind"]','300'); pg.dispatch_event('[data-level="1:behind"]','change'); pg.click('text=Uložit do láhve'); tick(2000); pg.evaluate('scrollTo(0,0)'); tick(5000); shot('urovne'); pg.evaluate('scrollTo(0,650)'); shot('urovne2')
        # oznámení úrovní: uloží se i bez spojení a zapnou načítání na pozadí
        assert pg.evaluate('[S.phone.sync,W.minutes]')==[30,30]
        pg.evaluate('act.disconnect()'); tick(500); n=cfg()['n']; assert not pg.is_enabled('text=Uložit do láhve')
        pg.click('[data-a=openLevel][data-v="2"]'); pg.select_option('[data-level="2:note"]','15'); pg.click('[data-v="level|2|loud|false"]'); pg.locator('[data-level="2:note"]').scroll_into_view_if_needed(); tick(5000); shot('urovne-oznameni')
        pg.click('text=Uložit oznámení'); tick(500); assert pg.evaluate('[S.cfg.levels[2].note,S.cfg.levels[2].loud]')==[15,False] and cfg()['n']==n
        pg.click('nav >> text=Nastavení'); assert pg.is_visible('text=řídí úrovněmi') and not pg.is_visible('text=Připomenout pití'); pg.click('nav >> text=Láhev')
        pg.click('text=Připojit'); tick(8000)
        # zkouška blikání: barva úrovně, vrácení nastavení, přerušené spojení, láhev bez hlášení
        was=pg.evaluate('JSON.stringify(W.set)'); pg.evaluate("openLevel=1;draw()"); pg.click('text=Vyzkoušet blikání'); tick(3000); assert rem()==[1,1,[.75,.75,0]], rem()
        assert pg.evaluate("Core.response(Core_hex('DoNotDisturbSettings')).set.state")==0 and not pg.is_visible('text=Uložit do láhve'); tick(7000); shot('zkouska')
        tick(125000); shot('zkouska-konec'); assert pg.is_visible('text=nahlásila bliknutí v') and pg.is_visible('text=nastavení je vrácené') and pg.evaluate('JSON.stringify(W.set)')==was and pg.evaluate('S.before')is None
        pg.click('text=Zavřít'); pg.evaluate("act.blink(1)"); tick(5000); pg.evaluate('act.disconnect()'); tick(9000); assert pg.is_visible('text=Spojení se přerušilo') and rem()[1]==1 and pg.evaluate('!!S.before')
        pg.click('text=Připojit'); tick(9000); assert pg.evaluate('S.before')is None and pg.evaluate('JSON.stringify(W.set)')==was; pg.click('text=Zavřít')
        pg.evaluate("W.mute=true;W.ui=11;act.blink(0)"); tick(190000); assert pg.is_visible('text=vlastní kalibrace') and pg.is_visible('text=žádné bliknutí nenahlásila') and pg.evaluate('JSON.stringify(W.set)')==was; pg.click('text=Zavřít'); pg.evaluate("W.ui=0;openLevel=null;draw()")
        # spící láhev: aplikace čeká a připojí se sama, i když láhev změnila adresu
        pg.evaluate('act.disconnect()'); tick(9000); assert pg.evaluate('state')=='off', 'po ručním odpojení se nepřipojuje'
        pg.evaluate('W.asleep=true;scrollTo(0,0)'); pg.click('text=Připojit'); tick(6000); shot('cekani')
        assert pg.is_visible('text=Čekání na láhev') and pg.evaluate('W.waits')==['AA','LARQ_test']; pg.click('text=Zrušit čekání'); tick(500); assert pg.is_visible('text=Vybrat jinou láhev')
        pg.click('text=Připojit'); tick(3000); pg.evaluate("W.moved='A2';W.asleep=false"); tick(9000); assert pg.evaluate('[state,S.bottle.addr]')==['on','A2'] and not pg.is_visible('text=Zrušit čekání')
        # výpadek spojení se obnoví sám
        pg.evaluate("W.on=false;event_({t:'state',s:'off',error:'x'})"); tick(1000); assert pg.evaluate('state')=='off'; tick(9000); assert pg.evaluate('state')=='on'
        keep=pg.evaluate('JSON.stringify(S.log)'); pg.evaluate('S.log=S.log.map(x=>({...x,ml:1}))'); tick(6000); late=pg.evaluate('behind(S.cfg)'); print('pozadu',round(late),rem())
        assert rem()==([1,10,[.3,0,.5]] if late>=500 else [1,60,[.75,.75,0]]), 'úroveň se přepne sama'
        n=cfg()['n']; tick(12000); assert cfg()['n']==n, 'beze změny úrovně se nezapisuje'
        pg.evaluate('j=>{S.log=JSON.parse(j)}',keep); tick(6000); assert rem()==[1,120,[0,0,.5]]
        pg.click('[data-v="cfg|style|one"]'); pg.click('text=Uložit do láhve'); tick(2000); assert rem()[:2]==[2,60]
        # hodiny, úsporný režim, čištění, filtr
        assert pg.evaluate('[Math.abs(W.skew)<2000,W.saving,S.fw]')==[True,1,'1.040']
        pg.click('text=Běžné'); tick(3000); assert pg.is_visible('text=Čištění probíhá'); shot('cisteni')
        pg.click('text=Zastavit čištění'); tick(3000); assert pg.evaluate('W.ui')==0 and pg.is_visible('text=Důkladné')
        pg.click('text=Důkladné'); tick(66000); assert pg.is_visible('text=Čištění skončilo')
        pg.evaluate('W.open=true'); pg.click('text=Běžné'); tick(4000); assert pg.is_visible('#toast:has-text("pojistka")'); pg.evaluate('W.open=false;W.ui=0')
        pg.select_option('[data-filter=type]','essential'); pg.fill('[data-filter=from]','2026-12-27'); pg.dispatch_event('[data-filter=from]','change')
        assert pg.is_visible('text=0,9 z') or pg.is_visible('text=1 z 94 l'); pg.evaluate('scrollTo(0,9999)'); shot('filtr')
        pg.fill('[data-filter=from]','2026-11-01'); pg.dispatch_event('[data-filter=from]','change'); pg.click('nav >> text=Dnes'); assert pg.is_visible('text=brzy potřeba')
        pg.evaluate('scrollTo(0,9999)'); shot('dnes-dny')
        # vybití láhve: hodiny od roku 1970, stará historie je v budoucnosti a nesmí se započítat znovu
        n=pg.evaluate('S.log.length'); pg.evaluate('act.disconnect();W.skew=Date.now()-5000'); tick(500); pg.click('text=Připojit'); tick(8000)
        assert pg.evaluate('[S.log.length,Math.abs(W.skew)<2000]')==[n,True]
        pg.evaluate(f'lid(680)'); tick(7000); pg.evaluate('lid(500)'); tick(7000); assert pg.evaluate('S.log.length')==n+1, 'po vybití se měří dál'
        pg.click('nav >> text=Nastavení'); shot('dia'); pg.click('text=Uložit diagnostiku')
        pg.click('text=Začít sken'); tick(500); shot('sken')
        for n,ml in enumerate((500,500,500,300,680,680)):
            pg.evaluate(f'lid({ml})'); pg.click('button:has-text("Spustit krok")'); tick(9000)
            if n==0: shot('sken-mereni')
            tick(17000)
        shot('sken-hotovo')
        with zipfile.ZipFile(f'/tmp/{scheme}-diagnostika.zip','w') as z:
            z.writestr('zaznam.json',pg.evaluate('W.saved')); z.writestr('scan.jsonl','\n'.join(json.dumps(x) for x in pg.evaluate('W.rec')))
        print('dotazy',pg.evaluate('W.asked'),'chyby',errs,'overflow',pg.evaluate('document.documentElement.scrollWidth>innerWidth'))
        pg.reload(); tick(2000); print('po restartu',pg.evaluate('[S.cal.key,S.log.length,state]'))
        # nápoje, oznámení, pozadí, záloha
        pg.click('nav >> text=Dnes'); sum0=pg.evaluate('Core.total(S.log,Date.now())')
        for kind,ml in(('caj',200),('alkohol',500)): pg.select_option('#addKind',kind); pg.fill('#addMl',str(ml)); pg.click('text=Přidat')
        assert pg.evaluate('Core.total(S.log,Date.now())')==sum0+200 and pg.is_visible('text=200 ml, čaj'); shot('napoje')
        pg.click('nav >> text=Nastavení'); pg.select_option('[data-phone=sync]','0'); shot('nastaveni-vychozi'); assert not pg.is_visible('text=Připomenout pití')
        pg.locator('.sizes').scroll_into_view_if_needed(); pg.evaluate('scrollBy(0,250)'); tick(5000); shot('widget'); pg.click('.sizes >> text=4×1'); assert pg.evaluate('W.pinned=="4x1"&&JSON.stringify(W.widget)===JSON.stringify(Core.summary(S,Date.now()))&&W.widget.level>0')
        pg.select_option('[data-phone=sync]','30'); assert pg.evaluate('[W.minutes,W.name]')==[30,'LARQ_test'] and pg.is_visible('text=nejvýš jednou za 30 minut')
        pg.evaluate('W.deny=true'); pg.select_option('[data-phone=remind]','60'); tick(500); assert pg.evaluate('S.phone.remind')==0 and pg.is_visible('text=nejsou povolená')
        pg.evaluate('W.deny=false'); pg.select_option('[data-phone=remind]','60'); tick(500); pg.check('[data-phone=care]'); tick(500)
        assert pg.evaluate('S.phone')=={'sync':30,'remind':60,'care':True}; pg.evaluate('scrollTo(0,250)'); tick(5000); shot('nastaveni')
        hide=lambda h:pg.evaluate("h=>{Object.defineProperty(document,'hidden',{value:h,configurable:true});document.dispatchEvent(new Event('visibilitychange'))}",h)
        pg.fill('[data-set=goal]','3000'); pg.dispatch_event('[data-set=goal]','change')
        hide(True); tick(500); assert pg.evaluate('state')=='off', 'skrytá aplikace láhev uvolní'
        n=pg.evaluate('S.log.length'); now=pg.evaluate('Date.now()')
        def job(hours,log,extra=''):
            bg=c.new_page(); bg.on('pageerror',lambda e:errs.append(str(e))); bg.clock.install(time=(now+hours*3600000)/1000)
            bg.add_init_script('window.POZADI=true;'+MOCK+f';W.skew=0;W.log={json.dumps(log)};{extra}')
            bg.goto('file://'+ROOT+'/app/src/main/assets/index.html')
            for _ in range(110):
                if bg.evaluate('!!W.done'): break
                bg.clock.run_for(500)
            r=bg.evaluate('[!!W.done&&W.ok===(state==="on"),Android.notes.map(x=>x.slice(0,3)),S.log.length,document.getElementById("view").innerHTML]'); bg.close(); return r
        mm=pg.evaluate('S.cal.points.map(p=>p.raw)'); t=now//1000
        r=job(2,[{'ts':t+1200,'k':3,'mm':mm[-1]},{'ts':t+1800,'k':3,'mm':mm[2]}]); print('pozadi',r[:3],'dnes',pg.evaluate('Core.total(JSON.parse(localStorage.telefon).log,Date.now())'),n)
        assert r[0] and r[2]==n+1 and [x[0] for x in r[1]]==[1,3] and r[3]=='', 'nové pití, po 1,5 h připomínka, opotřebený filtr'
        r=job(2.2,[]); assert r[0] and r[1]==[], 'neopakuje se hned'
        r=job(3.5,[],'W.asleep=true;'); print('mimo dosah',r[1]); assert r[0] and 'nebyla v dosahu' in r[1][0][2]
        r=job(13,[]); assert r[0] and r[1]==[], 'v noci ticho'
        # noční klid se nenačítá, ráno se pití doplní do správných dní
        assert pg.evaluate('[W.quiet,quiet(S.cfg)]')==[[81000,26100],{'from':81000,'to':26100}]
        keep=pg.evaluate('localStorage.telefon'); pg.evaluate('(d=>{d.log.unshift({ts:Date.now()-500*864e5,ml:7},{ts:Date.now()-300*864e5,ml:8});localStorage.telefon=JSON.stringify(d)})(JSON.parse(localStorage.telefon))'); before=pg.evaluate('JSON.parse(localStorage.telefon).log'); at=lambda d,h,m:pg.evaluate('a=>+new Date(2026,11,...a)/1000',[d,h,m])
        u=lambda ml:round(pg.evaluate('ml=>Core.usual(ml,680)',ml))
        hours=(at(29,7,45)*1000-now)/3600000
        r=job(hours,[{'ts':at(28,22,40),'k':3,'mm':u(680)},{'ts':at(28,23,30),'k':3,'mm':u(500)},{'ts':at(29,3,0),'k':3,'mm':u(300)}])
        assert [x['ml'] for x in pg.evaluate('JSON.parse(localStorage.telefon).log')][:2]==[8,before[2]['ml']], 'rok historie zůstává'
        new=pg.evaluate('JSON.parse(localStorage.telefon).log')[len(before)-1:]; print('ráno',[(pg.evaluate('t=>new Date(t).toLocaleString("cs-CZ")',x['ts']),x['ml']) for x in new])
        assert r[0] and [round(x['ts']/1000) for x in new][-2:]==[at(28,23,30),at(29,3,0)] and abs(new[-2]['ml']-180)<15 and abs(new[-1]['ml']-200)<15
        assert pg.evaluate('x=>Math.round(Core.total(JSON.parse(localStorage.telefon).log,x))',at(29,8,0)*1000)==new[-1]['ml'], 'pití po půlnoci patří do nového dne'
        pg.evaluate('t=>{localStorage.telefon=t}',keep)
        hide(False); tick(1500); assert pg.evaluate('S.log.length')==n+1, 'obrazovka převezme data z pozadí'
        plans=pg.evaluate('W.plans'); assert pg.evaluate('save();save();W.plans')==plans, 'beze změny se neplánuje znovu'
        pg.click('nav >> text=Nastavení'); pg.click('text=Uložit zálohu'); assert pg.evaluate('W.backup[1]').startswith('hladina-zaloha-2026-12-29')
        pg.evaluate('act.del(0)')  # hodiny jsou po nočním testu už v dalším dni, seznam Dnes je prázdný
        pg.evaluate("W.file='nesmysl'"); pg.click('text=Obnovit ze zálohy'); tick(500); assert pg.is_visible('text=není záloha')
        pg.evaluate('W.file=W.backup[0]'); pg.click('text=Obnovit ze zálohy'); tick(5000); pg.evaluate('scrollTo(0,600)'); shot('zaloha'); pg.click('button:text-is("Obnovit")'); tick(500)
        assert pg.evaluate('[S.log.length,S.cal.key,S.phone.sync]')==[n+1,'mm',30]
        print('konec, chyby',errs,'overflow',pg.evaluate('document.documentElement.scrollWidth>innerWidth')); assert not errs
