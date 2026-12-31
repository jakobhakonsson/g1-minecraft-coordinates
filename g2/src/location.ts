import { AppLocationAccuracy, type EvenAppBridge } from '@evenrealities/even_hub_sdk'
import { pointAt, type Fix } from './core.ts'

/** Measurements through the Even app, which has the permission. */
export class Locations {
  private bridge: EvenAppBridge
  private onFix: (fix: Fix) => void
  private last = Date.now()

  constructor(bridge: EvenAppBridge, onFix: (fix: Fix) => void) {
    this.bridge = bridge
    this.onFix = onFix
  }

  async start() {
    if (import.meta.env.DEV && location.search.includes('walk')) return this.pretend()
    this.bridge.onAppLocationChanged((l) => {
      this.last = Date.now()
      const known = (n?: number) => (typeof n === 'number' && n >= 0 ? n : undefined) // iPhones say -1 for unknown.
      // Measured by our own clock, as the unit of the timestamp is not documented.
      this.onFix({ latitude: l.latitude, longitude: l.longitude, accuracy: known(l.accuracy) ?? 999, speed: known(l.speed), course: known(l.heading), timeMs: this.last })
    })
    await this.subscribe()
    // Phones can end the updates while the app is in the background.
    setInterval(() => { if (Date.now() - this.last > 20_000) void this.subscribe() }, 20_000)
  }

  private async subscribe() {
    this.last = Date.now()
    const ok = await this.bridge.startAppLocationUpdates({ accuracy: AppLocationAccuracy.High, intervalMs: 1000, distanceFilter: 0 }).catch(() => false)
    if (!ok) console.warn('no location updates')
  }

  /** A walk to the north-east for the simulator, which has no GPS. */
  private pretend() {
    const from = { latitude: 52.3702, longitude: 4.8952 }
    let step = 0
    setInterval(() => {
      const d = Math.max(0, step++ - 15) * 1.4
      this.onFix({ ...pointAt(from, { east: d, north: d * 0.8 }), accuracy: 5, speed: d ? 1.8 : 0, course: d ? 51 : undefined, timeMs: Date.now() })
    }, 1000)
  }
}
