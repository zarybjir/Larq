"""Pohyb, váha a grafy v prohlížeči: povolení kroků, zápisy, cíle, grafy, obnova ze zálohy. Snímky do /tmp."""
import os, sys
from playwright.sync_api import sync_playwright
ROOT=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MOCK='''
window.W={state:'ask',days:{},reads:0};const E=o=>setTimeout(()=>window.event_(o),20);
window.Android={version:()=>'1',load:()=>localStorage.telefon||'',store:t=>{localStorage.telefon=t;return true},schedule(){},widget(){},background:()=>false,mark(){},
 stepsInfo:()=>JSON.stringify({phone:W.phone||'none',health:W.state,always:W.always||'ask',counts:!!W.counts,samsung:W.samsung,moves:W.state==='none'?'none':W.moves||'ask'}),countSteps(on){if(on&&W.denyCount)return E({t:'steps',state:'ask',denied:true});W.phone=on?'on':'off';this.steps(30)},appSettings(){W.app=true},pinWidget(n){W.pinned=n},steps(n){W.reads++;E(W.fail?{t:'steps',error:'x'}:{t:'steps',state:'on',days:W.days})},
 allowSteps(){if(!W.deny){W.state='on';W.moves='on';W.always=W.old?'none':'on'}W.deny?E({t:'steps',state:'ask'}):this.steps(30)},stepsSettings(){W.opened=true},openHealth(){W.health=true},
 samsung(on){if(on&&W.denyS)E({t:'say',text:'Čtení ze Samsung Health není povolené.'});else W.samsung={state:on?'on':'ask',steps:on,moves:on};this.steps(30)},
 updateAccess:()=>W.access||'none',saveToken(t){W.token=t;W.access=t?'on':'ask'},update(){W.updated=true},
 stepsDiag(){W.diag=true},saveData(t){W.backup=t},openData(){E({t:'restore',text:W.file})},disconnect(){}};
'''
FILL='''()=>{const day=86400000,now=Date.now(),r=i=>((i*7919)%101)/101;
 for(let i=1;i<300;i++){const t=now-i*day;S.log.push({ts:t,ml:Math.round(1300+r(i)*1200)});if(i%3)S.moves.push({ts:t,min:Math.round(15+r(i+5)*50),kind:['beh','kolo','joga'][i%3]});
  if(i%4==1)S.weight.push({ts:t,kg:Math.round((80+i*.025+r(i+9)*.8)*10)/10});S.steps[Core.dayKey(t)]=Math.round(3500+r(i+2)*8500)}
 S.log.push({ts:now,ml:900});save();draw()}'''
with sync_playwright() as p:
    b=p.chromium.launch(channel='chrome')
    for scheme in sys.argv[1:] or ('light','dark'):
        c=b.new_context(viewport={'width':410,'height':890},color_scheme=scheme,device_scale_factor=1,timezone_id='Europe/Prague',has_touch=True)
        pg=c.new_page(); errs=[]; pg.set_default_timeout(5000); pg.on('pageerror',lambda e:errs.append(str(e)))
        pg.clock.install(time='2026-12-28T14:00:00Z'); pg.add_init_script(MOCK); pg.goto('file://'+ROOT+'/app/src/main/assets/index.html')
        shot=lambda n:pg.screenshot(path=f'/tmp/{scheme}-{n}.png',full_page=True)
        wide=lambda:pg.evaluate('document.documentElement.scrollWidth>innerWidth')
        go=lambda n:pg.click(f'nav >> text={n}')
        assert not pg.is_visible('text=Cvičení'), 'bez údajů Dnes pohyb neukazuje'
        go('Grafy'); assert pg.locator('text=nejsou žádné údaje').count()==4
        # povolení: odmítnuté, potom udělené
        go('Pohyb'); assert pg.evaluate('W.reads')==0; pg.evaluate('W.deny=true'); pg.click('button:has-text("Číst z Health Connect")'); pg.clock.run_for(100)
        pg.click('button:has-text("Otevřít povolení Health")'); assert pg.evaluate('W.opened')
        pg.evaluate("W.state='on';readSteps()"); pg.clock.run_for(100); assert pg.is_visible('text=dnes žádné kroky nejsou') and pg.is_visible('text=Samsung Health'); pg.evaluate('W.counts=true;draw()'); assert pg.is_visible('text=až od udělení povolení'); pg.click('text=Otevřít Health Connect'); assert pg.evaluate('W.health')
        pg.evaluate("W.days={'2026-12-28':6420,'2026-12-27':9100}"); pg.click('text=Načíst znovu'); pg.clock.run_for(100); assert pg.is_visible('text=z 8 000')
        pg.evaluate('W.fail=true;readSteps()'); pg.clock.run_for(100); assert pg.is_visible('text=nepodařilo načíst: x') and '${' not in pg.inner_text('body') and pg.is_visible('text=z 8 000'); pg.evaluate('W.fail=false;readSteps()'); pg.clock.run_for(100)
        # widgety: kroky na pozadí odmítnuté, udělené, nedostupné
        pg.evaluate("alwaysAsked=false"); go('Nastavení'); box=pg.locator('#widgety'); box.scroll_into_view_if_needed(); assert 'jen při otevření' in box.inner_text(); pg.screenshot(path=f'/tmp/{scheme}-widgety.png',full_page=True)
        for n,want in((0,'2x1'),(4,'kroky-2x1'),(6,'oboji-2x1'),(8,'oboji-4x1')): box.locator('.sizes button').nth(n).click(); assert pg.evaluate('W.pinned')==want
        pg.evaluate('W.deny=true'); pg.click('text=Povolit obnovu na pozadí'); pg.clock.run_for(100); pg.evaluate('W.opened=false'); box.locator('text=Otevřít povolení').click(); assert pg.evaluate('W.opened')
        pg.evaluate('W.deny=false;act.allowSteps()'); pg.clock.run_for(100); assert 'po 5 až 10 minutách' in box.inner_text() and not box.locator('text=povolení').count()
        pg.evaluate("W.always='ask';readSteps()"); pg.clock.run_for(100); assert 'Chybí druhé' in box.inner_text(), 'změna povolení mimo aplikaci se projeví'; box.screenshot(path=f'/tmp/{scheme}-chybi.png'); pg.evaluate("W.always='none';draw()"); assert 'tento telefon neumí' in box.inner_text(); pg.evaluate("W.state='none';draw()"); assert box.locator('.sizes').count()==1; pg.evaluate("W.state='on';W.always='on'"); go('Pohyb')
        # senzor telefonu: odmítnutý, zapnutý, vypnutý
        pg.clock.run_for(100)
        pg.evaluate("saved=JSON.stringify(S.steps);days=W.days;S.steps={};W.days={};W.phone='off';W.state='ask';W.denyCount=true;stepsAsked=false;draw()"); shot('senzor')
        assert pg.is_visible('text=i když je aplikace zavřená'); pg.click('button:has-text("Počítat kroky senzorem")'); pg.clock.run_for(100); pg.click('text=Otevřít nastavení aplikace'); assert pg.evaluate('W.app')
        pg.evaluate("W.denyCount=false;countDenied=false;draw()"); pg.click('button:has-text("Počítat kroky senzorem")'); pg.clock.run_for(100); assert pg.is_visible('text=Počítání senzorem je zapnuté')
        pg.evaluate("W.days={'2026-12-28':4200}"); pg.click('text=Načíst znovu'); pg.clock.run_for(100); assert pg.evaluate("S.steps['2026-12-28']")==4200
        go('Nastavení'); z=pg.locator('#zdroje'); assert 'zapnuto' in z.inner_text() and 'není povolené' in z.inner_text() and 'jen se zapnutým displejem' in pg.inner_text('#widgety'); z.screenshot(path=f'/tmp/{scheme}-zdroje.png')
        pg.evaluate("W.state='on';draw()"); assert 'Uložit diagnostiku kroků' in z.inner_text(); z.locator('text=Uložit diagnostiku kroků').click(); assert pg.evaluate('W.diag'); pg.evaluate("W.state='ask';draw()")
        z.locator('text=Vypnout počítání').click(); pg.clock.run_for(100); assert 'vypnuto' in z.inner_text() and 'viz níže' in pg.inner_text('#widgety')
        pg.evaluate("W.state='on';W.days={};draw()"); go('Pohyb'); pg.clock.run_for(100); pg.evaluate("S.steps={};draw()"); assert pg.is_visible('text=dnes žádné kroky nejsou') and pg.is_visible('text=Počítat kroky senzorem')
        pg.evaluate("W.phone='none';W.days=days;S.steps=JSON.parse(saved);draw()")
        # aktivity z hodinek: povolení, načtení, smazání se nevrátí, chyba
        pg.evaluate("W.moves='ask';stepsAsked=false;draw()"); pg.click('button:has-text("Načítat aktivity")'); pg.clock.run_for(100); assert not pg.is_visible('text=Načítat aktivity')
        pg.evaluate("list=[{id:'a-1',app:'s',ts:Date.now()-36e5,end:Date.now()-18e5,type:33},{id:'a-2',app:'s',ts:Date.now()-72e5,end:Date.now()-66e5,type:53}];give=()=>window.event_({t:'moves',from:Date.now()-2592e6,list});give()"); shot('hodinky')
        assert 'Běh, 30 min' in pg.inner_text('#view') and pg.locator('.tag:has-text("načteno")').count()==2 and pg.evaluate('minutes()')==40
        pg.locator('[data-a=drop]').first.click(); pg.evaluate('give()'); assert pg.evaluate('S.moves.map(x=>x.id)')==['a-2'] and pg.evaluate('S.hidden')==['a-1']
        pg.evaluate("window.event_({t:'moves',error:'x'})"); assert pg.is_visible('text=Aktivity se nepodařilo načíst: x') and pg.evaluate('S.moves.length')==1; pg.evaluate("list=[];give()"); assert pg.evaluate('S.moves.length')==0
        # Samsung Health přes SDK: verze bez SDK ho nenabízí, odmítnutí, připojení, odpojení, chybějící aplikace
        assert not pg.locator('text=Číst ze Samsung Health').count(); go('Nastavení'); assert 'Samsung Health:' not in z.inner_text()
        pg.clock.run_for(100); pg.evaluate("keep=[W.state,W.moves,JSON.stringify(S.steps),W.days];W.state='none';W.moves='none';W.days={};S.steps={};W.samsung={state:'ask'};W.denyS=true;draw()"); go('Pohyb'); shot('samsung')
        pg.locator('button:has-text("Číst ze Samsung Health")').first.click(); pg.clock.run_for(100); assert pg.is_visible('text=není povolené') and pg.locator('text=Číst ze Samsung Health').count()==2
        pg.evaluate("W.denyS=false;W.days={'2026-12-28':5150}"); pg.locator('button:has-text("Číst ze Samsung Health")').first.click(); pg.clock.run_for(100); assert pg.evaluate("S.steps['2026-12-28']")==5150 and not pg.locator('text=Číst ze Samsung Health').count()
        go('Nastavení'); assert 'čtení kroků a cvičení je povolené' in z.inner_text() and 'po 5 až 10 minutách' in pg.inner_text('#widgety') and not wide(); z.screenshot(path=f'/tmp/{scheme}-zdroje-samsung.png')
        z.locator('text=Odpojit Samsung Health').click(); pg.clock.run_for(100); assert 'nepřipojeno' in z.inner_text(); pg.evaluate("W.samsung={state:'missing'};draw()"); assert 'v telefonu není' in z.inner_text() and not z.locator('button:has-text("Samsung")').count()
        # aktualizace osobní verze: bez tokenu, uložený, smazaný; veřejná verze token nechce
        assert not pg.locator('#token').count(); pg.evaluate("W.access='ask';draw()"); assert not pg.is_visible('text=Zkontrolovat aktualizaci') and not wide(); pg.locator('section:has(#token)').screenshot(path=f'/tmp/{scheme}-token.png')
        pg.click('text=Uložit token'); assert pg.is_visible('text=Vložte přístupový token'); pg.fill('#token',' abc '); pg.click('text=Uložit token'); assert pg.evaluate('W.token')=='abc'; pg.click('text=Zkontrolovat aktualizaci'); assert pg.evaluate('W.updated')
        pg.click('text=Smazat přístupový token'); assert pg.is_visible('#token'); pg.evaluate("W.access='none';draw()")
        pg.evaluate("W.samsung=undefined;[W.state,W.moves]=keep;S.steps=JSON.parse(keep[2]);W.days=keep[3];draw()"); go('Pohyb'); pg.clock.run_for(100)
        # cvičení: chyba, dnešek, starší den, budoucí den; psaní přežije překreslení
        pg.click('text=Přidat cvičení'); assert pg.is_visible('text=od 1 do 1440') and pg.evaluate('S.moves.length')==0
        pg.focus('[data-entry=min]'); pg.keyboard.type('4'); pg.evaluate('draw()'); pg.keyboard.type('5'); assert pg.input_value('[data-entry=min]')in('45','54'), pg.input_value('[data-entry=min]')
        pg.fill('[data-entry=min]','45'); pg.select_option('[data-entry=kind]','beh'); pg.click('text=Přidat cvičení'); assert pg.is_visible('text=Běh, 45 min') and pg.evaluate('minutes()')==45
        pg.fill('[data-entry=min]','20'); pg.fill('[data-entry=moveDay]','2026-12-26'); pg.click('text=Přidat cvičení'); assert pg.evaluate('[minutes(),S.moves.length]')==[45,2]
        pg.evaluate("entry={min:'5',moveDay:'2026-12-30'};act.addMove()"); assert pg.is_visible('text=nebo dřívější datum') and pg.evaluate('S.moves.length')==2; pg.evaluate('entry={};draw()')
        # váha s čárkou
        pg.fill('[data-entry=kg]','80,46'); pg.click('text=Zapsat váhu'); pg.fill('[data-entry=kg]','81'); pg.fill('[data-entry=kgDay]','2026-12-20'); pg.click('text=Zapsat váhu')
        assert pg.evaluate('S.weight.map(x=>x.kg)')==[80.5,81] and pg.is_visible('text=Od předchozího vážení −0,5 kg.'), pg.evaluate('S.weight')
        pg.evaluate("entry={kg:'8'};act.addWeight();entry={}"); assert pg.evaluate('S.weight.length')==2
        # cíle
        pg.click('text=Upravit cíle')
        for k,v in(('steps','9000'),('move','40'),('weight','78,5')): pg.fill(f'[data-target={k}]',v); pg.dispatch_event(f'[data-target={k}]','change')
        pg.evaluate("document.querySelector('[data-target=steps]').focus();document.activeElement.value='77';W.counts=!W.counts;readSteps()"); pg.clock.run_for(100); assert pg.input_value('[data-target=steps]')=='77', 'rozepsané číslo zůstane'; pg.evaluate('document.activeElement.blur();readSteps()'); pg.clock.run_for(100); assert pg.input_value('[data-target=steps]')=='9000'
        assert pg.evaluate('S.target')=={'steps':9000,'move':40,'weight':78.5}; pg.fill('[data-target=steps]','5'); pg.dispatch_event('[data-target=steps]','change'); assert pg.evaluate('S.target.steps')==9000
        go('Pohyb'); assert pg.is_visible('text=Do cíle −2 kg.'); shot('pohyb'); assert not wide()
        go('Dnes'); assert pg.is_visible('text=6 420'); shot('dnes-pohyb'); assert not wide()
        go('Pohyb'); pg.locator('[data-a=drop][data-v="moves:1"]').click(); assert pg.evaluate('S.moves.length')==1
        # grafy
        pg.evaluate(FILL); go('Grafy')
        for n,name in((7,'7 dní'),(30,'30 dní'),(91,'3 měsíce'),(364,'Rok')):
            pg.click(f'.seg >> text={name}'); assert pg.locator('svg.chart').count()==4 and not wide() and 'NaN' not in pg.inner_html('#view'), n; shot(f'grafy-{n}')
            pg.evaluate("document.querySelector('[data-chart=steps]').scrollIntoView({block:'center'})"); box=pg.locator('[data-chart=steps]').bounding_box(); pg.touchscreen.tap(box['x']+box['width']*.6,box['y']+box['height']/2)
            assert 'Průměr bez' not in pg.inner_text('#read-steps'); print(scheme,n,'|',pg.inner_text('#read-steps').replace('\n',' '),'|',pg.inner_text('#read-water').replace('\n',' '),'|',pg.inner_text('#read-weight').replace('\n',' '))
        pg.click('.seg >> text=7 dní'); pg.evaluate("document.querySelector('[data-chart=steps]').scrollIntoView({block:'center'})"); box=pg.locator('[data-chart=steps]').bounding_box(); pg.touchscreen.tap(box['x']+box['width']*.98,box['y']+50); assert '6 420' in pg.inner_text('#read-steps').replace('\xa0',' ') and 'Dnes' in pg.inner_text('#read-steps')
        pg.focus('[data-chart=steps]'); pg.keyboard.press('ArrowLeft'); assert '27. 12.' in pg.inner_text('#read-steps').replace('\xa0',' ')
        pg.screenshot(path=f'/tmp/{scheme}-grafy-vyber.png')
        pg.locator('[data-a=table][data-v=water]').click(); assert pg.locator('section ul li').count()==7
        # záloha a obnova
        n=pg.evaluate('[S.moves.length,S.weight.length,Object.keys(S.steps).length,S.target.steps]'); pg.evaluate('act.backup();W.file=W.backup;S={...DEF};save();act.openBackup()'); pg.clock.run_for(100); pg.evaluate('act.restore()')
        assert pg.evaluate('[S.moves.length,S.weight.length,Object.keys(S.steps).length,S.target.steps]')==n
        # data ze starší verze bez nových polí
        pg.evaluate("localStorage.telefon=JSON.stringify({goal:2500,log:[]})"); pg.evaluate('load();draw()'); go('Pohyb'); go('Grafy'); go('Láhev'); assert pg.is_visible('text=Výrobce pro připomínku') or pg.is_visible('text=nebude připomínat')
        pg.evaluate("S.cfg={...FALLBACK,plan:true,levels:LEVELS};S.white=true;tab='lahev';draw();act.openLevel(1)"); assert pg.is_visible('text=blikla bíle') and pg.locator('.dots').count()==0 and pg.locator('[data-v*=bright]').count()==0; shot('lahev-bila'); assert not wide()
        pg.click('text=Znovu zobrazit barvy'); assert pg.locator('.dots').count()==1
        pg.click('text=Přejít na kalibraci'); assert pg.is_visible('text=Trvá asi 10 minut') and pg.get_attribute('nav [data-v=lahev]','aria-current')=='true'
        # čekání na láhev: láhev s jiným názvem se nabídne, výběr ukončí čekání, paket bez názvu známý název nepřepíše
        pg.evaluate("Android.waitFor=()=>{};Android.connect=a=>{W.to=a};S.bottle={addr:'A',name:'LARQ'};tab='lahev';reconnect();window.event_({t:'addr',addr:'B',name:'LARQ_x',changed:true})"); assert pg.evaluate('S.bottle')=={'addr':'B','name':'LARQ_x'}
        assert pg.is_visible('text=Čekání na láhev') and not pg.is_visible('text=neodpovídá uložené')
        pg.evaluate("window.event_({t:'found',addr:'C',name:'LARQ',rssi:-60})"); assert pg.is_visible('text=neodpovídá uložené'); pg.evaluate("window.event_({t:'found',addr:'C',name:'LARQ_y',rssi:-60});window.event_({t:'found',addr:'C',name:'LARQ',rssi:-50})"); shot('jina-lahev')
        cal=pg.evaluate('JSON.stringify(S.log)'); pg.click('text=Vybrat'); assert pg.evaluate("[S.bottle.addr,S.bottle.name,W.to,waiting]")==['C','LARQ_y','C',False] and pg.evaluate('JSON.stringify(S.log)')==cal
        print(scheme,'konec, chyby',errs); assert not errs
