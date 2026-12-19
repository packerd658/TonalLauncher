package dev.tonal.launcher

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import androidx.preference.PreferenceManager

class LauncherApp : Application() {
    lateinit var prefs: Prefs
    lateinit var apps: AppRepository
    lateinit var icons: IconProvider
    lateinit var model: LauncherModel
    lateinit var ha: HomeAssistant
    lateinit var news: NewsRepository

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(PreferenceManager.getDefaultSharedPreferences(this))
        ha = HomeAssistant(prefs)
        news = NewsRepository(this, prefs)
        apps = AppRepository(this, prefs)
        icons = IconProvider(this, prefs)
        model = LauncherModel(this)
        apps.onPackageRemoved = { pkg, serial -> model.removePackage(pkg, serial) }
    }
}

val Context.launcherApp: LauncherApp get() = applicationContext as LauncherApp

val Int.dp: Int get() = (this * Resources.getSystem().displayMetrics.density + 0.5f).toInt()

class Prefs(val sp: SharedPreferences) {
    val themedIcons get() = sp.getBoolean(THEMED, true)
    val forceThemed get() = sp.getBoolean(FORCE_THEMED, false)
    val iconPack get() = sp.getString(ICON_PACK, "").orEmpty()
    val columns get() = sp.getString(COLUMNS, "5")!!.toInt()
    val rows get() = sp.getString(ROWS, "6")!!.toInt()
    val searchBar get() = sp.getBoolean(SEARCH_BAR, true)
    val feedEnabled get() = sp.getBoolean(FEED, true)

    /** The Google app's own feed instead of Tonal's. It only attaches to debuggable launchers. */
    val googleFeed get() = sp.getBoolean(FEED_GOOGLE, false)
    val newsTopics: Set<String> get() = sp.getStringSet(NEWS_TOPICS, null) ?: NewsCatalog.defaults
    val newsQueries get() = sp.getString(NEWS_QUERIES, "").orEmpty()
    val newsSites get() = sp.getString(NEWS_SITES, "").orEmpty()
    val newsHiddenSources: Set<String> get() = sp.getStringSet(NEWS_HIDDEN, null) ?: emptySet()
    val haLocal get() = sp.getString(HA_LOCAL, "").orEmpty()
    val haRemote get() = sp.getString(HA_REMOTE, "").orEmpty()
    val haToken get() = sp.getString(HA_TOKEN, "").orEmpty()

    /** Null until the person first picks lights, so defaults can apply until then. */
    val haHidden: Set<String>? get() = sp.getStringSet(HA_HIDDEN, null)

    val haWeather get() = sp.getBoolean(HA_WEATHER, true)

    /** Empty means use the first weather entity Home Assistant has. */
    val haWeatherEntity get() = sp.getString(HA_WEATHER_ENTITY, "").orEmpty()

    /** An entity (switch, button, input_button, script) or MAC address to wake; empty hides the PC card. */
    val haPc get() = sp.getString(HA_PC, "").orEmpty()
    val haPcName get() = sp.getString(HA_PC_NAME, "").orEmpty()
    val haPcStatus get() = sp.getString(HA_PC_STATUS, "").orEmpty()

    companion object {
        const val HA_PC = "ha_pc"
        const val HA_PC_NAME = "ha_pc_name"
        const val HA_PC_STATUS = "ha_pc_status"
        const val HA_WEATHER_ENTITY = "ha_weather_entity"
        const val HA_HIDDEN = "ha_hidden"
        const val HA_WEATHER = "ha_weather"
        const val HA_LOCAL = "ha_local"
        const val HA_REMOTE = "ha_remote"
        const val HA_TOKEN = "ha_token"
        const val THEMED = "themed_icons"
        const val FORCE_THEMED = "force_themed"
        const val ICON_PACK = "icon_pack"
        const val COLUMNS = "columns"
        const val ROWS = "rows"
        const val SEARCH_BAR = "search_bar"
        const val FEED = "feed"
        const val FEED_GOOGLE = "feed_google"
        const val NEWS_TOPICS = "news_topics"
        const val NEWS_QUERIES = "news_queries"
        const val NEWS_SITES = "news_sites"
        const val NEWS_HIDDEN = "news_hidden"
        const val USAGE = "usage"
    }
}
