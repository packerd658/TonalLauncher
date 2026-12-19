package dev.tonal.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Fetches the chosen feeds, keeps the last result on disk, and remembers taste. Call from the main thread. */
class NewsRepository(context: Context, private val prefs: Prefs) {
    private val main = Handler(Looper.getMainLooper())
    private val stateFile = File(context.filesDir, "news.json")
    private val imageDir = File(context.cacheDir, "news-images")
    private val network: ExecutorService by lazy { Executors.newFixedThreadPool(6) }
    private val images: ExecutorService by lazy { Executors.newFixedThreadPool(4) }
    private val disk: ExecutorService by lazy { Executors.newSingleThreadExecutor() }
    private val memory = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    private var taste = NewsTaste()
    private val read = LinkedHashSet<String>()
    private val hidden = LinkedHashSet<String>()
    private var fetched = ""
    private var loaded = false

    var articles: List<Article> = emptyList()
        private set
    var updatedAt = 0L
        private set
    var refreshing = false
        private set

    private val sources get() = NewsCatalog.sources(prefs.newsTopics, prefs.newsQueries, prefs.newsSites)
    private fun signature(list: List<NewsSource>) = list.joinToString("|") { it.topic + it.url }

    val hasSources get() = sources.isNotEmpty()

    /** True when the stories are old, or were fetched for a different choice of topics. */
    val isStale get() = System.currentTimeMillis() - updatedAt > STALE_MS || fetched != signature(sources)

    fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!stateFile.exists()) return
            val o = JSONObject(stateFile.readText())
            taste = NewsTaste.fromJson(o.getJSONObject("taste"))
            o.getJSONArray("read").let { a -> for (i in 0 until a.length()) read += a.getString(i) }
            o.getJSONArray("hidden").let { a -> for (i in 0 until a.length()) hidden += a.getString(i) }
            articles = o.getJSONArray("articles").let { a -> List(a.length()) { Article.fromJson(a.getJSONObject(it)) } }
            fetched = o.getString("fetched")
            updatedAt = o.getLong("updated")
        }.onFailure { Log.w(TAG, "couldn't read saved stories", it) }
    }

    private fun save() {
        fun trim(set: LinkedHashSet<String>) {
            while (set.size > MAX_REMEMBERED) set.remove(set.first())
        }
        trim(read)
        trim(hidden)
        val json = JSONObject()
            .put("taste", taste.toJson()).put("read", JSONArray(read)).put("hidden", JSONArray(hidden))
            .put("articles", articles.toJson()).put("fetched", fetched).put("updated", updatedAt)
        disk.execute {
            runCatching {
                val temp = File(stateFile.path + ".tmp")
                temp.writeText(json.toString())
                temp.renameTo(stateFile)
            }.onFailure { Log.w(TAG, "couldn't save stories", it) }
        }
    }

    /** The saved stories that still match the person's topics and hidden sites. */
    fun visible(): List<Article> {
        val topics = sources.map { it.topic }.toSet()
        val blocked = prefs.newsHiddenSources
        return articles.filter { it.topic in topics && it.source !in blocked && it.key !in hidden }
    }

    /** Reports true if anything could be fetched; one feed being down doesn't count as a failure. */
    fun refresh(callback: (Boolean) -> Unit) {
        val wanted = sources
        if (refreshing) return
        if (wanted.isEmpty()) {
            callback(true)
            return
        }
        refreshing = true
        val results = arrayOfNulls<List<Article>>(wanted.size)
        var waiting = wanted.size
        wanted.forEachIndexed { index, source ->
            network.execute {
                val result = runCatching { fetch(source) }
                    .onFailure { Log.i(TAG, "${NewsParser.host(source.url)} failed: $it") }.getOrNull()
                main.post {
                    results[index] = result
                    if (--waiting == 0) finish(wanted, results.filterNotNull(), callback)
                }
            }
        }
    }

    private fun finish(wanted: List<NewsSource>, results: List<List<Article>>, callback: (Boolean) -> Unit) {
        refreshing = false
        val ok = results.any { it.isNotEmpty() }
        if (ok) {
            articles = taste.rank(results.flatten(), System.currentTimeMillis(), read)
            fetched = signature(wanted)
            updatedAt = System.currentTimeMillis()
            save()
        }
        callback(ok)
    }

    private fun fetch(source: NewsSource): List<Article> = open(source.url) { stream, finalUrl ->
        val input = BufferedInputStream(stream)
        if (!source.discover) return@open NewsParser.parse(input, source)
        // A person may have typed a site's front page; look for the feed it points to.
        val bytes = input.readUpTo(MAX_FEED_BYTES)
        val head = String(bytes, 0, minOf(bytes.size, 1024)).lowercase()
        if ("<html" !in head && "<!doctype html" !in head) return@open NewsParser.parse(bytes.inputStream(), source)
        val feed = NewsParser.discoverFeed(String(bytes), finalUrl) ?: throw IllegalStateException("no feed on this page")
        open(feed) { s, _ -> NewsParser.parse(BufferedInputStream(s), source) }
    }

    private fun <T> open(url: String, use: (InputStream, String) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            // Not a browser-like name: Bing answers those with a web page instead of RSS.
            connection.setRequestProperty("User-Agent", "TonalFeed/1.0")
            if (connection.responseCode !in 200..299) throw IllegalStateException("HTTP ${connection.responseCode}")
            return connection.inputStream.use { use(it, connection.url.toString()) }
        } finally {
            connection.disconnect()
        }
    }

    private fun InputStream.readUpTo(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val count = read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    // region What the person does with a story

    fun isRead(article: Article) = article.key in read

    fun opened(article: Article) {
        if (read.add(article.key)) taste.opened(article)
        save()
    }

    fun more(article: Article) {
        taste.more(article)
        save()
    }

    fun less(article: Article) {
        taste.less(article)
        hidden += article.key
        save()
    }

    fun hideSource(source: String) = prefs.sp.edit { putStringSet(Prefs.NEWS_HIDDEN, prefs.newsHiddenSources + source) }

    fun resetTaste() {
        load()
        taste = NewsTaste()
        read.clear()
        hidden.clear()
        prefs.sp.edit { remove(Prefs.NEWS_HIDDEN) }
        // Fetch again next time, so the order no longer reflects what was forgotten.
        updatedAt = 0
        save()
    }

    // endregion

    fun cachedImage(url: String): Bitmap? = memory.get(url)

    fun image(url: String, width: Int, callback: (Bitmap?) -> Unit) {
        images.execute {
            val bitmap = runCatching { loadImage(url, width) }.getOrNull()
            main.post {
                if (bitmap != null) memory.put(url, bitmap)
                callback(bitmap)
            }
        }
    }

    private fun loadImage(url: String, width: Int): Bitmap? {
        val file = File(imageDir, Integer.toHexString(url.hashCode()) + "-" + url.length)
        val bytes = if (file.exists()) file.readBytes() else {
            val fresh = open(url) { s, _ -> s.readUpTo(MAX_IMAGE_BYTES) }
            imageDir.mkdirs()
            runCatching { file.writeBytes(fresh) }
            trimImages()
            fresh
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        // Tracking pixels and icons look broken at card width.
        if (bounds.outWidth < 120 || bounds.outHeight < 80) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (bounds.outWidth / (inSampleSize * 2) >= width) inSampleSize *= 2
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    @Synchronized
    private fun trimImages() {
        val files = imageDir.listFiles() ?: return
        if (files.size <= MAX_IMAGES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_IMAGES * 3 / 4).forEach { it.delete() }
    }

    private companion object {
        const val TAG = "TonalNews"
        const val STALE_MS = 30 * 60 * 1000L
        const val MAX_REMEMBERED = 400
        const val MAX_FEED_BYTES = 2 * 1024 * 1024
        const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
        const val MAX_IMAGES = 200
    }
}
