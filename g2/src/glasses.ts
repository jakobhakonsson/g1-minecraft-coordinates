import { OsEventTypeList, type EvenAppBridge, type EvenHubEvent } from '@evenrealities/even_hub_sdk'
import { pxTruncate } from '@evenrealities/pretext'
import type { Hud } from './core.ts'

const COLUMNS = [
  { id: 1, name: 'x', left: 8, width: 116 },
  { id: 2, name: 'y', left: 124, width: 116 },
  { id: 3, name: 'label', left: 240, width: 336 },
]
const TOP = 0
const HEIGHT = 64
export const MENU = { SET: 1, SAVE: 2 }

/** Three columns side by side, so the numbers line up whatever their width. Only sends what changed. */
export class Glasses {
  private bridge: EvenAppBridge
  private shown = ['', '', '']
  private wanted = [' ', ' ', ' ']
  private sending = false
  ready = false

  constructor(bridge: EvenAppBridge) { this.bridge = bridge }

  private page() {
    return {
      containerTotalNum: 4,
      textObject: [
        ...COLUMNS.map((c, i) => ({
          containerID: c.id, containerName: c.name, xPosition: c.left, yPosition: TOP, width: c.width, height: HEIGHT,
          content: this.wanted[i], isEventCapture: 0,
        })),
        // Messages and touches. As wide as the display, since a message is longer than a column.
        { containerID: 4, containerName: 'message', xPosition: 8, yPosition: HEIGHT, width: 568, height: 40, content: ' ', isEventCapture: 1 },
      ],
      menuObject: { menuItems: [{ itemID: MENU.SET, itemName: 'Set 0,0 here' }, { itemID: MENU.SAVE, itemName: 'Save this spot' }] },
    }
  }

  async open() {
    const result = await this.bridge.createStartUpPageContainer(this.page() as any)
    this.ready = Number(result) === 0
    // The page is still there from before, when this app was reloaded.
    if (!this.ready) this.ready = await this.bridge.rebuildPageContainer(this.page() as any)
    this.shown = [...this.wanted, ' ']
    return this.ready
  }

  show(hud: Hud | null) {
    const label = (text: string) => text.split('\n').map((line) => pxTruncate(line, COLUMNS[2].width - 12)).join('\n')
    this.wanted = !hud ? [' ', ' ', ' ', ' '] : 'message' in hud ? [' ', ' ', ' ', hud.message] : [hud.x, hud.y, label(hud.label), ' ']
    void this.send()
  }

  /** One at a time. What changed meanwhile goes out in the next round. */
  private async send() {
    if (this.sending || !this.ready) return
    this.sending = true
    try {
      for (let i; (i = this.wanted.findIndex((text, n) => text !== this.shown[n])) >= 0; ) {
        const content = this.wanted[i]
        const target = COLUMNS[i] ?? { id: 4, name: 'message' }
        const ok = await this.bridge.textContainerUpgrade({ containerID: target.id, containerName: target.name, content } as any)
        if (!ok) break // The next measurement tries again.
        this.shown[i] = content
      }
    } catch (e) {
      console.error('glasses', e)
    } finally {
      this.sending = false
    }
  }

  /** After the glasses were away, nothing is known about what they show. */
  forget() { this.shown = this.shown.map(() => '') }

  exit() { void this.bridge.shutDownPageContainer(1) }
}

export type Touch = 'tap' | 'up' | 'down' | 'double' | 'back' | { menu: number }

export function touch(event: EvenHubEvent): Touch | null {
  if (event.menuItemClickEvent?.itemID) return { menu: event.menuItemClickEvent.itemID }
  const source = event.textEvent ?? event.sysEvent
  if (!source) return null
  switch (source.eventType) {
    // Zero is left out on the way from the glasses.
    case undefined: case OsEventTypeList.CLICK_EVENT: return 'tap'
    case OsEventTypeList.SCROLL_TOP_EVENT: return 'up'
    case OsEventTypeList.SCROLL_BOTTOM_EVENT: return 'down'
    case OsEventTypeList.DOUBLE_CLICK_EVENT: return 'double'
    case OsEventTypeList.FOREGROUND_ENTER_EVENT: return 'back'
    default: return null
  }
}
