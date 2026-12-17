package com.peoplehub.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Canvas
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

class MainActivity : Activity() {
    private val teal = Color.rgb(24, 119, 242)
    private val ink = Color.rgb(28, 30, 33)
    private val muted = Color.rgb(101, 103, 107)
    private val pale = Color.rgb(228, 230, 235)
    private val canvas = Color.rgb(240, 242, 245)
    private val divider = Color.rgb(226, 229, 233)
    private val softBlue = Color.rgb(231, 243, 255)
    private lateinit var page: LinearLayout
    private lateinit var nav: LinearLayout
    private var selected = "Feed"
    private val screenHistory = ArrayDeque<String>()
    private var channelFilter = "For you"
    private var profileTab = "Posts"
    private var unreadNotificationsCount = 0
    private var notificationsMenuLabel: TextView? = null
    private val realtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var notificationsRealtimeStarted = false
    private var profileReady = false
    private var signedProfile = JSONObject()
    private var feedPosts: List<JSONObject> = emptyList()
    private var feedLoading = false
    private var feedLoaded = false
    private var feedError: String? = null
    private var profilePosts: List<JSONObject> = emptyList()
    private var profilePostsLoading = false
    private var profilePostsLoaded = false
    private var profilePostsError: String? = null
    private var activePost: JSONObject? = null
    private var activeConversationId: String? = null
    private var activeStory: JSONObject? = null
    private var storiesCache: List<JSONObject> = emptyList()
    private var storiesLoading = false
    private var storiesError: String? = null
    private var activeComments: List<JSONObject> = emptyList()
    private var commentsLoading = false
    private var commentsError: String? = null
    private val communityCache = mutableMapOf<String, List<JSONObject>>()
    private val communityLoading = mutableSetOf<String>()
    private val communityErrors = mutableMapOf<String, String>()
    private var activeCommunity: JSONObject? = null
    private var activeCommunityType: String? = null
    private val communityFeedCache = mutableMapOf<String, List<JSONObject>>()
    private val communityFeedLoading = mutableSetOf<String>()
    private val communityFeedErrors = mutableMapOf<String, String>()
    private var channelVideos: List<JSONObject> = emptyList()
    private var channelVideosLoading = false
    private var channelVideosError: String? = null
    private val draftPostImages = mutableListOf<Uri>()
    private val mediaImageExecutor = java.util.concurrent.Executors.newFixedThreadPool(3)

    override fun onResume() {
        super.onResume()
        GitHubReleaseUpdater.onHostResume(this)
        if (profileReady) {
            refreshUnreadNotificationsCount()
            startNotificationsRealtime()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!FirebaseAuthSession.hasSession(this)) {
            startActivity(Intent(this, AuthActivity::class.java).setData(intent.data))
            finish()
            return
        }

        // MainActivity is the launcher, so enforce profile resolution here too.
        // Never expose social screens for a Firebase identity without a PeopleHub profile.
        setContentView(TextView(this).apply {
            text = "Restoring your PeopleHub session…"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(ink)
            setBackgroundColor(Color.WHITE)
        })
        Thread {
            val profileResult = runCatching { ProfileRepository.ensureCurrentProfile() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (profileResult.isFailure) {
                    startActivity(Intent(this, AuthActivity::class.java).apply {
                        putExtra("profile_setup_error", profileResult.exceptionOrNull()?.message)
                    })
                    finish()
                    return@runOnUiThread
                }
                initializeMainUi(profileResult.getOrThrow())
            }
        }.start()
    }

    private fun initializeMainUi(profile: JSONObject) {
        signedProfile = profile
        profileReady = true
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(canvas); fitsSystemWindows = true }
        root.addView(header(), LinearLayout.LayoutParams(-1, dp(58)))
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(canvas) }
        scroll.addView(page)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(7), dp(5), dp(7), dp(5)); setBackgroundColor(Color.WHITE); elevation = dp(10).toFloat() }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(68)))
        setContentView(root)
        render()
        handleIncomingIntent(intent)
        GitHubReleaseUpdater.check(this)
        refreshUnreadNotificationsCount()
        startNotificationsRealtime()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: return
        if (uri.scheme != "peoplehub" || uri.host != "post") return
        val postId = uri.lastPathSegment ?: return
        openSharedPost(postId)
    }

    private fun openSharedPost(postId: String) {
        if (postId.isBlank()) return
        activePost = null
        open("Shared post")
        Thread {
            try {
                val post = FeedRepository.readPost(postId)
                runOnUiThread {
                    activePost = post
                    if (selected == "Shared post") render()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    activePost = null
                    if (selected == "Shared post") {
                        page.removeAllViews()
                        heading("Post unavailable", error.message ?: "This post may have been deleted or is private.")
                    }
                }
            }
        }.start()
    }

    private fun header(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(16), 0, dp(8), 0)
        setBackgroundColor(Color.WHITE)
        elevation = dp(3).toFloat()
        addView(label("PeopleHub", 25, teal, true).apply {
            letterSpacing = -0.035f
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(action("Search", "Search") { open("Search") })
        addView(action("Messages", "Messages") { open("Messenger") })
        addView(action("Menu", "Menu") { open("Menu") })
    }

    private fun action(name: String, description: String, click: () -> Unit): View =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            contentDescription = description
            background = selectableItemBackgroundBorderless()
            addView(headerGlyph(name), LinearLayout.LayoutParams(dp(24), dp(24)))
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(dp(44), -1)
        }

    private fun headerGlyph(name: String): View = object : View(this) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val scale = minOf(width, height) / 24f
            c.save()
            c.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
            c.scale(scale, scale)
            val path = Path()
            when (name) {
                "Search" -> { c.drawCircle(10.5f, 10.5f, 6.5f, p); path.moveTo(15.5f, 15.5f); path.lineTo(21f, 21f); c.drawPath(path, p) }
                "Messages" -> { c.drawRoundRect(2.5f, 3.5f, 21.5f, 18f, 5f, 5f, p); path.moveTo(7f, 18f); path.lineTo(5f, 22f); path.lineTo(12f, 18f); c.drawPath(path, p); path.reset(); path.moveTo(7f, 9f); path.lineTo(17f, 9f); path.moveTo(7f, 13f); path.lineTo(14f, 13f); c.drawPath(path, p) }
                else -> { path.moveTo(3f, 6f); path.lineTo(21f, 6f); path.moveTo(3f, 12f); path.lineTo(21f, 12f); path.moveTo(3f, 18f); path.lineTo(21f, 18f); c.drawPath(path, p) }
            }
            c.restore()
        }
    }

    private fun selectableItemBackgroundBorderless(): android.graphics.drawable.Drawable? {
        val attrs = intArrayOf(android.R.attr.selectableItemBackgroundBorderless)
        val typedArray = obtainStyledAttributes(attrs)
        val drawable = typedArray.getDrawable(0)
        typedArray.recycle()
        return drawable
    }

    private fun open(tab: String) {
        if (selected != tab) screenHistory.addLast(selected)
        selected = tab
        render()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (screenHistory.isNotEmpty()) {
            selected = screenHistory.removeLast()
            render()
        } else if (selected != "Feed") {
            selected = "Feed"
            render()
        } else super.onBackPressed()
    }

    private fun openComments(post: JSONObject) {
        activePost = post
        activeComments = emptyList()
        commentsError = null
        commentsLoading = true
        open("Comments")
        loadComments(post)
    }

    private fun loadComments(post: JSONObject) {
        val postId = post.optString("id")
        if (postId.isBlank()) { commentsLoading = false; commentsError = "This post cannot be opened for comments."; render(); return }
        Thread {
            try {
                val result = FeedRepository.readComments(postId)
                runOnUiThread { activeComments = result; commentsLoading = false; commentsError = null; if (selected == "Comments") render() }
            } catch (error: Exception) {
                runOnUiThread { commentsLoading = false; commentsError = error.message ?: "Could not load comments."; if (selected == "Comments") render() }
            }
        }.start()
    }

    private fun actionButton(text: String, click: () -> Unit): View =
        smallButton(text).apply { setOnClickListener { click() } }

    private fun infoRow(title: String, subtitle: String, click: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            setOnClickListener { click() }
        }
        row.addView(label(title, 16, ink, true))
        row.addView(label(subtitle, 13, muted).apply { setPadding(0, dp(5), 0, 0) })
        section(row, Color.WHITE, 1)
    }

    private fun render() {
        page.removeAllViews()
        when (selected) {
            "Feed" -> feed()
            "Friends" -> friends()
            "Channel" -> channels()
            "Profile" -> profile()
            "Menu" -> menu()
            "Page feed", "Group feed" -> communityDetailScreen()
            "Story detail" -> {
                val story = activeStory
                heading(story?.optJSONObject("author")?.optString("display_name") ?: "PeopleHub Story", "Text Story · expires 24 hours after publishing")
                if (story == null) section(label("This Story is no longer available.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                else {
                    section(label(story.optString("body"), 18, ink).apply { setPadding(dp(18), dp(22), dp(18), dp(22)) }, Color.WHITE, 8)
                    section(label("Expires: " + story.optString("expires_at").replace("T", " ").take(16), 12, muted).apply { setPadding(dp(16), dp(10), dp(16), dp(10)) }, Color.WHITE, 8)
                }
                section(actionButton("Back to Feed") { open("Feed") }, Color.WHITE, 1)
            }
            "Shared post" -> {
                heading("Shared post", "A post shared from PeopleHub.")
                activePost?.let { postCard(it) } ?: section(label("Loading shared post…", 14, muted).apply {
                    setPadding(dp(16), dp(20), dp(16), dp(20))
                }, Color.WHITE, 8)
            }
            else -> simpleScreen(selected)
        }
        buildNav()
    }

    private fun heading(title: String, note: String? = null) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(17), dp(16), dp(17))
            setBackgroundColor(Color.WHITE)
        }
        val accent = View(this).apply {
            background = rounded(teal, 3)
        }
        block.addView(accent, LinearLayout.LayoutParams(dp(4), dp(if (note == null) 28 else 42)))
        val copy = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        copy.addView(label(title, 23, ink, true).apply {
            includeFontPadding = false
            letterSpacing = -0.025f
        })
        if (note != null) copy.addView(label(note, 13, muted).apply {
            setPadding(0, dp(5), 0, 0)
        })
        block.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        section(block, Color.WHITE, 0)
    }

    private fun feed() {
        heading("Feed", "Your latest updates from friends and the PeopleHub community.")
        val composer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); setBackgroundColor(Color.WHITE) }
        composer.addView(circle(48), LinearLayout.LayoutParams(dp(48), dp(48)))
        val prompt = label("What's on your mind?", 16, muted)
        prompt.background = rounded(Color.WHITE, 28, Color.LTGRAY)
        prompt.setPadding(dp(18), dp(12), dp(18), dp(12))
        composer.addView(prompt, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        prompt.setOnClickListener {
            activeCommunity = null
            activeCommunityType = null
            open("Create post")
        }
        section(composer, Color.WHITE, 8)
        stories()
        section(actionButton("Refresh feed") {
            feedLoaded = false
            feedError = null
            loadFeed()
        }, Color.WHITE, 8)
        when {
            feedLoading -> section(label("Loading your feed…", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
            feedError != null -> {
                section(label(feedError ?: "Could not load your feed.", 14, muted).apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }, Color.WHITE, 8)
                section(actionButton("Try again") { feedLoaded = false; loadFeed() }, Color.WHITE, 1)
            }
            feedPosts.isEmpty() -> section(label("No posts yet. Be the first to share something.", 14, muted).apply {
                setPadding(dp(16), dp(22), dp(16), dp(22))
            }, Color.WHITE, 8)
            else -> feedPosts.forEach { postCard(it) }
        }
        if (!feedLoaded && !feedLoading) loadFeed()
    }

    private fun loadFeed() {
        if (feedLoading) return
        feedLoading = true
        feedError = null
        Thread {
            try {
                // Provision the profile for existing verified Firebase sessions before social queries.
                ProfileRepository.ensureCurrentProfile()
                val result = FeedRepository.readFeed()
                runOnUiThread {
                    feedPosts = result
                    feedLoaded = true
                    feedLoading = false
                    render()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    feedError = error.message ?: "Could not load your feed."
                    feedLoaded = true
                    feedLoading = false
                    render()
                }
            }
        }.start()
    }

    private fun stories() {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), 0, dp(13))
            setBackgroundColor(Color.WHITE)
        }
        block.addView(label("Stories", 18, ink, true).apply {
            setPadding(0, 0, 0, dp(11))
        })
        val strip = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tiles.addView(storyTile("Your story", true, null), LinearLayout.LayoutParams(dp(104), dp(154)).apply { rightMargin = dp(9) })
        val uniqueAuthors = storiesCache.mapNotNull { story -> story.optJSONObject("author")?.let { author -> author.optString("id") to author } }
            .distinctBy { it.first }
        uniqueAuthors.forEach { (_, author) ->
            val name = author.optString("display_name").ifBlank { author.optString("username").ifBlank { "PeopleHub member" } }
            val story = storiesCache.firstOrNull { it.optJSONObject("author")?.optString("id") == author.optString("id") }
            tiles.addView(storyTile(name, false, story), LinearLayout.LayoutParams(dp(104), dp(154)).apply { rightMargin = dp(9) })
        }
        strip.addView(tiles)
        block.addView(strip)
        if (storiesLoading) block.addView(label("Loading active Stories…", 12, muted).apply { setPadding(0, dp(8), 0, 0) })
        if (storiesError != null) block.addView(label(storiesError ?: "Stories unavailable", 12, muted).apply { setPadding(0, dp(8), 0, 0) })
        section(block, Color.WHITE, 8)
        if (!storiesLoading && storiesCache.isEmpty() && storiesError == null) loadStories()
    }

    private fun loadStories() {
        if (storiesLoading) return
        storiesLoading = true
        storiesError = null
        Thread {
            try {
                val result = StoryRepository.activeStories()
                runOnUiThread {
                    storiesCache = result
                    storiesLoading = false
                    storiesError = null
                    if (selected == "Feed") render()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    storiesLoading = false
                    storiesError = error.message ?: "Could not load active Stories."
                    if (selected == "Feed") render()
                }
            }
        }.start()
    }

    private fun storyTile(name: String, ownStory: Boolean, story: JSONObject?): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(7), dp(10), dp(7), dp(9))
            background = rounded(if (ownStory) Color.rgb(247, 249, 252) else Color.rgb(238, 243, 250), 12, if (ownStory) divider else Color.rgb(218, 230, 244))
            isClickable = true
            isFocusable = true
            setOnClickListener { if (ownStory) open("Create story") else { activeStory = story; open("Story detail") } }
        }
        val ring = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.WHITE, 32, if (ownStory) divider else teal)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val avatar = TextView(this).apply {
            text = if (ownStory) "+" else name.split(" ").mapNotNull { it.firstOrNull()?.toString() }.take(2).joinToString("")
            textSize = if (ownStory) 29f else 15f
            gravity = Gravity.CENTER
            setTextColor(if (ownStory) teal else Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            background = rounded(if (ownStory) softBlue else Color.rgb(85, 143, 210), 28)
        }
        ring.addView(avatar, LinearLayout.LayoutParams(dp(54), dp(54)))
        tile.addView(ring, LinearLayout.LayoutParams(dp(64), dp(64)))
        tile.addView(label(name, 12, ink, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(9), 0, 0)
        }, LinearLayout.LayoutParams(-1, -2))
        if (ownStory) tile.addView(label("Share a moment", 10, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        })
        return tile
    }

    private fun postMediaImage(url: String): ImageView {
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(pale, 10)
            clipToOutline = true
            contentDescription = "Post photo"
            tag = url
        }
        mediaImageExecutor.execute {
            val bitmap = try {
                val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply { connectTimeout = 12000; readTimeout = 20000 }
                try { connection.inputStream.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 }) } }
                finally { connection.disconnect() }
            } catch (_: Exception) { null }
            if (bitmap != null) runOnUiThread { if (image.tag == url) image.setImageBitmap(bitmap) }
        }
        return image
    }
    private fun postCard(post: JSONObject) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val author = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val authorProfile = post.optJSONObject("author")
        val authorAvatar = authorProfile?.optString("avatar_url").orEmpty()
        if (authorAvatar.startsWith("https://")) author.addView(postMediaImage(authorAvatar), LinearLayout.LayoutParams(dp(44), dp(44)))
        else author.addView(circle(44), LinearLayout.LayoutParams(dp(44), dp(44)))
        val authorId = post.optString("author_id")
        val authorName = authorProfile?.optString("display_name")?.takeIf { it.isNotBlank() }
            ?: authorProfile?.optString("username")?.takeIf { it.isNotBlank() }
            ?: if (authorId == signedProfile.optString("id")) signedProfile.optString("display_name").ifBlank { "You" }
            else "Member"
        val authorUsername = authorProfile?.optString("username")?.takeIf { it.isNotBlank() }?.let { "@$it" }
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(11), 0, 0, 0) }
        names.addView(label(if (post.optBoolean("shared_by_you")) "Reposted by you · $authorName" else authorName, 15, ink, true))
        if (authorUsername != null) names.addView(label(authorUsername, 11, muted).apply { setPadding(0, dp(2), 0, 0) })
        val audience = if (post.optString("visibility") == "public") "Public" else "Friends"
        val timestamp = post.optString("created_at").replace("T", " ").take(16)
        names.addView(label("$timestamp · $audience", 12, muted).apply { setPadding(0, dp(3), 0, 0) })
        author.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(author)
        val postBody = post.optString("body")
        if (postBody.isNotBlank()) card.addView(label(postBody, 15, ink).apply {
            setPadding(0, dp(15), 0, dp(13))
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        val mediaItems = post.optJSONArray("media") ?: JSONArray()
        for (index in 0 until mediaItems.length()) {
            val media = mediaItems.optJSONObject(index) ?: continue
            val mediaUrl = media.optString("url")
            if (media.optString("media_type") == "image" && mediaUrl.startsWith("https://")) {
                card.addView(postMediaImage(mediaUrl), LinearLayout.LayoutParams(-1, dp(230)).apply { topMargin = dp(4); bottomMargin = dp(8) })
            }
        }
        val reactionCounts = post.optJSONObject("reaction_counts") ?: JSONObject()
        var totalReactions = 0
        val reactionKeys = reactionCounts.keys()
        while (reactionKeys.hasNext()) totalReactions += reactionCounts.optInt(reactionKeys.next(), 0)
        val commentCount = post.optInt("comment_count", 0)
        card.addView(label(
            "$totalReactions reactions  ·  $commentCount comments",
            12, muted
        ).apply { setPadding(0, dp(2), 0, dp(10)) })
        card.addView(View(this).apply { setBackgroundColor(divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(Color.rgb(246, 248, 251), 10)
        }
        val postId = post.optString("id")
        val liked = post.optString("my_reaction") == "like"
        val likeCount = post.optJSONObject("reaction_counts")?.optInt("like", 0) ?: 0
        actions.addView(label(if (liked) "Liked · $likeCount" else if (likeCount > 0) "Like · $likeCount" else "Like", 14, if (liked) teal else muted, true).apply {
            gravity = Gravity.CENTER
            background = selectableItemBackgroundBorderless()
            setOnClickListener {
                if (postId.isBlank()) {
                    Toast.makeText(this@MainActivity, "This post is missing its identifier.", Toast.LENGTH_SHORT).show()
                } else {
                    isEnabled = false
                    Thread {
                        try {
                            val result = FeedRepository.toggleLike(postId)
                            runOnUiThread {
                                post.put("my_reaction", result.optString("my_reaction").takeIf { it.isNotBlank() && it != "null" } ?: JSONObject.NULL)
                                post.put("reaction_counts", result.optJSONObject("counts") ?: JSONObject())
                                render()
                            }
                        } catch (error: Exception) {
                            runOnUiThread { isEnabled = true; Toast.makeText(this@MainActivity, error.message ?: "Could not update reaction.", Toast.LENGTH_LONG).show() }
                        }
                    }.start()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        actions.addView(label("Comment", 14, muted, true).apply {
            gravity = Gravity.CENTER
            background = selectableItemBackgroundBorderless()
            setOnClickListener { openComments(post) }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        actions.addView(label("Repost", 14, muted, true).apply {
            gravity = Gravity.CENTER
            background = selectableItemBackgroundBorderless()
            setOnClickListener {
                if (postId.isBlank()) {
                    Toast.makeText(this@MainActivity, "This post is missing its identifier.", Toast.LENGTH_SHORT).show()
                } else {
                    isEnabled = false
                    Thread {
                        try {
                            FeedRepository.repost(postId)
                            runOnUiThread {
                                Toast.makeText(this@MainActivity, "Post added to your profile.", Toast.LENGTH_SHORT).show()
                                feedLoaded = false
                                loadFeed()
                            }
                        } catch (error: Exception) {
                            runOnUiThread {
                                isEnabled = true
                                Toast.makeText(this@MainActivity, error.message ?: "Could not repost.", Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        actions.addView(label("Share", 14, muted, true).apply {
            gravity = Gravity.CENTER
            background = selectableItemBackgroundBorderless()
            setOnClickListener { sharePost(post) }
        }, LinearLayout.LayoutParams(0, dp(42), 1f))
        card.addView(actions)
        section(card, Color.WHITE, 8)
    }

    /**
     * Opens Android's native Sharesheet. Share only the post text until PeopleHub
     * has a canonical public post URL; never fabricate a deep link.
     */
    private fun sharePost(post: JSONObject) {
        val body = post.optString("body").trim()
        if (body.isBlank()) {
            Toast.makeText(this, "This post has no text to share.", Toast.LENGTH_SHORT).show()
            return
        }
        val postId = post.optString("id")
        if (postId.isBlank()) {
            Toast.makeText(this, "This post is missing its identifier.", Toast.LENGTH_SHORT).show()
            return
        }
        val postLink = Uri.Builder().scheme("peoplehub").authority("post").appendPath(postId).build().toString()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "A post on PeopleHub")
            putExtra(Intent.EXTRA_TEXT, "$body\n\nOpen in PeopleHub: $postLink")
        }
        startActivity(Intent.createChooser(shareIntent, "Share post"))
    }

    private fun friends() {
        heading("Friends", "Find people, manage requests, and connect.")
        val searchField = EditText(this).apply { hint = "Search by name or username"; setSingleLine(true) }
        section(searchField, Color.WHITE, 8)
        section(actionButton("Search people") {
            val query = searchField.text.toString().trim()
            if (query.length < 2) Toast.makeText(this, "Enter at least two characters.", Toast.LENGTH_SHORT).show()
            else runFriendSearch(query)
        }, Color.WHITE, 1)
        section(actionButton("Refresh friends and requests") { loadFriendScreen() }, Color.WHITE, 8)
        loadFriendScreen()
    }

    private fun loadFriendScreen() {
        page.removeAllViews()
        heading("Friends", "Find people, manage requests, and connect.")
        val searchField = EditText(this).apply { hint = "Search by name or username"; setSingleLine(true) }
        section(searchField, Color.WHITE, 8)
        section(actionButton("Search people") {
            val query = searchField.text.toString().trim()
            if (query.length < 2) Toast.makeText(this, "Enter at least two characters.", Toast.LENGTH_SHORT).show()
            else runFriendSearch(query)
        }, Color.WHITE, 1)
        section(actionButton("Refresh friends and requests") { loadFriendScreen() }, Color.WHITE, 8)
        section(label("Loading friends and requests…", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
        Thread {
            try {
                val requests = FriendRepository.incomingRequests()
                val friends = FriendRepository.friends()
                runOnUiThread {
                    page.removeAllViews()
                    heading("Friends", "Find people, manage requests, and connect.")
                    val refreshedSearch = EditText(this).apply { hint = "Search by name or username"; setSingleLine(true) }
                    section(refreshedSearch, Color.WHITE, 8)
                    section(actionButton("Search people") {
                        val query = refreshedSearch.text.toString().trim()
                        if (query.length < 2) Toast.makeText(this, "Enter at least two characters.", Toast.LENGTH_SHORT).show()
                        else runFriendSearch(query)
                    }, Color.WHITE, 1)
                    section(actionButton("Refresh friends and requests") { loadFriendScreen() }, Color.WHITE, 8)
                    section(label("Friend requests (" + requests.size + ")", 18, ink, true).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }, Color.WHITE, 1)
                    requests.forEach { item ->
                        val person = item.optJSONObject("profile") ?: return@forEach
                        friendRow(person, "Accept") {
                            Thread { try { FriendRepository.accept(item.optString("request_id")); runOnUiThread { loadFriendScreen() } }
                                catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Action failed.", Toast.LENGTH_LONG).show() } } }.start()
                        }
                    }
                    section(label("Your friends (" + friends.size + ")", 18, ink, true).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }, Color.WHITE, 1)
                    friends.forEach { item ->
                        val person = item.optJSONObject("profile") ?: return@forEach
                        friendRow(person, "Remove") {
                            Thread { try { FriendRepository.remove(item.optString("friendship_id")); runOnUiThread { loadFriendScreen() } }
                                catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Action failed.", Toast.LENGTH_LONG).show() } } }.start()
                        }
                    }
                    if (requests.isEmpty() && friends.isEmpty()) section(label("No friends or pending requests yet. Search members above to connect.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                }
            } catch (error: Exception) {
                runOnUiThread {
                    page.removeAllViews()
                    heading("Friends", "Find people, manage requests, and connect.")
                    section(label(error.message ?: "Could not load friends.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    section(actionButton("Try again") { loadFriendScreen() }, Color.WHITE, 1)
                }
            }
        }.start()
    }

    private fun runFriendSearch(query: String) {
        Thread {
            try {
                val result = FriendRepository.search(query)
                runOnUiThread {
                    page.removeAllViews()
                    heading("Search results", "Members matching your search.")
                    section(actionButton("Back to Friends") { open("Friends") }, Color.WHITE, 8)
                    if (result.isEmpty()) section(label("No matching members found.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    result.forEach { person ->
                        val status = person.optString("friendship_status")
                        val direction = person.optString("request_direction")
                        val action = when { status == "accepted" -> "Friends"; status == "pending" && direction == "incoming" -> "Accept"; status == "pending" -> "Requested"; else -> "Add friend" }
                        friendRow(person, action) {
                            if (action == "Add friend" || action == "Accept") Thread {
                                try {
                                    if (action == "Accept") FriendRepository.sendRequest(person.optString("id")) else FriendRepository.sendRequest(person.optString("id"))
                                    runOnUiThread { Toast.makeText(this, "Friend relationship updated.", Toast.LENGTH_SHORT).show(); open("Friends") }
                                } catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Action failed.", Toast.LENGTH_LONG).show() } }
                            }.start()
                        }
                    }
                }
            } catch (error: Exception) { runOnUiThread { Toast.makeText(this, error.message ?: "Search failed.", Toast.LENGTH_LONG).show() } }
        }.start()
    }

    private fun friendRow(person: JSONObject, action: String, onAction: () -> Unit) {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        details.addView(label(person.optString("display_name", "PeopleHub member"), 15, ink, true))
        person.optString("username").takeIf { it.isNotBlank() }?.let {
            details.addView(label("@$it", 12, muted).apply { setPadding(0, dp(4), 0, 0) })
        }
        row.addView(circle(52), LinearLayout.LayoutParams(dp(52), dp(52)))
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(smallButton(action).apply {
            setOnClickListener { onAction() }
        }, LinearLayout.LayoutParams(-2, dp(40)))
        section(row, Color.WHITE, 1)
    }

    private fun channels() {
        heading("Channels", "Upload, browse and play videos from PeopleHub members.")
        section(actionButton("Upload video (max 50 MB)") {
            val pick = Intent(Intent.ACTION_GET_CONTENT).apply { type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE) }
            startActivityForResult(Intent.createChooser(pick, "Choose a video"), 7201)
        }, Color.WHITE, 8)
        section(actionButton("Refresh videos") { loadChannelVideos(force = true) }, Color.WHITE, 1)
        when {
            channelVideosLoading -> section(label("Loading videos…", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
            channelVideosError != null -> {
                section(label(channelVideosError ?: "Videos could not be loaded.", 14, muted).apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }, Color.WHITE, 8)
                section(actionButton("Try again") { loadChannelVideos(force = true) }, Color.WHITE, 1)
            }
            channelVideos.isEmpty() -> section(label("No videos yet. Upload the first video to this Channel.", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
            else -> channelVideos.forEach { video ->
                val id = video.optString("id")
                val title = video.optString("title").ifBlank { "PeopleHub video" }
                val description = video.optString("description")
                val owner = video.optString("owner_firebase_uid")
                val mine = owner == com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
                val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); setBackgroundColor(Color.WHITE) }
                card.addView(label("▶  PLAY VIDEO", 14, teal, true).apply {
                    gravity = Gravity.CENTER
                    background = rounded(softBlue, 12)
                    setPadding(dp(12), dp(26), dp(12), dp(26))
                    minHeight = dp(92)
                    elevation = dp(1).toFloat()
                    setOnClickListener {
                        Thread {
                            try {
                                val playback = VideoRepository.playbackUrl(id)
                                runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(playback))) }
                            } catch (error: Exception) {
                                runOnUiThread { Toast.makeText(this@MainActivity, error.message ?: "Playback failed.", Toast.LENGTH_LONG).show() }
                            }
                        }.start()
                    }
                })
                card.addView(label(title, 16, ink, true).apply { setPadding(0, dp(12), 0, dp(5)) })
                if (description.isNotBlank()) card.addView(label(description, 13, muted))
                val meta = video.optString("created_at").replace("T", " ").take(16)
                if (meta.isNotBlank()) card.addView(label(meta, 11, muted).apply { setPadding(0, dp(6), 0, 0) })
                if (mine) card.addView(actionButton("Delete my video") {
                    AlertDialog.Builder(this@MainActivity).setTitle("Delete video?")
                        .setMessage("This removes the video and its stored file.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ ->
                            Thread {
                                try {
                                    VideoRepository.deleteVideo(id)
                                    channelVideos = channelVideos.filterNot { it.optString("id") == id }
                                    runOnUiThread { render(); Toast.makeText(this@MainActivity, "Video deleted.", Toast.LENGTH_SHORT).show() }
                                } catch (error: Exception) {
                                    runOnUiThread { Toast.makeText(this@MainActivity, error.message ?: "Delete failed.", Toast.LENGTH_LONG).show() }
                                }
                            }.start()
                        }.show()
                })
                section(card, Color.WHITE, 8)
            }
        }
        if (channelVideos.isEmpty() && !channelVideosLoading && channelVideosError == null) loadChannelVideos()
    }

    private fun loadChannelVideos(force: Boolean = false) {
        if (channelVideosLoading) return
        if (!force && channelVideos.isNotEmpty()) return
        channelVideosLoading = true
        channelVideosError = null
        Thread {
            try {
                val json = VideoRepository.listVideos()
                val items = (0 until json.length()).mapNotNull { json.optJSONObject(it) }
                runOnUiThread {
                    channelVideos = items
                    channelVideosLoading = false
                    channelVideosError = null
                    if (selected == "Channel") render()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    channelVideosLoading = false
                    channelVideosError = error.message ?: "Could not load videos."
                    if (selected == "Channel") render()
                }
            }
        }.start()
    }

    @Deprecated("Deprecated in Android API; retained for the current Activity-based picker.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == 7203 || requestCode == 7204) {
            val uri = data.data ?: return
            val kind = if (requestCode == 7203) "avatar" else "cover"
            Toast.makeText(this, "Uploading your photo…", Toast.LENGTH_LONG).show()
            Thread {
                try {
                    val updated = ProfileMediaRepository.upload(this, uri, kind)
                    runOnUiThread {
                        signedProfile = updated
                        render()
                        Toast.makeText(this, "Profile photo updated.", Toast.LENGTH_LONG).show()
                    }
                } catch (error: Exception) {
                    runOnUiThread { Toast.makeText(this, error.message ?: "Photo upload failed.", Toast.LENGTH_LONG).show() }
                }
            }.start()
            return
        }
        if (requestCode == 7202) {
            val picked = mutableListOf<Uri>()
            data.clipData?.let { clip -> for (index in 0 until clip.itemCount) picked.add(clip.getItemAt(index).uri) }
            data.data?.let { if (picked.isEmpty()) picked.add(it) }
            if (picked.isEmpty()) return
            for (uri in picked) {
                if (draftPostImages.size >= 4) break
                if (draftPostImages.contains(uri)) continue
                val mime = contentResolver.getType(uri)?.lowercase()?.substringBefore(";")
                var size = -1L
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor -> if (cursor.moveToFirst()) size = cursor.getLong(0) }
                if (mime !in setOf("image/jpeg", "image/png", "image/webp") || size !in 1..(8L * 1024L * 1024L)) {
                    Toast.makeText(this, "Skipped an unsupported photo. Use JPEG, PNG, or WebP under 8 MB.", Toast.LENGTH_LONG).show()
                    continue
                }
                runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                draftPostImages.add(uri)
            }
            if (picked.size > draftPostImages.size && draftPostImages.size >= 4) Toast.makeText(this, "A post can contain up to four photos.", Toast.LENGTH_SHORT).show()
            if (selected == "Create post") render()
            return
        }
        if (requestCode != 7201) return
        val uri = data.data ?: return
        val mime = contentResolver.getType(uri) ?: "video/mp4"
        var size = -1L
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) size = cursor.getLong(0)
        }
        if (size <= 0) {
            Toast.makeText(this, "Could not determine the video file size.", Toast.LENGTH_LONG).show()
            return
        }
        val titleField = EditText(this).apply { hint = "Video title"; setText(uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "") }
        AlertDialog.Builder(this).setTitle("Publish video").setView(titleField)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Upload") { _, _ ->
                val title = titleField.text.toString().trim()
                if (title.isBlank()) {
                    Toast.makeText(this, "Enter a video title.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "Uploading video…", Toast.LENGTH_LONG).show()
                Thread {
                    try {
                        VideoRepository.upload(uri, title, mimeType = mime, sizeBytes = size)
                        channelVideos = emptyList()
                        channelVideosError = null
                        channelVideosLoading = false
                        runOnUiThread {
                            loadChannelVideos(force = true)
                            Toast.makeText(this, "Video uploaded and published.", Toast.LENGTH_LONG).show()
                        }
                    } catch (error: Exception) {
                        runOnUiThread { Toast.makeText(this, error.message ?: "Video upload failed.", Toast.LENGTH_LONG).show() }
                    }
                }.start()
            }.show()
    }

    private fun pickProfileImage(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, requestCode)
    }

    private fun profile() {
        heading("Profile", "Your profile, information and posts")
        val coverUrl = signedProfile.optString("cover_url")
        val cover = if (coverUrl.startsWith("https://")) postMediaImage(coverUrl) else View(this).apply {
            background = rounded(Color.rgb(225, 235, 245), 12)
        }
        cover.clipToOutline = true
        val coverFrame = FrameLayout(this).apply {
            addView(cover, FrameLayout.LayoutParams(-1, -1))
            addView(smallButton("Edit cover").apply {
                setTextColor(Color.WHITE)
                background = rounded(Color.argb(205, 28, 30, 33), 8)
                setOnClickListener { pickProfileImage(7204) }
            }, FrameLayout.LayoutParams(-2, dp(40), Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(12), dp(12))
            })
        }
        page.addView(coverFrame, LinearLayout.LayoutParams(-1, dp(178)).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            topMargin = dp(8)
            bottomMargin = dp(4)
        })
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(Color.WHITE) }
        val avatarUrl = signedProfile.optString("avatar_url")
        val avatarFrame = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.WHITE, 48, Color.rgb(225, 232, 240))
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val profileAvatar = if (avatarUrl.startsWith("https://")) postMediaImage(avatarUrl) else circle(82)
        avatarFrame.addView(profileAvatar, LinearLayout.LayoutParams(dp(82), dp(82)))
        details.addView(avatarFrame, LinearLayout.LayoutParams(dp(90), dp(90)))
        details.addView(smallButton("Change profile photo").apply {
            setTextColor(teal)
            background = rounded(softBlue, 8)
            setOnClickListener { pickProfileImage(7203) }
        }, LinearLayout.LayoutParams(-2, dp(40)).apply { topMargin = dp(8) })
        val displayName = signedProfile.optString("display_name").ifBlank { "PeopleHub member" }
        val username = signedProfile.optString("username").takeIf { it.isNotBlank() }?.let { "@$it" } ?: "Set your username"
        val bio = signedProfile.optString("bio").ifBlank { "Add a short bio" }
        details.addView(label(displayName, 23, ink, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        details.addView(label(username, 14, muted))
        details.addView(label(bio, 15, muted).apply { setPadding(0, dp(5), 0, dp(8)) })
        details.addView(smallButton("Edit profile").apply { setTextColor(Color.WHITE); background = rounded(teal, 8); setOnClickListener { open("Edit profile") } }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(14) })
        section(details, Color.WHITE)
        val tabs = LinearLayout(this).apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Color.WHITE) }
        listOf("Posts", "About", "Photos").forEach { t ->
            tabs.addView(label(t, 15, if (profileTab == t) teal else muted, true).apply { gravity = Gravity.CENTER; setOnClickListener { profileTab = t; render() } }, LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        section(tabs, Color.WHITE, 8)
        when (profileTab) {
            "Posts" -> {
                when {
                    profilePostsLoading -> section(label("Loading your posts…", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    profilePostsError != null -> {
                        section(label(profilePostsError ?: "Could not load your posts.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(8)) }, Color.WHITE, 8)
                        section(actionButton("Try again") { profilePostsLoaded = false; loadProfilePosts() }, Color.WHITE, 1)
                    }
                    profilePosts.isEmpty() -> section(label("You have not published any posts yet.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    else -> profilePosts.forEach { postCard(it) }
                }
                if (!profilePostsLoaded && !profilePostsLoading) loadProfilePosts()
                section(actionButton("Refresh your posts") { profilePostsLoaded = false; loadProfilePosts() }, Color.WHITE, 1)
            }
            "About" -> {
                infoRow("Name", displayName) { open("Edit profile") }
                infoRow("Username", username) { open("Edit profile") }
                infoRow("Bio", bio) { open("Edit profile") }
            }
            "Photos" -> {
                if (!profilePostsLoaded && !profilePostsLoading) loadProfilePosts()
                when {
                    profilePostsLoading -> section(label("Loading your photos…", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    profilePostsError != null -> {
                        section(label(profilePostsError ?: "Could not load your photos.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(8)) }, Color.WHITE, 8)
                        section(actionButton("Try again") { profilePostsLoaded = false; loadProfilePosts() }, Color.WHITE, 1)
                    }
                    else -> {
                        val photos = profilePosts.flatMap { post ->
                            val media = post.optJSONArray("media") ?: JSONArray()
                            (0 until media.length()).mapNotNull { media.optJSONObject(it) }
                                .filter { it.optString("media_type") == "image" && it.optString("url").startsWith("https://") }
                        }
                        if (photos.isEmpty()) section(label("Your published photos will appear here.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                        else {
                            val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(4)); setBackgroundColor(Color.WHITE) }
                            photos.chunked(2).forEach { pair ->
                                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                                pair.forEach { photo ->
                                    val image = postMediaImage(photo.optString("url"))
                                    line.addView(image, LinearLayout.LayoutParams(0, dp(170), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                                }
                                if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, dp(170), 1f))
                                grid.addView(line)
                            }
                            section(grid, Color.WHITE, 8)
                        }
                    }
                }
            }
        }
    }

    private fun loadProfilePosts() {
        if (profilePostsLoading) return
        profilePostsLoading = true
        profilePostsError = null
        Thread {
            try {
                val result = FeedRepository.readOwnPosts()
                runOnUiThread {
                    profilePosts = result
                    profilePostsLoading = false
                    profilePostsLoaded = true
                    if (selected == "Profile" && (profileTab == "Posts" || profileTab == "Photos")) render()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    profilePostsError = error.message ?: "Could not load your posts."
                    profilePostsLoading = false
                    profilePostsLoaded = true
                    if (selected == "Profile" && (profileTab == "Posts" || profileTab == "Photos")) render()
                }
            }
        }.start()
    }

    private fun menu() {
        heading("Menu", "Your shortcuts, communities and account settings.")
        menuGroup("App updates", listOf("Check for updates"))
        menuGroup("Messages", listOf("Messages"))
        menuGroup("Your shortcuts", listOf("Pages", "Groups", "Notifications"))
        menuGroup("Settings and account", listOf("Security and privacy", "Settings", "Log out"))
    }

    private fun menuGroup(title: String, items: List<String>) {
        val group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(8)); setBackgroundColor(Color.WHITE) }
        group.addView(label(title, 18, ink, true).apply { setPadding(0, dp(4), 0, dp(10)) })
        items.forEach { item ->
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(13), dp(10), dp(13))
                background = rounded(Color.WHITE, 9)
                isClickable = true
                isFocusable = true
            }
            val displayItem = if (item == "Notifications" && unreadNotificationsCount > 0) "$item · $unreadNotificationsCount unread" else item
            val itemLabel = label(displayItem, 16, ink)
            if (item == "Notifications") notificationsMenuLabel = itemLabel
            row.addView(itemLabel, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("›", 25, muted))
            row.setOnClickListener {
                if (item == "Log out") {
                    Thread {
                        FirebaseAuthSession.signOut(this)
                        runOnUiThread {
                            startActivity(Intent(this, AuthActivity::class.java))
                            finish()
                        }
                    }.start()
                } else if (item == "Check for updates") {
                    GitHubReleaseUpdater.check(this, force = true)
                } else {
                    open(if (item == "Messages") "Messenger" else item)
                }
            }
            group.addView(row)
            group.addView(View(this).apply { setBackgroundColor(Color.rgb(225, 230, 229)) }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        section(group, Color.WHITE, 8)
    }

    private fun communityScreen(title: String) {
        val isPages = title == "Pages"
        val key = if (isPages) "Pages" else "Groups"
        heading(key, if (isPages) "Create and manage your PeopleHub Pages." else "Create and manage your PeopleHub Groups.")
        section(actionButton(if (isPages) "Create a Page" else "Create a Group") {
            open(if (isPages) "Create page" else "Create group")
        }, Color.WHITE, 8)
        section(actionButton("Refresh $key") {
            communityCache.remove(key)
            communityErrors.remove(key)
            render()
        }, Color.WHITE, 1)
        val cached = communityCache[key]
        when {
            communityLoading.contains(key) -> section(label("Loading your $key…", 14, muted).apply {
                setPadding(dp(16), dp(20), dp(16), dp(20))
            }, Color.WHITE, 8)
            communityErrors.containsKey(key) -> {
                section(label(communityErrors[key] ?: "Could not load $key.", 14, muted).apply {
                    setPadding(dp(16), dp(16), dp(16), dp(8))
                }, Color.WHITE, 8)
                section(actionButton("Try again") {
                    communityCache.remove(key)
                    communityErrors.remove(key)
                    render()
                }, Color.WHITE, 1)
            }
            cached == null -> {
                section(label("Your $key will appear here.", 14, muted).apply {
                    setPadding(dp(16), dp(20), dp(16), dp(20))
                }, Color.WHITE, 8)
                communityLoading.add(key)
                Thread {
                    try {
                        val result = if (isPages) CommunityRepository.myPages() else CommunityRepository.myGroups()
                        runOnUiThread {
                            communityCache[key] = result
                            communityLoading.remove(key)
                            render()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            communityErrors[key] = error.message ?: "Could not load $key."
                            communityLoading.remove(key)
                            render()
                        }
                    }
                }.start()
            }
            cached.isEmpty() -> section(label("You have not joined or created any ${key.lowercase()} yet.", 14, muted).apply {
                setPadding(dp(16), dp(20), dp(16), dp(20))
            }, Color.WHITE, 8)
            else -> cached.forEach { membership ->
                val item = membership.optJSONObject(if (isPages) "page" else "group") ?: membership
                val name = item.optString("name", if (isPages) "Page" else "Group")
                val description = item.optString("description").ifBlank { if (isPages) "PeopleHub Page" else item.optString("privacy", "public").replaceFirstChar { it.uppercase() } + " Group" }
                infoRow(name, description) {
                    activeCommunity = item
                    activeCommunityType = if (isPages) "page" else "group"
                    open(if (isPages) "Page feed" else "Group feed")
                }
            }
        }
    }

    private fun communityDetailScreen() {
        val community = activeCommunity
        val type = activeCommunityType
        if (community == null || (type != "page" && type != "group")) {
            heading("Community unavailable", "Return to Pages or Groups and select a community.")
            return
        }
        val isPage = type == "page"
        val name = community.optString("name", if (isPage) "Page" else "Group")
        val id = community.optString("id")
        val key = type + ":" + id
        heading(name, community.optString("description").ifBlank { if (isPage) "PeopleHub Page feed" else "PeopleHub Group feed" })
        section(actionButton("Write a post as " + name) { open("Create post") }, Color.WHITE, 8)
        section(actionButton("Refresh feed") {
            communityFeedCache.remove(key)
            communityFeedErrors.remove(key)
            render()
        }, Color.WHITE, 1)
        when {
            communityFeedLoading.contains(key) -> section(label("Loading " + name + " posts…", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
            communityFeedErrors.containsKey(key) -> {
                section(label(communityFeedErrors[key] ?: "Could not load this feed.", 14, muted).apply { setPadding(dp(16), dp(16), dp(16), dp(8)) }, Color.WHITE, 8)
                section(actionButton("Try again") { communityFeedCache.remove(key); communityFeedErrors.remove(key); render() }, Color.WHITE, 1)
            }
            communityFeedCache[key] == null -> {
                section(label("Loading community posts…", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
                communityFeedLoading.add(key)
                Thread {
                    try {
                        val posts = FeedRepository.readDestinationFeed(type, id)
                        runOnUiThread {
                            communityFeedCache[key] = posts
                            communityFeedLoading.remove(key)
                            if (selected == (if (isPage) "Page feed" else "Group feed")) render()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            communityFeedErrors[key] = error.message ?: "Could not load this community feed."
                            communityFeedLoading.remove(key)
                            if (selected == (if (isPage) "Page feed" else "Group feed")) render()
                        }
                    }
                }.start()
            }
            communityFeedCache[key].isNullOrEmpty() -> section(label("No posts yet. Be the first to publish as " + name + ".", 14, muted).apply { setPadding(dp(16), dp(22), dp(16), dp(22)) }, Color.WHITE, 8)
            else -> communityFeedCache[key]?.forEach { postCard(it) }
        }
    }
    private fun createCommunityScreen(title: String) {
        val isPage = title == "Create page"
        val kind = if (isPage) "Page" else "Group"
        heading("Create a $kind", "Set up a $kind for your PeopleHub community.")
        val name = EditText(this).apply {
            hint = "$kind name"
            setSingleLine(true)
            maxLines = 1
        }
        val description = EditText(this).apply {
            hint = "Description (optional)"
            minLines = 3
            gravity = Gravity.TOP
        }
        section(name, Color.WHITE, 8)
        section(description, Color.WHITE, 1)
        var privacy = "public"
        if (!isPage) {
            lateinit var privacyButton: View
            privacyButton = actionButton("Group privacy: Public") {
                privacy = if (privacy == "public") "private" else "public"
                (privacyButton as? Button)?.text = "Group privacy: " + privacy.replaceFirstChar { it.uppercase() }
            }
            section(privacyButton, Color.WHITE, 1)
        }
        section(actionButton("Create $kind") {
            val enteredName = name.text.toString().trim()
            if (enteredName.isBlank()) {
                Toast.makeText(this, "Enter a $kind name.", Toast.LENGTH_SHORT).show()
            } else {
                Thread {
                    try {
                        if (isPage) CommunityRepository.createPage(enteredName, description.text.toString().trim())
                        else CommunityRepository.createGroup(enteredName, description.text.toString().trim(), privacy)
                        runOnUiThread {
                            val destination = if (isPage) "Pages" else "Groups"
                            communityCache.remove(destination)
                            communityErrors.remove(destination)
                            selected = destination
                            render()
                            Toast.makeText(this, "$kind created.", Toast.LENGTH_SHORT).show()
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, error.message ?: "Could not create this $kind.", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }, Color.WHITE, 1)
    }

    private fun messengerScreen() {
        heading("Messenger", "Private conversations with your accepted PeopleHub friends.")
        val search = EditText(this).apply { hint = "Find a friend by name or username"; setSingleLine(true) }
        section(search, Color.WHITE, 8)
        section(actionButton("Find friends to message") {
            val query = search.text.toString().trim()
            if (query.length < 2) Toast.makeText(this, "Enter at least two characters.", Toast.LENGTH_SHORT).show()
            else Thread {
                try {
                    val people = FriendRepository.search(query)
                    runOnUiThread {
                        section(label("People", 18, ink, true).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }, Color.WHITE, 1)
                        if (people.isEmpty()) section(label("No matching members.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                        people.forEach { person ->
                            val isFriend = person.optString("friendship_status") == "accepted"
                            friendRow(person, if (isFriend) "Message" else "Add friend first") {
                                if (!isFriend) Toast.makeText(this, "Messaging is available after the friend request is accepted.", Toast.LENGTH_LONG).show()
                                else Thread {
                                    try {
                                        val conversation = MessagingRepository.createConversation(person.optString("id"))
                                        runOnUiThread {
                                            activeConversationId = conversation.optString("id")
                                            open("Chat: " + person.optString("display_name", "PeopleHub member"))
                                        }
                                    } catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Could not start chat.", Toast.LENGTH_LONG).show() } }
                                }.start()
                            }
                        }
                    }
                } catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Member search failed.", Toast.LENGTH_LONG).show() } }
            }.start()
        }, Color.WHITE, 1)
        section(label("Your chats", 18, ink, true).apply { setPadding(dp(16), dp(12), dp(16), dp(8)) }, Color.WHITE, 1)
        Thread {
            try {
                val conversations = MessagingRepository.conversations()
                runOnUiThread {
                    if (conversations.isEmpty()) section(label("No conversations yet. Search for a friend above to start one.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    conversations.forEach { conversation ->
                        val person = conversation.optJSONObject("other_profile")
                        val name = person?.optString("display_name")?.takeIf { it.isNotBlank() } ?: "PeopleHub member"
                        val last = conversation.optJSONObject("last_message")?.optString("body") ?: "Start a conversation"
                        infoRow(name, last) {
                            activeConversationId = conversation.optString("id")
                            open("Chat: " + name)
                        }
                    }
                }
            } catch (e: Exception) { runOnUiThread { section(label(e.message ?: "Could not load conversations.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8) } }
        }.start()
    }

    private fun chatScreen(title: String) {
        heading(title.removePrefix("Chat: "), "Direct messages")
        val conversationId = activeConversationId
        if (conversationId.isNullOrBlank()) {
            section(label("This chat has no conversation ID. Open it from Messenger.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
            section(actionButton("Back to Messenger") { open("Messenger") }, Color.WHITE, 1)
            return
        }
        section(label("Loading messages…", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
        val composer = EditText(this).apply { hint = "Write a message"; minLines = 2; gravity = Gravity.TOP }
        Thread {
            try {
                val ownId = ProfileRepository.ensureCurrentProfile().optString("id")
                val messages = MessagingRepository.messages(conversationId)
                runOnUiThread {
                    page.removeAllViews()
                    heading(title.removePrefix("Chat: "), "Direct messages")
                    messages.forEach { message ->
                        val isMine = message.optString("sender_id") == ownId
                        val bubble = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)); setBackgroundColor(if (isMine) pale else Color.WHITE) }
                        bubble.addView(label(if (isMine) "You" else title.removePrefix("Chat: "), 12, teal, true))
                        bubble.addView(label(message.optString("body"), 15, ink).apply { setPadding(0, dp(4), 0, 0) })
                        bubble.addView(label(message.optString("created_at").replace("T", " ").take(16), 11, muted).apply { setPadding(0, dp(4), 0, 0) })
                        section(bubble, Color.WHITE, 6)
                    }
                    if (messages.isEmpty()) section(label("No messages yet. Say hello.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 8)
                    section(composer, Color.WHITE, 8)
                    section(actionButton("Send message") {
                        val body = composer.text.toString().trim()
                        if (body.isEmpty()) Toast.makeText(this, "Write a message first.", Toast.LENGTH_SHORT).show()
                        else Thread {
                            try { MessagingRepository.send(conversationId, body); runOnUiThread { Toast.makeText(this, "Message sent.", Toast.LENGTH_SHORT).show(); chatScreen(title) } }
                            catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Could not send message.", Toast.LENGTH_LONG).show() } }
                        }.start()
                    }, Color.WHITE, 1)
                    section(actionButton("Refresh messages") { chatScreen(title) }, Color.WHITE, 1)
                }
            } catch (e: Exception) { runOnUiThread { Toast.makeText(this, e.message ?: "Could not load messages.", Toast.LENGTH_LONG).show() } }
        }.start()
    }

    private fun startNotificationsRealtime() {
        if (notificationsRealtimeStarted || !FirebaseAuthSession.hasSession(this)) return
        notificationsRealtimeStarted = true
        Thread {
            val profileResult = runCatching { ProfileRepository.ensureCurrentProfile().getString("id") }
            runOnUiThread {
                val profileId = profileResult.getOrNull()
                if (profileId.isNullOrBlank() || isFinishing || isDestroyed) {
                    notificationsRealtimeStarted = false
                    return@runOnUiThread
                }
                NotificationsRealtime.start(profileId, realtimeScope) {
                    runOnUiThread {
                        refreshUnreadNotificationsCount()
                        if (selected == "Notifications") loadNotifications()
                    }
                }
            }
        }.start()
    }

    override fun onDestroy() {
        realtimeScope.cancel()
        super.onDestroy()
    }

    private fun refreshUnreadNotificationsCount() {
        if (!FirebaseAuthSession.hasSession(this)) return
        Thread {
            val countResult = runCatching {
                val items = NotificationsRepository.loadLatest(100)
                var count = 0
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (item.isNull("read_at") || item.optString("read_at").isBlank()) count++
                }
                count
            }
            runOnUiThread {
                if (countResult.isSuccess) {
                    unreadNotificationsCount = countResult.getOrNull() ?: 0
                    notificationsMenuLabel?.text = if (unreadNotificationsCount > 0) {
                        "Notifications · $unreadNotificationsCount unread"
                    } else "Notifications"
                }
            }
        }.start()
    }

    private fun notificationsScreen() {
        heading("Notifications", "Updates about your activity and community.")
        val tools = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        tools.addView(label("Your notifications", 16, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
        tools.addView(smallButton("Mark all read").apply {
            setOnClickListener {
                isEnabled = false
                Thread {
                    val outcome = runCatching { NotificationsRepository.markAllRead() }
                    runOnUiThread {
                        isEnabled = true
                        if (outcome.isSuccess) {
                            refreshUnreadNotificationsCount()
                            loadNotifications()
                        } else showNotificationError(outcome.exceptionOrNull()?.message)
                    }
                }.start()
            }
        })
        section(tools, Color.WHITE, 8)
        section(label("Loading notifications…", 15, muted).apply {
            setPadding(dp(16), dp(22), dp(16), dp(22))
        }, Color.WHITE)
        loadNotifications()
    }

    private fun loadNotifications() {
        Thread {
            val result = runCatching { NotificationsRepository.loadLatest() }
            runOnUiThread {
                if (selected != "Notifications") return@runOnUiThread
                page.removeAllViews()
                heading("Notifications", "Updates about your activity and community.")
                if (result.isFailure) {
                    showNotificationError(result.exceptionOrNull()?.message)
                    return@runOnUiThread
                }
                val items = result.getOrNull() ?: JSONArray()
                val tools = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    setBackgroundColor(Color.WHITE)
                }
                tools.addView(label("Your notifications · ${items.length()}", 16, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
                tools.addView(smallButton("Mark all read").apply {
                    setOnClickListener {
                        Thread {
                            val outcome = runCatching { NotificationsRepository.markAllRead() }
                            runOnUiThread {
                                if (outcome.isSuccess) {
                                    refreshUnreadNotificationsCount()
                                    loadNotifications()
                                } else showNotificationError(outcome.exceptionOrNull()?.message)
                            }
                        }.start()
                    }
                })
                section(tools, Color.WHITE, 8)
                if (items.length() == 0) {
                    section(label("You're all caught up. New activity will appear here.", 15, muted).apply {
                        setPadding(dp(16), dp(24), dp(16), dp(24))
                    }, Color.WHITE)
                    return@runOnUiThread
                }
                for (index in 0 until items.length()) {
                    val item = items.optJSONObject(index) ?: continue
                    notificationRow(item)
                }
            }
        }.start()
    }

    private fun showNotificationError(message: String?) {
        section(label(message ?: "Could not load notifications. Please try again.", 14, muted).apply {
            setPadding(dp(16), dp(20), dp(16), dp(20))
        }, Color.WHITE, 8)
        val retry = smallButton("Retry")
        retry.setOnClickListener { loadNotifications() }
        section(retry, Color.WHITE)
    }

    private fun notificationRow(item: JSONObject) {
        val unread = item.isNull("read_at") || item.optString("read_at").isBlank()
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            setBackgroundColor(if (unread) softBlue else Color.WHITE)
            isClickable = true
            isFocusable = true
            background = rounded(if (unread) softBlue else Color.WHITE, 0)
            setOnClickListener {
                val id = item.optString("id")
                Thread {
                    val result = runCatching { if (unread) NotificationsRepository.markRead(id) }
                    runOnUiThread {
                        if (result.isFailure) showNotificationError(result.exceptionOrNull()?.message)
                        else {
                            refreshUnreadNotificationsCount()
                            loadNotifications()
                        }
                    }
                }.start()
            }
        }
        row.addView(circle(42), LinearLayout.LayoutParams(dp(42), dp(42)))
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        val title = item.optString("title").ifBlank { item.optString("notification_type").replace('_', ' ').replaceFirstChar { it.uppercase() } }
        content.addView(label(title, 15, ink, true))
        val body = item.optString("body")
        if (body.isNotBlank()) content.addView(label(body, 13, muted).apply { setPadding(0, dp(4), 0, 0) })
        val date = item.optString("created_at")
        if (date.isNotBlank()) content.addView(label(date.take(16).replace('T', ' '), 11, muted).apply { setPadding(0, dp(5), 0, 0) })
        row.addView(content, LinearLayout.LayoutParams(0, -2, 1f))
        if (unread) row.addView(View(this).apply { background = rounded(teal, 5) }, LinearLayout.LayoutParams(dp(9), dp(9)))
        section(row, Color.WHITE, 1)
    }

    private fun simpleScreen(title: String) {
        heading(title, "Open and navigate PeopleHub features.")
        when {
            title == "Search" -> {
                val field = EditText(this).apply { hint = "Search people, posts and channels"; setSingleLine(true) }
                section(field, Color.WHITE, 8)
                section(actionButton("Search") {
                    val q = field.text.toString().trim()
                    if (q.isEmpty()) Toast.makeText(this, "Enter a search term.", Toast.LENGTH_SHORT).show()
                    else open("Search results: " + q)
                }, Color.WHITE, 1)
                infoRow("Friends", "Find and connect with people") { open("Friends") }
                infoRow("Channels", "Discover videos and channels") { open("Channel") }
                infoRow("Groups", "Explore communities") { open("Groups") }
            }
            title == "Messenger" -> messengerScreen()
            title.startsWith("Chat: ") -> chatScreen(title)
            title == "Create post" || title == "Create story" -> {
                val field = EditText(this).apply {
                    hint = if (title == "Create post") "What's on your mind?" else "Add text to your story"
                    minLines = 4
                    gravity = Gravity.TOP
                }
                section(field, Color.WHITE, 8)
                if (title == "Create post") {
                    var visibility = "friends"
                    lateinit var audienceButton: View
                    audienceButton = actionButton("Audience: Friends") {
                        visibility = if (visibility == "friends") "public" else "friends"
                        (audienceButton as? Button)?.text = "Audience: " + visibility.replaceFirstChar { c -> c.uppercase() }
                    }
                    section(audienceButton, Color.WHITE, 1)
                    section(actionButton("Add photos (up to 4)") {
                        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE); type = "image/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        }
                        startActivityForResult(pick, 7202)
                    }, Color.WHITE, 1)
                    if (draftPostImages.isNotEmpty()) {
                        section(label("${draftPostImages.size} photo(s) selected", 13, teal, true).apply { setPadding(dp(16), dp(10), dp(16), dp(10)) }, Color.WHITE, 1)
                        section(actionButton("Clear selected photos") { draftPostImages.clear(); render() }, Color.WHITE, 1)
                    }
                    val destinationType = activeCommunityType ?: "profile"
                    val destinationId = activeCommunity?.optString("id")?.takeIf { destinationType != "profile" }
                    if (destinationId != null) {
                        section(label("Publishing as " + (activeCommunity?.optString("name") ?: "community"), 13, teal, true).apply {
                            setPadding(dp(16), dp(8), dp(16), dp(8))
                        }, Color.WHITE, 1)
                    }
                    section(actionButton("Publish post") {
                        val body = field.text.toString().trim()
                        val selectedPhotos = draftPostImages.toList()
                        if (body.isEmpty() && selectedPhotos.isEmpty()) {
                            Toast.makeText(this, "Write something or add at least one photo.", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this, "Publishing your post…", Toast.LENGTH_SHORT).show()
                            Thread {
                                val uploadedPaths = mutableListOf<String>()
                                try {
                                    selectedPhotos.forEach { uri -> uploadedPaths.add(PostMediaRepository.upload(this@MainActivity, uri)) }
                                    val created = FeedRepository.createPost(body, visibility, destinationType, destinationId, uploadedPaths)
                                    runOnUiThread {
                                        draftPostImages.clear()
                                        if (destinationType == "profile") {
                                            feedPosts = listOf(created) + feedPosts.filterNot { it.optString("id") == created.optString("id") }
                                            feedLoaded = true; feedError = null; selected = "Feed"
                                        } else {
                                            val key = destinationType + ":" + destinationId
                                            communityFeedCache[key] = listOf(created) + (communityFeedCache[key] ?: emptyList())
                                            selected = if (destinationType == "page") "Page feed" else "Group feed"
                                        }
                                        render()
                                        Toast.makeText(this, "Your post was published.", Toast.LENGTH_SHORT).show()
                                    }
                                } catch (error: Exception) {
                                    if (uploadedPaths.isNotEmpty()) runCatching { ProfileRepository.gateway("media_upload_discard", JSONObject().put("media_paths", JSONArray(uploadedPaths))) }
                                    runOnUiThread { Toast.makeText(this, error.message ?: "Could not publish your post.", Toast.LENGTH_LONG).show() }
                                }
                            }.start()
                        }
                    }, Color.WHITE, 1)
                } else {
                    var storyVisibility = "friends"
                    lateinit var storyAudience: View
                    storyAudience = actionButton("Audience: Friends") {
                        storyVisibility = if (storyVisibility == "friends") "public" else "friends"
                        (storyAudience as? Button)?.text = "Audience: " + storyVisibility.replaceFirstChar { it.uppercase() }
                    }
                    section(storyAudience, Color.WHITE, 1)
                    section(label("Text Stories are visible to your selected audience and expire after 24 hours.", 12, muted).apply {
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                    }, Color.WHITE, 1)
                    section(actionButton("Share story") {
                        val body = field.text.toString().trim()
                        if (body.isEmpty()) Toast.makeText(this, "Add text to your Story first.", Toast.LENGTH_SHORT).show()
                        else Thread {
                            try {
                                StoryRepository.publish(body, storyVisibility)
                                val refreshed = StoryRepository.activeStories()
                                runOnUiThread {
                                    storiesCache = refreshed
                                    storiesError = null
                                    storiesLoading = false
                                    selected = "Feed"
                                    render()
                                    Toast.makeText(this, "Story shared. It expires in 24 hours.", Toast.LENGTH_LONG).show()
                                }
                            } catch (error: Exception) {
                                runOnUiThread { Toast.makeText(this, error.message ?: "Could not share Story.", Toast.LENGTH_LONG).show() }
                            }
                        }.start()
                    }, Color.WHITE, 1)
                }
            }
            title == "Comments" -> {
                val post = activePost
                if (post == null) {
                    section(label("Choose a post before opening comments.", 14, muted).apply { setPadding(dp(16), dp(20), dp(16), dp(20)) }, Color.WHITE, 8)
                } else {
                    section(label(post.optString("body"), 15, ink).apply { setPadding(dp(16), dp(14), dp(16), dp(14)) }, Color.WHITE, 8)
                    when {
                        commentsLoading -> section(label("Loading comments…", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 1)
                        commentsError != null -> section(label(commentsError ?: "Could not load comments.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 1)
                        activeComments.isEmpty() -> section(label("No comments yet. Start the conversation.", 14, muted).apply { setPadding(dp(16), dp(18), dp(16), dp(18)) }, Color.WHITE, 1)
                        else -> activeComments.forEach { comment ->
                            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Color.WHITE) }
                            val commentAuthor = comment.optJSONObject("author")
                            val commentAuthorId = comment.optString("author_id")
                            val commentName = commentAuthor?.optString("display_name")?.takeIf { it.isNotBlank() }
                                ?: commentAuthor?.optString("username")?.takeIf { it.isNotBlank() }
                                ?: if (commentAuthorId == signedProfile.optString("id")) signedProfile.optString("display_name").ifBlank { "You" } else "Member"
                            row.addView(label(commentName, 13, ink, true))
                            commentAuthor?.optString("username")?.takeIf { it.isNotBlank() }?.let {
                                row.addView(label("@$it", 11, muted).apply { setPadding(0, dp(2), 0, 0) })
                            }
                            row.addView(label(comment.optString("body"), 14, ink).apply { setPadding(0, dp(5), 0, 0) })
                            row.addView(label(comment.optString("created_at").replace("T", " ").take(16), 11, muted).apply { setPadding(0, dp(4), 0, 0) })
                            section(row, Color.WHITE, 1)
                        }
                    }
                    val field = EditText(this).apply { hint = "Write a comment"; minLines = 2; gravity = Gravity.TOP }
                    section(field, Color.WHITE, 8)
                    section(actionButton("Post comment") {
                        val body = field.text.toString().trim()
                        if (body.isEmpty()) {
                            Toast.makeText(this, "Write a comment first.", Toast.LENGTH_SHORT).show()
                        } else {
                            Thread {
                                try {
                                    FeedRepository.createComment(post.optString("id"), body)
                                    val result = FeedRepository.readComments(post.optString("id"))
                                    runOnUiThread { activeComments = result; commentsError = null; commentsLoading = false; render(); Toast.makeText(this, "Comment published.", Toast.LENGTH_SHORT).show() }
                                } catch (error: Exception) {
                                    runOnUiThread { Toast.makeText(this, error.message ?: "Could not publish comment.", Toast.LENGTH_LONG).show() }
                                }
                            }.start()
                        }
                    }, Color.WHITE, 1)
                    section(actionButton("Refresh comments") { commentsLoading = true; render(); loadComments(post) }, Color.WHITE, 1)
                }
            }
            title == "Pages" || title == "Groups" -> communityScreen(title)
            title == "Create page" || title == "Create group" -> createCommunityScreen(title)
            title == "Notifications" -> notificationsScreen()
            title == "Edit profile" -> {
                val nameField = EditText(this).apply { hint = "Display name"; setText(signedProfile.optString("display_name")); setSingleLine(true) }
                val usernameField = EditText(this).apply { hint = "Username"; setText(signedProfile.optString("username")); setSingleLine(true) }
                val bioField = EditText(this).apply { hint = "Bio (160 characters max)"; setText(signedProfile.optString("bio")); minLines = 3; gravity = Gravity.TOP }
                section(nameField, Color.WHITE, 8)
                section(usernameField, Color.WHITE, 8)
                section(bioField, Color.WHITE, 8)
                section(actionButton("Save profile") {
                    val name = nameField.text.toString().trim()
                    val username = usernameField.text.toString().trim()
                    val bio = bioField.text.toString().trim()
                    if (name.isEmpty() || username.isEmpty() || name.length > 80 || username.length > 30 || bio.length > 160) {
                        Toast.makeText(this, "Check display name, username (30 max), and bio (160 max).", Toast.LENGTH_LONG).show()
                    } else {
                        Thread {
                            try {
                                val updated = ProfileRepository.gateway("profile_update", JSONObject()
                                    .put("display_name", name).put("username", username).put("bio", bio))
                                    .optJSONObject("profile") ?: throw IllegalStateException("PeopleHub did not return your updated profile.")
                                runOnUiThread {
                                    signedProfile = updated
                                    selected = "Profile"
                                    render()
                                    Toast.makeText(this, "Profile updated.", Toast.LENGTH_SHORT).show()
                                }
                            } catch (error: Exception) {
                                runOnUiThread { Toast.makeText(this, error.message ?: "Could not update profile.", Toast.LENGTH_LONG).show() }
                            }
                        }.start()
                    }
                }, Color.WHITE, 1)
            }
            title == "Settings" -> {
                infoRow("Profile", "Edit your profile information") { open("Profile") }
                infoRow("Security and privacy", "Review account security") { open("Security and privacy") }
                infoRow("Notifications", "Notification preferences") { open("Notification settings") }
                infoRow("About PeopleHub", "Application information") { open("About PeopleHub") }
            }
            title == "Security and privacy" -> {
                infoRow("Password and sign-in", "Firebase protects your account sign-in") {
                    Toast.makeText(this, "Use Forgot password from the sign-in screen.", Toast.LENGTH_LONG).show()
                }
                infoRow("Privacy controls", "Profile visibility and data controls") {
                    Toast.makeText(this, "Privacy controls need the account settings service.", Toast.LENGTH_LONG).show()
                }
                infoRow("Log out", "Sign out of this device") { open("Log out") }
            }
            title == "Log out" -> section(actionButton("Confirm log out") {
                Thread {
                    FirebaseAuthSession.signOut(this)
                    runOnUiThread {
                        startActivity(Intent(this, AuthActivity::class.java))
                        finish()
                    }
                }.start()
            }, Color.WHITE, 8)
            title == "Search results: " + title.removePrefix("Search results: ") -> {
                section(label("Search results will appear when the search service is connected.", 15, muted), Color.WHITE, 8)
            }
            else -> {
                section(label(title + " is a working navigation destination. Live content requires its connected data service.", 15, muted).apply {
                    setPadding(dp(18), dp(20), dp(18), dp(20))
                }, Color.WHITE, 8)
                section(actionButton("Back to Feed") { open("Feed") }, Color.WHITE, 1)
            }
        }
    }

        private fun vectorIcon(name: String, tint: Int): View = object : View(this) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = tint
            style = Paint.Style.STROKE
            strokeWidth = 1.9f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val scale = minOf(width, height) / 24f
            canvas.save()
            canvas.translate((width - 24f * scale) / 2f, (height - 24f * scale) / 2f)
            canvas.scale(scale, scale)
            val path = Path()
            when (name) {
                "Feed" -> {
                    path.moveTo(3f, 10.5f); path.lineTo(12f, 3f); path.lineTo(21f, 10.5f)
                    path.moveTo(5.5f, 9.5f); path.lineTo(5.5f, 20f); path.lineTo(10f, 20f)
                    path.lineTo(10f, 14f); path.lineTo(14f, 14f); path.lineTo(14f, 20f)
                    path.lineTo(18.5f, 20f); path.lineTo(18.5f, 9.5f)
                    canvas.drawPath(path, paint)
                }
                "Friends" -> {
                    canvas.drawCircle(9f, 8f, 3f, paint)
                    canvas.drawCircle(17f, 9f, 2.4f, paint)
                    path.moveTo(3f, 20f); path.cubicTo(3f, 15f, 6f, 13f, 9f, 13f)
                    path.cubicTo(12f, 13f, 15f, 15f, 15f, 20f)
                    path.moveTo(14f, 14f); path.cubicTo(18f, 13.5f, 21f, 16f, 21f, 20f)
                    canvas.drawPath(path, paint)
                }
                "Channel" -> {
                    canvas.drawRoundRect(2.5f, 4.5f, 21.5f, 19.5f, 3f, 3f, paint)
                    path.moveTo(10f, 8.5f); path.lineTo(16f, 12f); path.lineTo(10f, 15.5f); path.close()
                    canvas.drawPath(path, paint)
                }
                "Menu" -> {
                    path.moveTo(3f, 6f); path.lineTo(21f, 6f)
                    path.moveTo(3f, 12f); path.lineTo(21f, 12f)
                    path.moveTo(3f, 18f); path.lineTo(21f, 18f)
                    canvas.drawPath(path, paint)
                }
                else -> {
                    canvas.drawCircle(12f, 8f, 3.5f, paint)
                    path.moveTo(4f, 21f); path.cubicTo(4f, 16f, 7f, 14f, 12f, 14f)
                    path.cubicTo(17f, 14f, 20f, 16f, 20f, 21f)
                    canvas.drawPath(path, paint)
                }
            }
            canvas.restore()
        }
    }

    private fun buildNav() {
        nav.removeAllViews()
        // Preserve the established five destinations and their order.
        // This is a visual refinement only; routing and screen IDs stay unchanged.
        listOf("Feed", "Friends", "Channel", "Profile", "Menu").forEach { tab ->
            val active = selected == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                isSelected = active
                contentDescription = tab
                background = rounded(if (active) softBlue else Color.WHITE, 12)
                setOnClickListener { open(tab) }
                setPadding(dp(2), dp(5), dp(2), dp(4))
            }
            item.addView(vectorIcon(tab, if (active) teal else muted), LinearLayout.LayoutParams(dp(25), dp(25)).apply {
                gravity = Gravity.CENTER
            })
            item.addView(label(tab, 11, if (active) teal else muted, active).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                letterSpacing = 0f
                maxLines = 1
            }, LinearLayout.LayoutParams(-1, dp(17)))
            nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f).apply {
                setMargins(dp(3), dp(2), dp(3), dp(2))
            })
        }
    }

    private fun section(view: View, color: Int, gap: Int = 0) {
        if (gap > 0) page.addView(View(this).apply { setBackgroundColor(canvas) }, LinearLayout.LayoutParams(-1, dp(gap)))
        // Shared card treatment improves every screen without changing its content or behavior.
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(color, 14)
            clipToOutline = true
            elevation = dp(1).toFloat()
        }
        wrap.addView(view)
        page.addView(wrap, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(2)
        })
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        includeFontPadding = false
        typeface = if (bold) Typeface.create("sans-serif-medium", Typeface.NORMAL)
            else Typeface.create("sans-serif", Typeface.NORMAL)
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun circle(size: Int): View = View(this).apply { background = rounded(pale, size / 2) }
    private fun rounded(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }
    private fun smallButton(text: String) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 14f
        minHeight = dp(44)
        minWidth = dp(48)
        setTextColor(teal)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
        background = rounded(softBlue, 10)
        setPadding(dp(14), 0, dp(14), 0)
        stateListAnimator = null
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
