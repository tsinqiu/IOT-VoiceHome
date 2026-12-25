package edu.jnu.voicehome

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import edu.jnu.voicehome.designsys.VoiceHomeTheme
import edu.jnu.voicehome.ui.VoiceHomeViewModel
import edu.jnu.voicehome.ui.screens.HomeScreen
import edu.jnu.voicehome.ui.screens.LogsScreen
import edu.jnu.voicehome.ui.screens.MonitorRulesScreen
import edu.jnu.voicehome.ui.screens.SettingsScreen

private data class NavTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
)

private val NAV_TABS = listOf(
    NavTab("控制", Icons.Filled.Home, Icons.Outlined.Home),
    NavTab("规则", Icons.Filled.ShowChart, Icons.Outlined.ShowChart),
    NavTab("日志", Icons.Filled.History, Icons.Outlined.History),
    NavTab("设置", Icons.Filled.Settings, Icons.Outlined.Settings),
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VoiceHomeRoot()
        }
    }
}

@Composable
fun VoiceHomeRoot(vm: VoiceHomeViewModel = viewModel()) {
    val uiState by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        vm.toast.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    VoiceHomeTheme(themeMode = uiState.config.themeMode) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    NAV_TABS.forEachIndexed { idx, tab ->
                        val active = selectedTab == idx
                        NavigationBarItem(
                            selected = active,
                            onClick = { selectedTab = idx },
                            icon = {
                                Icon(
                                    imageVector = if (active) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label,
                                )
                            },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                when (selectedTab) {
                    0 -> HomeScreen(
                        state = uiState,
                        onAction = vm::sendAction,
                        onRefresh = { vm.refreshNow(silent = false) },
                        onOpenSettings = { selectedTab = 3 },
                    )
                    1 -> MonitorRulesScreen(
                        state = uiState,
                        onUpdateDark = vm::updateDarkDraft,
                        onUpdateHot = vm::updateHotDraft,
                        onSaveRules = vm::saveRules,
                    )
                    2 -> LogsScreen(
                        state = uiState,
                        onSelectSource = vm::selectSourceFilter,
                    )
                    3 -> SettingsScreen(
                        state = uiState,
                        onSaveConnection = vm::saveConnectionAndTest,
                        onDiagnose = vm::runDiagnosticsOnly,
                        onSetTheme = vm::setThemeMode,
                    )
                }
            }
        }
    }
}
