package dev.bookah.tasks.platform

import android.app.Activity
import android.content.res.Resources
import android.provider.Settings
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import dev.bookah.tasks.Texts
import java.util.Locale

// The phone's side of the few things the shared screens cannot do themselves. The Windows program has a file with the same functions.

@Composable fun stringResource(@StringRes id: Int): String = androidx.compose.ui.res.stringResource(id)
@Composable fun stringResource(@StringRes id: Int, vararg args: Any): String = androidx.compose.ui.res.stringResource(id, *args)
@Composable fun pluralStringResource(@PluralsRes id: Int, count: Int): String = androidx.compose.ui.res.pluralStringResource(id, count)
@Composable fun pluralStringResource(@PluralsRes id: Int, count: Int, vararg args: Any): String = androidx.compose.ui.res.pluralStringResource(id, count, *args)

class ResTexts(private val res: Resources) : Texts {
    override val locale: Locale get() = res.configuration.locales[0]
    override fun get(id: Int, vararg args: Any): String = res.getString(id, *args)
    override fun plural(id: Int, n: Int, vararg args: Any): String = res.getQuantityString(id, n, *args)
}

/** The words of the app in the current language, for code that is not a composable. */
@Composable
fun appTexts(): Texts {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(configuration) { ResTexts(context.resources) }
}

@Composable fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = androidx.activity.compose.BackHandler(enabled, onBack)

@Composable fun artPainter(id: Int): androidx.compose.ui.graphics.painter.Painter = androidx.compose.ui.res.painterResource(id)

/** Says a short text to a screen reader. */
@Composable
fun rememberAnnouncer(): (String) -> Unit {
    val view = LocalView.current
    return remember(view) { { text -> @Suppress("DEPRECATION") view.announceForAccessibility(text) } }
}

/** The icons of the system bars follow the theme: light icons on a dark page, dark icons on a light page. */
@Composable
fun SystemBars(dark: Boolean) {
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }
}

/** Opens the app's notification settings. */
@Composable
fun AllowRemindersButton() {
    val context = LocalContext.current
    androidx.compose.material3.OutlinedButton({
        context.startActivity(android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }) { androidx.compose.material3.Text(stringResource(dev.bookah.tasks.R.string.settings_notif_allow)) }
}

/** Settings that only the Windows program has. */
@Composable fun DeviceSettings() {}
