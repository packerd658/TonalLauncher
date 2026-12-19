package dev.tonal.launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/** A page to the left of the first home screen, pulled in by the workspace. */
interface FeedOverlay {
    val attached: Boolean
    fun startScroll()
    fun onScroll(progress: Float)
    fun endScroll()
    fun close()
}

/** Tonal's own news page. It needs nothing from the Google app. */
@SuppressLint("ViewConstructor")
class NewsFeed(context: Context, private val onProgress: (Float) -> Unit) : FrameLayout(context), FeedOverlay {
    private val news = context.launcherApp.news
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val surface = color(MaterialR.attr.colorSurfaceContainerLow)
    private val card = color(MaterialR.attr.colorSurfaceContainerHigh)
    private val placeholder = color(MaterialR.attr.colorSurfaceContainerHighest)
    private val onSurface = color(MaterialR.attr.colorOnSurface)
    private val onVariant = color(MaterialR.attr.colorOnSurfaceVariant)
    private val primary = color(androidx.appcompat.R.attr.colorPrimary)
    private val onPrimary = color(MaterialR.attr.colorOnPrimary)
    private val rippleColor = ColorStateList.valueOf(color(android.R.attr.colorControlHighlight))

    private val header = LinearLayout(context)
    private val chipRow = HorizontalScrollView(context)
    private val chips = LinearLayout(context)
    private val subtitle = TextView(context)
    private val refresher = SwipeRefreshLayout(context)
    private val list = RecyclerView(context)
    private val message = TextView(context)
    private val newStories = TextView(context)
    private val adapter = Adapter()
    private var stories: List<Article> = emptyList()
    private var topic: String? = null

    private var animator: ValueAnimator? = null
    private var lastProgress = 0f
    private var lastTime = 0L
    private var velocity = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var dragging = false

    var progress = 0f
        private set

    /** Where the page is headed, so a press mid-animation acts on the result. */
    var isOpen = false
        private set

    override val attached get() = true

    init {
        setBackgroundColor(surface)
        isClickable = true
        visibility = INVISIBLE
        buildViews()
    }

    private fun color(attr: Int) = MaterialColors.getColor(context, attr, Color.GRAY)

    private fun buildViews() {
        val title = TextView(context).apply {
            setText(R.string.news_title)
            textSize = 28f
            setTextColor(onSurface)
        }
        subtitle.apply {
            textSize = 13f
            setTextColor(onVariant)
        }
        val settings = ImageView(context).apply {
            setImageResource(R.drawable.ic_settings)
            setColorFilter(onVariant)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = context.getString(R.string.news_customize)
            background = RippleDrawable(rippleColor, null, null)
            setOnClickListener { openSettings() }
        }
        header.apply {
            orientation = LinearLayout.VERTICAL
            addView(
                LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24.dp, 12.dp, 12.dp, 8.dp)
                    addView(
                        LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(title)
                            addView(subtitle)
                        },
                        LinearLayout.LayoutParams(0, WRAP, 1f),
                    )
                    addView(settings, LinearLayout.LayoutParams(48.dp, 48.dp))
                },
            )
            chips.setPadding(16.dp, 0, 8.dp, 8.dp)
            addView(
                chipRow.apply {
                    isHorizontalScrollBarEnabled = false
                    addView(chips)
                },
                LinearLayout.LayoutParams(MATCH, WRAP),
            )
        }
        list.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = this@NewsFeed.adapter
            itemAnimator = null
            clipToPadding = false
        }
        refresher.apply {
            setColorSchemeColors(primary)
            setProgressBackgroundColorSchemeColor(card)
            setOnRefreshListener { refresh() }
            addView(list, ViewGroup.LayoutParams(MATCH, MATCH))
        }
        message.apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(onVariant)
            setPadding(40.dp, 0, 40.dp, 0)
            visibility = GONE
        }
        newStories.apply {
            setText(R.string.news_new_stories)
            textSize = 14f
            setTextColor(onPrimary)
            setPadding(20.dp, 10.dp, 20.dp, 10.dp)
            background = rounded(primary, 24.dp)
            elevation = 6.dp.toFloat()
            visibility = GONE
            setOnClickListener {
                show(news.visible())
                list.scrollToPosition(0)
            }
        }
        addView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(header, LinearLayout.LayoutParams(MATCH, WRAP))
                addView(
                    FrameLayout(context).apply {
                        addView(refresher, LayoutParams(MATCH, MATCH))
                        addView(message, LayoutParams(MATCH, WRAP, Gravity.CENTER))
                        addView(newStories, LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = 8.dp })
                    },
                    LinearLayout.LayoutParams(MATCH, 0, 1f),
                )
            },
            LayoutParams(MATCH, MATCH),
        )
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    fun applyInsets(top: Int, bottom: Int) {
        setPadding(0, top, 0, 0)
        list.setPadding(0, 0, 0, bottom + 16.dp)
    }

    // region Stories

    /** Saved stories show at once; newer ones load behind them. */
    private fun prepare() {
        news.load()
        val saved = news.visible()
        // Coming back from a story shouldn't lose the reader's place.
        if (saved != stories || stories.isEmpty()) show(saved)
        if (news.isStale && news.hasSources) refresh()
    }

    /** Picks up changes made in settings while the page was open. */
    fun onReturn() {
        if (isOpen) prepare()
    }

    private fun refresh() {
        refresher.isRefreshing = true
        news.refresh { ok ->
            refresher.isRefreshing = false
            val fresh = news.visible()
            val reading = list.canScrollVertically(-1) && stories.isNotEmpty()
            if (reading && ok) {
                // Don't move the page under someone who is partway down it.
                newStories.visibility = if (fresh != stories) VISIBLE else GONE
            } else {
                show(fresh)
            }
            updateMessage(failed = !ok)
            if (!ok && stories.isNotEmpty() && isOpen) Toast.makeText(context, R.string.news_failed, Toast.LENGTH_SHORT).show()
        }
        updateMessage(failed = false)
    }

    private fun show(articles: List<Article>) {
        stories = articles
        newStories.visibility = GONE
        val topics = articles.map { it.topic }.toSet()
        if (topic != null && topic !in topics) topic = null
        subtitle.text = if (news.updatedAt == 0L) "" else context.getString(
            R.string.news_updated,
            DateUtils.formatDateTime(context, news.updatedAt, DateUtils.FORMAT_SHOW_TIME),
        )
        bindChips(topics)
        adapter.submit(if (topic == null) articles else articles.filter { it.topic == topic })
        updateMessage(failed = false)
    }

    private fun updateMessage(failed: Boolean) {
        message.visibility = if (stories.isEmpty()) VISIBLE else GONE
        message.setText(
            when {
                !news.hasSources -> R.string.news_no_topics
                news.refreshing -> R.string.news_loading
                failed -> R.string.news_failed
                else -> R.string.news_empty
            },
        )
    }

    private fun topicLabel(id: String) = NewsCatalog.queryText(id)
        ?: context.getString(NewsCatalog.topics.firstOrNull { it.id == id }?.label ?: R.string.news_my_sites)

    private fun bindChips(present: Set<String>) {
        chips.removeAllViews()
        // Catalog order first, then the person's own topics, so chips don't jump around between refreshes.
        val catalog = NewsCatalog.topics.map { it.id }
        val ordered = catalog.filter { it in present } + (present - catalog.toSet()).sorted()
        for (id in listOf<String?>(null) + ordered) {
            val selected = id == topic
            chips.addView(
                TextView(context).apply {
                    text = if (id == null) context.getString(R.string.news_for_you) else topicLabel(id)
                    textSize = 14f
                    maxLines = 1
                    gravity = Gravity.CENTER
                    isSelected = selected
                    setTextColor(if (selected) onPrimary else onVariant)
                    setPadding(16.dp, 0, 16.dp, 0)
                    background = RippleDrawable(rippleColor, rounded(if (selected) primary else card, 18.dp), null)
                    setOnClickListener {
                        topic = id
                        show(stories)
                        list.scrollToPosition(0)
                    }
                },
                LinearLayout.LayoutParams(WRAP, 36.dp).apply { marginEnd = 8.dp },
            )
        }
    }

    private fun open(article: Article) {
        news.opened(article)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(article.link))
            // Asks the default browser for a custom tab; browsers without them open normally.
            .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            .putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
            .putExtra("android.support.customtabs.extra.TOOLBAR_COLOR", surface)
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, R.string.cannot_open, Toast.LENGTH_SHORT).show() }
        adapter.changed(article)
    }

    private fun openSettings() {
        context.startActivity(Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.SCROLL_TO, Prefs.FEED))
    }

    private fun showMenu(anchor: View, article: Article) {
        PopupMenu(context, anchor, Gravity.END).apply {
            menu.add(0, 1, 0, R.string.news_more)
            menu.add(0, 2, 1, R.string.news_less)
            menu.add(0, 3, 2, context.getString(R.string.news_hide_source, article.source))
            menu.add(0, 4, 3, R.string.news_share)
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> {
                        news.more(article)
                        Toast.makeText(context, R.string.news_noted, Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        news.less(article)
                        show(stories - article)
                    }
                    3 -> {
                        news.hideSource(article.source)
                        show(stories.filter { s -> s.source != article.source })
                    }
                    4 -> runCatching {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, article.title).putExtra(Intent.EXTRA_TEXT, article.link)
                        context.startActivity(Intent.createChooser(send, null))
                    }
                }
                true
            }
            show()
        }
    }

    private inner class Card(val root: LinearLayout) : RecyclerView.ViewHolder(root) {
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val title = TextView(context).apply {
            textSize = 19f
            setTextColor(onSurface)
            setLineSpacing(0f, 1.08f)
            maxLines = 4
            ellipsize = TextUtils.TruncateAt.END
            setPadding(16.dp, 14.dp, 16.dp, 0)
        }
        val summary = TextView(context).apply {
            textSize = 14f
            setTextColor(onVariant)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(16.dp, 6.dp, 16.dp, 0)
        }
        val meta = TextView(context).apply {
            textSize = 13f
            setTextColor(onVariant)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val more = ImageView(context).apply {
            setImageResource(R.drawable.ic_more_vert)
            setColorFilter(onVariant)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = context.getString(R.string.news_options)
            background = RippleDrawable(rippleColor, null, null)
        }

        init {
            root.orientation = LinearLayout.VERTICAL
            root.background = RippleDrawable(rippleColor, rounded(card, 24.dp), null)
            root.outlineProvider = ViewOutlineProvider.BACKGROUND
            root.clipToOutline = true
            root.addView(image, LinearLayout.LayoutParams(MATCH, 200.dp))
            root.addView(title)
            root.addView(summary)
            root.addView(
                LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(16.dp, 0, 4.dp, 2.dp)
                    addView(meta, LinearLayout.LayoutParams(0, WRAP, 1f))
                    addView(more, LinearLayout.LayoutParams(48.dp, 48.dp))
                },
            )
        }

        fun bind(article: Article) {
            root.setOnClickListener { open(article) }
            root.setOnLongClickListener {
                showMenu(more, article)
                true
            }
            more.setOnClickListener { showMenu(more, article) }
            title.text = article.title
            summary.text = article.summary
            val age = if (article.published == 0L) null else {
                val now = System.currentTimeMillis()
                DateUtils.getRelativeTimeSpanString(
                    article.published.coerceAtMost(now), now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE,
                )
            }
            meta.text = listOfNotNull(article.source, age).joinToString(" · ")
            val dim = if (news.isRead(article)) 0.55f else 1f
            for (view in listOf(image, title, summary, meta)) view.alpha = dim
            bindImage(article.image)
        }

        private fun bindImage(url: String?) {
            image.tag = url
            setHasImage(url != null)
            if (url == null) return
            val cached = news.cachedImage(url)
            if (cached != null) {
                image.setImageBitmap(cached)
                return
            }
            image.setImageDrawable(ColorDrawable(placeholder))
            news.image(url, resources.displayMetrics.widthPixels) { bitmap ->
                // The card may have been reused for another story by now.
                if (image.tag != url) return@image
                if (bitmap == null) setHasImage(false) else image.setImageBitmap(bitmap)
            }
        }

        private fun setHasImage(has: Boolean) {
            image.visibility = if (has) VISIBLE else GONE
            summary.visibility = if (!has && summary.text.isNotEmpty()) VISIBLE else GONE
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Card>() {
        private var items: List<Article> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(next: List<Article>) {
            items = next
            notifyDataSetChanged()
        }

        fun changed(article: Article) {
            items.indexOf(article).takeIf { it >= 0 }?.let(::notifyItemChanged)
        }

        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: Card, position: Int) = holder.bind(items[position])
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card(
            LinearLayout(context).apply {
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { setMargins(16.dp, 6.dp, 16.dp, 6.dp) }
            },
        )
    }

    // endregion

    // region Sliding in and out

    private fun moveTo(value: Float) {
        progress = value.coerceIn(0f, 1f)
        val span = (parent as? View)?.width ?: width
        translationX = (progress - 1f) * span
        visibility = if (progress > 0f) VISIBLE else INVISIBLE
        onProgress(progress)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        isOpen = target == 1f
        if (progress == target) {
            moveTo(target)
            return
        }
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = (120 + 200 * abs(target - progress)).toLong()
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { moveTo(it.animatedValue as Float) }
            start()
        }
    }

    override fun startScroll() {
        animator?.cancel()
        velocity = 0f
        lastProgress = progress
        lastTime = SystemClock.uptimeMillis()
        if (progress == 0f) prepare()
    }

    override fun onScroll(progress: Float) {
        val now = SystemClock.uptimeMillis()
        if (now > lastTime) {
            // Measured here because touch positions are relative to views that are themselves moving.
            velocity = 0.6f * (progress - lastProgress) / (now - lastTime) * 1000 + 0.4f * velocity
            lastProgress = progress
            lastTime = now
        }
        moveTo(progress)
    }

    override fun endScroll() {
        val paused = SystemClock.uptimeMillis() - lastTime > 100
        animateTo(
            when {
                !paused && velocity > FLING -> 1f
                !paused && velocity < -FLING -> 0f
                else -> if (progress > 0.5f) 1f else 0f
            },
        )
    }

    override fun close() {
        if (progress > 0f || isOpen) animateTo(0f)
    }

    /** Puts the page away at once, for when the feed is turned off. */
    fun reset() {
        if (progress == 0f && !isOpen) return
        animator?.cancel()
        isOpen = false
        moveTo(0f)
    }

    private fun wantsDrag(ev: MotionEvent): Boolean {
        val dx = ev.x - downX
        return dx < -slop && abs(dx) > abs(ev.y - downY) * 1.2f && !startedOnScrollingChips()
    }

    /** Swiping the chips only ever moves the chips, even once they reach the end. */
    private fun startedOnScrollingChips(): Boolean {
        val top = paddingTop + chipRow.top
        return downY >= top && downY < top + chipRow.height && (chipRow.canScrollHorizontally(1) || chipRow.canScrollHorizontally(-1))
    }

    private fun beginDrag(ev: MotionEvent) {
        dragging = true
        lastX = ev.rawX
        parent.requestDisallowInterceptTouchEvent(true)
        startScroll()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && wantsDrag(ev)) beginDrag(ev)
        }
        return dragging
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && wantsDrag(ev)) beginDrag(ev)
                if (dragging) {
                    onScroll((progress + (ev.rawX - lastX) / width).coerceIn(0f, 1f))
                    lastX = ev.rawX
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) endScroll()
                dragging = false
            }
        }
        return true
    }

    // endregion

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        /** Page widths per second. */
        const val FLING = 0.8f
    }
}
