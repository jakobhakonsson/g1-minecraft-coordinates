# Coordinates for Even G2

The same idea as the Android app, as an [Even Hub](https://hub.evenrealities.com/docs) app. It is a small web page that runs inside the Even Realities app, on Android and iPhone.

On the glasses:

- **Swipe** to pick where you want to go: nothing, Start (0,0), or one of your places.
- **Tap** to hide or show the coordinates.
- **Tap, then hold** for the menu: "Set 0,0 here" and "Save this spot".
- **Double tap** to close the app.

The page on the phone has the compass and the list of places. Places are added by standing there, or by pasting coordinates or a full Google Maps link. Short Google Maps links don't work here.

## Working on it

```bash
npm install
npm test
npm run dev        # and in a second terminal:
npm run simulate   # Even's simulator, with a pretend walk
npm run pack       # makes coordinates-g2.ehpk to upload to Even Hub
```

Raise `version` in `app.json` before each upload. `icon.png` is the 24x24 icon for Even Hub.

`src/core.ts` holds the same rules as `core/` in the Android app, so a change in one usually belongs in the other.
