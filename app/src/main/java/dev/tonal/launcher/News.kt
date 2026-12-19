package dev.tonal.launcher

import android.text.Html
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.pow

data class Article(
    val title: String,
    val link: String,
    val source: String,
    val topic: String,
    val published: Long,
    val image: String? = null,
    val summary: String = "",
) {
    /** The same story often arrives from two feeds with different links. */
    val key get() = title.lowercase().filter { it.isLetterOrDigit() }

    fun toJson(): JSONObject = JSONObject()
        .put("title", title).put("link", link).put("source", source).put("topic", topic)
        .put("published", published).put("image", image).put("summary", summary)

    companion object {
        fun fromJson(o: JSONObject) = Article(
            o.getString("title"), o.getString("link"), o.getString("source"), o.getString("topic"),
            o.getLong("published"), o.optString("image").ifEmpty { null }, o.optString("summary"),
        )
    }
}

/** [name] labels stories from [url]; null means each item, or the feed itself, names its own source. */
data class NewsSource(val topic: String, val url: String, val name: String? = null, val discover: Boolean = false)

data class NewsTopic(val id: String, val label: Int, val sources: List<NewsSource>)

object NewsCatalog {
    private fun topic(id: String, label: Int, vararg feeds: Pair<String, String>) =
        NewsTopic(id, label, feeds.map { (name, url) -> NewsSource(id, url, name) })

    val topics = listOf(
        topic("top", R.string.topic_top, "NPR" to "https://feeds.npr.org/1001/rss.xml", "BBC News" to "https://feeds.bbci.co.uk/news/rss.xml"),
        topic("us", R.string.topic_us, "The Guardian" to "https://www.theguardian.com/us/rss"),
        topic("world", R.string.topic_world, "BBC News" to "https://feeds.bbci.co.uk/news/world/rss.xml"),
        topic(
            "tech", R.string.topic_tech,
            "Ars Technica" to "https://feeds.arstechnica.com/arstechnica/index",
            "The Verge" to "https://www.theverge.com/rss/index.xml",
            "Engadget" to "https://www.engadget.com/rss.xml",
        ),
        topic("android", R.string.topic_android, "Android Authority" to "https://www.androidauthority.com/feed/", "9to5Google" to "https://9to5google.com/feed/"),
        topic("gaming", R.string.topic_gaming, "Polygon" to "https://www.polygon.com/rss/index.xml", "PC Gamer" to "https://www.pcgamer.com/rss/"),
        topic("science", R.string.topic_science, "NASA" to "https://www.nasa.gov/feed/", "ScienceDaily" to "https://www.sciencedaily.com/rss/top/science.xml"),
        topic("entertainment", R.string.topic_entertainment, "Variety" to "https://variety.com/feed/"),
        topic("sports", R.string.topic_sports, "ESPN" to "https://www.espn.com/espn/rss/news", "BBC Sport" to "https://feeds.bbci.co.uk/sport/rss.xml"),
        topic("business", R.string.topic_business, "CNBC" to "https://www.cnbc.com/id/10001147/device/rss/rss.html", "BBC News" to "https://feeds.bbci.co.uk/news/business/rss.xml"),
        topic("health", R.string.topic_health, "BBC News" to "https://feeds.bbci.co.uk/news/health/rss.xml"),
        topic("cars", R.string.topic_cars, "Car and Driver" to "https://www.caranddriver.com/rss/all.xml/"),
        topic("food", R.string.topic_food, "The Guardian" to "https://www.theguardian.com/food/rss"),
        topic("smarthome", R.string.topic_smarthome, "Home Assistant" to "https://www.home-assistant.io/atom.xml"),
    )

    val defaults = setOf("top", "tech", "android", "gaming", "science")

    const val SITES = "sites"
    private const val QUERY = "q:"

    // The interval is the past week; without it, many searches come back with only a couple of stories.
    private const val BING_NEWS = "https://www.bing.com/news/search?format=rss&qft=interval%3d%228%22&q="

    fun queryTopic(text: String) = QUERY + text
    fun queryText(topic: String) = topic.takeIf { it.startsWith(QUERY) }?.removePrefix(QUERY)

    /** Splits a comma or line separated setting into its entries. */
    fun entries(text: String) = text.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    fun sources(enabled: Set<String>, queries: String, sites: String): List<NewsSource> =
        topics.filter { it.id in enabled }.flatMap { it.sources } +
            entries(queries).map {
                NewsSource(queryTopic(it), BING_NEWS + URLEncoder.encode(it, "UTF-8"))
            } +
            entries(sites).map { NewsSource(SITES, if ("://" in it) it else "https://$it", discover = true) }
}

/** Reads RSS and Atom, including the several ways feeds attach pictures. */
object NewsParser {
    private const val MAX_ITEMS = 30
    private val imgTag = Regex("""<img[^>]+src\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val linkTag = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val bbcSize = Regex("""(ichef\.bbci\.co\.uk/ace/(?:standard|ws)/)\d+/""")

    fun parse(input: InputStream, source: NewsSource): List<Article> {
        val out = ArrayList<Article>()
        val parser = Xml.newPullParser()
        // Keep prefixes: media:content and content:encoded mean different things.
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        runCatching { parser.setFeature(Xml.FEATURE_RELAXED, true) }
        parser.setInput(input, null)
        var feedTitle: String? = null
        try {
            while (out.size < MAX_ITEMS) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.START_TAG -> when (parser.name.lowercase()) {
                        "item", "entry" -> readItem(parser, source, feedTitle)?.let { out += it }
                        "title" -> if (feedTitle == null) feedTitle = plain(text(parser))
                    }
                }
            }
        } catch (e: Exception) {
            // Feeds are often cut off or slightly malformed; whatever was read before that is still good.
            if (out.isEmpty()) throw e
        }
        return out
    }

    private fun readItem(p: XmlPullParser, source: NewsSource, feedTitle: String?): Article? {
        var title = ""
        var link = ""
        var itemSource: String? = null
        var date = ""
        var updated = ""
        var body = ""
        var summary = ""
        var image: String? = null
        var imageWidth = -1
        val depth = p.depth

        fun offer(url: String?, width: Int) {
            if (url.isNullOrBlank() || width <= imageWidth) return
            image = url
            imageWidth = width
        }

        while (true) {
            val event = p.next()
            if (event == XmlPullParser.END_DOCUMENT || (event == XmlPullParser.END_TAG && p.depth == depth)) break
            if (event != XmlPullParser.START_TAG) continue
            when (p.name.lowercase()) {
                "title" -> title = plain(text(p))
                "link" -> {
                    val href = p.getAttributeValue(null, "href")
                    val rel = p.getAttributeValue(null, "rel")
                    if (href == null) link = text(p).trim()
                    else if (link.isEmpty() || rel == "alternate") if (rel == null || rel == "alternate") link = href
                }
                "pubdate", "published", "dc:date" -> date = text(p).trim()
                "updated" -> updated = text(p).trim()
                "news:source" -> itemSource = plain(text(p))
                "description", "summary" -> summary = text(p)
                "content:encoded", "content" -> body = text(p)
                "news:image" -> offer(text(p).trim(), 800)
                "media:content", "media:thumbnail", "enclosure" -> {
                    val kind = (p.getAttributeValue(null, "type") ?: p.getAttributeValue(null, "medium") ?: "image")
                    if (kind.startsWith("image")) {
                        offer(p.getAttributeValue(null, "url"), p.getAttributeValue(null, "width")?.toIntOrNull() ?: 0)
                    }
                }
            }
        }
        if (title.isBlank() || link.isBlank()) return null
        if (image == null) image = imgTag.find(summary)?.groupValues?.get(1) ?: imgTag.find(body)?.groupValues?.get(1)
        val target = directLink(link)
        if (!target.startsWith("http")) return null
        return Article(
            title = title,
            link = target,
            source = source.name ?: itemSource ?: feedTitle?.takeIf { it.isNotBlank() } ?: host(target),
            topic = source.topic,
            published = parseDate(date.ifEmpty { updated }),
            image = image?.let { cleanImage(it) },
            summary = plain(summary.ifEmpty { body }).take(220),
        )
    }

    /** All text inside the current element, leaving the parser on its end tag. */
    private fun text(p: XmlPullParser): String {
        val depth = p.depth
        val out = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.TEXT -> out.append(p.text)
                XmlPullParser.END_TAG -> if (p.depth == depth) return out.toString()
                XmlPullParser.END_DOCUMENT -> return out.toString()
            }
        }
    }

    private fun plain(html: String) =
        Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT).toString().replace('\uFFFC', ' ').replace(Regex("\\s+"), " ").trim()

    private fun cleanImage(url: String): String? {
        val clean = url.replace("&amp;", "&").let { if (it.startsWith("//")) "https:$it" else it }.replaceFirst("http://", "https://")
        // BBC feeds list a 240px thumbnail of a picture that is also served larger.
        return bbcSize.replace(clean) { it.groupValues[1] + "800/" }.takeIf { it.startsWith("https://") }
    }

    /** Bing wraps each story in a click-tracking redirect that carries the real address. */
    private fun directLink(link: String): String {
        if ("bing.com/news/apiclick" !in link) return link
        val target = link.substringAfter("&url=", "").substringBefore('&')
        return if (target.isEmpty()) link else URLDecoder.decode(target, "UTF-8")
    }

    fun host(url: String) = runCatching { URI(url).host.removePrefix("www.") }.getOrDefault("")

    fun parseDate(text: String): Long {
        if (text.isEmpty()) return 0
        runCatching { return OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        for (pattern in listOf("EEE, dd MMM yyyy HH:mm:ss z", "EEE, dd MMM yyyy HH:mm z", "dd MMM yyyy HH:mm:ss z")) {
            runCatching { return SimpleDateFormat(pattern, Locale.US).parse(text)!!.time }
        }
        return 0
    }

    /** Finds the feed a web page advertises, so a person can enter a site's plain address. */
    fun discoverFeed(html: String, pageUrl: String): String? = linkTag.findAll(html).map { it.value }
        .firstOrNull { "application/rss+xml" in it || "application/atom+xml" in it }
        ?.let { Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        ?.let { runCatching { URI(pageUrl).resolve(it.replace("&amp;", "&")).toString() }.getOrNull() }
}

/** What the person has opened and dismissed. Stays on the phone and only reorders the feed. */
class NewsTaste(val weights: HashMap<String, Double> = HashMap()) {
    fun opened(article: Article) = learn(article, 0.3, 0.3, 0.2)
    fun more(article: Article) = learn(article, 0.8, 0.6, 0.5)
    fun less(article: Article) = learn(article, -0.6, -0.6, -0.6)

    private fun learn(article: Article, topic: Double, source: Double, word: Double) {
        add("t:" + article.topic, topic)
        add("s:" + article.source, source)
        words(article.title).forEach { add("w:$it", word) }
        // Words pile up; forget the faintest ones.
        if (weights.size > MAX_WEIGHTS) {
            weights.entries.sortedBy { kotlin.math.abs(it.value) }.take(weights.size - MAX_WEIGHTS * 3 / 4).map { it.key }.forEach(weights::remove)
        }
    }

    private fun add(key: String, amount: Double) {
        weights[key] = ((weights[key] ?: 0.0) + amount).coerceIn(-2.5, 2.5)
    }

    fun score(article: Article, now: Long): Double {
        val hours = (now - article.published).coerceAtLeast(0) / 3_600_000.0
        val interest = (weights["t:" + article.topic] ?: 0.0) + (weights["s:" + article.source] ?: 0.0) +
            words(article.title).sumOf { weights["w:$it"] ?: 0.0 }.coerceIn(-2.0, 2.0)
        val followed = if (article.topic == NewsCatalog.SITES || NewsCatalog.queryText(article.topic) != null) FOLLOWED_BONUS else 0.0
        return 4 * 0.5.pow(hours / 14) + interest + followed + if (article.image != null) 0.5 else 0.0
    }

    /** Best first, but without letting one busy site or topic take over the page. */
    fun rank(articles: List<Article>, now: Long, read: Set<String> = emptySet()): List<Article> {
        val left = articles.distinctBy { it.key }.distinctBy { it.link }
            .filter { it.published == 0L || now - it.published < MAX_AGE_MS }
            .map { it to score(it, now) - if (it.key in read) READ_PENALTY else 0.0 }
            // Each topic keeps its best, so a busy one can't crowd out something the person follows.
            .groupBy { it.first.topic }.values.flatMap { topic -> topic.sortedByDescending { it.second }.take(MAX_PER_TOPIC) }
            .toMutableList()
        val out = ArrayList<Article>()
        while (left.isNotEmpty()) {
            val recent = out.takeLast(4)
            val next = left.maxBy { (article, score) ->
                score - recent.count { it.source == article.source } * 0.9 - recent.count { it.topic == article.topic } * 0.4
            }
            left.remove(next)
            out += next.first
        }
        return out
    }

    fun toJson() = JSONObject().apply { weights.forEach { (k, v) -> put(k, v) } }

    companion object {
        private const val MAX_WEIGHTS = 600
        private const val MAX_PER_TOPIC = 25
        private const val FOLLOWED_BONUS = 0.8
        private const val READ_PENALTY = 6.0
        private const val MAX_AGE_MS = 14 * 24 * 3_600_000L
        private val common = setOf(
            "about", "after", "again", "against", "also", "been", "before", "being", "best", "could", "does", "down", "every", "first",
            "from", "have", "heres", "here", "into", "just", "like", "made", "make", "more", "most", "much", "only", "other", "over", "says",
            "should", "some", "still", "than", "that", "their", "them", "then", "there", "these", "they", "this", "time", "today", "under",
            "until", "very", "want", "were", "what", "when", "where", "which", "while", "will", "with", "would", "year", "years", "your",
        )

        fun words(title: String) = title.lowercase().replace("’", "").replace("'", "").split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 3 && it !in common }.toSet()

        fun fromJson(o: JSONObject) = NewsTaste().apply { o.keys().forEach { weights[it] = o.getDouble(it) } }
    }
}

fun List<Article>.toJson() = JSONArray().also { array -> forEach { array.put(it.toJson()) } }
