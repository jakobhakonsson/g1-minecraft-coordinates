package app.g1coordinates

import android.content.Context

class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Otherwise the coordinates only show while looking up. */
    var alwaysShow: Boolean
        get() = store.getBoolean("alwaysShow", false)
        set(value) = store.edit().putBoolean("alwaysShow", value).apply()

    var askedAboutBattery: Boolean
        get() = store.getBoolean("askedAboutBattery", false)
        set(value) = store.edit().putBoolean("askedAboutBattery", value).apply()

    /** The number of the glasses to use, such as 55 in "Even G1_55_L_1A2B3C", or null for any. */
    var pair: String?
        get() = store.getString("pair", null)
        set(value) = store.edit().putString("pair", value).apply()

    /** The glasses that connected last. */
    var lastPair: String?
        get() = store.getString("lastPair", null)
        set(value) = store.edit().putString("lastPair", value).apply()
}
