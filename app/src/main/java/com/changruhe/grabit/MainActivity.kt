package com.changruhe.grabit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import com.changruhe.grabit.ui.Haptics
import androidx.lifecycle.viewmodel.compose.viewModel
import com.changruhe.grabit.ui.HomeScreen
import com.changruhe.grabit.ui.SettingsScreen
import com.changruhe.grabit.ui.grabItColorScheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val autotest = intent?.getStringExtra("GRABIT_AUTOTEST")
        setContent {
            MaterialTheme(colorScheme = grabItColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MainTabs(autotest)
                }
            }
        }
    }
}

@Composable
private fun MainTabs(autotest: String?) {
    val tabs = listOf("取片" to Icons.Outlined.VideoLibrary, "设置" to Icons.Outlined.Settings)
    var selected by remember { mutableIntStateOf(0) }
    val vm: GrabViewModel = viewModel()
    val view = LocalView.current

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, (title, icon) ->
                    NavigationBarItem(
                        selected = selected == index,
                        onClick = {
                            Haptics.light(view)
                            selected = index
                        },
                        icon = { Icon(icon, contentDescription = null) },
                        label = { Text(title) },
                    )
                }
            }
        },
    ) { padding ->
        LaunchedEffect(Unit) {
            autotest?.let { raw ->
                val links = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                if (links.isNotEmpty()) {
                    vm.runAutotest(links)
                }
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().padding(padding)) {
            if (selected == 0) {
                HomeScreen(vm)
            } else {
                SettingsScreen()
            }
        }
    }
}
