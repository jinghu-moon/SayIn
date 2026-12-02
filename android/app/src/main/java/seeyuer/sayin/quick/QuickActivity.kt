package seeyuer.sayin.quick

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import seeyuer.sayin.MainActivity
import seeyuer.sayin.SayInApplication
import seeyuer.sayin.designsystem.Appearance
import seeyuer.sayin.designsystem.AppearanceMode
import seeyuer.sayin.designsystem.VoiceLinkTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme
import seeyuer.sayin.ui.VoiceLinkApp

internal val QuickWindowHorizontalMargin = 12.dp

/** A real translucent native card. It presents the existing session and never starts recording itself. */
class QuickActivity : AppCompatActivity() {
    private var autoRecordVersion by mutableIntStateOf(0)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (application as SayInApplication).model.speaking.cancelAutoSend()
        if (intent.getBooleanExtra(EXTRA_AUTO_RECORD, false)) autoRecordVersion++
    }
    override fun onStart() {
        super.onStart()
        QuickEntryService.setQuickWindowVisible(true)
    }

    override fun onStop() {
        QuickEntryService.setQuickWindowVisible(false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra(EXTRA_AUTO_RECORD, false)) autoRecordVersion = 1
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.attributes = window.attributes.apply { dimAmount = 0.22f }
        setFinishOnTouchOutside(true)
        val density = resources.displayMetrics.density
        val cardHeight = (resources.displayMetrics.heightPixels / density * 0.66f).coerceAtMost(500f).dp
        val windowWidth = (resources.displayMetrics.widthPixels - 2 * QuickWindowHorizontalMargin.value * density).toInt()
        setContent {
            val mode by Appearance.mode.collectAsStateWithLifecycle()
            val dark = when (mode) {
                AppearanceMode.LIGHT -> false
                AppearanceMode.DARK -> true
                AppearanceMode.SYSTEM -> isSystemInDarkTheme()
            }
            VoiceLinkTheme(dark = dark) {
                Box(Modifier.fillMaxWidth().height(cardHeight)
                    .clip(RoundedCornerShape(28.dp)).background(MiuixTheme.colorScheme.background)) {
                    VoiceLinkApp(quick = true, autoRecordVersion = autoRecordVersion, onExpand = { settings ->
                        QuickEntryService.startIfEnabled(this@QuickActivity)
                        startActivity(Intent(this@QuickActivity, MainActivity::class.java)
                            .putExtra(MainActivity.OPEN_SETTINGS, settings?.name)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        finish()
                    }, onDismiss = {
                        QuickEntryService.startIfEnabled(this@QuickActivity)
                        finish()
                    })
                }
            }
        }
        // AppCompat installs its floating-window decor during setContent and
        // resets its dimensions. Configure the actual decor after installation.
        // Keep native height flexible: a fixed height can measure beyond the
        // available IME frame, clipping the bottom controls on floating windows.
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        window.setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        window.attributes = window.attributes.apply { y = (14 * density).toInt() }
        window.setLayout(windowWidth, WindowManager.LayoutParams.WRAP_CONTENT)
    }
    companion object {
        private const val EXTRA_AUTO_RECORD = "seeyuer.sayin.AUTO_RECORD"
        fun intent(context: Context, autoRecord: Boolean = false) = Intent(context, QuickActivity::class.java)
            .putExtra(EXTRA_AUTO_RECORD, autoRecord)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun pendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(context, 43, intent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
