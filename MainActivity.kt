package com.advancediptv.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.*
import com.advancediptv.app.diagnostics.DeviceProbe
import com.advancediptv.app.ui.AppRoot
import com.advancediptv.app.ui.IptvTheme
import com.advancediptv.app.ui.MainViewModel

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(LocaleHelper.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as IptvApp
        setContent {
            var ready by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { app.settings.awaitLoaded(); ready = true }
            if (ready) {
                val st by vm.s.collectAsState()
                val tv = when (st.deviceMode) { "tv" -> true; "tablet" -> false; else -> DeviceProbe.isTv(this@MainActivity) }
                IptvTheme(st, tv) { AppRoot(vm, tv) }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        vm.relock()               // parental unlocks never survive backgrounding
        vm.hub.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            vm.hub.release()
            if (vm.s.value.clearCacheOnExit) vm.cacheMgr.clear()
            vm.cacheMgr.release()
        }
    }
}
