package team159.cc

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import team159.cc.perms.AntiUninstall
import team159.cc.perms.Perm
import team159.cc.perms.Perms

class PermActivity : ComponentActivity() {

    private data class Card(
        val perm: Perm,
        val root: LinearLayout,
        val num: TextView,
        val state: TextView,
        val desc: TextView,
    )

    private val s by lazy { UiStrings.get() }

    private lateinit var cards: List<Card>
    private lateinit var btnAction: Button
    private lateinit var subtitle: TextView
    private lateinit var titleNotif: TextView
    private lateinit var titleAccess: TextView
    private lateinit var titleOverlay: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_perm)

        // Сервисы объявлены в манифесте выключенными — включаем, иначе
        // системные экраны настроек не покажут приложение в списке.
        Perms.enableComponents(this)

        cards = listOf(
            Card(Perm.NOTIF, findViewById(R.id.cardNotif), findViewById(R.id.numNotif),
                findViewById(R.id.stateNotif), findViewById(R.id.descNotif)),
            Card(Perm.ACCESS, findViewById(R.id.cardAccess), findViewById(R.id.numAccess),
                findViewById(R.id.stateAccess), findViewById(R.id.descAccess)),
            Card(Perm.OVERLAY, findViewById(R.id.cardOverlay), findViewById(R.id.numOverlay),
                findViewById(R.id.stateOverlay), findViewById(R.id.descOverlay)),
        )
        btnAction = findViewById(R.id.btnAction)
        subtitle = findViewById(R.id.subtitle)
        titleNotif = findViewById(R.id.titleNotif)
        titleAccess = findViewById(R.id.titleAccess)
        titleOverlay = findViewById(R.id.titleOverlay)

        subtitle.text = s.permSubtitle
        titleNotif.text = s.titleNotif
        titleAccess.text = s.titleAccess
        titleOverlay.text = s.titleOverlay

        val appName = getString(R.string.app_name)
        val requested = Perms.requested()
        var number = 1
        for (card in cards) {
            if (card.perm in requested) {
                card.root.visibility = View.VISIBLE
                card.num.text = (number++).toString()
                card.desc.text = when (card.perm) {
                    Perm.NOTIF -> s.descNotif(appName)
                    Perm.ACCESS -> s.descAccess(appName)
                    Perm.OVERLAY -> s.descOverlay
                }
            } else {
                card.root.visibility = View.GONE
            }
        }

        btnAction.setOnClickListener { onAction() }
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    private fun onAction() {
        val next = Perms.pending(this).firstOrNull()
        if (next == null) {
            finish()
            return
        }
        if (next == Perm.ACCESS) Perms.setAwaitingAccess(this, true)
        AntiUninstall.suppressForGrant()
        try { startActivity(Perms.settingsIntent(this, next)) } catch (_: Exception) {}
    }

    private fun refreshUi() {
        var allDone = true
        for (card in cards) {
            if (card.root.visibility != View.VISIBLE) continue
            val done = Perms.isGranted(this, card.perm)
            if (!done) allDone = false
            if (done) {
                card.state.text = s.stateDone
                card.state.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan))
                card.num.setBackgroundResource(R.drawable.bg_circle_done)
            } else {
                card.state.text = s.stateNeeded
                card.state.setTextColor(ContextCompat.getColor(this, R.color.accent_purple))
                card.num.setBackgroundResource(R.drawable.bg_circle)
            }
        }
        if (allDone) {
            btnAction.text = s.btnFinish
        } else {
            btnAction.text = s.btnAllow
        }
    }
}
