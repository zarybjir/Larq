const test = require('node:test'), assert = require('node:assert')
const C = require('../app/src/main/assets/core.js')
const vi = n => { const o = []; do { o.push(n % 128 + (n >= 128 ? 128 : 0)); n = Math.floor(n / 128) } while (n); return o }
const hex = a => a.map(x => x.toString(16).padStart(2, '0')).join('')
// zpráva: 1 = čas, 2 = { 1: vzdálenost, 2: teplota }, 3 = čítač
const msg = (t, d, k) => { const i = [8, ...vi(d), 16, ...vi(21)]; return hex([8, ...vi(t), 18, i.length, ...i, 24, ...vi(k)]) }

test('protobuf: vnořená pole a neplatná data', () => {
  assert.deepEqual(C.proto(C.bytes(msg(1766650000, 150, 3))).map(x => [x.path, x.value]),
    [['1', 1766650000], ['2.1', 150], ['2.2', 21], ['3', 3]])
  assert.equal(C.proto(C.bytes('ff')), null)
  assert.deepEqual(C.signals('x', ''), {})
})

function calibrate(dist, noise = 2) {
  let t = 1766650000, k = 0
  return C.plan(1000).map((ml, s) => {
    const values = {}
    for (let i = 0; i < 5; i++) {
      t += 3; k++
      const n = [0, 1, -1, noise, -noise][i]
      for (const [key, v] of Object.entries(C.signals('u', msg(t, Math.round(dist(ml)) + n, k)))) (values[key] ||= []).push(v)
    }
    return { ml, values }
  })
}

test('najde vzdálenost, ne čas ani čítač', () => {
  const steps = calibrate(ml => 220 - ml * 0.18)
  const r = C.rank(steps)
  assert.equal(r[0].key, 'u|p2.1')
  assert.ok(!r.some(x => x.key === 'u|p1' || x.key === 'u|p3'))
})

test('nic nenajde, když se hladina v datech neprojeví', () => {
  assert.deepEqual(C.rank(calibrate(() => 100)).filter(x => x.key.includes('|p')), [])
})

test('nelineární láhev: chyba po kalibraci do 25 ml', () => {
  const dist = ml => 220 - 0.12 * ml - 0.00006 * ml * ml
  const c = C.curve(C.plan(1000).map(ml => ({ raw: Math.round(dist(ml)), ml })))
  for (let ml = 0; ml <= 1000; ml += 10) assert.ok(Math.abs(C.toMl(c, Math.round(dist(ml))) - ml) < 25, `${ml}`)
})

test('křivka je monotonní i s chybným bodem', () => {
  const c = C.curve([{ raw: 40, ml: 1000 }, { raw: 80, ml: 700 }, { raw: 90, ml: 760 }, { raw: 220, ml: 0 }])
  for (let r = 40, last = 1e9; r <= 220; r++) { const v = C.toMl(c, r); assert.ok(v <= last + 1e-9); last = v }
  assert.equal(C.toMl(c, 10), 1000); assert.equal(C.toMl(c, 400), 0)
  assert.equal(C.plausible(c, 400), false)
})

test('ustálení: odlehlé čtení se vyřadí, kolísání se odmítne', () => {
  assert.equal(C.settle([500, 505, 495, 900], 60), 500)
  assert.equal(C.settle([100, 300, 500, 700], 60), null)
  assert.equal(C.settle([], 60), null)
})

test('den: doušky, doplnění, malé doušky se sečtou', () => {
  let level = null, drunk = 0
  for (const ml of [1000, 985, 975, 960, 700, 710, 1000, 600]) {
    const r = C.step(level, ml); level = r.level
    if (r.type === 'drink') drunk += r.ml
  }
  assert.equal(drunk, 40 + 260 + 400)
})

test('plán: prázdná, plná, pak dolů', () => {
  for (const cap of [500, 680, 1000]) {
    const p = C.plan(cap)
    assert.equal(p[0], 0); assert.equal(p[1], cap); assert.ok(p.length >= 6)
    for (let i = 2; i < p.length; i++) assert.ok(p[i] < p[i - 1] && p[i] > 0)
  }
})

// Skutečná zpráva z láhve a zprávy sestavené oficiální knihovnou protobuf podle definice láhve.
test('protokol: odpověď skutečné láhve s historií měření', () => {
  const r = C.response('0d1700000010011a450a28747970652e676f6f676c65617069732e636f6d2f526573706f6e7365476574436170546f664c6f6712190a170895b5b9d90610031dad00000025de0000002d98474246')
  assert.deepEqual(r, { id: 23, code: 1, what: 'TofLog', items: [{ ts: 1798199957, trigger: 3, mm: 173, kcps: 222 }] })
  assert.deepEqual(C.response('0d0c0000001001'), { id: 12, code: 1, what: null })
  assert.equal(C.response('0d0c00'), null)
})

test('protokol: okamžité měření a hodiny', () => {
  assert.deepEqual(C.response('0d0500000010011a3a0a2a747970652e676f6f676c65617069732e636f6d2f526573706f6e7365476574436170546f665374617465120c0a0a0dab000000152c010000'),
    { id: 5, code: 1, what: 'TofState', mm: 171, kcps: 300 })
  assert.equal(C.response('0d0600000010011a3b0a2e747970652e676f6f676c65617069732e636f6d2f526573706f6e736547657443617054696d6553657474696e677312090a070883adc7e8aa34').ms, 1798199957123)
})

test('protokol: dotazy mají přesný tvar', () => {
  assert.equal(C.request(0x40000001, 'TofState'), '0d01000040122b0a29747970652e676f6f676c65617069732e636f6d2f52657175657374476574436170546f665374617465')
  assert.equal(C.request(7, 'TofLog', 1798199957), '0d0700000012380a27747970652e676f6f676c65617069732e636f6d2f52657175657374476574436170546f664c6f67120d0a0b0895b5b9d9061504000000')
})

test('nastavení láhve: zápis je bajt po bajtu podle definice', () => {
  const rem = { state: 1, start: 1, stop: 86400, interval: 5400, color: [1, 0, 0.5, 1] }
  const inner = '0801' + '1501000000' + '1d80510100' + '2518150000' + '2a0f' + '0d0000803f' + '1d0000003f' + '250000803f'
  assert.ok(C.command(7, 'HydroReminderSettings', rem).endsWith('0a22' + inner))
  assert.ok(C.command(7, 'HydroReminderSettings', rem).startsWith('0d07000000'))
  assert.ok(C.command(7, 'HydroReminderSettings', rem).length / 2 <= 182)
  assert.throws(() => C.command(7, 'UvSettings', rem))
  // láhev vrací stejnou zprávu, jen v odpovědi
  const text = s => hex([...s].map(c => c.charCodeAt(0))), len = h => (h.length / 2).toString(16).padStart(2, '0')
  const back = (name, h) => {
    const t = text('type.googleapis.com/ResponseGetCap' + name), body = '0a' + len(h) + h, any = '0a' + len(t) + t + '12' + len(body) + body
    return C.response('0d070000001001' + '1a' + len(any) + any)
  }
  assert.deepEqual(back('HydroReminderSettings', inner).set, rem)
  assert.deepEqual(back('DoNotDisturbSettings', '0802' + '1510270000' + '250f000000').set, { state: 2, start: 10000, stop: 0, snooze: 15 })
})

test('nastavení láhve: časy v UTC, připomínky jen mimo noc', () => {
  const now = { rem: { state: 2, start: 5, stop: 6, interval: 7, color: [0, 0, 0, 0] }, dnd: { state: 0, start: 8, stop: 9, snooze: 15 } }
  const cfg = { remind: true, every: 60, mode: 2, color: [0, 1, 1], night: 'auto', from: 22 * 3600, to: 7 * 3600 }
  const w = C.wanted(cfg, now, 3600)
  assert.deepEqual(w, { rem: { state: 2, start: 6 * 3600, stop: 21 * 3600, interval: 3600, color: [0, 1, 1, 1] }, dnd: { state: 2, start: 21 * 3600, stop: 6 * 3600, snooze: 15 } })
  assert.deepEqual(C.current(w, 3600), cfg)
  assert.equal(C.toBottle(3600, 3600), 86400) // půlnoc UTC láhev zná jako 86400
  assert.equal(C.toLocal(86400, 3600), 3600)
  assert.equal(C.toBottle(1800, 7200), 86400 - 5400)
  assert.equal(C.toBottle(7200, 3600, 600), 3000) // láhev jde o 10 minut pozadu
  const off = C.wanted({ ...cfg, remind: false, night: 'off' }, now, 3600)
  assert.deepEqual([off.rem.state, off.rem.start, off.rem.stop, off.dnd.state, off.dnd.start], [0, 1, 86400, 0, 8])
  // letní čas: totéž přání, jiné nastavení
  assert.ok(C.same(w.rem, C.wanted(cfg, now, 3600).rem)); assert.ok(!C.same(w.rem, C.wanted(cfg, now, 7200).rem))
  assert.ok(C.same({ ...w.dnd, start: 86400 }, { ...w.dnd, start: 30 }))
  assert.ok(!C.same(w.rem, { ...w.rem, color: [1, 1, 1, 1] }))
  assert.deepEqual(C.wanted({ ...cfg, color: null }, now, 3600).rem.color, now.rem.color)
})

test('hodiny, čištění a úsporný režim: přesné zprávy, jiné režimy odmítne', () => {
  const type = s => hex([...`type.googleapis.com/${s}`].map(c => c.charCodeAt(0)))
  assert.ok(C.command(1, 'UvActivate', { mode: 1 }).endsWith(type('RequestSetCapUvActivate') + '12020801'))
  assert.ok(C.command(1, 'PowerSavingMode', { mode: 1 }).endsWith(type('RequestSetCapPowerSavingMode') + '12020801'))
  assert.ok(C.command(1, 'TimeSettings', { ms: 1798452000000 }).endsWith(hex([18, 9, 10, 7, 8, ...vi(1798452000000)])))
  for (const mode of [0, 4, undefined]) assert.throws(() => C.command(1, 'UvActivate', { mode }))
  assert.throws(() => C.command(1, 'PowerSavingMode', { mode: 0 }))
  // odpověď zachycená na skutečné láhvi: všechno zhasnuté, úsporný režim vypnutý
  const r = C.response('0d0300000010011a310a29747970652e676f6f676c65617069732e636f6d2f526573706f6e7365476574436170556953746174651204080f1001')
  assert.deepEqual([r.what, r.ui, r.saving], ['UiState', 15, false])
})

test('filtr: rozhoduje objem i čas, ruční zápis se nepočítá', () => {
  const day = 864e5, from = 1798000000000, log = (n, ml) => Array.from({ length: n }, (_, i) => ({ ts: from + i * 1000, ml }))
  const use = (type, l, days) => C.filterUse({ type, from }, l, from + days * day)
  assert.deepEqual([use('essential', log(10, 500), 3).ml, use('essential', log(10, 500), 3).state], [5000, 'ok'])
  assert.equal(use('essential', log(188, 500), 20).state, 'replace')
  assert.equal(use('advanced', log(188, 500), 20).state, 'ok')
  assert.equal(use('advanced', [], 55).state, 'soon'); assert.equal(use('advanced', [], 60).state, 'replace')
  assert.equal(use('essential', [{ ts: from, ml: 300, hand: 1 }, { ts: from - 1, ml: 300 }], 1).ml, 0)
})

test('oznámení: připomínka, noc, splněný cíl, baterie a filtr jen jednou', () => {
  const at = (h, m = 0) => new Date(2026, 11, 28, h, m), night = { from: 22 * 3600, to: 7 * 3600 }
  const S = { log: [{ ts: +at(9), ml: 300 }], goal: 2000, filter: null, sent: {}, phone: { remind: 60, care: true } }
  const run = (now, x = {}, s = S) => C.notices(s, now, { battery: 80, synced: true, ...night, ...x })
  assert.deepEqual(run(at(9, 30)).list, [])
  const r = run(at(10))
  assert.equal(r.list[0].text, 'Dnes 300 z 2000 ml.')
  assert.deepEqual(run(at(10, 30), {}, { ...S, sent: r.sent }).list, [])
  assert.equal(run(at(11), {}, { ...S, sent: r.sent }).list.length, 1)
  assert.match(run(at(10), { synced: false }).list[0].text, /nebyla v dosahu/)
  assert.deepEqual(run(at(23), { battery: 5 }).list, [])
  assert.deepEqual(run(at(7, 30), {}, { ...S, log: [] }).list, [], 'ráno se čeká od konce noci')
  assert.equal(run(at(8), {}, { ...S, log: [] }).list.length, 1)
  assert.deepEqual(run(at(12), {}, { ...S, goal: 300 }).list, [])
  assert.deepEqual(run(at(12), {}, { ...S, phone: { remind: 0, care: false } }).list, [])
  const low = run(at(9, 10), { battery: 12 })
  assert.deepEqual(low.list.map(x => x.id), [2])
  assert.deepEqual(run(at(9, 20), { battery: 11 }, { ...S, sent: low.sent }).list, [])
  assert.equal(run(at(9, 20), { battery: 90 }, { ...S, sent: low.sent }).sent.battery, 0)
  const f = { ...S, filter: { type: 'essential', from: +at(9) - 70 * 864e5 } }, worn = run(at(9, 10), {}, f)
  assert.deepEqual(worn.list.map(x => x.id), [3]); assert.deepEqual(run(at(9, 20), {}, { ...f, sent: worn.sent }).list, [])
})

test('nápoje: alkohol se do cíle nepočítá, neznámý druh ano', () => {
  const now = new Date(2026, 11, 28, 12), log = [{ ml: 100 }, { ml: 200, kind: 'caj' }, { ml: 500, kind: 'alkohol' }, { ml: 50, kind: 'x' }].map(x => ({ ts: +now, ...x }))
  assert.equal(C.total([...log, { ts: +now - 864e5, ml: 900 }], now), 350)
})

test('záloha: projde beze změny, poškozený nebo podvržený obsah ne', () => {
  const points = [{ ml: 0, raw: 230 }, { ml: 300, raw: 170 }, { ml: 680, raw: 60 }]
  const S = { bottle: { addr: 'C1:02:03:04:05:06', name: 'Láhev' }, capacity: 680, goal: 2100, minDrink: 30, cal: { key: 'mm', points, curve: C.curve(points), error: C.error(points), at: 5 },
    level: 300, levelAt: 7, cursor: 9, log: [{ ts: 1, ml: 100 }, { ts: 2, ml: 200, hand: 1, kind: 'caj' }],
    cfg: { remind: true, every: 90, mode: 2, color: [0, 1, 0], night: 'auto', from: 81000, to: 26100 }, filter: { type: 'essential', from: 3 }, phone: { sync: 30, remind: 60, care: true },
    steps: { '2026-12-28': 7000 }, white: false, moves: [{ ts: 4, min: 30, kind: 'beh' }], hidden: ['ab-9'], weight: [{ ts: 6, kg: 80.5 }], target: { steps: 9000, move: 45, weight: null } }
  assert.deepEqual(C.restore(C.backup(S, 11)), { at: 11, data: S })
  for (const x of ['', 'x', 'null', '{}', '{"hladina":1}', '[]']) assert.equal(C.restore(x), null)
  const bad = C.restore(JSON.stringify({ hladina: 1, data: { goal: '<b>', bottle: { addr: '"><script>' }, log: [null, { ts: 'x', ml: 1 }, { ts: 5, ml: 9e9 }, { ts: 5, ml: 10, kind: 'constructor' }],
    cfg: { every: '<i>', color: ['x', 1, 1], night: 'x' }, cal: { key: 'mm', points: [{}] }, filter: { type: 'toString', from: 1 } } })).data
  assert.deepEqual([bad.goal, bad.bottle, bad.log, bad.cfg.every, bad.cfg.color, bad.cfg.night, bad.cal, bad.filter], [2000, null, [{ ts: 5, ml: 10 }], 60, [0, 1, 1], 'off', null, null])
})

test('plán a úrovně: skluz vybírá barvu, jas a četnost', () => {
  const at = (h, m = 0) => new Date(2026, 11, 28, h, m), from = 22 * 3600, to = 7 * 3600
  assert.deepEqual([at(6), at(7), at(14, 30), at(22), at(23)].map(t => C.planned(2000, t, from, to)), [0, 0, 1000, 2000, 2000])
  assert.equal(C.planned(1600, at(16), 0, 8 * 3600), 800) // noc od půlnoci
  assert.equal(C.planned(1600, at(0, 15), 1800, 8 * 3600), 0) // po půlnoci začíná nový den
  const levels = [{ behind: 0, color: [0, 0, 1], bright: 0.5, every: 0, note: 0, loud: false }, { behind: 200, color: [1, 1, 0], bright: 1, every: 60, note: 60, loud: false }, { behind: 500, color: [1, 0, 0], bright: 0.5, every: 15, note: 30, loud: true }]
  assert.deepEqual([-300, 0, 199, 200, 499, 500, 9000].map(b => C.level(levels, b)), [0, 0, 0, 1, 1, 2, 2])
  const cfg = { remind: true, plan: true, levels, every: 90, mode: 2, color: [1, 1, 1], night: 'auto', from, to }
  const now = { rem: { state: 0, start: 1, stop: 1, interval: 0, color: [0, 0, 0, 0] }, dnd: { state: 0, start: 1, stop: 1, snooze: 0 } }
  const rem = b => C.wanted(C.effective(cfg, b), now, 3600).rem
  assert.equal(rem(0).state, 0) // „Neblikat“
  assert.deepEqual([rem(300).state, rem(300).interval, rem(300).color], [1, 3600, [1, 1, 0, 1]])
  assert.deepEqual([rem(600).interval, rem(600).color], [900, [0.5, 0, 0, 1]])
  assert.deepEqual(C.effective({ ...cfg, plain: true }, 600).color, null)
  assert.equal(C.effective({ ...cfg, plan: false }, 600).every, 90)
  const back = C.restore(C.backup({ cfg }, 1)).data.cfg
  assert.deepEqual(back, cfg)
  assert.equal(C.restore(C.backup({ cfg: { ...cfg, levels: [{ color: 'x' }] } }, 1)).data.cfg.plan, undefined)
})

test('oznámení podle úrovní: každá má svou četnost a zvuk', () => {
  const at = (h, m = 0) => new Date(2026, 11, 28, h, m), levels = [{ behind: 0, note: 0 }, { behind: 200, note: 60 }, { behind: 500, note: 30, loud: true }]
  // Cíl 1500 ml od 7 do 22 h, tedy 100 ml za hodinu.
  const S = { log: [{ ts: +at(8), ml: 100 }], goal: 1500, filter: null, sent: {}, cfg: { remind: true, plan: true, levels }, phone: { remind: 60, care: false } }
  let sent = {}
  const run = (now, x = {}) => { const r = C.notices({ ...S, ...x, sent }, now, { battery: 80, synced: true, from: 22 * 3600, to: 7 * 3600 }); sent = r.sent; return r.list }
  assert.deepEqual(run(at(9, 30)), [], 'podle plánu se neposílá, i když je zapnutá obecná připomínka')
  const first = run(at(10))
  assert.deepEqual([first[0].text, first[0].quiet], ['Dnes 100 z 1500 ml. Do plánu chybí 200 ml.', true])
  assert.deepEqual(run(at(10, 30)), []); assert.equal(run(at(11)).length, 1)
  assert.deepEqual([...run(at(13)), ...run(at(13, 15)), ...run(at(13, 30))].map(x => x.quiet), [false, false], 'horší úroveň hned, potom po 30 min')
  assert.deepEqual(run(at(13, 35), { log: [...S.log, { ts: +at(13, 34), ml: 10 }] }), [], 'po napití ticho')
  sent = {}
  assert.deepEqual(run(at(13), { log: [...S.log, { ts: +at(12, 55), ml: 10 }] }), [], 'přechod těsně po napití se neohlásí')
  assert.equal(run(at(13, 15), { log: [...S.log, { ts: +at(12, 55), ml: 10 }] }).length, 1, 'ohlásí se později')
  assert.deepEqual(run(at(14), { goal: 100 }), [])
  assert.equal(run(at(15), { cfg: { ...S.cfg, plan: false } }).length, 1, 'bez plánu platí obecná připomínka')
})

test('údaje pro widget: místní den, bez alkoholu, hladina jen s kalibrací', () => {
  const now = +new Date(2026, 0, 5, 0, 30), S = { log: [{ ts: now - 3600000, ml: 400 }, { ts: now, ml: 200 }, { ts: now, ml: 300, kind: 'alkohol' }], goal: 2000, capacity: 680, cal: {}, level: 310.4, levelAt: 7, target: { steps: 8000 } }
  assert.deepEqual(C.summary(S, now), { day: '2026-01-05', ml: 200, goal: 2000, capacity: 680, steps: 8000, level: 310, at: 7 })
  assert.deepEqual(C.summary({ ...S, cal: null }, now), { day: '2026-01-05', ml: 200, goal: 2000, capacity: 680, steps: 8000 })
})

test('denní řady: voda bez alkoholu, dny před prvním záznamem a bez měření jsou null', () => {
  const at = (d, h = 9) => +new Date(2026, 11, d, h), now = at(29, 20)
  const S = { log: [{ ts: at(27), ml: 500 }, { ts: at(27), ml: 300, kind: 'alkohol' }, { ts: at(29), ml: 200 }], steps: { '2026-12-28': 7000 },
    moves: [{ ts: at(28), min: 20 }, { ts: at(28, 18), min: 25 }], weight: [{ ts: at(28, 20), kg: 80.4 }, { ts: at(28, 7), kg: 81 }] }
  const v = (w, n = 4) => C.series(S, w, n, now).map(x => x.v)
  assert.deepEqual(v('water'), [null, 500, 0, 200]); assert.deepEqual(v('steps'), [null, null, 7000, null])
  assert.deepEqual(v('move'), [null, null, 45, 0]); assert.deepEqual(v('weight'), [null, null, 80.4, null])
  assert.equal(C.series(S, 'water', 4, now)[0].day, '2026-12-26')
  // přechod na letní čas nesmí den vynechat ani zdvojit
  const spring = C.series(S, 'water', 5, +new Date(2026, 2, 31, 0, 30)).map(x => x.day); assert.deepEqual(spring, ['2026-03-27', '2026-03-28', '2026-03-29', '2026-03-30', '2026-03-31'])
})

test('souhrn, týdenní průměry a osa grafu', () => {
  const list = [null, 10, 20, null, 30].map((v, i) => ({ day: String(i), v }))
  assert.deepEqual(C.stats(list, 20), { n: 3, mean: 20, hit: 2, change: 20 }); assert.deepEqual(C.stats([], 5), { n: 0, mean: null, hit: 0, change: null })
  const w = C.weekly(Array.from({ length: 14 }, (_, i) => ({ day: 'd' + i, v: i < 7 ? null : i }))); assert.deepEqual(w, [{ day: 'd0', v: null }, { day: 'd7', v: 10 }])
  assert.deepEqual(C.scale(0, 8000).ticks, [0, 5000, 10000]); assert.deepEqual(C.scale(0, 45).ticks, [0, 20, 40, 60])
  for (const [a, b] of [[79.2, 81.3], [80, 80], [60.1, 95]]) { const s = C.scale(a, b, false); assert.ok(s.lo <= a && s.hi >= b && s.ticks.length >= 2 && s.ticks.length <= 5, JSON.stringify(s)) }
  assert.ok(C.scale(0, 0).hi > 0)
})

test('kroky: sloučení dní a nedůvěryhodné hodnoty', () => {
  assert.deepEqual(C.mergeSteps({ '2026-12-27': 5, '2026-12-28': 100 }, { '2026-12-28': 250, '2026-12-29': 3, x: 9, '2026-12-30': -1 }), { '2026-12-27': 5, '2026-12-28': 250, '2026-12-29': 3 })
  const many = Object.fromEntries(Array.from({ length: 500 }, (_, i) => [C.dayKey(+new Date(2025, 0, 1 + i, 12)), i])); const m = C.mergeSteps({}, many); assert.equal(Object.keys(m).length, 400); assert.equal(Object.values(m).at(-1), 499)
})

test('záloha drží pohyb, váhu a cíle', () => {
  const S = { steps: { '2026-12-28': 7000 }, white: true, moves: [{ ts: 5, min: 30, kind: 'beh' }], weight: [{ ts: 6, kg: 80.5 }], target: { steps: 9000, move: 45, weight: 78 } }
  const d = C.restore(C.backup(S, 1)).data; for (const k of Object.keys(S)) assert.deepEqual(d[k], S[k], k)
  const bad = C.restore(C.backup({ moves: [{ ts: 5, min: -1 }, { ts: 5, min: 9, kind: '<b>' }], weight: [{ ts: 1, kg: 9999 }], steps: { '<i>': 1 } }, 1)).data
  assert.deepEqual([bad.moves, bad.weight, bad.steps, bad.target], [[{ ts: 5, min: 9, kind: 'jine' }], [], {}, { steps: 8000, move: 30, weight: null }])
})

test('kontrola kalibrace: obvyklá vzdálenost a odlišné body', () => {
  // body z přepočtu, který pro láhev 680 ml používá i albi005/bottle, zaokrouhlené na 5 ml
  for (const [ml, mm] of [[0, 211], [60, 200], [135, 180], [245, 140], [365, 100], [525, 60], [605, 40], [680, 19]]) assert.ok(Math.abs(C.usual(ml, 680) - mm) <= 4, `${ml} ml: ${C.usual(ml, 680)}`)
  for (let ml = 1; ml <= 720; ml++) assert.ok(C.usual(ml, 700) <= C.usual(ml - 1, 700))
  assert.equal(C.usual(300, 500), null); assert.equal(C.usual(300, 1000), null); assert.equal(C.usual(NaN, 680), null)
  const good = [[0, 230], [340, 112], [680, 30]].map(([ml, raw]) => ({ ml, raw }))
  assert.deepEqual(C.odd(good, 680), []); assert.deepEqual(C.odd([{ ml: 300, raw: 150 }, ...good], 680), [{ ml: 300, raw: 150, usual: 120 }]); assert.deepEqual(C.odd([{ ml: 300, raw: 150 }], 1000), [])
})

test('aktivity z hodinek: ruční zůstanou, načtené se nahradí, smazané se nevrátí', () => {
  const m = 60000, t = 1e12, x = (id, at, min, type, app = 'a') => ({ id, app, ts: t + at * m, end: t + (at + min) * m, type })
  const old = [{ ts: t + 5 * m, min: 20, kind: 'joga' }, { ts: t - 9e6, min: 30, kind: 'beh', id: 'starsi' }, { ts: t + m, min: 11, kind: 'kolo', id: 'zmizela' }]
  const r = C.mergeMoves(old, [x('b', 100, 32, 33), x('c', 200, 45.4, 53), x('d', 300, 10, 51), x('h', 400, 10, 4), x('kratka', 500, 0.2, 4), null, { id: 5 }], t, ['h'])
  assert.deepEqual(r.map(y => [y.id, y.min, y.kind]), [['starsi', 30, 'beh'], [undefined, 20, 'joga'], ['b', 32, 'beh'], ['c', 45, 'chuze'], ['d', 10, 'jine']])
  assert.deepEqual(C.mergeMoves(r, [x('b', 100, 40, 33)], t, []).map(y => y.min), [30, 20, 40])
  // Samsung Health posílá místo čísla název druhu, totéž cvičení z Health Connect se nezapočítá podruhé
  assert.deepEqual(C.mergeMoves([], [x('s1', 0, 30, 'RUNNING', 'samsung-sdk'), x('s2', 40, 30, 'POOL_SWIMMING', 'samsung-sdk'), x('s3', 80, 30, 'GOLF', 'samsung-sdk'), x('s4', 120, 5, 'PLANK', 'samsung-sdk'), x('hc', 0, 30, 33)], t, []).map(y => [y.id, y.kind]), [['s1', 'beh'], ['s2', 'plavani'], ['s3', 'jine'], ['s4', 'posilovani']])
  // tatáž aktivita ze dvou aplikací jednou, navazující a z jedné aplikace zvlášť
  assert.deepEqual(C.mergeMoves([], [x('a1', 0, 60, 33), x('b1', 2, 55, 33, 'b'), x('b2', 61, 20, 4, 'b'), x('a2', 10, 10, 45)], t, []).map(y => y.id), ['a1', 'a2', 'b2'])
  const S = { moves: [{ ts: 5, min: 30, kind: 'beh', id: 'ab-1' }, { ts: 6, min: 3, kind: 'beh', id: '<b>' }], hidden: ['ab-2', '<i>', 5] }, d = C.restore(C.backup(S, 1)).data
  assert.deepEqual([d.moves, d.hidden], [[{ ts: 5, min: 30, kind: 'beh', id: 'ab-1' }, { ts: 6, min: 3, kind: 'beh' }], ['ab-2']])
})
