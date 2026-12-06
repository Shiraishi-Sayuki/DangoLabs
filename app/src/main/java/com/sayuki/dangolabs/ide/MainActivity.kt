package com.sayuki.dangolabs.ide

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ViewModelProvider
import com.sayuki.dangolabs.ide.ui.DangoApp
import com.sayuki.dangolabs.ide.ui.DangoTheme

class MainActivity : ComponentActivity() {
    private var editorViewModel: IdeViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setOnExitAnimationListener { provider ->
            val reduceMotion = android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
            if (reduceMotion) {
                provider.remove()
            } else {
                provider.view.animate()
                    .alpha(0f)
                    .scaleX(1.04f)
                    .scaleY(1.04f)
                    .setDuration(250L)
                    .withEndAction(provider::remove)
                    .start()
            }
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[IdeViewModel::class.java]
        editorViewModel = model
        setContent {
            val dark = isSystemInDarkTheme()
            val dynamicDark = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicDarkColorScheme(this) else darkColorScheme()
            val dynamicLight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) dynamicLightColorScheme(this) else lightColorScheme()
            DangoTheme(
                theme = model.settings.theme,
                dynamicDark = dynamicDark,
                dynamicLight = dynamicLight,
                systemDark = dark,
                densityScale = model.settings.density,
                reduceMotion = model.settings.reduceMotion || android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f,
                importedColors = model.settings.importedColors,
                importedSyntax = model.settings.importedSyntax,
                accentOverride = model.settings.accent,
            ) {
                DangoApp(model)
            }
        }
    }

    override fun onStop() {
        editorViewModel?.persistSession()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) editorViewModel?.close()
        editorViewModel = null
        super.onDestroy()
    }
}
