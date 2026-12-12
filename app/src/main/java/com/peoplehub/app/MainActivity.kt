package com.peoplehub.app

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private val blue = Color.rgb(24, 119, 242)
    private val ink = Color.rgb(28, 34, 46)
    private lateinit var content: LinearLayout
    private lateinit var navigation: LinearLayout
    private var selectedTab = "Feed"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.WHITE
        window.navigationBarColor = Color.WHITE
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(244, 246, 249))
        }
        root.addView(header(), LinearLayout.LayoutParams(-1, dp(58)))
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(12))
        }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(messengerEntry(), LinearLayout.LayoutParams(-1, dp(58)))
        navigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            elevation = dp(8).toFloat()
        }
        root.addView(navigation, LinearLayout.LayoutParams(-1, dp(62)))
        setContentView(root)
        showTab("Feed")
        buildNavigation()
    }

    private fun header(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(12), 0)
        setBackgroundColor(Color.WHITE)
        val brand = TextView(this@MainActivity).apply {
            text = "PeopleHub"
            textSize = 25f
            setTextColor(blue)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        addView(Button(this@MainActivity).apply {
            text = "Menu"
            isAllCaps = false
            setOnClickListener { showTab("Menu") }
        })
    }

    private fun messengerEntry(): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(6), dp(16), dp(6))
        setBackgroundColor(Color.rgb(244, 246, 249))
        addView(Button(this@MainActivity).apply {
            text = "✉  Messenger · Open chats"
            isAllCaps = false
            setTextColor(blue)
            setOnClickListener { showTab("Messenger") }
        }, LinearLayout.LayoutParams(-1, -1))
    }

    private fun buildNavigation() {
        navigation.removeAllViews()
        listOf("Feed", "Friends", "Channel", "Profile").forEach { tab ->
            val item = TextView(this).apply {
                text = tab
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(2), 0, dp(2), 0)
                setOnClickListener { showTab(tab); buildNavigation() }
            }
            navigation.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
        buildNavigationSelection()
    }

    private fun showTab(tab: String) {
        selectedTab = tab
        content.removeAllViews()
        val title = TextView(this).apply {
            text = tab
            textSize = 24f
            setTextColor(ink)
            setTypeface(null, android.graphics.Typeface.BOLD)
        }
        content.addView(title)
        val description = when (tab) {
            "Feed" -> "Your latest posts and updates will appear here."
            "Friends" -> "Find people and manage your connections."
            "Channel" -> "Discover and follow channels."
            "Profile" -> "Your profile and personal posts."
            "Menu" -> "Settings, privacy, messages, pages, groups, notifications and account options."
            "Messenger" -> "Your conversations will appear here."
            else -> "Welcome to PeopleHub."
        }
        content.addView(TextView(this).apply {
            text = description
            textSize = 15f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(10), 0, 0)
        })
        if (tab == "Menu") {
            listOf("Settings & privacy", "Pages", "Groups", "Notifications", "Messages", "Log out").forEach { label ->
                content.addView(Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener {
                        if (label == "Messages") showTab("Messenger")
                    }
                })
            }
        }
        buildNavigationSelection()
    }

    private fun buildNavigationSelection() {
        if (!::navigation.isInitialized) return
        for (i in 0 until navigation.childCount) {
            val view = navigation.getChildAt(i) as? TextView ?: continue
            val active = view.text.toString() == selectedTab
            view.setTextColor(if (active) blue else Color.DKGRAY)
            view.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
