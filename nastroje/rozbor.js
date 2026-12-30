'use strict'
/* Rozbor diagnostiky z telefonu: node nastroje/rozbor.js kondice-diagnostika.zip (potřebuje unzip) */
const { execFileSync } = require('node:child_process')
const Core = require('../app/src/main/assets/core.js')

const lines = text => text.split('\n').filter(Boolean).flatMap(l => { try { return [JSON.parse(l)] } catch { return [] } })

/** Reklamní paket → [{type, hex}] (délka, typ, data). */
function advert(hex) {
  const b = Core.bytes(hex), out = []
  for (let i = 0; i < b.length && b[i]; i += b[i] + 1) out.push({ type: b[i + 1], hex: hex.slice(2 * i + 4, 2 * (i + b[i] + 1)) })
  return out
}

/** Úseky mezi značkami „… začátek“ a „… konec“. Přerušené a zrušené se vynechají, opakované nahradí dřívější. */
function sections(events) {
  const done = new Map(); let open = null
  for (const e of events) {
    if (e.t === 'start') open = null
    if (e.t === 'value' && open) open.values.push(e)
    if (e.t !== 'mark') continue
    if (e.text === 'sken začátek' || e.text === 'sken konec' || e.text === 'sken zrušen') { open = null; continue }
    const m = /^(krok|kalibrace) (\S+) (začátek|konec)$/.exec(e.text)
    if (m && m[3] === 'začátek') open = { kind: m[1], name: m[2], values: [] }
    else {
      if (m && open && open.name === m[2]) { done.delete(`${m[1]} ${m[2]}`); done.set(`${m[1]} ${m[2]}`, open) }
      open = null
    }
  }
  return [...done.values()]
}

function numbers(values) {
  const out = {}
  for (const e of values) for (const [k, v] of Object.entries(Core.signals(e.uuid, e.hex))) (out[k] ||= []).push(v)
  return out
}

/** Signály, které v klidu téměř stojí a v jiném kroku se změní. Čas a čítače se vynechají. */
function reactions(list) {
  const steps = list.filter(s => s.kind === 'krok').map(s => ({ name: s.name, sig: numbers(s.values) }))
  const rest = steps.find(s => s.name === 'klid')
  if (!rest) return []
  const res = []
  for (const key of Object.keys(rest.sig)) {
    const on = steps.filter(s => s.sig[key])
    if (Core.drifts(on.map(s => s.sig[key]))) continue
    const lo = Math.min(...rest.sig[key]), hi = Math.max(...rest.sig[key]), width = hi - lo
    const hit = on.filter(s => s !== rest && s.sig[key].some(v => v > hi + width || v < lo - width))
      .map(s => ({ name: s.name, min: Math.min(...s.sig[key]), max: Math.max(...s.sig[key]) }))
    if (hit.length) res.push({ key, lo, hi, hit })
  }
  // Pole zprávy (p) mají přednost před hrubými bajty.
  return res.sort((a, b) => b.key.includes('|p') - a.key.includes('|p'))
}

function calibration(list) {
  const steps = list.filter(s => s.kind === 'kalibrace').map(s => ({ ml: +s.name, values: numbers(s.values) }))
  return { count: steps.length, best: Core.rank(steps).slice(0, 10) }
}

const PROPS = { 2: 'čtení', 4: 'zápis bez odpovědi', 8: 'zápis', 16: 'oznámení', 32: 'indikace' }
const props = n => Object.keys(PROPS).filter(k => n & k).map(k => PROPS[k]).join(', ')
const UUID = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi

/** codeUuids = Map uuid → soubor, ve kterém se v aplikaci LARQ vyskytuje. */
function report(events, codeUuids = new Map()) {
  const out = [], p = (...a) => out.push(a.join(' ')), of = t => events.filter(e => e.t === t)
  const inCode = u => codeUuids.has(u) ? ` [v kódu LARQ: ${codeUuids.get(u)}]` : ''
  p(`# Záznam: ${events.length} událostí, spuštění aplikace: ${of('start').length}`)
  for (const e of of('start').slice(-1)) p(`telefon ${e.telefon}, Android API ${e.android}, verze ${e.verze}`)

  p('\n# Reklamní pakety')
  for (const h of new Set(of('adv').map(e => e.hex))) p(advert(h).map(x => `${x.type.toString(16).padStart(2, '0')}:${x.hex}`).join(' '))

  p('\n# Služby')
  const label = new Map(of('desc').filter(e => e.text).map(e => [e.uuid, e.text]))
  for (const s of (of('services').at(-1) || { list: [] }).list) {
    p(s.uuid + (s.firmware ? ' (firmware, vynecháno)' : '') + inCode(s.uuid))
    for (const c of s.chars) p(`  ${c.uuid} ${props(c.props)}${label.has(c.uuid) ? ` „${label.get(c.uuid)}“` : ''}${inCode(c.uuid)}`)
  }

  p('\n# Spojení a chyby')
  const count = new Map()
  for (const e of events) {
    const { t, ts, ...rest } = e
    if (t === 'err' || t === 'mtu' || (t === 'state' && (rest.error || rest.s === 'on')) || (t === 'notify' && e.status)) {
      const k = `${t} ${JSON.stringify(rest)}`; count.set(k, (count.get(k) || 0) + 1)
    }
  }
  for (const [k, n] of count) p(`${n}× ${k}`)

  p('\n# Hodnoty')
  for (const u of new Set(of('value').map(e => e.uuid))) {
    const v = of('value').filter(e => e.uuid === u), kinds = [...new Set(v.map(e => e.hex))]
    p(`${u}: ${v.length} zpráv, z toho oznámení ${v.filter(e => e.push).length}, různých ${kinds.length}, délky ${[...new Set(kinds.map(h => h.length / 2))].sort((a, b) => a - b).join('/')} B`)
    for (const h of kinds.length > 4 ? [...kinds.slice(0, 2), ...kinds.slice(-2)] : kinds) {
      const b = Core.bytes(h), pb = b.length > 1 && Core.proto(b), text = Buffer.from(b).toString('latin1')
      p(`  ${h.slice(0, 160)}${/^[\x20-\x7e]{2,}$/.test(text) ? ` „${text}“` : ''}${pb && pb.length ? ` | protobuf ${pb.slice(0, 20).map(x => `${x.path}=${x.value}`).join(' ')}` : ''}`)
    }
  }

  p('\n# Dotazy této aplikace a měření')
  const asked = new Map(of('ask').map(e => [Core.response(e.hex)?.id, e.hex]))
  const replies = of('value').filter(e => e.uuid.startsWith('6e400003')).map(e => ({ at: e.ts, ...Core.response(e.hex) }))
  p(`dotazů ${asked.size}, zodpovězeno ${replies.filter(r => asked.has(r.id)).length}`)
  for (const r of replies) {
    const who = asked.has(r.id) ? 'Kondice' : 'LARQ', at = new Date(r.at).toISOString()
    if (r.code !== 1) p(`${at} ${who}: kód ${r.code}`)
    if (r.what === 'TofState') p(`${at} ${who}: teď ${r.mm} mm, signál ${r.kcps}`)
    if (r.what === 'TimeSettings') p(`${at} ${who}: hodiny láhve ${new Date(r.ms).toISOString()}`)
    if (r.set) p(`${at} ${who}: ${r.what} ${JSON.stringify(r.set)}`)
    for (const x of r.items || []) p(`${at} ${who}: historie ${new Date(x.ts * 1000).toISOString()} ${x.mm} mm, signál ${x.kcps}, spouštěč ${x.trigger}`)
  }

  const list = sections(events)
  p('\n# Reakce na kroky skenu')
  p('kroky:', list.filter(s => s.kind === 'krok').map(s => `${s.name} (${s.values.length} zpráv)`).join(', ') || 'žádné')
  for (const r of reactions(list).slice(0, 40)) p(`${r.key}: v klidu ${r.lo} až ${r.hi}; ${r.hit.map(h => `${h.name} ${h.min} až ${h.max}`).join('; ')}`)

  const cal = calibration(list)
  p(`\n# Kalibrace: ${cal.count} objemů`)
  for (const b of cal.best) p(`${b.key}: shoda ${b.score.toFixed(3)}, šum ${b.noise}`)

  if (codeUuids.size) {
    p('\n# UUID v kódu aplikace LARQ')
    for (const [u, f] of codeUuids) p(`${u} ${f}`)
  }
  return out.join('\n')
}

function main(file) {
  const unzip = (...a) => execFileSync('unzip', a, { maxBuffer: 1 << 30 })
  const names = unzip('-Z1', file).toString().split('\n').filter(Boolean)
  const events = ['scan-starsi.jsonl', 'scan.jsonl'].filter(n => names.includes(n)).flatMap(n => lines(unzip('-p', file, n).toString()))
  const code = new Map()
  for (const n of names.filter(n => n.startsWith('larq/') && !/[*?[\]\\]/.test(n))) {
    for (const u of unzip('-p', file, n).toString('latin1').match(UUID) || []) if (!code.has(u.toLowerCase())) code.set(u.toLowerCase(), n)
  }
  console.log(report(events, code))
}

module.exports = { lines, advert, sections, reactions, calibration, report }
if (require.main === module) {
  if (process.argv[2]) main(process.argv[2])
  else { console.error('Použití: node nastroje/rozbor.js kondice-diagnostika.zip'); process.exitCode = 1 }
}
