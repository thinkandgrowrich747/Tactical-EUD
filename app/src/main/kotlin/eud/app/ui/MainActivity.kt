package eud.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eud.app.EudApp
import eud.app.data.EudRepository
import eud.app.service.EudService

enum class Tab(val label: String, val icon: ImageVector) {
    MAP("Map", Icons.Filled.Map),
    TEAM("Team", Icons.Filled.Groups),
    CHAT("Chat", Icons.Filled.Chat),
    DETECT("Detect", Icons.Filled.Radar),
    TOOLS("Tools", Icons.Filled.Explore),
    SETUP("Setup", Icons.Filled.Settings),
}

class MainActivity : ComponentActivity() {
    private val repo: EudRepository by lazy { (application as EudApp).repo }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        EudService.start(this)
    }

    private fun neededPermissions(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
        if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.POST_NOTIFICATIONS); add(Manifest.permission.NEARBY_WIFI_DEVICES) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val missing = neededPermissions().filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) EudService.start(this) else permissionLauncher.launch(missing.toTypedArray())

        setContent {
            val settings by repo.settings.flow.collectAsStateWithLifecycle()
            EudTheme(nightRed = settings.nightRed) { App(repo) }
        }
    }
}

@Composable
fun App(repo: EudRepository) {
    var tab by rememberSaveable { mutableStateOf(if (repo.settings.value.callsign.isBlank()) Tab.SETUP else Tab.MAP) }
    val team by repo.team.collectAsStateWithLifecycle()
    val sos = team.activeSos.filter { it.fromNode != team.myNodeNum }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = t.label) }, label = { Text(t.label, maxLines = 1) }, alwaysShowLabel = true)
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            // Incoming SOS banner, always visible until they cancel it.
            for (a in sos) {
                Box(Modifier.fillMaxWidth().background(SosRed).padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Column {
                        Text("SOS: ${a.callsign} ${clockMs(a.timeMs)}", color = Color.White, fontWeight = FontWeight.Bold)
                        if (a.note.isNotBlank()) Text(a.note, color = Color.White)
                        TextButton(onClick = {
                            a.point?.let { repo.navTarget.value = "SOS ${a.callsign}" to it }
                            tab = Tab.MAP
                        }) { Text("Show on map / navigate", color = Color.White) }
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
                when (tab) {
                    Tab.MAP -> MapScreen(repo)
                    Tab.TEAM -> TeamScreen(repo, onNavigate = { tab = Tab.TOOLS })
                    Tab.CHAT -> ChatScreen(repo)
                    Tab.DETECT -> DetectScreen(repo, onShowMap = { tab = Tab.MAP })
                    Tab.TOOLS -> ToolsScreen(repo)
                    Tab.SETUP -> SetupScreen(repo)
                }
            }
        }
    }
}
