import { readChart, type Chart } from './core.ts'

type Box = { getLocalStorage(key: string): Promise<string>; setLocalStorage(key: string, value: string): Promise<boolean> }

/** Keeps 0,0 and the places in the Even app, because the page itself can be thrown away at any time. */
export class Store {
  chart: Chart = { places: [] }
  private box: Box
  private changed: () => void
  constructor(box: Box, changed: () => void) {
    this.box = box
    this.changed = changed
  }

  async load() {
    this.chart = readChart(await this.box.getLocalStorage('chart').catch(() => ''))
    this.changed()
  }

  set(change: Partial<Chart>) {
    this.chart = { ...this.chart, ...change }
    this.box.setLocalStorage('chart', JSON.stringify(this.chart)).catch((e) => console.error('not saved', e))
    this.changed()
  }

  add(name: string, point: Chart['origin'] & object) {
    this.set({ places: [...this.chart.places, { id: crypto.randomUUID?.() ?? `${Date.now()}`, name, point }] })
  }
}
