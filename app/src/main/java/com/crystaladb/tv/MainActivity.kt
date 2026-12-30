package com.crystaladb.tv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.crystaladb.tv.data.BrandInfo
import com.crystaladb.tv.data.Repository
import com.crystaladb.tv.ui.*
import com.crystaladb.tv.ui.theme.*
import kotlinx.coroutines.launch

sealed interface AppPage {
    data object Main : AppPage
    data object OneClick : AppPage
    data class Brand(val id: String) : AppPage
    data class CustomIr(val brandId: String?) : AppPage
    data class RecipeEdit(val brandId: String) : AppPage
    data object AppStore : AppPage
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val repo = Services.repo
            val ir = Services.ir
            val adb = Services.adb
            val nsd = Services.nsd
            val dark by repo.darkTheme.collectAsState()

            CrystalTheme(darkTheme = dark) {
                val g = LocalGlassColors.current
                val scope = rememberCoroutineScope()
                val snackbar = remember { SnackbarHostState() }
                val controller = remember { GuideController() }
                val seq by controller.state.collectAsState()
                val stack = remember { mutableStateListOf<AppPage>(AppPage.Main) }
                val current = stack.last()
                var mainTab by remember { mutableIntStateOf(0) }

                val brands by repo.brands.collectAsState()
                val genericBrand by repo.genericBrand.collectAsState()
                val savedDevices by repo.savedDevices.collectAsState()
                val adbState by adb.state.collectAsState()

                val notify: (String) -> Unit = { msg ->
                    scope.launch { snackbar.showSnackbar(msg.take(180)) }
                }
                val pop: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }

                BackHandler(enabled = stack.size > 1, onBack = pop)

                Box(Modifier.fillMaxSize()) {
                    LiquidBackground(dark)
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        snackbarHost = {
                            SnackbarHost(snackbar) { data ->
                                Snackbar(data, containerColor = Color(0xE61B2942), contentColor = Color.White, shape = RoundedCornerShape(20.dp))
                            }
                        },
                        bottomBar = {
                            if (current == AppPage.Main) {
                                Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp).navigationBarsPadding()) {
                                    GlassCard(radius = 30.dp) {
                                        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                            val items = listOf(Triple("开启", "⌘", 0), Triple("连接", "⇄", 1), Triple("设备", "▣", 2), Triple("设置", "⚙", 3))
                                            items.forEach { (label, glyph, idx) ->
                                                val sel = mainTab == idx
                                                Column(
                                                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable { mainTab = idx }.padding(vertical = 4.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally
                                                ) {
                                                    Box(Modifier.size(30.dp).background(if (sel) g.accent else Color.Transparent, CircleShape), contentAlignment = Alignment.Center) {
                                                        Text(glyph, color = if (sel) Color.White else g.secondary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                    Text(label, color = if (sel) g.accent else g.secondary, fontSize = 11.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    ) { innerPadding ->
                        Box(Modifier.fillMaxSize().padding(innerPadding).statusBarsPadding()) {
                            when (val page = current) {
                                is AppPage.Main -> {
                                    when (mainTab) {
                                        0 -> HomeScreen(
                                            brands = brands, genericBrand = genericBrand, ir = ir, adbState = adbState, savedDevices = savedDevices,
                                            onOpenBrand = { id -> stack.add(AppPage.Brand(id)) },
                                            onOpenSettings = { mainTab = 3 },
                                            onGoConnect = { mainTab = 1 },
                                            onGoToolbox = { mainTab = 2 },
                                            onOpenCustomIr = { stack.add(AppPage.CustomIr(null)) },
                                            onOpenOneClick = { stack.add(AppPage.OneClick) },
                                            onOpenAppStore = { stack.add(AppPage.AppStore) }
                                        )
                                        1 -> ConnectionScreen(adb, nsd, repo, onGoToolbox = { mainTab = 2 }, notify = notify)
                                        2 -> DeviceScreen(adb, repo, onGoConnect = { mainTab = 1 }, onOpenAppStore = { stack.add(AppPage.AppStore) }, notify = notify)
                                        3 -> SettingsScreen(repo, ir, adb, onBack = { mainTab = 0 }, notify = notify)
                                    }
                                }

                                is AppPage.AppStore -> {
                                    AppStoreScreen(
                                        adb = adb, repo = repo, onBack = { pop() },
                                        onGoConnect = { stack.clear(); stack.add(AppPage.Main); mainTab = 1 },
                                        notify = notify
                                    )
                                }

                                is AppPage.OneClick -> {
                            com.crystaladb.tv.ui.OneClickScreen(
                                repo = repo,
                                controller = controller,
                                ir = ir,
                                adb = adb,
                                onBack = { pop() },
                                onGoConnect = { stack.clear(); stack.add(AppPage.Main); mainTab = 1 },
                                onGoToolbox = { stack.clear(); stack.add(AppPage.Main); mainTab = 2 },
                                notify = notify
                            )
                        }
                        is AppPage.Brand -> {
                                    val brand: BrandInfo? = brands.firstOrNull { it.id == page.id } ?: genericBrand?.takeIf { page.id == "generic" }
                                    if (brand != null) {
                                        BrandDetailScreen(
                                            brand = brand, repo = repo, controller = controller, ir = ir, notify = notify,
                                            onBack = pop, onGoConnect = { stack.removeAt(stack.lastIndex); mainTab = 1 },
                                            onOpenCustomIr = { stack.add(AppPage.CustomIr(brand.id)) },
                                            onCreateCustomRoute = { bid -> stack.add(AppPage.RecipeEdit(bid)) },
                                            onDeleteCustomRoute = { bid, rid -> repo.deleteCustomRoute(bid, rid); notify("已删除自定义方案") }
                                        )
                                    } else {
                                        LaunchedEffect(Unit) { pop() }
                                    }
                                }

                                is AppPage.CustomIr -> CustomIrScreen(repo, ir, controller, page.brandId, onBack = pop, notify = notify)

                                is AppPage.RecipeEdit -> {
                                    val brand = brands.firstOrNull { it.id == page.brandId }
                                    if (brand != null) RecipeEditorScreen(brand, repo, onBack = pop, notify = notify)
                                    else LaunchedEffect(Unit) { pop() }
                                }
                            }

                            // Global safety stop pill whenever an IR sequence is running
                            if (seq.running && current !is AppPage.Brand) {
                                Box(Modifier.fillMaxWidth().padding(top = 10.dp), contentAlignment = Alignment.TopCenter) {
                                    GradientButton("■ 红外序列发送中 · 点击立即停止 (${seq.done}/${seq.total})", onClick = { controller.stop(ir) }, danger = true)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
