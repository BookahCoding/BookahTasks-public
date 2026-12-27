package dev.bookah.tasks.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.bookah.tasks.AppViewModel
import dev.bookah.tasks.LocalHost
import dev.bookah.tasks.Phase
import dev.bookah.tasks.R
import dev.bookah.tasks.Screen
import dev.bookah.tasks.UiState
import dev.bookah.tasks.Words
import dev.bookah.tasks.platform.BackHandler
import dev.bookah.tasks.platform.appTexts
import dev.bookah.tasks.platform.stringResource
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference


/** Everything on the screen, for the phone and for the Windows program. */
@Composable
fun AppRoot(model: AppViewModel, state: UiState) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val host = LocalHost.current
    val today = rememberToday(ZoneId.systemDefault())
    LaunchedEffect(today) { model.dayChanged() }
    // Back closes the topmost thing: the drawer, then the task page or Settings; otherwise the system leaves the app.
    BackHandler(enabled = drawer.isOpen || state.openTask != null || state.searchOpen || state.settingsOpen || state.reordering || state.screen != Screen.Schedule) {
        if (drawer.isOpen) scope.launch { drawer.close() } else model.back()
    }
    val texts = appTexts()
    val words = remember(texts) { Words(texts) }
    // a Surface sets the default text and icon colour for everything inside (otherwise black text on a dark page)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        BoxWithConstraints {
            val sidebar = host.isDesktop && maxWidth >= 860.dp
            CompositionLocalProvider(LocalSidebar provides sidebar) {
                when (state.phase) {
                    Phase.Loading -> {}
                    Phase.SignedOut -> SignInScreen(state.signingIn, state.browserWaiting, state.signInError, model::signInWithBrowser, model::cancelBrowserSignIn, model::signIn)
                    Phase.SignedIn -> Signed(model, state, words, today, sidebar, drawer)
                }
            }
        }
    }
}

/** The app once somebody is signed in: menu, list, and whatever lies over them. */
@Composable
private fun Signed(model: AppViewModel, state: UiState, words: Words, today: LocalDate, sidebar: Boolean, drawer: DrawerState) {
    val scope = rememberCoroutineScope()
    var rescheduling by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.askReschedule) { state.askReschedule?.let { rescheduling = it; model.rescheduleAsked() } }
    val env = RowEnv(state, words, today, ZoneId.systemDefault(), model::openTask, model, onReschedule = { rescheduling = it.href + "|" + it.uid },
        onMoveAll = model::moveAllOverdue, dayEvents = state.dayEvents, onEvent = { model.openCalendar() })
    Box(Modifier.fillMaxSize()) {
        SideMenu(
            sidebar,
            drawerContent = {
                AppDrawer(
                    state,
                    onShow = { model.show(it); scope.launch { drawer.close() } },
                    onToggleList = model::setListVisible,
                    onRefresh = { model.refresh(); scope.launch { drawer.close() } },
                    onSettings = { model.openSettings(true); scope.launch { drawer.close() } },
                    onSearch = { model.openSearch(true); scope.launch { drawer.close() } },
                )
            },
            drawerState = drawer,
            gesturesEnabled = drawer.isOpen,          // a swipe on a task row is for that row; the menu button opens the drawer
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    // a writable list with something to order gets a Reorder / Done button
                    val oneList = (state.screen as? Screen.OneList)?.let { s -> state.taskLists.firstOrNull { it.id == s.listId } }
                    val canOrder = oneList?.editable == true && state.tasks.count { it.listId == oneList.id && it.isOpen && !it.someday } >= 2
                    TopBar(
                        screenTitle(state), onMenu = { scope.launch { drawer.open() } }, syncing = state.syncing, offline = state.lastReport?.offline == true,
                        action = {
                            if (canOrder || state.reordering) TextButton({ model.setReordering(!state.reordering) }) {
                                Text(stringResource(if (state.reordering) R.string.order_done else R.string.order_reorder))
                            }
                            if (!state.reordering) IconButton({ model.openSearch(true) }) { Icon(Icons.Filled.Search, stringResource(R.string.search_open)) }
                        },
                    )
                    SyncLine(state)
                    MainList(env)
                }
                // the search page sits under a task opened from its results, so closing that task comes back to the results
                if (state.searchOpen) SearchPage(env, state.searchQuery, model::setSearchQuery, onClose = { model.openSearch(false) })
                if (state.settingsOpen) SettingsScreen(
                    state, onBack = model::back, onSignOut = model::signOut, onTheme = model::setTheme, onAppearance = model::setAppearance,
                    onEveningHour = model::setEveningHour, onSync = model::refresh, onClearCrash = model::clearCrashLog,
                    onArtwork = model::setArtwork, onDefaultList = model::setDefaultList,
                    onRetry = model::retryFailed, onDiscard = model::discardFailed,
                    onDayStrip = model::setDayStrip, onShowEvents = model::setShowEvents, onCheckUpdates = model::checkUpdates,
                )
            }
        }
        // keyed by task: when a link opens another task over this one, the old page saves its own typing to its own task
        state.openTask?.let { t -> key(t.href, t.uid) { PageFrame(model::back, tall = true) { TaskPage(t, env, onClose = model::back) } } }
        // not on top of the open menu, nor over the arrows of the reorder mode
        val showFab = state.openTask == null && !state.settingsOpen && !state.searchOpen && !state.reordering && drawer.targetValue == DrawerValue.Closed
        if (showFab) FloatingActionButton(
            onClick = { model.openQuickAdd(true) }, modifier = Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(16.dp),
        ) { Icon(Icons.Filled.Add, stringResource(R.string.add_task)) }
        rescheduling?.let { key ->
            val task = state.tasks.firstOrNull { !it.isOccurrenceCopy && it.href + "|" + it.uid == key }
            if (task == null) rescheduling = null
            else RescheduleSheet(task, today, state.prefs.eveningHour, onPick = { model.reschedule(task, it); rescheduling = null }, onDismiss = { rescheduling = null })
        }
        state.undo?.let { bar ->
            UndoBarView(bar, model::undo, Modifier.align(Alignment.BottomStart).safeDrawingPadding().padding(start = if (sidebar) 316.dp else 16.dp, end = if (showFab) 88.dp else 16.dp, bottom = 16.dp).widthIn(max = 560.dp))
        }
        // A task page opened by a link (BookahCalendar) goes over an open quick-add sheet without closing it: the sheet
        // waits and comes back when the page closes, with its typed text kept the same way it survives a rotation.
        val quickAddSaved = rememberSaveableStateHolder()
        // a new share gets a fresh sheet (its own saved state), so its text replaces what was typed before
        val sheetKey = "quick-add-" + (state.prefill?.token ?: 0L)
        val lastKey = remember { AtomicReference(sheetKey) }
        LaunchedEffect(state.quickAdd, sheetKey) {
            if (lastKey.get() != sheetKey) { quickAddSaved.removeState(lastKey.get()); lastKey.set(sheetKey) }
            if (!state.quickAdd) quickAddSaved.removeState(sheetKey)
        }
        if (state.quickAdd && state.openTask == null) quickAddSaved.SaveableStateProvider(sheetKey) {
            key(sheetKey) {
                QuickAddSheet(
                    state.taskLists.filter { it.editable && it.visible }, model.addTarget()?.id, today, state.prefs.eveningHour,
                    onAdd = { n, keepOpen -> model.add(n); if (!keepOpen) model.openQuickAdd(false) }, onDismiss = { model.openQuickAdd(false) },
                    prefill = state.prefill,
                )
            }
        }
        state.conflicts.firstOrNull()?.let { ConflictDialog(it, model::keepMine, model::keepServers, model::keepBoth) }
        if (state.confirmSignOut) SignOutDialog(model::signOutNow, model::cancelSignOut)
        state.message?.let { MessageDialog(it.resolve(), model::dismissMessage) }
    }
}

/** One quiet line under the title when the last sync did not finish: the saved copy is still shown. */
@Composable
private fun SyncLine(state: UiState) {
    val r = state.lastReport ?: return
    val text = when {
        r.offline -> stringResource(R.string.sync_offline)
        r.errorCode == 401 -> stringResource(R.string.sync_wrong_password)
        r.error != null -> stringResource(R.string.sync_error, r.errorCode)
        r.listErrors > 0 -> stringResource(R.string.sync_list_errors)
        else -> return
    }
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The menu: always there beside the page on a wide window, otherwise a drawer that slides in. */
@Composable
private fun SideMenu(always: Boolean, drawerContent: @Composable () -> Unit, drawerState: androidx.compose.material3.DrawerState, gesturesEnabled: Boolean, content: @Composable () -> Unit) {
    if (always) androidx.compose.material3.PermanentNavigationDrawer(drawerContent, content = content)
    else ModalNavigationDrawer(drawerContent, drawerState = drawerState, gesturesEnabled = gesturesEnabled, content = content)
}

/**
 * A page that lies over the lists. On the phone it fills the screen; in a Windows window it is a card in the middle, and a click beside it
 * closes it when [onOutside] is given (never the form: what was typed would be lost).
 */
@Composable
private fun PageFrame(onOutside: (() -> Unit)?, tall: Boolean = false, page: @Composable () -> Unit) {
    if (!LocalHost.current.isDesktop) { page(); return }
    val quiet = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f)).clickable(quiet, null) { onOutside?.invoke() }.padding(24.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.material3.Surface(
            Modifier.widthIn(max = 620.dp).heightIn(max = if (tall) 760.dp else 520.dp).fillMaxSize(), shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp), shadowElevation = 12.dp,
        ) { page() }
    }
}
