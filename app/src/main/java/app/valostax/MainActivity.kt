package app.valostax

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Red = Color(0xFFFF4655)
val Bg = Color(0xFF0B0B0E)
val CardBg = Color(0xFF17171D)
val Ink = Color(0xFFECE8E1)
val Muted = Color(0xFF8B8B96)

private val scheme = darkColorScheme(
    primary = Red, onPrimary = Color.White, secondary = Red,
    background = Bg, onBackground = Ink, surface = Bg, onSurface = Ink,
    surfaceVariant = CardBg, onSurfaceVariant = Muted, surfaceContainer = CardBg,
)

private sealed interface Screen {
    data object Login : Screen
    data object Loading : Screen
    data object Home : Screen
    data class Failed(val message: String) : Screen
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(newBase.localized())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme(colorScheme = scheme) { App() } }
    }
}

@Composable
private fun App() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }
    val scope = rememberCoroutineScope()
    // Signed in before: renew from the saved cookies straight away, without loading the Riot page.
    LaunchedEffect(Unit) { screen = if (withContext(Dispatchers.IO) { RiotSession.renew() }) Screen.Home else Screen.Login }
    fun login(access: String, id: String) {
        screen = Screen.Loading
        scope.launch {
            screen = try {
                withContext(Dispatchers.IO) { parse(Core.login(access, id)) }
                Screen.Home
            } catch (e: CoreError) {
                if (e.expired) Screen.Login else Screen.Failed(e.message.orEmpty())
            } catch (e: Exception) {
                Screen.Failed(e.message ?: e.toString())
            }
        }
    }

    // Every launch: is there a newer release on GitHub?
    var update by remember { mutableStateOf<Updates.Release?>(null) }
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty() }
    LaunchedEffect(Unit) { update = withContext(Dispatchers.IO) { runCatching { Updates.latest(version) }.getOrNull() } }
    update?.let { u -> UpdateDialog(u, version) { update = null } }

    AnimatedContent(
        screen,
        contentKey = { it::class },
        transitionSpec = { (fadeIn(tween(450)) + scaleIn(tween(450), 0.96f)) togetherWith fadeOut(tween(200)) },
        label = "screen",
    ) { s ->
        when (s) {
            Screen.Login -> LoginScreen(::login)
            Screen.Loading -> LoadingScreen()
            // Token expired: back to the WebView, which renews it on its own when "stay signed in" was ticked.
            Screen.Home -> HomeScreen(onExpired = { screen = Screen.Login }, onLogout = { logout(ctx); screen = Screen.Login })
            is Screen.Failed -> FailedScreen(s.message, onRetry = { screen = Screen.Login }, onLogin = { screen = Screen.Login })
        }
    }
}

@Composable
private fun UpdateDialog(u: Updates.Release, current: String, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CardBg,
        title = { Text(stringResource(R.string.update_title), color = Ink, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(stringResource(R.string.update_body, u.version, current), color = Ink)
                // Release notes are Markdown; headings and bold marks are dropped rather than rendered.
                val notes = u.notes.lines().joinToString("\n") { it.trimStart('#', ' ').replace("**", "").replace("`", "") }.trim()
                if (notes.isNotEmpty()) Text(
                    notes, Modifier.padding(top = 12.dp).heightIn(max = 280.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    color = Muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            Button({
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u.url)))
                onDismiss()
            }, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text(stringResource(R.string.update_download)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.update_later), color = Muted) } },
    )
}

@Composable
private fun LoadingScreen() {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.92f, 1.06f, infiniteRepeatable(tween(700, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "pulse",
    )
    Column(
        Modifier.fillMaxSize().background(Bg),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("VALOSTAX", Modifier.scale(pulse), color = Red, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black)
        Spacer(Modifier.height(24.dp))
        CircularProgressIndicator(color = Red, strokeWidth = 3.dp)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.signing_in), color = Muted)
    }
}

@Composable
private fun FailedScreen(message: String, onRetry: () -> Unit, onLogin: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Bg).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.load_failed), color = Red, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(message, color = Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(onRetry, colors = ButtonDefaults.buttonColors(containerColor = Red)) { Text(stringResource(R.string.retry)) }
        TextButton(onLogin) { Text(stringResource(R.string.login_again), color = Ink) }
    }
}
