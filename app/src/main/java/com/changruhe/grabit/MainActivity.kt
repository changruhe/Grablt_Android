package com.changruhe.grabit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel
import com.changruhe.grabit.data.LoginStore
import com.changruhe.grabit.ui.HomeScreen
import com.changruhe.grabit.ui.LoginScreen
import com.changruhe.grabit.ui.grabItColorScheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        LoginStore.init(applicationContext)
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

private data class TabSpec(val title: String, val icon: ImageVector)

@Composable
private fun MainTabs(autotest: String?) {
    // 顺序：登录、取片；默认落在「取片」
    val tabs = listOf(
        TabSpec("登录", Icons.Outlined.Person),
        TabSpec("取片", Icons.Outlined.VideoLibrary),
    )
    var selected by remember { mutableIntStateOf(1) }
    val vm: GrabViewModel = viewModel()

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = selected == index,
                        onClick = { selected = index },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(tab.title) },
                    )
                }
            }
        },
    ) { padding ->
        val tab = tabs[selected].title
        LaunchedEffect(Unit) {
            autotest?.let { raw ->
                val links = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                if (links.isNotEmpty()) {
                    selected = 1
                    vm.runAutotest(links)
                }
            }
        }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().padding(padding)) {
            if (tab == "取片") {
                HomeScreen(vm)
            } else {
                LoginScreen()
            }
        }
    }
}
