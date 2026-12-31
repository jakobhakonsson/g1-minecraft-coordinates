import { waitForEvenAppBridge } from '@evenrealities/even_hub_sdk'
import { Average, Tracker, START, choices, hud, type Fix } from './core.ts'
import { Glasses, MENU, touch } from './glasses.ts'
import { Locations } from './location.ts'
import { Phone } from './phone.ts'
import { Store } from './store.ts'

const bridge = await waitForEvenAppBridge()
const tracker = new Tracker()
const glasses = new Glasses(bridge)
let visible = true
let measuring: { average: Average; what: 'origin' | 'place' } | undefined
let note: { text: string; until: number } | undefined

const store: Store = new Store(bridge, () => render())
const phone = new Phone(store, tracker, { setOrigin: () => measure('origin'), savePlace: () => measure('place') })

function render() {
  const now = Date.now()
  if (note && now > note.until) note = undefined
  const progress = measuring && (measuring.average.accuracy
    ? `Stand still: ${Math.min(measuring.average.seconds, Average.SECONDS)} of ${Average.SECONDS} s, accurate to ${Math.round(measuring.average.accuracy)} m`
    : 'Stand still. Looking for GPS')
  const message = progress ?? note?.text
  glasses.show(message ? { message } : visible ? hud(tracker, store.chart, now) : null)
  phone.render(now, message)
}

function measure(what: 'origin' | 'place') {
  measuring = { average: new Average(), what }
  render()
}

function onFix(fix: Fix) {
  tracker.add(fix)
  if (measuring) {
    measuring.average.add(fix)
    if (measuring.average.done) {
      const { what, average } = measuring
      measuring = undefined
      finish(what, average.point!)
    }
  }
  render()
}

function finish(what: 'origin' | 'place', point: NonNullable<Average['point']>) {
  const time = new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
  if (what === 'place') {
    store.add(`Spot ${time}`, point)
    note = { text: `Saved as Spot ${time}`, until: Date.now() + 3000 }
  } else {
    // One wrong choice in the menu should not cost someone their way back.
    if (store.chart.origin) store.add(`Old start ${time}`, store.chart.origin)
    store.set({ origin: point })
    note = { text: 'This is 0,0 now', until: Date.now() + 3000 }
  }
}

/** Swiping goes through: no destination, Start, and the places. */
function choose(step: number) {
  const ids = [undefined, ...choices(store.chart, tracker.position).map((p) => p.id)]
  const at = Math.max(0, ids.indexOf(store.chart.selected))
  store.set({ selected: ids[(at + step + ids.length) % ids.length] })
}

bridge.onEvenHubEvent((event) => {
  const t = touch(event)
  if (!t) return
  if (typeof t === 'object') {
    visible = true
    if (t.menu === MENU.SET) measure('origin')
    if (t.menu === MENU.SAVE) measure('place')
  } else if (t === 'tap') {
    if (measuring) measuring = undefined
    else visible = !visible
  } else if (t === 'double') return glasses.exit()
  else if (t === 'back') glasses.forget()
  else {
    visible = true
    choose(t === 'down' ? 1 : -1)
  }
  render()
})

await store.load()
if (import.meta.env.DEV && location.search.includes('walk') && !store.chart.places.length) {
  store.add('Café de Jaren', { latitude: 52.37105, longitude: 4.9002 })
  store.set({ selected: START })
  measure('origin')
}
if (!(await glasses.open())) console.error('The glasses did not open the page')
render()
await new Locations(bridge, onFix).start()
setInterval(render, 1000)
