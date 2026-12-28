package io.github.batatinha.stremio.ui

import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import io.github.batatinha.stremio.R

// The theme's colours (Themes.current), read while drawing so a new theme repaints.
val Accent: Color get() = Themes.current.accent
val Surface1: Color get() = Themes.current.modal
val Surface2: Color get() = Themes.current.secondary

@Immutable
sealed interface Route {
    data object Home : Route
    data object Search : Route
    data object Discover : Route
    data object Stats : Route
    data object Addons : Route
    data object Library : Route
    data object Settings : Route
    data class Details(val type: String, val id: String, val videoId: String? = null, val autoplay: Boolean = false) : Route
    data object Live : Route
    data object Player : Route
}

class Navigator(start: Route) {
    val stack = mutableStateListOf(start)
    val current get() = stack.last()
    fun push(route: Route) { stack.add(route) }
    fun pop(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
    fun tab(route: Route) { stack.clear(); stack.add(route) }
}

/** The fade between screens. */
private const val SCREEN_FADE_MS = 150

@Composable
fun App() {
    // The account's theme (picked here, on the TV or on the PC).
    val profile by io.github.batatinha.stremio.core.Core.flow<io.github.batatinha.stremio.core.Profile>("ctx").collectAsState()
    LaunchedEffect(profile?.theme) { if (profile != null) Themes.follow(profile?.theme) }
    // Lists, marks, filters and extensions follow the account through the PC's service;
    // extensions run again when the list changes (here or by sync).
    val appContext = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(profile?.userId, profile?.streamingServerUrl) {
        io.github.batatinha.stremio.store.DeviceSync.start(
            io.github.batatinha.stremio.player.WatchParty.service(appContext, profile?.streamingServerUrl), profile?.userId,
        )
    }
    LaunchedEffect(Unit) {
        io.github.batatinha.stremio.store.Extensions.start(appContext)
        io.github.batatinha.stremio.store.LocalStore.changes.collect { key ->
            if (key == io.github.batatinha.stremio.store.Extensions.KEY) io.github.batatinha.stremio.store.Extensions.start(appContext)
            if (key == io.github.batatinha.stremio.store.DisabledAddons.KEY) io.github.batatinha.stremio.store.DisabledAddons.changed()
        }
    }
    MaterialTheme(colorScheme = Themes.scheme(Themes.current)) {
        val nav = remember { Navigator(Route.Home) }
        // Each screen keeps its scroll position when you come back to it.
        val saved = rememberSaveableStateHolder()
        BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
        // The player is a layer over the screen it was opened from, so it can
        // shrink to the mini player (and come back) without stopping.
        val full = nav.current is Route.Player
        val mini by PlayerSession.mini
        LaunchedEffect(full) { if (full) PlayerSession.mini.value = false }
        val route = nav.stack.lastOrNull { it !is Route.Player } ?: Route.Home
        Box(Modifier.fillMaxSize()) {
            val tabs = route is Route.Home || route is Route.Discover || route is Route.Search || route is Route.Library || route is Route.Settings
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                bottomBar = { if (tabs) BottomBar(route, nav) },
            ) { padding ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(if (route is Route.Details) androidx.compose.foundation.layout.PaddingValues() else padding)
                        // Landscape: keep clear of the navigation bar at the side.
                        .then(
                            Modifier.windowInsetsPadding(
                                androidx.compose.foundation.layout.WindowInsets.navigationBars
                                    .only(androidx.compose.foundation.layout.WindowInsetsSides.Horizontal),
                            )
                        ),
                ) {
                    // Behind the tabs; a title page has its own picture there.
                    if (tabs) Themes.current.lights?.let { SeasonLights(it) }
                    AnimatedContent(
                        targetState = route,
                        // Short: both screens are drawn for the whole fade (Compose's default is a slower spring).
                        transitionSpec = { fadeIn(tween(SCREEN_FADE_MS)) togetherWith fadeOut(tween(SCREEN_FADE_MS / 2)) },
                        label = "route",
                    ) { r ->
                        saved.SaveableStateProvider(r.toString()) { when (r) {
                            Route.Home -> HomeScreen(nav)
                            Route.Search -> SearchScreen(nav)
                            Route.Discover -> DiscoverScreen(nav)
                            Route.Stats -> StatsScreen(nav)
                            Route.Addons -> AddonsScreen()
                            Route.Live -> LiveScreen(nav)
                            Route.Library -> LibraryScreen(nav)
                            Route.Settings -> SettingsScreen(nav)
                            is Route.Details -> DetailsScreen(r, nav)
                            Route.Player -> {}
                        } }
                    }
                }
            }
            if (full || mini) PlayerScreen(nav)
        }
    }
}

@Composable
private fun BottomBar(route: Route, nav: Navigator) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        val itemColors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer)
        listOf(
            Triple(Route.Home, Icons.Filled.Home, R.string.tab_home),
            Triple(Route.Discover, PlayerIcons.Compass, R.string.tab_discover),
            Triple(Route.Search, Icons.Filled.Search, R.string.tab_search),
            Triple(Route.Library, Icons.Filled.Star, R.string.tab_library),
            Triple(Route.Settings, Icons.Filled.Settings, R.string.tab_settings),
        ).forEach { (target, icon, label) ->
            NavigationBarItem(
                selected = route == target,
                onClick = { if (route != target) nav.tab(target) },
                icon = { Icon(icon, null) },
                label = { Text(stringResource(label)) },
                colors = itemColors,
            )
        }
    }
}
