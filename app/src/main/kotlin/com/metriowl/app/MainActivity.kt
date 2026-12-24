package com.metriowl.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.metriowl.core.*
import com.metriowl.designsystem.*
import kotlinx.coroutines.*
import org.json.JSONObject
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.hardware.biometrics.BiometricManager.Authenticators.*
import android.hardware.biometrics.BiometricPrompt
import android.net.*
import android.os.*
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.luminance
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.activity.compose.*
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.lifecycleScope
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.metriowl.home.Today
import com.metriowl.metrics.Numbers
import com.metriowl.reviews.*
import com.metriowl.search.Results
import com.metriowl.settings.*
import com.metriowl.support.*
import com.metriowl.widgets.*
import kotlinx.coroutines.flow.update


class OwlApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val api = Client.get(this)
        Vendor.start(this)
        widgetsChanged = { context -> schedule(context) }
        api.scope.launch { api.revision.collect { if (it > 0) refreshWidgets(this@OwlApplication) } }
        api.onRightsChanged = { refreshWidgets(this, fetch = false) }
        api.onLogout = {
            clearPush(this)
            schedule(this, revoke = true)
            getSystemService(ShortcutManager::class.java).removeAllDynamicShortcuts()
        }
        api.scope.launch {
            api.start()
            if (api.state.value != null || api.store.load("revocations") != null) schedule(this@OwlApplication)
        }
    }
}

class MainActivity : ComponentActivity() {
    private val api by lazy { Client.get(this) }
    private var stoppedAt = 0L
    private var unlocked by mutableStateOf(false)
    private var incoming by mutableStateOf("")
    private var proposed by mutableStateOf("")
    private var notice by mutableStateOf("")
    private var direct = false
    private var coldStart by mutableStateOf(true)
    // The system launch screen stays until the first frame has real content, then hands over without its own fade:
    // the owl of OwlIntro is drawn exactly where the launch screen's owl was, so the two read as one picture.
    private var contentComposed = false
    private var introComposed = false
    private var waitingForBrowser = ""
    private val browser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val state = waitingForBrowser
        if (state.isNotEmpty()) lifecycleScope.launch {
            // Some browsers finish the custom tab just before the callback arrives.
            delay(500)
            if (waitingForBrowser == state) {
                waitingForBrowser = ""
                api.cancelLogin(state)
            }
        }
    }

    private var prompt: CancellationSignal? = null

    private fun holdLaunchScreen() {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (!contentComposed) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
        // Never keep the launch screen forever if restoring the settings hangs.
        lifecycleScope.launch { delay(3_000); contentComposed = true }
        splashScreen.setOnExitAnimationListener { view ->
            if (introComposed) view.remove()
            else view.animate().alpha(0f).setDuration(200).withEndAction { view.remove() }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Fail closed until encrypted settings and the device session have been restored.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        direct = intent.hasExtra("destination") || intent.data != null
        coldStart = savedInstanceState == null
        holdLaunchScreen()
        if (savedInstanceState == null || intent.data != null) handle(intent)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                api.start()
                while (isActive) {
                    api.state.value?.let { account -> runCatching { api.sync(account) } }
                    delay(86_400_000L)
                }
            }
        }
        setContent {
            val mode by api.theme.collectAsState()
            val lock by api.lock.collectAsState()
            val ready by api.ready.collectAsState()
            val current by api.state.collectAsState()
            val bar = remember { SnackbarHostState() }
            val online = connectivity()
            LaunchedEffect(ready) {
                if (ready && coldStart) { delay(950); coldStart = false }
            }
            LaunchedEffect(lock, ready) {
                if (!ready || lock >= 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
            LaunchedEffect(notice) {
                if (notice.isNotBlank()) { bar.showSnackbar(notice); notice = "" }
            }
            OwlTheme(mode) {
                val light = MaterialTheme.colorScheme.surface.luminance() > .5f
                SideEffect {
                    val controls = WindowCompat.getInsetsController(window, window.decorView)
                    controls.isAppearanceLightStatusBars = light
                    controls.isAppearanceLightNavigationBars = light
                }
                Surface(Modifier.fillMaxSize()) {
                    if (!ready) return@Surface
                    SideEffect { contentComposed = true }
                    val rings = remember { LaunchRings() }
                    // Decided once per start: turning the switch off or on takes effect at the next one.
                    val wanted = remember { api.launchAnimation.value }
                    val intro = coldStart && !direct && wanted
                    CompositionLocalProvider(Api provides api, Bar provides bar, Online provides online, RingPositions provides rings) {
                        val account = current
                        if (account == null) {
                            Scaffold(snackbarHost = { SnackbarHost(bar) }) { padding ->
                                Box(Modifier.padding(padding).imePadding()) {
                                    Connect(proposed) { uri ->
                                        val tab = CustomTabsIntent.Builder().build().intent.setData(uri)
                                        waitingForBrowser = uri.getQueryParameter("state").orEmpty()
                                        browser.launch(tab)
                                    }
                                }
                            }
                            if (intro) { OwlIntro(); SideEffect { introComposed = true } }
                        } else if (lock >= 0 && !unlocked) {
                            LaunchedEffect(account.key) { unlock() }
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Button({ unlock() }) { Text(tr("Unlock", "Entsperren")) }
                            }
                        } else key(account.key) {
                            LaunchedEffect(account) { setShortcuts(account) }
                            var wasOnline by remember { mutableStateOf(online) }
                            LaunchedEffect(online) {
                                val reconnected = online && !wasOnline
                                wasOnline = online
                                if (reconnected) runCatching { api.sync(account) }
                            }
                            val rev by api.revision.collectAsState()
                            CompositionLocalProvider(Session provides account, Refresh provides rev,
                                FirstLaunch provides intro) {
                                Shell(incoming, { incoming = "" }, { api.scope.launch { api.logout() } })
                                PushPermission(account)
                                if (intro) { OwlIntro(); SideEffect { introComposed = true } }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.dataString.orEmpty().startsWith("$CALLBACK?")) waitingForBrowser = ""
        handle(intent)
    }

    private fun handle(intent: Intent) {
        lifecycleScope.launch {
            api.start()
            val link = intent.dataString.orEmpty()
            val site = connectLink(link)
            val chosen = intent.getStringExtra("destination").orEmpty()
            when {
                site != null && api.state.value != null -> notice = tr("Sign out before switching accounts.", "Zum Wechseln zuerst abmelden.")
                site != null -> proposed = site
                link.startsWith("$CALLBACK?") -> {
                    waitingForBrowser = ""
                    // Let the one-time exchange complete even if the device folds or rotates.
                    api.scope.launch {
                        try { api.complete(link) }
                        catch (e: Failure) { withContext(Dispatchers.Main) { notice = e.label() } }
                    }
                }
                api.state.value != null && chosen.matches(Regex("[a-z]+(/[A-Za-z0-9_-]*){0,2}")) -> incoming = chosen
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Do this synchronously before Android can draw a frame with stale unlocked state.
        if (api.ready.value) enforceLock()
        lifecycleScope.launch {
            api.start()
            enforceLock()
            api.revision.update { it + 1 }
            Vendor.opened()
        }
    }

    private fun enforceLock() {
        if (api.lock.value < 0 || api.state.value == null) unlocked = true
        else if (stoppedAt == 0L || SystemClock.elapsedRealtime() - stoppedAt >= api.lock.value * 60_000L) unlocked = false
    }

    override fun onDestroy() {
        prompt?.cancel()
        super.onDestroy()
    }

    override fun onStop() {
        stoppedAt = SystemClock.elapsedRealtime()
        if (api.lock.value == 0) unlocked = false
        super.onStop()
    }

    private fun unlock() {
        if (prompt != null) return
        val cancel = CancellationSignal()
        prompt = cancel
        BiometricPrompt.Builder(this).setTitle(tr("Unlock MetriOwl", "MetriOwl entsperren"))
            .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
            .authenticate(cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { prompt = null; unlocked = true }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { prompt = null }
            })
    }

    private fun setShortcuts(a: Account) {
        val actions = tabs(a).drop(1).map { tab ->
            ShortcutInfo.Builder(this, tab.id).setShortLabel(tab.label)
                .setIcon(Icon.createWithResource(this, R.mipmap.owl))
                .setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("destination", tab.id)).build()
        }
        getSystemService(ShortcutManager::class.java).dynamicShortcuts = actions
    }
}

@Composable private fun connectivity(): Boolean {
    val cm = LocalContext.current.getSystemService(ConnectivityManager::class.java)
    var online by remember { mutableStateOf(cm.activeNetwork != null) }
    DisposableEffect(cm) {
        val listener = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { online = true }
            override fun onLost(network: Network) { online = cm.activeNetwork != null }
        }
        cm.registerDefaultNetworkCallback(listener)
        onDispose { cm.unregisterNetworkCallback(listener) }
    }
    return online
}

@Composable internal fun Connect(proposed: String, signIn: ((Uri) -> Unit)? = null) {
    val api = Api.current
    val context = LocalContext.current
    val expired by api.signedOut.collectAsState()
    var address by remember(proposed) { mutableStateOf(proposed) }
    var site by remember(proposed) { mutableStateOf("") }
    var meta by remember(proposed) { mutableStateOf<JSONObject?>(null) }
    val run = action()
    var checking by remember(proposed) { mutableStateOf(false) }
    var failure by remember(proposed) { mutableStateOf<Failure?>(null) }
    var request by remember(proposed) { mutableIntStateOf(0) }
    var validation by remember(proposed) { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    fun verify(raw: String) {
        validation?.cancel()
        val attempt = ++request
        address = raw
        checking = true
        failure = null
        validation = scope.launch {
            try {
                val candidate = origin(raw)
                val checked = api.check(candidate)
                ensureActive()
                if (request == attempt) {
                    site = candidate
                    address = site
                    meta = checked
                }
            } catch (e: Failure) {
                if (request == attempt) failure = e
            } finally {
                if (request == attempt) checking = false
            }
        }
    }
    Page("MetriOwl", 480.dp, header = { Spacer(Modifier.height(24.dp)); Owl(88.dp) }) {
        if (expired) Text(tr("This device was signed out.", "Dieses Gerät wurde abgemeldet."))
        Heading(tr("Connect a workspace", "Arbeitsbereich verbinden"))
        Text(tr("Enter the web address of your MetriOwl instance.", "Gib die Webadresse deiner MetriOwl-Instanz ein."))
        val ready = address.isNotBlank() && !checking
        OutlinedTextField(address, {
            request++
            validation?.cancel()
            checking = false
            failure = null
            address = it
            meta = null
        }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp), isError = failure != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { if (ready && meta == null) verify(address) }),
            label = { Text(tr("Instance address", "Adresse der Instanz")) }, placeholder = { Text("https://") })
        if (meta == null) {
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { Text(it.label(), color = MaterialTheme.colorScheme.error) }
            Button({ verify(address) }, Modifier.fillMaxWidth(), enabled = ready) {
                Text(if (failure == null) tr("Check address", "Adresse prüfen") else tr("Retry", "Erneut versuchen"))
            }
            OutlinedButton({ verify(DEMO) }, Modifier.fillMaxWidth(), enabled = !checking) { Text(tr("Try the demo", "Demo ausprobieren")) }
        } else Panel {
            Heading(meta!!.str("name").ifBlank { "MetriOwl" })
            Text(site)
            if (site == DEMO || meta!!.optBoolean("demo")) Sub(tr("The demo sends no notifications.", "Die Demo sendet keine Mitteilungen."))
            Button({ run {
                val url = api.begin(site, meta!!)
                val uri = url.toUri()
                try {
                    if (signIn != null) signIn(uri)
                    else CustomTabsIntent.Builder().build().launchUrl(context, uri)
                } catch (_: android.content.ActivityNotFoundException) {
                    api.cancelLogin(uri.getQueryParameter("state").orEmpty())
                    throw Failure(-5)
                }
            } }, Modifier.fillMaxWidth()) { Text(tr("Confirm and sign in", "Bestätigen und anmelden")) }
        }
    }
}

private data class Tab(val id: String, val label: String, val icon: ImageVector)
private fun tabs(a: Account) = buildList {
    add(Tab("today", tr("Today", "Heute"), Icons.Default.Home))
    if (a.can("reviews:read")) add(Tab("reviews", "Reviews", Icons.Default.Star))
    if (a.support) add(Tab("support", "Support", OwlIcons.Chat))
    add(Tab("numbers", tr("Numbers","Zahlen"), OwlIcons.Chart))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun Shell(incoming: String, consumed: () -> Unit, logout: () -> Unit) {
    val api = Api.current
    val a = Session.current
    val bar = Bar.current
    val choices = tabs(a)
    val shortcuts = remember { Shortcuts() }
    var showShortcuts by remember { mutableStateOf(false) }
    var pickedAppVersion by rememberSaveable { mutableIntStateOf(0) }
    var tabId by rememberSaveable { mutableStateOf("today") }
    val stateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val stacks = choices.associate { destination ->
        destination.id to key(destination.id) {
            rememberSaveable(saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() })) {
                mutableStateListOf(destination.id)
            }
        }
    }
    val stack = stacks[tabId] ?: stacks.getValue("today")
    val current = stack.last()
    val filters = rememberInboxFilters()
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    val go: (String) -> Unit = { route ->
        keyboard.clearFocus()
        query = ""
        val root = route.substringBefore('/')
        val destination = when (root) {
            "review", "approvals" -> "reviews"
            "chat" -> "support"
            "account", "inbox", "notifications", "feedback" -> "today"
            else -> root
        }
        if (destination !in stacks) scope.launch { bar.showSnackbar(Failure(403).label()) }
        stacks[destination]?.let { next ->
            if (route.startsWith("today/")) {
                pickedAppVersion++
                while (next.size > 1) next.removeAt(next.lastIndex)
            }
            val sameTab = tabId == destination
            tabId = destination
            if (route != destination || sameTab || incoming == route) {
                val existing = next.indexOf(route)
                if (existing < 0) next.add(route)
                else while (next.lastIndex > existing) next.removeAt(next.lastIndex)
            }
        }
    }
    LaunchedEffect(incoming) { if (incoming.isNotBlank()) { go(incoming); consumed() } }
    val alerts = fetch(if (a.can("notifications:read")) Call(Op.notifications_inbox_summary_get) else null)
    val reviews = fetch(if (a.can("reviews:read")) Call(Op.reviews_queue_summary) else null)
    val support = fetch(if (a.support && a.has("support-read-state")) Call(Op.support_counts_get) else null)
    val unread = alerts.data.optInt("unread")
    val context = LocalContext.current
    val actions = alerts.data.obj("unreadByClass").optInt("action")
    LaunchedEffect(unread, actions, alerts.writable, Refresh.current) {
        if (alerts.writable) updateBadge(context, api, a, actions, unread)
    }
    val counts = mapOf("reviews" to reviews.data.obj("headline").optInt("mine"), "support" to support.data.optInt("unread"))
    val selected = when (val item = current.substringBefore('/')) {
        "chat" -> "support"
        "review", "approvals" -> "reviews"
        "numbers", "reviews", "support" -> item
        else -> "today"
    }
    var refreshing by remember { mutableStateOf(false) }
    fun refresh() {
        scope.launch {
            refreshing = true
            api.revision.update { it + 1 }
            runCatching { api.sync(a) }
            refreshing = false
        }
    }
    BackHandler(query.isEmpty() && stack.size == 1 && tabId != "today") { tabId = "today" }
    BackHandler(query.isNotEmpty()) { query = ""; keyboard.clearFocus() }
    if (showShortcuts) AlertDialog(
        onDismissRequest = { showShortcuts = false },
        title = { Text(tr("Keyboard shortcuts", "Tastenkürzel")) },
        text = {
            Text(tr("Ctrl+1…4: switch tabs\nCtrl+F: search\nCtrl+R: refresh\nCtrl+J / K: next / previous\nCtrl+E: reply\nCtrl+Enter: send",
                "Strg+1…4: Bereich wechseln\nStrg+F: Suchen\nStrg+R: Aktualisieren\nStrg+J / K: Weiter / Zurück\nStrg+E: Antworten\nStrg+Enter: Senden"))
        },
        confirmButton = { TextButton({ showShortcuts = false }) { Text("OK") } }
    )
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (!it.isCtrlPressed || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (it.key) {
            Key.F -> focus.requestFocus()
            Key.R -> refresh()
            Key.One, Key.Two, Key.Three, Key.Four -> choices.getOrNull(listOf(Key.One,Key.Two,Key.Three,Key.Four).indexOf(it.key))?.let { tab -> go(tab.id) }
            Key.Slash -> showShortcuts = true
            else -> return@onPreviewKeyEvent shortcuts.perform(it.key)
        }
        true
    }) {
        val wide = maxWidth >= 760.dp
        val expanded = maxWidth >= 1190.dp && LocalDensity.current.fontScale <= 1.4f
        Scaffold(snackbarHost = { SnackbarHost(bar) }, topBar = {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (stack.size > 1) IconButton({ stack.removeAt(stack.lastIndex) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, tr("Back", "Zurück")) }
                Box(Modifier.weight(1f)) {
                    TextField(query, { query = it }, Modifier.widthIn(max = 560.dp).fillMaxWidth().focusRequester(focus), singleLine = true,
                        shape = CircleShape, placeholder = { Text(tr("Search","Suche")) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = if (query.isEmpty()) null else ({
                            IconButton({ query = "" }) { Icon(Icons.Default.Close, tr("Clear search", "Suche leeren")) }
                        }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                }
                if (a.can("notifications:read")) Box {
                    val label = tr("Notifications","Mitteilungen") + if (unread > 0) ", $unread " + tr("unread", "ungelesen") else ""
                    IconButton({ go("inbox") }) { Icon(Icons.Default.Notifications, label) }
                    // Outside the button, whose round shape would cut the number off.
                    Box(Modifier.align(Alignment.TopEnd).offset((-4).dp, 5.dp).clearAndSetSemantics {}) { BarScale { Count(unread) } }
                }
                IconButton({ go("account") }) { Icon(Icons.Default.AccountCircle, tr("Account", "Konto")) }
            }
        }, bottomBar = {
            if (!wide) BarScale { NavigationBar {
                choices.forEach { tab -> NavigationBarItem(selected == tab.id, { go(tab.id) },
                    icon = { BadgedBox(badge = { Count(counts[tab.id] ?: 0) }) { Icon(tab.icon, null) } },
                    label = { Text(tab.label, maxLines = 1) }) }
            } }
        }) { padding ->
            // Without consuming the bar's height the keyboard would leave a gap as tall as the bar below the reply field.
            Row(Modifier.padding(padding).consumeWindowInsets(padding).imePadding()) {
                if (wide) BarScale { NavigationRail {
                    choices.forEach { tab -> NavigationRailItem(selected == tab.id, { go(tab.id) },
                        icon = { BadgedBox(badge = { Count(counts[tab.id] ?: 0) }) { Icon(tab.icon, null) } },
                        label = { Text(tab.label, maxLines = 1) }) }
                } }
                CompositionLocalProvider(Navigate provides go, Search provides query, LocalShortcuts provides shortcuts) {
                    PullToRefreshBox(refreshing, ::refresh, Modifier.weight(1f)) {
                        if (query.isNotBlank()) Results()
                        else stateHolder.SaveableStateProvider(tabId) {
                            val listed = wide && tabId in setOf("reviews", "support")
                            Row {
                                if (listed) {
                                    // One list for all details: choosing an entry must not scroll it back to the top.
                                    val list = stack.last { it.substringBefore('/') == tabId }
                                    Box(Modifier.weight(.9f)) {
                                        CompositionLocalProvider(Selection provides current.split('/').getOrElse(1) { "" }) {
                                            key(list) { ListFor(list, filters) }
                                        }
                                    }
                                    VerticalDivider()
                                }
                                Box(Modifier.weight(if (expanded) 1.95f else 1.1f)) {
                                    NavDisplay(backStack = stack, onBack = { if (stack.size > 1) stack.removeAt(stack.lastIndex) },
                                        entryProvider = { route -> NavEntry(route) {
                                            key(if (it.startsWith("today/")) pickedAppVersion else 0) {
                                                PageFor(it, listed, expanded, filters, logout)
                                            }
                                        } })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The bars have a fixed width per entry, so their text grows only to a point; everything else follows the system fully. */
@Composable private fun BarScale(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f)), content = content)
}

@Composable private fun Count(value: Int) { if (value > 0) Badge { Text(if (value > 99) "99+" else value.toString()) } }

@Composable private fun ListFor(route: String, filters: InboxFilters) {
    val parts = route.split('/')
    val id = parts.getOrNull(1).orEmpty()
    val extra = parts.getOrNull(2).orEmpty()
    if (parts.first() == "reviews") Queue(id, extra) else Inbox(id, extra, filters)
}

@Composable private fun PageFor(route: String, listed: Boolean, expanded: Boolean, filters: InboxFilters, logout: () -> Unit) {
    val a = Session.current
    val parts = route.split('/')
    val id = parts.getOrNull(1).orEmpty()
    val extra = parts.getOrNull(2).orEmpty()
    val kind = parts.first()
    val hasDetail = id.isNotBlank() && (kind == "review" && a.can("reviews:read") || kind == "chat" && a.support)
    val sidePane = expanded && hasDetail
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1.1f)) {
            when {
                kind == "today" -> Today(id)
                kind == "reviews" && a.can("reviews:read") -> {
                    if (listed) Hint(tr("Choose a review.", "Review wählen.")) else ListFor(route, filters)
                }
                kind == "review" && a.can("reviews:read") && id.isNotBlank() -> Review(id, extra, sidePane)
                kind == "approvals" && a.can("reviews:publish") -> Approvals(id)
                kind == "support" && a.support -> {
                    if (listed) Hint(tr("Choose a conversation.", "Konversation wählen.")) else ListFor(route, filters)
                }
                kind == "chat" && a.support && id.isNotBlank() -> Chat(id, sidePane)
                kind == "numbers" -> Numbers(id, extra)
                kind == "account" -> AccountScreen(logout, Vendor.available)
                kind == "feedback" -> Vendor.Feedback()
                kind == "inbox" && a.can("notifications:read") -> NotificationInbox()
                kind == "notifications" && a.can("notifications:read") -> Notifications(pushConfigured = com.google.firebase.FirebaseApp.getApps(LocalContext.current).isNotEmpty())
                else -> Empty(Failure(403).label())
            }
        }
        if (sidePane) {
            VerticalDivider()
            Box(Modifier.weight(.85f)) {
                if (kind == "review") ReviewContext(id) else ChatDiagnostics(id)
            }
        }
    }
}

@Composable private fun Hint(text: String) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Empty(text) }
