package com.changruhe.grabit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.changruhe.grabit.ui.HomeScreen
import com.changruhe.grabit.ui.grabItColorScheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val autotest = intent?.getStringExtra("GRABIT_AUTOTEST")
        setContent {
            MaterialTheme(colorScheme = grabItColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val vm: GrabViewModel = viewModel()
                    HomeScreen(vm)
                    LaunchedEffect(Unit) {
                        autotest?.let { raw ->
                            val links = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
                            if (links.isNotEmpty()) {
                                
                                vm.runAutotest(links)
                            }
                        }
                    }
                }
            }
        }
    }
}
