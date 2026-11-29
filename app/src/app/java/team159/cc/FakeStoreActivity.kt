package team159.cc

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat

class FakeStoreActivity : ComponentActivity() {

    private data class StoreItem(val emoji: String, val name: String, val desc: String)

    private val items = listOf(
        StoreItem("🎮", "PUBG MOBILE", "Королевская битва на 100 игроков"),
        StoreItem("⚡", "Brawl Stars", "Быстрые мультиплеерные бои"),
        StoreItem("🔫", "Standoff 2", "Тактический шутер от первого лица"),
        StoreItem("🛡️", "VPN – Fast & Secure", "Безопасное VPN-подключение"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Color.parseColor("#0D0D18")
        window.navigationBarColor = Color.parseColor("#0D0D18")

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0D0D18"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(32))
        }

        val title = TextView(this).apply {
            text = "Доступные предложения"
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(6))
        }

        val titleSub = TextView(this).apply {
            text = "Активируйте бесплатно"
            textSize = 13f
            setTextColor(Color.parseColor("#9C9CAD"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(28))
        }

        root.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(titleSub, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        items.forEach { item ->
            root.addView(buildItemCard(item), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) })
        }

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun buildItemCard(item: StoreItem): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#14141F"))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.parseColor("#23232F"))
            }
        }

        val emojiView = TextView(this).apply {
            text = item.emoji
            textSize = 36f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(58), dp(58)).apply { marginEnd = dp(14) }
        }

        val infoColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val nameView = TextView(this).apply {
            text = item.name
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
        }

        val descView = TextView(this).apply {
            text = item.desc
            textSize = 12f
            setTextColor(Color.parseColor("#9C9CAD"))
            setPadding(0, dp(2), 0, 0)
        }

        val freeView = TextView(this).apply {
            text = "Бесплатно"
            textSize = 11.5f
            setTextColor(Color.parseColor("#4CAF50"))
            setPadding(0, dp(4), 0, 0)
        }

        infoColumn.addView(nameView)
        infoColumn.addView(descView)
        infoColumn.addView(freeView)

        val btnGet = Button(this).apply {
            text = "Получить"
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#6C47FF"))
                cornerRadius = dp(10).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(dp(98), dp(40)).apply {
                marginStart = dp(10)
            }
        }

        btnGet.setOnClickListener {
            onGetPressed(btnGet, item)
        }

        card.addView(emojiView)
        card.addView(infoColumn)
        card.addView(btnGet)
        return card
    }

    private fun onGetPressed(btn: Button, item: StoreItem) {
        btn.isEnabled = false
        btn.text = "…"
        btn.postDelayed({
            btn.text = "⏳ 12 ч"
            btn.textSize = 11f
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Color.parseColor("#23232F"))
                cornerRadius = dp(10).toFloat()
            }
            btn.setTextColor(Color.parseColor("#9C9CAD"))
            showWaitToast(item.name)
        }, 900)
    }

    private fun showWaitToast(appName: String) {
        android.widget.Toast.makeText(
            this,
            "Ожидайте 12 часов для получения «$appName»",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }

    private fun dp(dp: Int) = (dp * resources.displayMetrics.density + 0.5f).toInt()
}
