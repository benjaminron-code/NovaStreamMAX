package com.advancediptv.app.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument

data class Dest(val id: String, val he: String, val en: String, val icon: ImageVector)

val DESTS = listOf(
    Dest("home", "בית", "Home", Icons.Default.Home),
    Dest("live", "שידור חי", "Live TV", Icons.Default.PlayArrow),
    Dest("movies", "סרטים", "Movies", Icons.Default.DateRange),
    Dest("series", "סדרות", "Series", Icons.Default.List),
    Dest("discover", "גילוי", "Discover", Icons.Default.Star),
    Dest("search", "חיפוש", "Search", Icons.Default.Search),
    Dest("library", "הספרייה שלי", "My Library", Icons.Default.Menu),
    Dest("favorites", "מועדפים", "Favorites", Icons.Default.Favorite),
    Dest("addons", "תוספים (VOD)", "Add-ons", Icons.Default.Add),
    Dest("sources", "מקורות IPTV", "IPTV Sources", Icons.Default.Add),
    Dest("catchup", "ארכיון", "Catch-up", Icons.Default.Refresh),
    Dest("epg", "מדריך שידורים", "TV Guide", Icons.Default.Menu),
    Dest("now", "עכשיו בטלוויזיה", "On now", Icons.Default.Star),
    Dest("recent", "צפייה אחרונה", "Recent", Icons.Default.Info),
    Dest("qr_config", "הגדרה מהטלפון", "Phone QR", Icons.Default.Settings),
    Dest("settings", "הגדרות", "Settings", Icons.Default.Settings),
    Dest("diagnostics", "אבחון", "Diagnostics", Icons.Default.Build),
)

@Composable
fun AppRoot(vm: MainViewModel, isTv: Boolean) {
    val nav = rememberNavController()
    val st by vm.s.collectAsState()
    val back by nav.currentBackStackEntryAsState()
    val route = back?.destination?.route?.substringBefore("/") ?: "home"
    val snack = remember { SnackbarHostState() }
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    var autoOpened by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) { vm.toast.collect { snack.showSnackbar(it) } }
    // stop playback when leaving the screens that own it
    LaunchedEffect(route) { if (route != "player" && route != "live") vm.hub.stop() }
    LaunchedEffect(Unit) {
        if (!autoOpened && st.autoOpenLast && st.lastChannelUid.isNotBlank()) { autoOpened = true; vm.playLast { nav.navigate("player") } }
        autoOpened = true
    }

    val fullscreen = route == "player"
    Scaffold(
        modifier = Modifier.background(NeonBackdrop),
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = { if (!wide && !fullscreen && !isTv) BottomBar(route, nav, st.language) },
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
    ) { pad ->
        Row(Modifier.padding(if (fullscreen) PaddingValues() else pad).fillMaxSize()) {
            if ((wide || isTv) && !fullscreen) SideRail(route, nav, st.language, st.homeHidden)
            NavHost(nav, startDestination = st.startDestination.takeIf { d -> DESTS.any { it.id == d } } ?: "home", modifier = Modifier.weight(1f)) {
                composable("home") { HomeScreen(vm, nav, isTv) }
                composable("live") { LiveScreen(vm, nav, isTv) }
                composable("now") { NowScreen(vm, nav, isTv) }
                composable("movies") { VodScreen(vm, nav, com.advancediptv.app.data.K.MOVIE) }
                composable("series") { VodScreen(vm, nav, com.advancediptv.app.data.K.SERIES) }
                composable("discover") { DiscoverScreen(nav) }
                composable("library") { MyLibraryScreen(nav) }
                composable("addons") { AddonsManagerScreen(nav) }
                composable("qr_config") { QrConfiguratorScreen() }
                composable("catchup") { CatchupScreen(vm, nav) }
                composable("epg") { EpgScreen(vm, nav) }
                composable("favorites") { FavoritesScreen(vm, nav, 0) }
                composable("recent") { FavoritesScreen(vm, nav, 1) }
                composable("search") { SearchScreen(vm, nav) }
                composable("sources") { SourcesScreen(vm) }
                composable("settings") { SettingsScreen(vm, nav) }
                composable("diagnostics") { DiagnosticsScreen(vm) }
                composable("player") { PlayerScreen(vm, nav, isTv) }
                composable("series/{uid}", listOf(navArgument("uid") { type = NavType.StringType })) { SeriesDetailScreen(vm, nav, it.arguments?.getString("uid") ?: "") }
            }
        }
    }
}

fun NavHostController.go(route: String) = navigate(route) { launchSingleTop = true; popUpTo("home") { saveState = false } }

@Composable
private fun SideRail(route: String, nav: NavHostController, lang: String, hidden: Set<String>) {
    NavigationRail(containerColor = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxHeight()) {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxHeight(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            val visible = DESTS.filter { it.id == "home" || it.id !in hidden || it.id == "settings" }
            items(visible.size) { i ->
                val d = visible[i]
                NavigationRailItem(selected = route == d.id, onClick = { nav.go(d.id) },
                    icon = { Icon(d.icon, null) }, label = { Text(if (lang == "he") d.he else d.en, maxLines = 1) }, alwaysShowLabel = true)
            }
        }
    }
}

@Composable
private fun BottomBar(route: String, nav: NavHostController, lang: String) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        listOf("home", "live", "movies", "series", "discover", "settings").forEach { id ->
            val d = DESTS.first { it.id == id }
            NavigationBarItem(selected = route == id, onClick = { nav.go(id) }, icon = { Icon(d.icon, null) },
                label = { Text(if (lang == "he") d.he else d.en, maxLines = 1, style = MaterialTheme.typography.labelSmall) })
        }
    }
}
