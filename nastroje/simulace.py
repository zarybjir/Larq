"""Simulovaná láhev v prohlížeči: párování, kalibrace, neúspěšná kalibrace, den pití, řízený sken. Snímky a záznam do /tmp."""
import os, json, zipfile
from playwright.sync_api import sync_playwright
ROOT=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOCK='''
window.W={rec:[],ml:0,on:false,blind:false,k:0,saved:null};
const vi=n=>{const o=[];do{o.push(n%128+(n>=128?128:0));n=Math.floor(n/128)}while(n);return o};
const hx=a=>a.map(x=>x.toString(16).padStart(2,'0')).join('');
const log=o=>W.rec.push({ts:Date.now(),...o});
const E=o=>setTimeout(()=>window.event_(o),50);
document.addEventListener('DOMContentLoaded',()=>{const f=window.event_;window.event_=o=>{if(o.t!='found')log(o);f(o)}});
window.Android={version:()=>'1',mark(text){log({t:'mark',text})},scan(){E({t:'scan',on:true});E({t:'found',addr:'AA',name:'LARQ Bottle',rssi:-50});E({t:'found',addr:'BB',name:'TV',rssi:-40})},
 stopScan(){},connect(){E({t:'scan',on:false});E({t:'state',s:'connecting'});setTimeout(()=>{W.on=true;event_({t:'state',s:'on'});event_({t:'value',uuid:'00002a19-0000-1000-8000-00805f9b34fb',hex:'57',ts:Date.now()})},300)},
 disconnect(){W.on=false;E({t:'state',s:'off'})},update(){},save(t){W.saved=t}};
setInterval(()=>{if(!W.on)return;const d=W.blind?90:Math.round(230-0.2*W.ml-0.00008*W.ml*W.ml)+[0,1,-1][W.k%3];W.k++;
 const i=[8,...vi(d),16,21];event_({t:'value',uuid:'abcd0001-1111-2222-3333-444455556666',hex:hx([8,...vi(Math.floor(Date.now()/1000)),18,i.length,...i,24,...vi(W.k)]),ts:Date.now()})},2000);
'''
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    for scheme in('light','dark'):
        c=b.new_context(viewport={'width':410,'height':890},color_scheme=scheme,device_scale_factor=1)
        pg=c.new_page(); errs=[]; pg.on('pageerror',lambda e:errs.append(str(e)))
        pg.clock.install(); pg.add_init_script(MOCK)
        pg.goto('file://'+ROOT+'/app/src/main/assets/index.html')
        shot=lambda n:pg.screenshot(path=f'/tmp/{scheme}-{n}.png')
        def tick(ms): pg.clock.run_for(ms)
        def cal():
            pg.click('nav >> text=Kalibrace'); pg.click('text=Začít')
            for ml in pg.evaluate('Core.plan(S.capacity)'):
                pg.evaluate(f'W.ml={ml}'); 
                if ml==460: shot('krok')
                pg.click('button:has-text("Změřit")'); tick(12500)
        pg.click('text=Hledat láhev'); tick(100); shot('vyber'); pg.click('ul button >> nth=0'); tick(500)
        if scheme=='dark':
            pg.evaluate('W.blind=true'); cal(); shot('nenalezeno'); pg.evaluate('W.blind=false'); pg.click('text=Ukončit')
        cal(); shot('kalibrace')
        print(scheme,pg.evaluate('[S.cal&&S.cal.key,S.cal&&S.cal.error,S.level]'))
        pg.click('nav >> text=Dnes')
        for ml in(680,665,655,400,400,680,250): pg.evaluate(f'W.ml={ml}'); tick(20000)
        print(pg.evaluate('[S.log.map(x=>x.ml),S.level]'),'skutecne 25+255+430=710'); shot('dnes')
        pg.click('nav >> text=Diagnostika'); shot('dia'); pg.click('text=Uložit diagnostiku'); print(len(pg.evaluate('W.saved')),errs)
        print('overflow',pg.evaluate('document.documentElement.scrollWidth>innerWidth'))
        pg.click('text=Začít sken'); tick(100); shot('sken')
        for n,ml in enumerate((500,500,500,300,680,680)):
            pg.evaluate(f'W.ml={ml}'); pg.click('button:has-text("Spustit krok")'); tick(9000)
            if n==0: shot('sken-mereni')
            tick(17000)
        shot('sken-hotovo'); print(pg.inner_text('main section >> nth=0'))
        with zipfile.ZipFile(f'/tmp/{scheme}-diagnostika.zip','w') as z:
            z.writestr('zaznam.json',pg.evaluate('W.saved')); z.writestr('scan.jsonl','\n'.join(json.dumps(x) for x in pg.evaluate('W.rec')))
        print('chyby',errs,'overflow',pg.evaluate('document.documentElement.scrollWidth>innerWidth'))
        pg.reload(); tick(600); print('po restartu',pg.evaluate('[S.cal.key,S.log.length,state]'))
