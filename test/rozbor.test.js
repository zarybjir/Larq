const test = require('node:test'), assert = require('node:assert')
const R = require('../nastroje/rozbor.js'), C = require('../app/src/main/assets/core.js')
const u = 'abcd0001-1111-2222-3333-444455556666'
const le = n => (n & 255).toString(16).padStart(2, '0') + (n >> 8 & 255).toString(16).padStart(2, '0')

// Zpráva: čítač, vzdálenost, víčko (vždy 2 bajty). Není to protobuf, čte se po bajtech.
function record() {
  const ev = [{ t: 'start' }]; let k = 300
  const mark = text => ev.push({ t: 'mark', text })
  const run = (name, f) => {
    mark(`${name} začátek`)
    for (let i = 0; i < 8; i++) { const [d, lid] = f(i); ev.push({ t: 'value', uuid: u, hex: 'ffff' + le(k++) + le(d + [0, 1, -1][i % 3]) + le(lid), push: true }) }
    mark(`${name} konec`)
  }
  mark('sken začátek')
  run('krok klid', () => [100, 0])
  run('krok vicko', i => [100, i > 2 && i < 6 ? 1 : 0])
  run('krok ubrano', () => [140, 0])
  mark('sken konec')
  for (const ml of C.plan(680)) run(`kalibrace ${ml}`, () => [230 - Math.round(ml * 0.2), 0])
  return ev
}

test('rozbor: každý krok ukáže signál, který na něj reaguje, bez čítače', () => {
  const r = R.reactions(R.sections(record())), at = o => r.find(x => x.key === `${u}|l${o}`)
  assert.deepEqual(at(4).hit.map(h => h.name), ['ubrano'])
  assert.deepEqual(at(6).hit.map(h => h.name), ['vicko'])
  assert.equal(at(2), undefined)
})

test('rozbor: kalibrace ze značek najde vzdálenost', () => {
  const c = R.calibration(R.sections(record()))
  assert.equal(c.count, 7)
  assert.ok(c.best.some(b => b.key === `${u}|l4`))
  // Čítač (bajty 2 a 3) ani víčko (6 a 7) mezi nálezy nepatří.
  assert.ok(!c.best.some(b => /\|.(2|6|7)$/.test(b.key)))
})

test('rozbor: přerušený krok se nepoužije, opakovaný nahradí dřívější', () => {
  const v = hex => ({ t: 'value', uuid: u, hex }), m = text => ({ t: 'mark', text })
  const s = R.sections([m('krok klid začátek'), v('01'), m('krok klid přerušeno'), v('02'), m('krok klid začátek'), v('03'), m('krok klid konec'),
    m('krok klid začátek'), v('04'), m('krok klid konec'), m('krok vicko začátek'), v('05'), { t: 'start' }, m('krok vicko konec')])
  assert.deepEqual(s.map(x => [x.name, x.values.map(y => y.hex)]), [['klid', ['04']]])
})

test('rozbor: reklamní paket a poškozený řádek záznamu', () => {
  assert.deepEqual(R.advert('02010605094c41525103ff34120000'), [{ type: 1, hex: '06' }, { type: 9, hex: '4c415251' }, { type: 255, hex: '3412' }])
  assert.equal(R.lines('{"t":"start"}\n{"t":"val').length, 1)
  assert.match(R.report([]), /žádné/)
})

test('čas a čítač se nepovažují za senzor ani při přetečení bajtu', () => {
  assert.equal(C.drifts([[1, 2, 3], [4, 5, 6], [250, 255, 3], [7, 8, 9]]), true)
  assert.equal(C.drifts([[90, 91, 89], [120, 119, 121], [90, 90, 90]]), false)
})
