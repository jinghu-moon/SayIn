package seeyuer.sayin

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.animation.doOnEnd
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import seeyuer.sayin.designsystem.Appearance
import seeyuer.sayin.designsystem.AppearanceMode
import seeyuer.sayin.designsystem.VoiceLinkTheme
import seeyuer.sayin.data.sharedText
import seeyuer.sayin.ui.VoiceLinkApp
import seeyuer.sayin.ui.settings.SettingsRoute

class MainActivity : AppCompatActivity() {
    private var settingsRequested by mutableStateOf<SettingsRoute?>(null)
    private var entryVersion by mutableStateOf(0)
    private var sharedImage by mutableStateOf<Uri?>(null)
    private var sharedText by mutableStateOf<String?>(null)
    private var shareVersion by mutableStateOf(0)
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_SayIn)
        super.onCreate(savedInstanceState)
        shareVersion = savedInstanceState?.getInt(SHARE_VERSION) ?: 0
        splashScreen.setOnExitAnimationListener { screen ->
            val fadeOut = ObjectAnimator.ofFloat(screen, View.ALPHA, 0f)
            AnimatorSet().apply {
                val icon = screen.iconView
                if (icon == null) {
                    play(fadeOut)
                } else {
                    playTogether(
                        fadeOut,
                        ObjectAnimator.ofFloat(icon, View.SCALE_X, 1.08f),
                        ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1.08f),
                    )
                }
                duration = 200L
                interpolator = DecelerateInterpolator()
                doOnEnd { screen.remove() }
                start()
            }
        }
        enableEdgeToEdge()
        settingsRequested = intent.settingsRoute()
        sharedImage = intent.imageUri()
        sharedText = intent.sharedText(this)
        setContent {
            val mode by Appearance.mode.collectAsStateWithLifecycle()
            val dark = when (mode) {
                AppearanceMode.LIGHT -> false
                AppearanceMode.DARK -> true
                AppearanceMode.SYSTEM -> isSystemInDarkTheme()
            }
            VoiceLinkTheme(dark = dark) {
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                VoiceLinkApp(openSettings = settingsRequested, entryVersion = entryVersion,
                    sharedImage = sharedImage, sharedText = sharedText, shareVersion = shareVersion)
            }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(SHARE_VERSION, shareVersion)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        (application as SayInApplication).model.speaking.cancelAutoSend()
        settingsRequested = intent.settingsRoute()
        sharedImage = intent.imageUri()
        sharedText = intent.sharedText(this)
        shareVersion++
        entryVersion++
    }

    private fun Intent.settingsRoute(): SettingsRoute? =
        getStringExtra(OPEN_SETTINGS)?.let { name -> SettingsRoute.entries.firstOrNull { it.name == name } }

    private fun Intent.imageUri(): Uri? {
        if (action != Intent.ACTION_SEND) return null
        @Suppress("DEPRECATION")
        val direct = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else getParcelableExtra(Intent.EXTRA_STREAM)
        val item = clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)
        val candidate = direct ?: data ?: item?.uri ?: item?.intent?.data ?: return null
        val mime = contentResolver.getType(candidate) ?: type
        return candidate.takeIf { mime?.startsWith("image/") == true }
    }

    companion object {
        const val OPEN_SETTINGS = "open_settings"
        private const val SHARE_VERSION = "share_version"
    }
}
