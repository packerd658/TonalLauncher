package dev.tonal.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NewsTest {
    private val source = NewsSource("tech", "https://example.com/feed", "Example")
    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L

    private fun parse(xml: String, from: NewsSource = source) = NewsParser.parse(xml.byteInputStream(), from)

    private fun article(title: String, source: String = "A", topic: String = "tech", age: Long = 1, image: String? = null) =
        Article(title, "https://example.com/" + title.hashCode(), source, topic, now - age * hour, image)

    @Test
    fun readsRssWithTheWidestPicture() {
        val story = parse(
            """<?xml version="1.0"?><rss version="2.0" xmlns:media="http://search.yahoo.com/mrss/"><channel><title>Site</title>
            <image><title>Logo</title><url>https://e.com/logo.png</url></image>
            <item><title>Tom &amp;amp; Jerry&#8217;s return</title><link>https://example.com/a</link>
            <description>&lt;p&gt;Some &lt;b&gt;bold&lt;/b&gt; text&lt;/p&gt;</description>
            <pubDate>Thu, 17 Dec 2026 21:26:00 GMT</pubDate>
            <media:content url="https://e.com/small.jpg" width="140"/><media:content url="http://e.com/big.jpg" width="700"/>
            <media:content url="https://e.com/clip.mp4" type="video/mp4" width="1920"/></item></channel></rss>""",
        ).single()
        assertEquals("Tom & Jerry’s return", story.title)
        assertEquals("Some bold text", story.summary)
        assertEquals("https://e.com/big.jpg", story.image)
        assertEquals("Example", story.source)
        assertEquals(NewsParser.parseDate("2026-12-17T21:26:00Z"), story.published)
    }

    @Test
    fun readsAtomAndFindsPicturesInTheBody() {
        val story = parse(
            """<feed xmlns="http://www.w3.org/2005/Atom"><title>Blog</title><entry><title type="html">Hello</title>
            <link rel="replies" href="https://e.com/comments"/><link rel="alternate" href="https://e.com/post"/>
            <updated>2026-12-17T10:00:00-05:00</updated>
            <content type="html">&lt;img alt="x" src="https://e.com/p.jpg"&gt; Body</content></entry></feed>""",
            source.copy(name = null),
        ).single()
        assertEquals("https://e.com/post", story.link)
        assertEquals("https://e.com/p.jpg", story.image)
        assertEquals("Blog", story.source)
        assertTrue(story.published > 0)
    }

    @Test
    fun unwrapsBingLinksAndNamesThePublisher() {
        val story = parse(
            """<rss xmlns:News="https://www.bing.com/news"><channel><title>q - BingNews</title><item><title>T</title>
            <link>http://www.bing.com/news/apiclick.aspx?ref=x&amp;url=https%3a%2f%2fsite.com%2fstory&amp;c=1</link>
            <News:Source>Site</News:Source><News:Image>http://www.bing.com/th?id=1&amp;pid=News</News:Image></item></channel></rss>""",
            source.copy(name = null),
        ).single()
        assertEquals("https://site.com/story", story.link)
        assertEquals("Site", story.source)
        assertEquals("https://www.bing.com/th?id=1&pid=News", story.image)
    }

    @Test
    fun asksBbcForTheLargerPicture() {
        val story = parse(
            """<rss xmlns:media="m"><channel><item><title>T</title><link>https://bbc.com/1</link>
            <media:thumbnail width="240" url="https://ichef.bbci.co.uk/ace/standard/240/cps/x.jpg"/></item></channel></rss>""",
        ).single()
        assertEquals("https://ichef.bbci.co.uk/ace/standard/800/cps/x.jpg", story.image)
    }

    @Test
    fun keepsWhatItReadFromACutOffFeed() {
        val item = "<item><title>One</title><link>https://e.com/1</link></item>"
        assertEquals("One", parse("<rss><channel>$item<item><title>Tw").first().title)
    }

    @Test
    fun rejectsLinksThatAreNotWebPages() {
        assertTrue(parse("<rss><channel><item><title>X</title><link>intent://evil</link></item></channel></rss>").isEmpty())
    }

    @Test
    fun findsTheFeedOfAPlainWebsite() {
        val html = """<html><head><link rel="stylesheet" href="/a.css"><link rel="alternate" type="application/rss+xml" href="/feed.xml"></head>"""
        assertEquals("https://blog.com/feed.xml", NewsParser.discoverFeed(html, "https://blog.com/about"))
        assertNull(NewsParser.discoverFeed("<html></html>", "https://blog.com/"))
    }

    @Test
    fun buildsSourcesFromSettings() {
        val sources = NewsCatalog.sources(setOf("food"), "3D printing, , nintendo,Nintendo", "example.com\nhttps://b.com/rss")
        assertEquals(listOf("food", "q:3D printing", "q:nintendo", "sites", "sites"), sources.map { it.topic })
        assertTrue(sources[1].url.endsWith("q=3D+printing"))
        assertEquals("https://example.com", sources[3].url)
    }

    @Test
    fun mixesSourcesAndDropsRepeatsAndOldStories() {
        val busy = (1..6).map { article("Busy story number $it", source = "Busy", age = 1) }
        val quiet = article("Quiet one", source = "Quiet", topic = "food", age = 6)
        val repeat = article("QUIET one!", source = "Other", topic = "food", age = 7)
        val old = article("Ancient", age = 24 * 30)
        val ranked = NewsTaste().rank(busy + quiet + repeat + old, now)
        assertEquals(7, ranked.size)
        assertTrue("quiet source should surface early", ranked.indexOf(quiet) in 1..3)
        assertFalse(old in ranked)
    }

    @Test
    fun busyTopicsDoNotCrowdOutFollowedOnes() {
        val busy = (1..300).map { article("Busy number $it", source = "S$it", age = 1) }
        val followed = (1..5).map { article("Followed number $it", topic = "q:trains", age = 100) }
        assertTrue(NewsTaste().rank(busy + followed, now).containsAll(followed))
    }

    @Test
    fun readStoriesSinkBelowUnreadOnes() {
        val read = article("Already read", age = 0)
        val unread = article("Not yet", source = "B", topic = "food", age = 30)
        assertEquals(listOf(unread, read), NewsTaste().rank(listOf(read, unread), now, setOf(read.key)))
    }

    @Test
    fun learnsFromWhatIsOpenedAndDismissed() {
        val taste = NewsTaste()
        val space = article("Rocket launch delayed", source = "S", topic = "science")
        val phone = article("Phone review", source = "P", topic = "tech")
        assertEquals(taste.score(space, now), taste.score(phone, now), 0.001)
        taste.opened(article("Giant rocket lands", source = "S", topic = "science"))
        assertTrue(taste.score(space, now) > taste.score(phone, now))
        repeat(2) { taste.less(space) }
        assertTrue(taste.score(space, now) < taste.score(phone, now))
        val restored = NewsTaste.fromJson(taste.toJson())
        assertEquals(taste.score(space, now), restored.score(space, now), 0.001)
    }

    @Test
    fun articlesSurviveSaving() {
        val original = article("Saved", image = "https://e.com/i.jpg")
        assertEquals(original, Article.fromJson(original.toJson()))
        assertNull(Article.fromJson(original.copy(image = null).toJson()).image)
    }
}
