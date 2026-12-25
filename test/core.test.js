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
  assert.equal(C.settle([500, 505, 495, 900]), 500)
  assert.equal(C.settle([100, 300, 500, 700]), null)
  assert.equal(C.settle([]), null)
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
