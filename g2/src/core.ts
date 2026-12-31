// The same rules as the Android app: see core/ in this repository for the longer explanations.

export type Point = { latitude: number; longitude: number }
/** Metres from 0,0: east is x and north is y. */
export type Offset = { east: number; north: number }
export type Fix = Point & { accuracy: number; speed?: number; course?: number; timeMs: number }

const rad = Math.PI / 180
const mod = (a: number, n: number) => ((a % n) + n) % n
export const length = (o: Offset) => Math.hypot(o.east, o.north)
export const minus = (a: Offset, b: Offset): Offset => ({ east: a.east - b.east, north: a.north - b.north })
/** Degrees clockwise from north. */
export const bearing = (o: Offset) => mod(Math.atan2(o.east, o.north) / rad, 360)
/** Whole metres. Adding 0 turns -0 into 0. */
export const metres = (n: number) => Math.round(n) + 0

function scale(origin: Point) {
  const flat = 0.00669437999014
  const bend = 1 - flat * Math.sin(origin.latitude * rad) ** 2
  return {
    north: (6378137 * (1 - flat)) / (bend * Math.sqrt(bend)) * rad,
    east: (6378137 / Math.sqrt(bend)) * Math.cos(origin.latitude * rad) * rad,
  }
}

export function offset(origin: Point, p: Point): Offset {
  const s = scale(origin)
  return { east: (mod(p.longitude - origin.longitude + 540, 360) - 180) * s.east, north: (p.latitude - origin.latitude) * s.north }
}

export function pointAt(origin: Point, o: Offset): Point {
  const s = scale(origin)
  return { latitude: origin.latitude + o.north / s.north, longitude: origin.longitude + o.east / s.east }
}

const names = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW']
export const direction = (degrees: number) => names[Math.round(mod(degrees, 360) / 45) % 8]
const turn = (from: number, to: number) => mod(to - from + 540, 360) - 180

/** Worse measurements than this many metres are not worth showing. */
export const USABLE = 35
const STALE = 10_000

/** Makes jumpy measurements calm enough to read: a simple Kalman filter that holds still when you do. */
export class Tracker {
  position?: Point
  accuracy?: number
  heading?: string
  course?: number
  moving = false
  private origin?: Point
  private guess: Offset = { east: 0, north: 0 }
  private doubt = 0
  private lastTime = -Infinity
  private lastGood = -Infinity
  private slowSince?: number
  private settled?: Offset
  private arrow: Offset = { east: 0, north: 0 }
  private arrows = 0
  private lastArrow = 0

  silent(now: number) { return now - this.lastTime > STALE }
  weak(now: number) { return !this.position || now - this.lastGood > STALE }

  add(fix: Fix) {
    if (fix.timeMs <= this.lastTime) return
    this.lastTime = fix.timeMs
    this.accuracy = fix.accuracy
    if (fix.accuracy > USABLE) return
    const gap = fix.timeMs - this.lastGood
    const fresh = !this.origin || gap > 60_000
    this.lastGood = fix.timeMs
    if (fresh) {
      this.origin = { latitude: fix.latitude, longitude: fix.longitude }
      this.guess = { east: 0, north: 0 }
      this.doubt = fix.accuracy ** 2
      this.settled = undefined
      this.forgetCourse()
    }
    const measured = offset(this.origin!, fix)
    this.updateMoving(fix)
    if (!fresh) {
      const drift = (Math.max(fix.speed ?? 1, this.moving ? 1 : 0.1) * gap) / 1000
      this.doubt += drift ** 2
      const pull = this.doubt / (this.doubt + Math.max(fix.accuracy, 1) ** 2)
      this.guess = {
        east: this.guess.east + pull * (measured.east - this.guess.east),
        north: this.guess.north + pull * (measured.north - this.guess.north),
      }
      this.doubt *= 1 - pull
    }
    this.updateHeading(fix)
    let shown = this.guess
    if (this.moving) this.settled = undefined
    else if (!this.settled || length(minus(this.guess, this.settled)) > Math.max(5, fix.accuracy / 2)) this.settled = this.guess
    else shown = this.settled
    this.position = pointAt(this.origin!, shown)
  }

  private updateMoving(fix: Fix) {
    if (fix.speed === undefined) return
    if (fix.speed >= 0.7) {
      this.moving = true
      this.slowSince = undefined
    } else if (fix.speed < 0.4 && this.moving) {
      this.slowSince ??= fix.timeMs
      if (fix.timeMs - this.slowSince >= 3000) {
        this.moving = false
        this.slowSince = undefined
      }
    } else this.slowSince = undefined
  }

  private updateHeading(fix: Fix) {
    if (!this.moving) return this.forgetCourse()
    if (fix.course !== undefined && (fix.speed ?? 0) >= 0.4) {
      this.arrow = {
        east: this.arrow.east * 0.6 + Math.sin(fix.course * rad),
        north: this.arrow.north * 0.6 + Math.cos(fix.course * rad),
      }
      this.arrows++
      this.lastArrow = fix.timeMs
    }
    if (this.arrows < 2 || fix.timeMs - this.lastArrow > STALE) {
      this.heading = this.course = undefined
      return
    }
    this.course = bearing(this.arrow)
    if (!this.heading || Math.abs(turn(names.indexOf(this.heading) * 45, this.course)) > 28.5) this.heading = direction(this.course)
  }

  private forgetCourse() {
    this.arrow = { east: 0, north: 0 }
    this.arrows = 0
    this.heading = this.course = undefined
  }
}

/** Averages measurements taken while standing still. Precise ones count for more. */
export class Average {
  static readonly SECONDS = 10
  private origin?: Point
  private sum: Offset = { east: 0, north: 0 }
  private weights = 0
  private accuracies: number[] = []
  private first = 0
  private last = -Infinity

  add(fix: Fix) {
    if (fix.accuracy > USABLE || fix.timeMs <= this.last) return
    if (!this.origin) {
      this.origin = { latitude: fix.latitude, longitude: fix.longitude }
      this.first = fix.timeMs
    }
    const o = offset(this.origin, fix)
    const weight = 1 / Math.max(fix.accuracy, 1) ** 2
    this.sum = { east: this.sum.east + o.east * weight, north: this.sum.north + o.north * weight }
    this.weights += weight
    this.accuracies.push(fix.accuracy)
    this.last = fix.timeMs
  }

  get point() {
    return this.origin && pointAt(this.origin, { east: this.sum.east / this.weights, north: this.sum.north / this.weights })
  }
  get seconds() { return this.origin ? Math.floor((this.last - this.first) / 1000) : 0 }
  get done() { return this.accuracies.length >= 5 && this.seconds >= Average.SECONDS }
  get accuracy() { return [...this.accuracies].sort((a, b) => a - b)[Math.floor(this.accuracies.length / 2)] }
}

// Places

export type Place = { id: string; name: string; point: Point }
export type Chart = { origin?: Point; places: Place[]; selected?: string }
export const START = 'start'

export function destination(chart: Chart): Place | undefined {
  if (chart.selected === START) return chart.origin && { id: START, name: 'Start', point: chart.origin }
  return chart.places.find((p) => p.id === chart.selected)
}

/** Start, then the places, nearest first. */
export function choices(chart: Chart, here?: Point): Place[] {
  const start = chart.origin ? [{ id: START, name: 'Start', point: chart.origin }] : []
  const far = (p: Place) => (here ? length(offset(here, p.point)) : 0)
  return [...start, ...[...chart.places].sort((a, b) => far(a) - far(b))]
}

/** Saved text that can't be read counts as empty. */
export function readChart(text: string | null | undefined): Chart {
  try {
    const raw = JSON.parse(text || '{}')
    const ok = (p: any): p is Point => valid(p?.latitude, p?.longitude)
    return {
      origin: ok(raw.origin) ? raw.origin : undefined,
      places: (Array.isArray(raw.places) ? raw.places : []).filter((p: any) => typeof p?.id === 'string' && typeof p?.name === 'string' && ok(p.point)),
      selected: typeof raw.selected === 'string' ? raw.selected : undefined,
    }
  } catch {
    return { places: [] }
  }
}

const valid = (latitude: unknown, longitude: unknown) =>
  typeof latitude === 'number' && typeof longitude === 'number' && Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180

/** Coordinates such as "52.3702, 4.8952", or a full Google Maps link that holds them. */
export function readPoint(text: string): Point | undefined {
  const n = '([-+]?\\d{1,3}\\.\\d+)'
  let decoded = text.trim()
  try { decoded = decodeURIComponent(decoded) } catch { /* not encoded */ }
  const pins = [...decoded.matchAll(new RegExp(`!3d${n}!4d${n}`, 'g'))]
  const match =
    pins.at(-1) ??
    decoded.match(new RegExp(`^\\(?${n}\\s*[,;\\s]\\s*${n}\\)?$`)) ??
    decoded.match(new RegExp(`[?&](?:q|query|ll|destination)=(?:loc:)?${n},\\s*${n}`)) ??
    (/\/maps\/@/.test(decoded) ? decoded.match(new RegExp(`/@${n},${n}`)) : null)
  if (!match) return undefined
  const [latitude, longitude] = [Number(match[1]), Number(match[2])]
  return valid(latitude, longitude) ? { latitude, longitude } : undefined
}

// Glasses

/** Columns of up to two lines: you, and where you want to go. */
export type Hud = { x: string; y: string; label: string } | { message: string }

export function hud(tracker: Tracker, chart: Chart, now: number): Hud {
  if (tracker.silent(now)) return { message: 'Looking for GPS' }
  if (tracker.weak(now)) return { message: `GPS is weak, about ${Math.round(tracker.accuracy ?? 0)} m off` }
  if (!chart.origin) return { message: 'Tap, then hold, and choose Set 0,0 here' }
  const here = offset(chart.origin, tracker.position!)
  const goal = destination(chart)
  const at = goal && offset(chart.origin, goal.point)
  const near = at && length(minus(at, here)) <= 10
  const column = (key: 'east' | 'north', letter: string) => [here, at].filter((o) => !!o).map((o) => `${letter} ${metres(o![key])}`).join('\n')
  return { x: column('east', 'x'), y: column('north', 'y'), label: `${tracker.heading ?? ' '}\n${goal ? (near ? `${goal.name}: here` : goal.name) : ' '}` }
}
