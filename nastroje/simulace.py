"""Simulovaná láhev se skutečným protokolem: připojení, kalibrace, neúspěšná kalibrace, pití se spojením
i bez něj, řízený sken. Snímky a záznam do /tmp."""
import os, json, zipfile
from playwright.sync_api import sync_playwright
ROOT=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOCK='''
const RX='6e400003-b5a3-f393-e0a9-e50e24dcca9e';
window.W={rec:[],asked:{},ml:0,on:false,blind:false,noTof:false,log:[],saved:null,n:0};
const log=o=>W.rec.push({ts:Date.now(),...o});
document.addEventListener('DOMContentLoaded',()=>{const f=window.event_;window.event_=o=>{if(o.t!='found')log(o);f(o)}});
const E=o=>setTimeout(()=>window.event_(o),50);
const vi=n=>{const o=[];do{o.push(n%128+(n>=128?128:0));n=Math.floor(n/128)}while(n);return o};
const u4=n=>[n&255,n>>>8&255,n>>>16&255,n>>>24], sub=(f,b)=>[f*8+2,...vi(b.length),...b], tx=s=>[...s].map(c=>c.charCodeAt(0));
const clock=()=>Date.now()-90000; // hodiny láhve jdou o 90 s pozadu
const mm=()=>W.blind?90:Math.round(230-0.2*W.ml-0.00008*W.ml*W.ml)+[0,1,-1,2][W.n++%4];
window.lid=ml=>{W.ml=ml;W.log.push({ts:Math.floor(clock()/1000),k:3,mm:mm()})}; // zavření víčka = láhev změří sama
const send=(id,name,body)=>{const a=name?sub(3,[...sub(1,tx('type.googleapis.com/ResponseGetCap'+name)),...sub(2,body)]):[];
 if(a.length>175)throw Error('odpoved delsi nez 182 B');
 E({t:'value',uuid:RX,hex:[13,...u4(id),16,1,...a].map(x=>x.toString(16).padStart(2,'0')).join(''),push:true,ts:Date.now()})};
function ask(hex){const f=Core.fields(Core.bytes(hex)),id=f[0].value,any=Core.fields(f[1].value),name=String.fromCharCode(...any[0].value).split('RequestGetCap')[1];
 W.asked[name]=(W.asked[name]||0)+1; log({t:'ask',hex}); if(!W.on)return;
 if(name=='TimeSettings')send(id,name,sub(1,[8,...vi(clock())]));
 if(name=='TofState'&&!W.noTof){const d=mm();W.log.push({ts:Math.floor(clock()/1000),k:0,mm:d});send(id,name,sub(1,[13,...u4(d),21,...u4(300)]))}
 if(name=='TofLog'){const q=Core.fields(Core.fields(any[1].value)[0].value),g=n=>(q.find(x=>x.field==n)||{value:0}).value;
  const it=W.log.filter(x=>x.ts>g(1)).slice(0,g(2));
  it.length?send(id,name,it.flatMap(x=>sub(1,[8,...vi(x.ts),...(x.k?[16,x.k]:[]),29,...u4(x.mm),37,...u4(222),45,0,0,64,70]))):send(id)}}
window.Android={version:()=>'1',ask,mark(text){log({t:'mark',text})},
 scan(){E({t:'scan',on:true});E({t:'found',addr:'AA',name:'LARQ_test',rssi:-50});E({t:'found',addr:'BB',name:'TV',rssi:-40})},
 stopScan(){},connect(){E({t:'scan',on:false});E({t:'state',s:'connecting'});setTimeout(()=>{W.on=true;event_({t:'state',s:'on'});event_({t:'value',uuid:'00002a19-0000-1000-8000-00805f9b34fb',hex:'57',ts:Date.now()})},300)},
 disconnect(){W.on=false;E({t:'state',s:'off'})},update(){},save(t){W.saved=t}};
'''
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    for scheme in('light','dark'):
        c=b.new_context(viewport={'width':410,'height':890},color_scheme=scheme,device_scale_factor=1)
        pg=c.new_page(); errs=[]; pg.on('pageerror',lambda e:errs.append(str(e)))
        pg.clock.install(); pg.add_init_script(MOCK)
        pg.goto('file://'+ROOT+'/app/src/main/assets/index.html')
        shot=lambda n:pg.screenshot(path=f'/tmp/{scheme}-{n}.png')
        def tick(ms):
            for _ in range(0,ms,500): pg.clock.run_for(500)
        def cal():
            pg.click('nav >> text=Kalibrace'); pg.click('text=Začít')
            for ml in pg.evaluate('Core.plan(S.capacity)'):
                pg.evaluate(f'lid({ml})'); tick(6000)
                if ml==460: shot('krok')
                pg.click('button:has-text("Změřit")'); tick(16000)
        pg.click('text=Hledat láhev'); tick(500); shot('vyber'); pg.click('ul button >> nth=0'); tick(1000)
        # světlý režim: měření na dotaz, tmavý: nejdřív neúspěch, potom jen měření po zavření víčka
        if scheme=='dark':
            pg.evaluate('W.blind=true'); cal(); shot('nenalezeno'); pg.evaluate('W.blind=false;W.noTof=true'); pg.click('text=Ukončit')
        cal(); shot('kalibrace')
        print(scheme,'kalibrace',pg.evaluate('S.cal&&[S.cal.points.map(p=>p.raw),S.cal.error,S.level]'))
        pg.click('nav >> text=Dnes'); tick(6000)
        assert pg.evaluate('S.log.length')==0, 'odlévání při kalibraci se nesmí počítat'
        for ml in(680,665,655,400,400): pg.evaluate(f'lid({ml})'); tick(7000)
        pg.click('nav >> text=Diagnostika'); pg.click('text=Odpojit láhev'); tick(500)
        for ml in(680,500,380,250,240,680,480): pg.evaluate(f'lid({ml})'); tick(60000)
        pg.click('nav >> text=Dnes'); pg.click('text=Připojit'); tick(16000)
        drunk=pg.evaluate('S.log.map(x=>x.ml)'); real=25+255+180+120+130+10+200
        print('zaznamy',drunk,'soucet',sum(drunk),'skutecne',real,'zpozdeni zapisu s',pg.evaluate('Math.round((Date.now()-S.log.at(-1).ts)/1000)')); shot('dnes')
        assert abs(sum(drunk)-real)<80
        pg.click('nav >> text=Diagnostika'); shot('dia'); pg.click('text=Uložit diagnostiku')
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
