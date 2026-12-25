'use strict'
/* Výpočty bez závislosti na telefonu. Testy: node --test */
const Core = (() => {
  const bytes = hex => Uint8Array.from((hex.match(/../g) || []).map(h => parseInt(h, 16)))
  const median = a => {
    const s = [...a].sort((x, y) => x - y), m = s.length >> 1
    return s.length ? (s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2) : NaN
  }

  /** Pole jedné zprávy protobuf: [{field, type, value}], u typu 2 jsou value bajty. Null = neplatná zpráva. */
  function fields(b) {
    const out = [], dv = new DataView(b.buffer, b.byteOffset, b.byteLength)
    let i = 0
    const varint = () => {
      let r = 0, m = 1
      for (let n = 0; n < 10; n++) {
        if (i >= b.length) return null
        const c = b[i++]
        r += (c & 127) * m
        m *= 128
        if (c < 128) return r
      }
      return null
    }
    while (i < b.length) {
      const key = varint()
      if (key === null) return null
      const field = Math.floor(key / 8), type = key % 8
      if (field < 1 || field > 5000) return null
      let value
      if (type === 0) { value = varint(); if (value === null) return null }
      else if (type === 5) { if (i + 4 > b.length) return null; value = dv.getUint32(i, true); i += 4 }
      else if (type === 1) { if (i + 8 > b.length) return null; value = dv.getFloat64(i, true); i += 8 }
      else if (type === 2) {
        const n = varint()
        if (n === null || i + n > b.length) return null
        value = b.subarray(i, i + n); i += n
      } else return null
      out.push({ field, type, value })
    }
    return out
  }

  /** Protobuf bez schématu. Vrátí [{path, value}] nebo null, když data nejsou platná zpráva. */
  function proto(b, prefix = '', depth = 0) {
    const all = fields(b), out = []
    if (!all) return null
    for (const { field, type, value } of all) {
      const path = prefix + field
      if (type === 0) out.push({ path, value })
      else if (type === 5) {
        const f = new Float32Array(Uint32Array.of(value).buffer)[0]
        out.push({ path: path + 'u', value })
        if (Number.isFinite(f) && Math.abs(f) > 1e-6 && Math.abs(f) < 1e9) out.push({ path: path + 'f', value: f })
      } else if (type === 1) {
        if (Number.isFinite(value) && Math.abs(value) > 1e-9 && Math.abs(value) < 1e12) out.push({ path: path + 'd', value })
      } else {
        const inner = value.length && depth < 6 ? proto(value, path + '.', depth + 1) : null
        if (inner) out.push(...inner)
      }
    }
    return out
  }

  // ---- protokol láhve, popis v PROTOKOL.md ----
  const URL = 'type.googleapis.com/'
  const LOG_LIMIT = 4 // odpověď má nejvýš 182 bajtů, vejde se do ní nejvýš 5 měření
  const vi = n => { const o = []; do { o.push(n % 128 + (n >= 128 ? 128 : 0)); n = Math.floor(n / 128) } while (n); return o }
  const u32 = n => [n & 255, n >>> 8 & 255, n >>> 16 & 255, n >>> 24]
  const sub = (field, body) => [field * 8 + 2, ...vi(body.length), ...body]
  const text = s => [...s].map(c => c.charCodeAt(0))

  /** Dotaz na láhev jako hex. what: 'TofLog' (měření po čase from v sekundách), 'TofState' (změřit teď), 'TimeSettings' (hodiny). */
  function request(id, what, from = 0) {
    const body = what === 'TofLog' ? sub(1, [...(from ? [8, ...vi(from)] : []), 21, ...u32(LOG_LIMIT)]) : []
    const any = [...sub(1, text(`${URL}RequestGetCap${what}`)), ...(body.length ? sub(2, body) : [])]
    return [13, ...u32(id), ...sub(2, any)].map(x => x.toString(16).padStart(2, '0')).join('')
  }

  /** Odpověď láhve: {id, code, what, items | mm, kcps | ms}. Bez těla (třeba prázdná historie) je what null. */
  function response(hex) {
    const all = fields(bytes(hex))
    if (!all) return null
    // Nulové hodnoty protobuf vynechává, proto výchozí 0.
    const get = (list, n) => ((list || []).find(x => x.field === n) || { value: 0 }).value
    const inner = (list, n) => { const v = get(list, n); return v ? fields(v) : [] }
    const out = { id: get(all, 1), code: get(all, 2), what: null }
    const any = inner(all, 3), url = any && get(any, 1)
    if (!url) return out
    out.what = String.fromCharCode(...url).replace(`${URL}ResponseGetCap`, '')
    const body = inner(any, 2)
    if (out.what === 'TofLog') out.items = (body || []).filter(x => x.field === 1 && x.type === 2).map(x => {
      const f = fields(x.value)
      return { ts: get(f, 1), trigger: get(f, 2), mm: get(f, 3), kcps: get(f, 4) }
    })
    if (out.what === 'TofState') { const f = inner(body, 1); out.mm = get(f, 1); out.kcps = get(f, 2) }
    if (out.what === 'TimeSettings') out.ms = get(inner(body, 1), 1)
    return out
  }

  /** Všechna čísla, která lze ze zprávy vyčíst. Klíč = charakteristika + umístění. U opakovaných polí platí poslední. */
  function signals(uuid, hex) {
    const b = bytes(hex), out = {}
    if (!b.length) return out
    const p = b.length > 1 ? proto(b) : null
    if (p) for (const { path, value } of p) out[`${uuid}|p${path}`] = value
    if (b.length <= 32) {
      const dv = new DataView(b.buffer)
      for (let i = 0; i < b.length; i++) {
        out[`${uuid}|b${i}`] = b[i]
        if (i + 1 < b.length) {
          out[`${uuid}|l${i}`] = dv.getUint16(i, true)
          out[`${uuid}|m${i}`] = dv.getUint16(i, false)
        }
      }
    }
    return out
  }

  /**
   * Čas nebo čítač: láhev stojí, a hodnota přesto v měřeních stále roste (nebo stále klesá).
   * Senzor v klidu kolísá na obě strany. Několik výjimek je povoleno kvůli přetečení bajtu.
   */
  function drifts(series) {
    let up = 0, down = 0
    for (const v of series) {
      if (new Set(v).size < 3) continue
      if (v.every((x, i) => !i || x >= v[i - 1])) up++
      else if (v.every((x, i) => !i || x <= v[i - 1])) down++
    }
    return Math.max(up, down) >= series.length * 0.6
  }

  /**
   * Který signál odpovídá hladině? steps = [{ml, values: {klíč: [čísla]}}].
   * Vyhoví jen signál, který s objemem stále roste, nebo stále klesá, a při stejné hladině se nemění.
   * Čas a čítače vypadnou díky pořadí kroků: prázdná, plná, pak postupné odlévání.
   */
  function rank(steps) {
    if (steps.length < 4) return []
    const order = steps.map((s, i) => i).sort((a, b) => steps[a].ml - steps[b].ml)
    const res = []
    for (const key of Object.keys(steps[0].values)) {
      if (!steps.every(s => s.values[key] && s.values[key].length)) continue
      if (drifts(steps.map(s => s.values[key]))) continue
      const med = order.map(i => median(steps[i].values[key]))
      const range = Math.max(...med) - Math.min(...med)
      if (!(range > 0) || new Set(med).size < med.length - 1) continue
      const dir = Math.sign(med[med.length - 1] - med[0])
      let back = 0
      for (let i = 1; i < med.length; i++) back += Math.max(0, -dir * (med[i] - med[i - 1]))
      const noise = Math.max(...order.map(i => {
        const v = steps[i].values[key]
        return median(v.map(x => Math.abs(x - median(v))))
      }))
      // Odchylka od přímky: láhev je skoro válec, vzdálenost má být zhruba lineární.
      const x = order.map(i => steps[i].ml), n = x.length
      const mx = x.reduce((a, c) => a + c) / n, my = med.reduce((a, c) => a + c) / n
      let sxy = 0, sxx = 0, syy = 0
      for (let i = 0; i < n; i++) { sxy += (x[i] - mx) * (med[i] - my); sxx += (x[i] - mx) ** 2; syy += (med[i] - my) ** 2 }
      const r2 = sxy * sxy / (sxx * syy)
      const score = r2 - back / range * 2 - noise / range * 2
      if (score > 0.8) res.push({ key, score, r2, noise })
    }
    // Při shodě má přednost pole zprávy (p) před hrubými bajty.
    return res.sort((a, b) => Math.abs(b.score - a.score) > 0.005 ? b.score - a.score
      : (b.key.includes('|p') - a.key.includes('|p')) || b.score - a.score)
  }

  /** Křivka signál → ml: seřazené body, vynucená monotonie (isotonická regrese). */
  function curve(points) {
    const groups = new Map()
    for (const p of points) {
      if (!Number.isFinite(p.raw) || !Number.isFinite(p.ml)) continue
      if (!groups.has(p.raw)) groups.set(p.raw, [])
      groups.get(p.raw).push(p.ml)
    }
    const pts = [...groups].map(([raw, a]) => ({ raw, ml: a.reduce((x, y) => x + y) / a.length, w: a.length }))
      .sort((a, b) => a.raw - b.raw)
    if (pts.length < 2) return null
    const n = pts.length, mr = pts.reduce((a, p) => a + p.raw, 0) / n, mv = pts.reduce((a, p) => a + p.ml, 0) / n
    const dir = pts.reduce((a, p) => a + (p.raw - mr) * (p.ml - mv), 0) < 0 ? -1 : 1
    const blocks = []
    for (const p of pts) {
      blocks.push({ sum: p.ml * p.w, w: p.w, raws: [p.raw] })
      while (blocks.length > 1) {
        const a = blocks[blocks.length - 2], b = blocks[blocks.length - 1]
        if (dir * (b.sum / b.w - a.sum / a.w) >= 0) break
        blocks.splice(-2, 2, { sum: a.sum + b.sum, w: a.w + b.w, raws: [...a.raws, ...b.raws] })
      }
    }
    return blocks.flatMap(b => b.raws.map(raw => ({ raw, ml: b.sum / b.w })))
  }

  function toMl(c, raw) {
    if (!c || !Number.isFinite(raw)) return NaN
    if (raw <= c[0].raw) return c[0].ml
    for (let i = 1; i < c.length; i++) if (raw <= c[i].raw) {
      const a = c[i - 1], b = c[i]
      return a.ml + (b.ml - a.ml) * (raw - a.raw) / (b.raw - a.raw)
    }
    return c[c.length - 1].ml
  }

  /** Měření daleko mimo kalibrovaný rozsah (náklon, otevřené víčko) se nepoužije. */
  function plausible(c, raw) {
    const lo = c[0].raw, hi = c[c.length - 1].raw, m = (hi - lo) * 0.1
    return raw >= lo - m && raw <= hi + m
  }

  /** Odhad chyby: každý vnitřní bod se spočítá z ostatních. Vrací největší odchylku v ml. */
  function error(points) {
    const s = [...points].sort((a, b) => a.raw - b.raw)
    let worst = NaN
    for (let i = 1; i < s.length - 1; i++) {
      const e = Math.abs(toMl(curve(s.filter((_, j) => j !== i)), s[i].raw) - s[i].ml)
      worst = Number.isNaN(worst) ? e : Math.max(worst, e)
    }
    return worst
  }

  /** Jedna série čtení → jedna hodnota, nebo null, když čtení kolísá. */
  function settle(mls, tolerance) {
    if (!mls.length) return null
    const m = median(mls)
    const ok = mls.filter(v => Math.abs(v - m) <= tolerance / 2)
    return ok.length * 2 > mls.length ? median(ok) : null
  }

  /**
   * Nová hladina oproti uložené. Změna pod prahem se nezapíše a uložená hladina zůstane,
   * malé doušky se proto sečtou.
   */
  function step(level, ml, { minDrink = 30, minRefill = 50 } = {}) {
    if (level === null || level === undefined) return { level: ml, type: 'start' }
    const d = level - ml
    if (d >= minDrink) return { level: ml, type: 'drink', ml: Math.round(d) }
    if (-d >= minRefill) return { level: ml, type: 'refill', ml: Math.round(-d) }
    return { level, type: 'none' }
  }

  /** Objemy pro kalibraci: prázdná, plná, pak odlévání. */
  function plan(capacity) {
    const s = Math.round(capacity / 60) * 10
    return [0, capacity, ...[1, 2, 3, 4, 5].map(i => capacity - i * s)].filter((v, i) => i < 2 || v > s / 2)
  }

  return { LOG_LIMIT, bytes, median, fields, proto, request, response, signals, drifts, rank, curve, toMl, plausible, error, settle, step, plan }
})()
if (typeof module !== 'undefined') module.exports = Core
