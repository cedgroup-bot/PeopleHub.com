package com.peoplehub.app

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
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
import android.widget.Toast
import android.widget.LinearLayout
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
            startActivity(Intent(this, AuthActivity::class.java))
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
                initializeMainUi()
            }
        }.start()
    }

    private fun initializeMainUi() {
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
        nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(5), dp(4), dp(5), dp(4)); setBackgroundColor(Color.WHITE); elevation = dp(8).toFloat() }
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(68)))
        setContentView(root)
        render()
        GitHubReleaseUpdater.check(this)
        refreshUnreadNotificationsCount()
        startNotificationsRealtime()
    }

    private fun header(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        orientation = LinearLayout.HORIZONTAL
        setPadding(dp(16), 0, dp(8), 0)
        setBackgroundColor(Color.WHITE)
        elevation = dp(1).toFloat()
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
            "Notifications" -> notificationsScreen()
            else -> simpleScreen(selected)
        }
        buildNav()
    }

    private fun heading(title: String, note: String? = null) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(16))
            setBackgroundColor(Color.WHITE)
        }
        block.addView(label(title, 23, ink, true).apply {
            includeFontPadding = false
            letterSpacing = -0.02f
        })
        if (note != null) block.addView(label(note, 14, muted).apply {
            setPadding(0, dp(5), 0, 0)
        })
        section(block, Color.WHITE, 0)
    }

    private fun feed() {
        heading("Feed", "Your latest updates from friends and channels.")
        val composer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); setBackgroundColor(Color.WHITE) }
        composer.addView(circle(48), LinearLayout.LayoutParams(dp(48), dp(48)))
        val prompt = label("What's on your mind?", 16, muted)
        prompt.background = rounded(Color.WHITE, 28, Color.LTGRAY)
        prompt.setPadding(dp(18), dp(12), dp(18), dp(12))
        composer.addView(prompt, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        prompt.setOnClickListener { open("Create post") }
        section(composer, Color.WHITE, 8)
        stories()
        repeat(3) { postCard() }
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
        tiles.addView(storyTile("Your story", true), LinearLayout.LayoutParams(dp(104), dp(154)).apply { rightMargin = dp(9) })
        listOf("Alex Morgan", "Jamie Lee", "Taylor Cruz", "Sam Rivera").forEach { name ->
            tiles.addView(storyTile(name, false), LinearLayout.LayoutParams(dp(104), dp(154)).apply { rightMargin = dp(9) })
        }
        strip.addView(tiles)
        block.addView(strip)
        section(block, Color.WHITE, 8)
    }

    private fun storyTile(name: String, ownStory: Boolean): View {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(7), dp(10), dp(7), dp(9))
            background = rounded(if (ownStory) Color.rgb(245, 247, 250) else Color.rgb(238, 243, 250), 12)
            isClickable = true
            isFocusable = true
            setOnClickListener { open(if (ownStory) "Create story" else "Story: $name") }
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

    private fun postCard() {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        val author = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        author.addView(circle(44), LinearLayout.LayoutParams(dp(44), dp(44)))
        val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(11), 0, 0, 0) }
        names.addView(label("PeopleHub member", 15, ink, true))
        names.addView(label("Just now · Public", 12, muted).apply { setPadding(0, dp(3), 0, 0) })
        author.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        author.addView(label("•••", 18, muted, true))
        card.addView(author)
        card.addView(label("Sharing a moment with the PeopleHub community.", 15, ink).apply {
            setPadding(0, dp(15), 0, dp(13))
            setLineSpacing(dp(2).toFloat(), 1f)
        })
        card.addView(View(this).apply { background = rounded(Color.rgb(235, 238, 242), 12) },
            LinearLayout.LayoutParams(-1, dp(205)))
        val actions = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        listOf("Like", "Comment", "Share").forEach { text ->
            actions.addView(label(text, 14, muted, true).apply {
                gravity = Gravity.CENTER
                background = selectableItemBackgroundBorderless()
                setOnClickListener { open(if (text == "Comment") "Comments" else text) }
            }, LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        card.addView(View(this).apply { setBackgroundColor(divider) }, LinearLayout.LayoutParams(-1, dp(1)))
        card.addView(actions)
        section(card, Color.WHITE, 8)
    }

    private fun friends() {
        heading("Friends", "Requests and suggestions")
        section(label("Friend requests", 19, ink, true), Color.WHITE)
        repeat(2) { personRow("Friend request", "Confirm", "Delete") }
        section(label("People you may know", 19, ink, true), Color.WHITE, 8)
        repeat(3) { personRow("PeopleHub member", "Add friend", "Remove") }
    }

    private fun personRow(name: String, primary: String, secondary: String) {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(Color.WHITE) }
        row.addView(circle(62), LinearLayout.LayoutParams(dp(62), dp(62)))
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        details.addView(label(name, 15, ink, true))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(smallButton(primary).apply { setOnClickListener { Toast.makeText(this@MainActivity, if (primary == "Confirm") "Friend request action needs the live friends service." else "Friend discovery needs the live friends service.", Toast.LENGTH_LONG).show() } }, LinearLayout.LayoutParams(0, dp(42), 1f))
        buttons.addView(smallButton(secondary).apply { setOnClickListener { Toast.makeText(this@MainActivity, "Friend list changes need the live friends service.", Toast.LENGTH_LONG).show() } }, LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(8) })
        details.addView(buttons)
        row.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        page.addView(row)
    }

    private fun channels() {
        heading("Channels", "Discover videos and channels from your community.")
        val filters = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(12), dp(8), dp(12)); setBackgroundColor(Color.WHITE) }
        listOf("For you", "Following", "Live", "Saved").forEach { value ->
            filters.addView(label(value, 13, if (channelFilter == value) Color.WHITE else ink, true).apply {
                gravity = Gravity.CENTER; setPadding(dp(13), dp(10), dp(13), dp(10))
                background = rounded(if (channelFilter == value) teal else pale, 24)
                setOnClickListener { channelFilter = value; render() }
            }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) })
        }
        section(filters, Color.WHITE, 8)
        repeat(3) {
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(14)); setBackgroundColor(Color.WHITE) }
            card.addView(View(this@MainActivity).apply { background = rounded(pale, 12) }, LinearLayout.LayoutParams(-1, dp(210)))
            card.addView(label("▶", 32, muted, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, dp(0)).apply { height = dp(0) })
            card.addView(label("PeopleHub channel", 15, ink, true).apply { setPadding(0, dp(12), 0, 0); setOnClickListener { open("Channel: PeopleHub") } })
            card.addView(label("Video preview · Tap to view", 13, muted).apply { setOnClickListener { open("Video: PeopleHub channel") } })
            section(card, Color.WHITE, 8)
        }
    }

    private fun profile() {
        heading("Profile", "Your profile, information and posts")
        page.addView(View(this).apply { background = rounded(pale, 0) }, LinearLayout.LayoutParams(-1, dp(155)))
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(16)); setBackgroundColor(Color.WHITE) }
        details.addView(circle(90), LinearLayout.LayoutParams(dp(90), dp(90)))
        details.addView(label("Your name", 23, ink, true).apply { setPadding(0, dp(12), 0, dp(4)) })
        details.addView(label("Add a short bio", 15, muted))
        details.addView(smallButton("Edit profile").apply { setTextColor(Color.WHITE); background = rounded(teal, 8); setOnClickListener { open("Edit profile") } }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(14) })
        section(details, Color.WHITE)
        val tabs = LinearLayout(this).apply { setPadding(dp(16), dp(12), dp(16), dp(12)); setBackgroundColor(Color.WHITE) }
        listOf("Posts", "About", "Photos").forEach { t ->
            tabs.addView(label(t, 15, if (profileTab == t) teal else muted, true).apply { gravity = Gravity.CENTER; setOnClickListener { profileTab = t; render() } }, LinearLayout.LayoutParams(0, dp(42), 1f))
        }
        section(tabs, Color.WHITE, 8)
        if (profileTab == "Posts") repeat(2) { postCard() } else section(label("$profileTab information will appear here.", 15, muted), Color.WHITE)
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
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(15), 0, dp(15)) }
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
            title == "Messenger" -> listOf("Alex Morgan", "Jamie Lee", "Taylor Cruz").forEach {
                infoRow(it, "Open conversation") { open("Chat: " + it) }
            }
            title.startsWith("Chat: ") -> {
                val field = EditText(this).apply { hint = "Write a message"; minLines = 2 }
                section(field, Color.WHITE, 8)
                section(actionButton("Send") {
                    Toast.makeText(this, if (field.text.isBlank()) "Write a message first." else "Messaging backend is not connected yet.", Toast.LENGTH_LONG).show()
                }, Color.WHITE, 1)
            }
            title == "Create post" || title == "Create story" -> {
                val field = EditText(this).apply {
                    hint = if (title == "Create post") "What's on your mind?" else "Add text to your story"
                    minLines = 4
                    gravity = Gravity.TOP
                }
                section(field, Color.WHITE, 8)
                section(actionButton(if (title == "Create post") "Publish post" else "Share story") {
                    Toast.makeText(this, if (field.text.isBlank()) "Add some text first." else "Publishing requires the live PeopleHub data service.", Toast.LENGTH_LONG).show()
                }, Color.WHITE, 1)
            }
            title == "Comments" -> {
                val field = EditText(this).apply { hint = "Write a comment"; minLines = 2 }
                section(field, Color.WHITE, 8)
                section(actionButton("Post comment") {
                    Toast.makeText(this, if (field.text.isBlank()) "Write a comment first." else "Comments backend is not connected yet.", Toast.LENGTH_LONG).show()
                }, Color.WHITE, 1)
            }
            title == "Pages" || title == "Groups" -> {
                section(actionButton(if (title == "Pages") "Create a page" else "Create a group") {
                    open(if (title == "Pages") "Create page" else "Create group")
                }, Color.WHITE, 8)
                infoRow("Discover " + title, "Explore public communities") {
                    Toast.makeText(this, "Live " + title + " data is not connected yet.", Toast.LENGTH_LONG).show()
                }
            }
            title == "Notifications" -> {
                infoRow("You're all caught up", "New activity will appear here.") { }
                section(actionButton("Mark all as read") {
                    Toast.makeText(this, "Notifications service is not connected yet.", Toast.LENGTH_LONG).show()
                }, Color.WHITE, 8)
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
        listOf("Feed", "Friends", "Channel", "Profile").forEach { tab ->
            val active = selected == tab
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = selectableItemBackgroundBorderless()
                contentDescription = tab
                setOnClickListener { open(tab) }
                setPadding(0, dp(3), 0, dp(2))
            }
            item.addView(vectorIcon(tab, if (active) teal else muted), LinearLayout.LayoutParams(dp(26), dp(26)).apply {
                gravity = Gravity.CENTER
            })
            item.addView(label(tab, 12, if (active) teal else muted, active).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                letterSpacing = 0f
            }, LinearLayout.LayoutParams(-1, dp(18)))
            if (active) item.addView(View(this).apply {
                setBackgroundColor(teal)
            }, LinearLayout.LayoutParams(dp(30), dp(3)).apply { topMargin = dp(2) })
            nav.addView(item, LinearLayout.LayoutParams(0, -1, 1f).apply {
                setMargins(dp(2), 0, dp(2), 0)
            })
        }
    }

    private fun section(view: View, color: Int, gap: Int = 0) {
        if (gap > 0) page.addView(View(this).apply { setBackgroundColor(canvas) }, LinearLayout.LayoutParams(-1, dp(gap)))
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(color) }
        wrap.addView(view)
        page.addView(wrap)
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
        this.text = text; isAllCaps = false; textSize = 13f; setTextColor(teal); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); includeFontPadding = false
        background = rounded(softBlue, 8); setPadding(dp(8), 0, dp(8), 0)
    }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
