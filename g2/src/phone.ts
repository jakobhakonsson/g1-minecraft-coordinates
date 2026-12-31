import { START, bearing, choices, destination, direction, length, metres, minus, offset, readPoint, type Tracker } from './core.ts'
import type { Store } from './store.ts'

const $ = <T extends Element = HTMLElement>(id: string) => document.getElementById(id) as unknown as T
const svg = (name: string, attributes: Record<string, string | number>, text?: string) => {
  const e = document.createElementNS('http://www.w3.org/2000/svg', name)
  for (const [k, v] of Object.entries(attributes)) e.setAttribute(k, `${v}`)
  if (text) e.textContent = text
  return e
}

/** The page inside the Even app: a compass in thin lines, and the list of places. */
export class Phone {
  private store: Store
  private tracker: Tracker
  private facing?: number
  private listed = ''

  constructor(store: Store, tracker: Tracker, on: { setOrigin(): void; savePlace(): void }) {
    this.store = store
    this.tracker = tracker
    this.drawDial()
    this.listenToCompass()
    $('set').onclick = () => {
      if (!store.chart.origin) return on.setOrigin()
      this.ask('Replace 0,0? All places get new numbers. The current 0,0 is kept as a place.', 'Replace', on.setOrigin)
    }
    $('here').onclick = () => { $<HTMLDialogElement>('add').close(); on.savePlace() }
    $('open').onclick = () => $<HTMLDialogElement>('add').showModal()
    $('cancel').onclick = () => $<HTMLDialogElement>('add').close()
    const check = () => {
      const text = $<HTMLInputElement>('where').value
      const point = readPoint(text)
      $('found').textContent = !text ? '' : point ? 'Found.' : /goo\.gl/.test(text)
        ? 'Short links hold no coordinates. In Google Maps, hold your finger on the spot and copy the coordinates.'
        : 'Paste coordinates such as 52.3702, 4.8952.'
      $<HTMLButtonElement>('save').disabled = !point || !$<HTMLInputElement>('name').value.trim()
    }
    $('where').oninput = $('name').oninput = check
    $('save').onclick = () => {
      store.add($<HTMLInputElement>('name').value.trim(), readPoint($<HTMLInputElement>('where').value)!)
      $<HTMLInputElement>('name').value = $<HTMLInputElement>('where').value = ''
      check()
      $<HTMLDialogElement>('add').close()
    }
    check()
  }

  private ask(text: string, yes: string, action: () => void) {
    $('question').textContent = text
    $('yes').textContent = yes
    $('yes').onclick = () => { $<HTMLDialogElement>('ask').close(); action() }
    $('no').onclick = () => $<HTMLDialogElement>('ask').close()
    $<HTMLDialogElement>('ask').showModal()
  }

  private drawDial() {
    const dial = $('dial')
    for (let d = 0; d < 360; d += 6) {
      const long = d % 30 === 0
      dial.append(svg('line', { x1: 0, y1: -144, x2: 0, y2: long ? -135 : -139, transform: `rotate(${d})`, class: long ? 'long' : 'short' }))
    }
    for (const [i, name] of ['N', 'E', 'S', 'W'].entries()) {
      const a = (i * Math.PI) / 2
      dial.append(svg('text', { x: Math.sin(a) * 118, y: -Math.cos(a) * 118, class: `letter ${name}` }, name))
    }
  }

  /** Android reports it by itself. iPhones want a tap first. */
  private listenToCompass() {
    const hear = (e: DeviceOrientationEvent) => {
      const iphone = (e as any).webkitCompassHeading
      if (typeof iphone === 'number') this.facing = iphone
      else if (e.absolute && e.alpha !== null) this.facing = 360 - e.alpha
      else return
      this.turn()
    }
    addEventListener('deviceorientationabsolute' as 'deviceorientation', hear)
    const ask = (globalThis as any).DeviceOrientationEvent?.requestPermission
    if (!ask) return
    $('compass').onclick = async () => { if ((await ask().catch(() => '')) === 'granted') addEventListener('deviceorientation', hear) }
  }

  private turn() {
    const facing = this.facing ?? 0
    $('dial').setAttribute('transform', `rotate(${-facing})`)
    for (const t of document.querySelectorAll('.letter')) t.setAttribute('transform', `rotate(${facing} ${t.getAttribute('x')} ${t.getAttribute('y')})`)
    $('facing').textContent = this.facing === undefined ? (this.tracker.heading ? `heading ${this.tracker.heading}` : '') : `facing ${direction(facing)}`
  }

  render(now: number, message?: string) {
    const { chart } = this.store
    const good = !this.tracker.weak(now)
    const here = chart.origin && good ? offset(chart.origin, this.tracker.position!) : undefined
    $('x').textContent = `x ${here ? metres(here.east) : '\u2013'}`
    $('y').textContent = `y ${here ? metres(here.north) : '\u2013'}`
    const goal = destination(chart) ?? (chart.origin && { id: START, name: 'Start', point: chart.origin })
    const way = here && goal && minus(offset(chart.origin!, goal.point), here)
    const dot = $('dot')
    dot.style.display = way && length(way) > 5 ? '' : 'none'
    if (way) dot.setAttribute('transform', `rotate(${bearing(way)})`)
    this.turn()
    const accuracy = Math.round(this.tracker.accuracy ?? 0)
    $('status').textContent = message ?? (this.tracker.silent(now) ? 'Looking for GPS. It works best with a clear view of the sky.'
      : !good ? `GPS is weak here, about ${accuracy} m off.`
      : !chart.origin ? `Tap Set 0,0 here to start. GPS is accurate to about ${accuracy} m.`
      : `Dot: ${goal!.name}. GPS accurate to about ${accuracy} m.`)
    this.list()
  }

  private list() {
    const { chart } = this.store
    // The order follows the distance, but only changes with the list, not under someone's finger.
    const key = JSON.stringify([chart, !!this.tracker.position])
    if (key === this.listed) return
    this.listed = key
    $('list').replaceChildren(...choices(chart, this.tracker.position).map((place) => {
      const row = document.createElement('li')
      const pick = document.createElement('button')
      const o = chart.origin && offset(chart.origin, place.point)
      const selected = chart.selected === place.id
      pick.className = selected ? 'pick selected' : 'pick'
      pick.setAttribute('aria-pressed', `${selected}`)
      const name = document.createElement('span')
      name.textContent = place.id === START ? 'Start (0,0)' : place.name
      const numbers = document.createElement('small')
      numbers.textContent = o ? `x ${metres(o.east)}   y ${metres(o.north)}` : ''
      pick.append(name, numbers)
      pick.onclick = () => this.store.set({ selected: selected ? undefined : place.id })
      row.append(pick)
      const remove = document.createElement('button')
      remove.className = 'remove'
      remove.textContent = '\u00d7'
      remove.setAttribute('aria-label', `Remove ${place.name}`)
      if (place.id === START) remove.style.visibility = 'hidden'
      remove.onclick = () => this.ask(`Remove ${place.name}?`, 'Remove', () => this.store.set({
        places: chart.places.filter((p) => p.id !== place.id), selected: selected ? undefined : chart.selected,
      }))
      row.append(remove)
      return row
    }))
  }
}
