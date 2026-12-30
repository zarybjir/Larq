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

  const envelope = (id, name, body) => {
    const any = [...sub(1, text(URL + name)), ...(body.length ? sub(2, body) : [])]
    return [13, ...u32(id), ...sub(2, any)].map(x => x.toString(16).padStart(2, '0')).join('')
  }

  /**
   * Dotaz na láhev jako hex. what: 'TofLog' (měření po čase from v sekundách), 'TofState' (změřit teď),
   * 'TimeSettings' (hodiny), 'HydroReminderSettings' (připomínky), 'DoNotDisturbSettings' (nerušit),
   * 'UiState' (co láhev právě dělá).
   */
  function request(id, what, from = 0) {
    const body = what === 'TofLog' ? sub(1, [...(from ? [8, ...vi(from)] : []), 21, ...u32(LOG_LIMIT)]) : []
    return envelope(id, `RequestGetCap${what}`, body)
  }

  /**
   * Zápis. what: 'HydroReminderSettings' nebo 'DoNotDisturbSettings' (s = všechna pole nastavení),
   * 'TimeSettings' ({ms}), 'UvActivate' ({mode}: 1 běžné, 2 důkladné, 3 zastavit), 'PowerSavingMode' ({mode}: 1 vypnout).
   */
  function command(id, what, s) {
    if (what === 'TimeSettings') return envelope(id, 'RequestSetCapTimeSettings', sub(1, [8, ...vi(s.ms)]))
    if (what === 'UvActivate' && [1, 2, 3].includes(s.mode) || what === 'PowerSavingMode' && s.mode === 1) return envelope(id, `RequestSetCap${what}`, [8, s.mode])
    const e = (n, v) => v ? [n * 8, ...vi(v)] : [], x = (n, v) => v ? [n * 8 + 5, ...u32(v)] : []
    const f = (n, v) => v ? [n * 8 + 5, ...new Uint8Array(Float32Array.of(v).buffer)] : []
    const all = [...e(1, s.state), ...x(2, s.start), ...x(3, s.stop)]
    if (what === 'HydroReminderSettings') all.push(...x(4, s.interval), ...sub(5, s.color.flatMap((v, i) => f(i + 1, v))))
    else if (what === 'DoNotDisturbSettings') all.push(...x(4, s.snooze))
    else throw new Error('neznámé nastavení')
    return envelope(id, `RequestSetCap${what}`, sub(1, all))
  }

  // ---- druhy nápojů ----
  /** Podíl, který se počítá do denního cíle. Nealkoholické nápoje se počítají celé, alkohol vůbec. */
  const KINDS = { voda: ['Voda', 1], caj: ['Čaj', 1], kava: ['Káva', 1], mleko: ['Mléko', 1], dzus: ['Džus', 1], limo: ['Limonáda', 1], alkohol: ['Alkohol', 0] }
  const counted = x => x.ml * (KINDS[x.kind] || KINDS.voda)[1]
  const total = (log, date) => log.filter(x => new Date(x.ts).toDateString() === new Date(date).toDateString()).reduce((a, x) => a + counted(x), 0)

  // ---- oznámení v telefonu ----
  /** Čas dne v sekundách mezi from a to, i přes půlnoc. */
  const inside = (sec, from, to) => from <= to ? sec >= from && sec < to : sec >= from || sec < to

  /**
   * Oznámení, která se mají teď ukázat. S = uložená data, now = Date,
   * at = {battery (% nebo null), from, to (noční klid, s), synced (láhev odpověděla)}.
   * Vrací {list: [{id, title, text, quiet}], sent}, sent patří zpátky do S.sent.
   * Při blikání podle plánu má každá úroveň vlastní připomínku: note (min, 0 = žádná) a loud (se zvukem).
   */
  function notices(S, now, at) {
    const list = [], sent = { ...S.sent }, t = +now, sec = now.getHours() * 3600 + now.getMinutes() * 60 + now.getSeconds()
    if (at.battery !== null && at.battery > 30) sent.battery = 0
    if (inside(sec, at.from, at.to)) return { list, sent }
    const sum = total(S.log, now), wake = t - ((sec - at.to + DAY) % DAY) * 1000
    const last = Math.max(0, ...S.log.filter(x => x.ts <= t).map(x => x.ts))
    // Odpočet začíná posledním pitím, poslední připomínkou nebo koncem noci. Minuta rezervy pokrývá nepřesné spouštění.
    const since = Math.max(wake, sent.drink || 0, last)
    let every = S.phone.remind, worse = false, loud = true, missing = ''
    if (S.cfg && S.cfg.remind && S.cfg.plan) {
      const late = planned(S.goal, now, at.from, at.to) - sum, i = level(S.cfg.levels, late), l = S.cfg.levels[i]
      every = l.note || 0
      loud = !!l.loud
      if (i) missing = ` Do plánu chybí ${Math.round(late)} ml.`
      // Horší úroveň se ohlásí hned, jen ne těsně po napití.
      worse = every > 0 && i > (sent.level || 0) && t - last >= 15 * 60000
      if (worse || !every || i <= (sent.level || 0)) sent.level = i
    }
    if (every && sum < S.goal && (worse || t - since >= every * 60000 - 60000)) {
      sent.drink = t
      list.push({ id: 1, title: 'Čas se napít', text: `Dnes ${Math.round(sum)} z ${S.goal} ml.${missing}` + (at.synced ? '' : ' Láhev nebyla v dosahu, údaj nemusí být úplný.'), quiet: !loud })
    }
    if (S.phone.care && at.battery !== null && at.battery <= 15 && !sent.battery) {
      sent.battery = 1
      list.push({ id: 2, title: 'Slabá baterie láhve', text: `Zbývá ${at.battery} %.` })
    }
    const f = S.phone.care && S.filter && filterUse(S.filter, S.log, t), key = f && `${S.filter.from}:${f.state}`
    if (f && f.state !== 'ok' && sent.filter !== key) {
      sent.filter = key
      list.push({ id: 3, title: 'Filtr láhve', text: f.state === 'soon' ? 'Brzy bude potřeba výměna.' : 'Filtr je na konci životnosti.' })
    }
    return { list, sent }
  }

  // ---- záloha ----
  const backup = (S, now) => JSON.stringify({ hladina: 1, at: +now, data: S })
  /** Záloha → {at, data}, nebo null. Přebírá jen známá pole ve správném tvaru, soubor mohl kdokoli upravit. */
  function restore(json) {
    let b
    try { b = JSON.parse(json) } catch (e) { return null }
    if (!b || b.hladina !== 1 || !b.data || typeof b.data !== 'object') return null
    const d = b.data, n = (v, lo, hi, def) => typeof v === 'number' && v >= lo && v <= hi ? v : def, arr = v => Array.isArray(v) ? v : []
    const T = 4e12, points = arr(d.cal && d.cal.points).filter(p => p && n(p.ml, 0, 3000, null) !== null && n(p.raw, 1, 2000, null) !== null).map(p => ({ ml: p.ml, raw: p.raw }))
    const c = d.cfg, color = c && Array.isArray(c.color) && c.color.length === 3 ? c.color.map(v => n(v, 0, 1, 0)) : null
    const levels = arr(c && c.levels).filter(l => l && Array.isArray(l.color) && l.color.length === 3).slice(0, 5).map((l, i) => ({ behind: i ? n(l.behind, 1, 5000, i * 200) : 0,
      color: l.color.map(v => n(v, 0, 1, 0)), bright: n(l.bright, 0.1, 1, 1), every: n(l.every, 0, 1440, 60), note: n(l.note, 0, 1440, 0), loud: !!l.loud })).sort((a, b) => a.behind - b.behind)
    const p = d.phone || {}, f = d.filter, data = {
      bottle: d.bottle && /^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(d.bottle.addr) ? { addr: d.bottle.addr, name: String(d.bottle.name || '').slice(0, 60) } : null,
      capacity: n(d.capacity, 200, 3000, 680), goal: n(d.goal, 500, 6000, 2000), minDrink: n(d.minDrink, 10, 200, 30),
      cal: d.cal && d.cal.key === 'mm' && points.length >= 3 ? { key: 'mm', points, curve: curve(points), error: error(points), at: n(d.cal.at, 0, T, 0), ...(d.cal.kept ? { kept: true } : {}) } : null,
      level: n(d.level, 0, 3000, null), levelAt: n(d.levelAt, 0, T, 0), cursor: n(d.cursor, 0, T / 1000, null),
      log: arr(d.log).filter(x => x && n(x.ts, 1, T, 0) && n(x.ml, 1, 3000, 0)).map(x => ({ ts: x.ts, ml: x.ml, ...(x.hand ? { hand: 1 } : {}), ...(Object.hasOwn(KINDS, x.kind) ? { kind: x.kind } : {}) })),
      cfg: c && typeof c === 'object' ? { remind: !!c.remind, every: n(c.every, 1, 1440, 60), mode: c.mode === 1 ? 1 : 2, color, night: ['off', 'auto', 'on'].includes(c.night) ? c.night : 'off', from: n(c.from, 0, DAY - 1, 79200), to: n(c.to, 0, DAY - 1, 25200),
        ...(levels.length ? { plan: !!c.plan, levels, ...(c.plain ? { plain: true } : {}) } : {}) } : null,
      filter: f && Object.hasOwn(FILTERS, f.type) && n(f.from, 1, T, 0) ? { type: f.type, from: f.from } : null,
      phone: { sync: n(p.sync, 0, 1440, 0), remind: n(p.remind, 0, 1440, 0), care: !!p.care },
      steps: mergeSteps({}, d.steps && typeof d.steps === 'object' ? d.steps : {}), white: !!d.white,
      moves: arr(d.moves).filter(x => x && n(x.ts, 1, T, 0) && n(x.min, 1, 1440, 0)).map(x => ({ ts: x.ts, min: x.min, kind: Object.hasOwn(MOVES, x.kind) ? x.kind : 'jine', ...(typeof x.id === 'string' && /^[\w-]{1,64}$/.test(x.id) ? { id: x.id } : {}) })),
      hidden: arr(d.hidden).filter(x => typeof x === 'string' && /^[\w-]{1,64}$/.test(x)).slice(-300),
      weight: arr(d.weight).filter(x => x && n(x.ts, 1, T, 0) && n(x.kg, 20, 400, 0)).map(x => ({ ts: x.ts, kg: x.kg })),
      target: { steps: n(d.target && d.target.steps, 500, 100000, 8000), move: n(d.target && d.target.move, 1, 1440, 30), weight: n(d.target && d.target.weight, 20, 400, null) },
    }
    return { at: n(b.at, 0, T, 0), data }
  }

  // ---- filtr ----
  /** Výdrž podle výrobce: Essential 94 l, Advanced 151 l, oba nejvýš 2 měsíce. */
  const FILTERS = { essential: 94000, advanced: 151000 }
  /** Opotřebení filtru z pití od výměny. Ručně zapsané pití (hand) z láhve nebylo. */
  function filterUse(filter, log, now) {
    const ml = log.filter(x => x.ts >= filter.from && !x.hand).reduce((a, x) => a + x.ml, 0), days = Math.max(0, Math.floor((now - filter.from) / 864e5))
    const used = Math.max(ml / FILTERS[filter.type], days / 60)
    return { ml, days, limit: FILTERS[filter.type], used, state: used >= 1 ? 'replace' : used >= 0.9 ? 'soon' : 'ok' }
  }

  // ---- nastavení láhve ----
  const DAY = 86400
  /** Místní čas dne v sekundách → čas dne v láhvi (UTC, 1 až 86400). shift = o kolik s je telefon před láhví. */
  const toBottle = (sec, tz, shift = 0) => ((sec - tz - shift) % DAY + DAY) % DAY || DAY
  const toLocal = (sec, tz, shift = 0) => ((sec + tz + shift) % DAY + DAY) % DAY

  /**
   * Přání uživatele → nastavení láhve. Pole, která přání neřeší (průhlednost barvy, odklad), zůstanou z now.
   * cfg = {remind, every (min), mode (1 pevný, 2 přizpůsobený), color [r, g, b] nebo null (neměnit), night ('off', 'auto', 'on'), from, to (s, místní čas)}
   */
  function wanted(cfg, now, tz, shift = 0) {
    const from = toBottle(cfg.from, tz, shift), to = toBottle(cfg.to, tz, shift), night = cfg.night === 'auto'
    return {
      // Připomínky běží jen mimo noc. Bez nočního klidu celý den.
      rem: { state: cfg.remind ? cfg.mode : 0, start: night ? to : 1, stop: night ? from : DAY, interval: cfg.every * 60, color: cfg.color ? [...cfg.color, now.rem.color[3] || 1] : now.rem.color },
      dnd: { state: { off: 0, on: 1, auto: 2 }[cfg.night], start: night ? from : now.dnd.start, stop: night ? to : now.dnd.stop, snooze: now.dnd.snooze },
    }
  }

  // ---- plán a úrovně blikání ----
  /** Kolik ml má být v tuto chvíli vypito: rovnoměrně od konce do začátku nočního klidu. */
  function planned(goal, now, from, to) {
    const sec = now.getHours() * 3600 + now.getMinutes() * 60 + now.getSeconds(), long = (from - to + DAY) % DAY || DAY
    return sec < to ? 0 : goal * Math.min(1, (sec - to) / long)
  }
  /** Pořadí úrovně pro skluz v ml. Úrovně jsou seřazené, první platí vždy. */
  const level = (levels, behind) => levels.reduce((best, l, i) => i && behind >= l.behind ? i : best, 0)
  /** Přání s úrovněmi → přání s jednou barvou a intervalem pro daný skluz. Láhev sama úrovně nezná. */
  function effective(cfg, behind) {
    if (!cfg.remind || !cfg.plan) return cfg
    const l = cfg.levels[level(cfg.levels, behind)]
    return { ...cfg, remind: l.every > 0, every: l.every || cfg.every, mode: 1, color: cfg.plain ? null : l.color.map(v => v * l.bright) }
  }

  /** Nastavení láhve → přání, pro první zobrazení. */
  function current({ rem, dnd }, tz, shift = 0) {
    const min = s => Math.round(s / 60) * 60 % DAY, dark = !rem.color[0] && !rem.color[1] && !rem.color[2]
    return { remind: rem.state !== 0, every: Math.round(rem.interval / 60) || 60, mode: rem.state === 1 ? 1 : 2, color: dark ? [1, 1, 1] : rem.color.slice(0, 3),
      night: ['off', 'on', 'auto'][dnd.state] || 'off', from: dnd.start ? min(toLocal(dnd.start, tz, shift)) : 22 * 3600, to: dnd.stop ? min(toLocal(dnd.stop, tz, shift)) : 7 * 3600 }
  }

  /** Stejné nastavení? Časy s tolerancí minuty (posun hodin), barva s tolerancí zaokrouhlení. */
  function same(a, b) {
    const time = (x, y) => { const d = Math.abs(x - y); return Math.min(d, DAY - d) <= 60 }
    return a.state === b.state && time(a.start, b.start) && time(a.stop, b.stop) && (a.interval || 0) === (b.interval || 0) &&
      (a.snooze || 0) === (b.snooze || 0) && (a.color || []).every((v, i) => Math.abs(v - b.color[i]) < 0.01)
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
    if (out.what === 'HydroReminderSettings') {
      const f = inner(body, 1), c = inner(f, 5), float = n => new Float32Array(Uint32Array.of(get(c, n)).buffer)[0]
      out.set = { state: get(f, 1), start: get(f, 2), stop: get(f, 3), interval: get(f, 4), color: [1, 2, 3, 4].map(float) }
    }
    if (out.what === 'DoNotDisturbSettings') { const f = inner(body, 1); out.set = { state: get(f, 1), start: get(f, 2), stop: get(f, 3), snooze: get(f, 4) } }
    if (out.what === 'UiState') { out.ui = get(body, 1); out.saving = get(body, 2) === 0 }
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

  // Obvyklá vzdálenost hladiny u láhve 680 ml, zaokrouhlená. Slouží jen ke kontrole kalibrace, měření se počítá z vlastních bodů.
  const USUAL = [[0, 211], [50, 202], [100, 189], [200, 157], [300, 120], [450, 78], [600, 42], [680, 19]]
  /** Obvyklá vzdálenost v mm pro objem, null pro jinou velikost láhve. */
  function usual(ml, capacity) {
    if (capacity < 640 || capacity > 720 || !(ml >= 0)) return null
    const i = Math.max(1, USUAL.findIndex(p => p[0] >= ml)), [a, b] = ml > 680 ? USUAL.slice(-2) : [USUAL[i - 1], USUAL[i]]
    return Math.max(5, Math.round(a[1] + (b[1] - a[1]) * (ml - a[0]) / (b[0] - a[0])))
  }
  /** Kalibrační body, které se od obvyklých hodnot liší víc, než dělá rozdíl mezi kusy. Dno prázdné láhve odráží hůř, má větší toleranci. */
  const odd = (points, capacity) => points.map(p => ({ ...p, usual: usual(p.ml, capacity) }))
    .filter(p => p.usual !== null && Math.abs(p.raw - p.usual) > (p.ml < 30 ? 25 : 15))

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

  /** Místní den jako RRRR-MM-DD. */
  function dayKey(t) { const d = new Date(t), two = n => String(n).padStart(2, '0'); return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}` }

  /** Údaje pro widget na ploše. Den je místní, aby widget sám poznal půlnoc. */
  function summary(S, now) {
    const known = S.cal && S.level !== null
    return { day: dayKey(now), ml: Math.round(total(S.log, now)), goal: S.goal, capacity: S.capacity, steps: S.target.steps, ...(known ? { level: Math.round(S.level), at: S.levelAt } : {}) }
  }

  // ---- pohyb, váha a grafy ----
  const MOVES = { chuze: 'Chůze', beh: 'Běh', kolo: 'Kolo', plavani: 'Plavání', posilovani: 'Posilování', joga: 'Jóga', jine: 'Jiné' }
  /** Posledních n dní včetně dneška, poledne kvůli změně času. */
  const lastDays = (n, now) => Array.from({ length: n }, (_, i) => { const d = new Date(now); d.setHours(12, 0, 0, 0); d.setDate(d.getDate() - (n - 1 - i)); return d })
  /**
   * Denní hodnoty veličiny water (ml), steps, move (min) nebo weight (kg). v = null znamená, že údaj není:
   * den před prvním záznamem, kroky bez měření, den bez vážení. Tyto dny se nepočítají ani do průměru.
   */
  function series(S, what, n, now) {
    const groups = new Map(), list = { water: S.log, move: S.moves, weight: S.weight }[what]
    if (list) for (const x of [...list].sort((a, b) => a.ts - b.ts)) {
      const k = dayKey(x.ts), v = what === 'water' ? counted(x) : what === 'move' ? x.min : x.kg
      groups.set(k, what === 'weight' ? v : (groups.get(k) || 0) + v)
    }
    const first = [...groups.keys()].sort()[0]
    return lastDays(n, now).map(d => {
      const day = dayKey(d)
      return { day, v: what === 'steps' ? S.steps[day] ?? null : groups.get(day) ?? (what !== 'weight' && first && day > first ? 0 : null) }
    })
  }
  /** Průměr dne za každých sedm dní, day = první den týdne. */
  function weekly(list) {
    const out = []
    for (let i = 0; i < list.length; i += 7) {
      const vs = list.slice(i, i + 7).filter(x => x.v !== null).map(x => x.v)
      out.push({ day: list[i].day, v: vs.length ? vs.reduce((a, b) => a + b, 0) / vs.length : null })
    }
    return out
  }
  /** Souhrn dní s údajem: počet, průměr, dny se splněným cílem a změna od prvního k poslednímu. */
  function stats(list, goal) {
    const vs = list.filter(x => x.v !== null).map(x => x.v)
    return { n: vs.length, mean: vs.length ? vs.reduce((a, b) => a + b, 0) / vs.length : null, hit: goal ? vs.filter(v => v >= goal).length : 0, change: vs.length > 1 ? vs.at(-1) - vs[0] : null }
  }
  /** Osa grafu: kulaté kroky, nejvýš čtyři. Od nuly, jen u váhy kolem naměřených hodnot. */
  function scale(lo, hi, zero = true) {
    if (zero) lo = 0
    if (hi - lo < 1e-9) hi = lo + 1
    const raw = (hi - lo) / 3, p = 10 ** Math.floor(Math.log10(raw)), step = [1, 2, 2.5, 5, 10].map(k => k * p).find(k => k >= raw - 1e-9)
    const a = Math.floor(lo / step + 1e-9) * step, b = Math.ceil(hi / step - 1e-9) * step, ticks = []
    for (let i = 0; a + i * step <= b + step / 1e6; i++) ticks.push(+(a + i * step).toFixed(6))
    return { lo: a, hi: ticks.at(-1), ticks }
  }
  /** Nové denní součty kroků z telefonu. Dny bez údaje nechá, jak byly, a drží nejvýš 400 dní. */
  /** Druh aktivity podle čísla ExerciseSessionType z Androidu nebo názvu ze Samsung Health, ostatní jsou „jine“. */
  const TYPES = {
    chuze: [53, 21, 40, 'WALKING', 'HIKING', 'BACKPACKING'], beh: [33, 34, 'RUNNING', 'TRACK_RUNNING', 'TREADMILL'], kolo: [4, 5, 'BIKING', 'MOUNTAIN_BIKING', 'STATIONARY_BIKING'],
    plavani: [48, 49, 'POOL_SWIMMING', 'OPEN_WATER_SWIMMING'], joga: [57, 27, 46, 'YOGA', 'PILATES', 'STRETCHING'],
    posilovani: [6, 8, 20, 45, 55, ...'WEIGHT_MACHINE CIRCUIT_TRAINING PUSH_UPS PULL_UPS SIT_UPS MOUNTAIN_CLIMBERS JUMPING_JACKS BURPEES BENCH_PRESS SQUATS LUNGES LEG_PRESSES LEG_EXTENSIONS LEG_CURLS BACK_EXTENSIONS LAT_PULLDOWNS DEADLIFTS SHOULDER_PRESSES FRONT_RAISES LATERAL_RAISES CRUNCH LEG_RAISES PLANK ARM_CURLS ARM_EXTENSIONS'.split(' ')],
  }
  /**
   * Doplní aktivity z Health Connect a Samsung Health. Ruční zápisy zůstávají. Načtené (id) se od času from nahradí novým seznamem, tím se projeví i změny a smazání v telefonu.
   * hidden = id aktivit smazaných v této aplikaci. Tutéž aktivitu mohou zapsat dvě aplikace, z překrytých zůstane delší.
   */
  function mergeMoves(old, list, from, hidden) {
    const found = list.filter(x => x && typeof x.id === 'string' && x.ts > 0 && x.end - x.ts >= 30000 && !hidden.includes(x.id)).sort((a, b) => (b.end - b.ts) - (a.end - a.ts)), kept = []
    for (const x of found) if (!kept.some(y => y.app !== x.app && Math.min(x.end, y.end) - Math.max(x.ts, y.ts) > (x.end - x.ts) / 2)) kept.push(x)
    return [...old.filter(x => !x.id || x.ts < from), ...kept.map(x => ({ ts: x.ts, min: Math.min(1440, Math.round((x.end - x.ts) / 60000)), kind: (Object.entries(TYPES).find(t => t[1].includes(x.type)) || ['jine'])[0], id: x.id }))].sort((a, b) => a.ts - b.ts)
  }

  function mergeSteps(old, days) {
    const all = { ...old }
    for (const [k, v] of Object.entries(days)) if (/^\d{4}-\d\d-\d\d$/.test(k) && Number.isFinite(v) && v >= 0 && v < 1e6) all[k] = Math.max(all[k] || 0, Math.round(v)) // jeden ze zdrojů mohl při čtení chybět
    return Object.fromEntries(Object.entries(all).sort(([a], [b]) => a < b ? -1 : 1).slice(-400))
  }

  return { usual, odd, LOG_LIMIT, bytes, median, fields, proto, request, command, response, toBottle, toLocal, wanted, current, same, planned, level, effective, KINDS, counted, total, inside, notices, backup, restore, FILTERS, filterUse, dayKey, summary, MOVES, series, weekly, stats, scale, mergeSteps, mergeMoves, signals, drifts, rank, curve, toMl, plausible, error, settle, step, plan }
})()
if (typeof module !== 'undefined') module.exports = Core
