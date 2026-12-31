import assert from 'node:assert/strict'
import { test } from 'node:test'
import { Average, START, Tracker, choices, direction, hud, length, minus, offset, pointAt, readChart, readPoint, type Chart, type Fix } from '../src/core.ts'

const home = { latitude: 52.3702, longitude: 4.8952 }
const fix = (east: number, north: number, second: number, more: Partial<Fix> = {}): Fix =>
  ({ ...pointAt(home, { east, north }), accuracy: 5, speed: 0, timeMs: second * 1000, ...more })
const noise = (seed: number) => () => ((seed = (seed * 16807) % 2147483647) / 2147483647 - 0.5) * 8

test('metres match the published lengths of a degree', () => {
  const o = offset({ latitude: 45, longitude: 0 }, { latitude: 45.01, longitude: 0.01 })
  assert.ok(Math.abs(o.north - 1111.32) < 0.1 && Math.abs(o.east - 788.47) < 0.1)
  assert.ok(Math.abs(offset({ latitude: 0, longitude: 179.999 }, { latitude: 0, longitude: -179.999 }).east - 222.64) < 0.1)
})

test('directions', () => assert.deepEqual([0, 359, 30, 180, 315].map(direction), ['N', 'N', 'NE', 'S', 'NW']))

test('holds steady while standing, follows while walking', () => {
  const t = new Tracker(), n = noise(7), seen = new Set<string>()
  for (let i = 0; i < 200; i++) {
    t.add(fix(n(), n(), i))
    const o = offset(home, t.position!)
    if (i > 20) seen.add(`${Math.round(o.east)},${Math.round(o.north)}`)
  }
  assert.ok(seen.size <= 3, [...seen].join(' '))
  for (let i = 0; i < 60; i++) t.add(fix(i * 1.4 + n() / 2, n() / 2, 200 + i, { speed: 1.4, course: 90 }))
  assert.ok(length(minus(offset(home, t.position!), { east: 82.6, north: 0 })) < 8)
  assert.equal(t.heading, 'E')
  for (let i = 0; i < 5; i++) t.add(fix(83, 0, 260 + i))
  assert.equal(t.heading, undefined)
})

test('the text on the glasses', () => {
  const t = new Tracker()
  const chart: Chart = { places: [{ id: 'a', name: 'Café', point: pointAt(home, { east: 340, north: 95 }) }] }
  assert.deepEqual(hud(t, chart, 0), { message: 'Looking for GPS' })
  t.add(fix(0, 0, 0, { accuracy: 80 }))
  assert.deepEqual(hud(t, chart, 1000), { message: 'GPS is weak, about 80 m off' })
  t.add(fix(120, -80, 1))
  assert.match((hud(t, chart, 1000) as any).message, /Set 0,0/)
  chart.origin = home
  assert.deepEqual(hud(t, chart, 1000), { x: 'x 120', y: 'y -80', label: ' \n ' })
  chart.selected = 'a'
  assert.deepEqual(hud(t, chart, 1000), { x: 'x 120\nx 340', y: 'y -80\ny 95', label: ' \nCafé' })
  chart.selected = START
  assert.deepEqual(hud(t, { ...chart, origin: pointAt(home, { east: 118, north: -80 }) }, 1000), { x: 'x 2\nx 0', y: 'y 0\ny 0', label: ' \nStart: here' })
  assert.deepEqual(hud(t, chart, 20_000), { message: 'Looking for GPS' })
})

test('averaging ignores bad measurements', () => {
  const a = new Average()
  for (let i = 0; i <= 10; i++) a.add(fix(i % 2 ? 4 : -4, 0, i))
  a.add(fix(500, 0, 11, { accuracy: 200 }))
  assert.ok(a.done && length(offset(home, a.point!)) < 1)
})

test('coordinates and full links are read, others refused', () => {
  assert.deepEqual(readPoint(' 52.3702, 4.8952 '), home)
  assert.deepEqual(readPoint('https://www.google.com/maps/place/X/@52.3,4.8,17z/data=!3d52.3702!4d4.8952'), home)
  assert.deepEqual(readPoint('https://www.google.com/maps/search/?api=1&query=52.3702%2C4.8952'), home)
  for (const bad of ['', '12 34', '95.5, 4.1', 'https://maps.app.goo.gl/abc', 'https://www.google.com/maps/place/X/@52.3,4.8,17z', '100%']) assert.equal(readPoint(bad), undefined, bad)
})

test('damaged storage is no problem, and choices are sorted by distance', () => {
  for (const bad of ['', '{', 'null', '{"places":5,"origin":{"latitude":"x"}}']) assert.deepEqual(readChart(bad).places, [])
  const at = (id: string, east: number) => ({ id, name: id, point: pointAt(home, { east, north: 0 }) })
  const chart: Chart = { origin: home, places: [at('far', 900), at('near', 100)] }
  assert.deepEqual(choices(readChart(JSON.stringify(chart)), home).map((p) => p.id), [START, 'near', 'far'])
})
