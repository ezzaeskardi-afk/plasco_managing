package ir.plasco.managing.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.NavType
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ir.plasco.managing.data.AppContainer
import ir.plasco.managing.model.ID
import ir.plasco.managing.ui.screens.DataScreen
import ir.plasco.managing.ui.screens.HomeScreen
import ir.plasco.managing.ui.screens.MoreScreen
import ir.plasco.managing.ui.screens.MovementScreen
import ir.plasco.managing.ui.screens.MovementsScreen
import ir.plasco.managing.ui.screens.ProductFormScreen
import ir.plasco.managing.ui.screens.ProductsScreen
import ir.plasco.managing.ui.screens.StockTakeScreen
import ir.plasco.managing.ui.theme.ApplyAppNightMode
import ir.plasco.managing.ui.theme.PlascoTheme
import kotlinx.coroutines.launch

/** مسیرهای برنامه (همان کاره‌ای که HashRouter نسخهٔ وب می‌کرد). */
object Routes {
    const val Home = "home"
    const val Products = "products"
    const val ProductsFiltered = "products?location={locationId}&brand={brandId}&category={categoryId}"
    const val ProductNew = "products/new"
    const val ProductEdit = "products/{id}"
    const val Movements = "movements"
    const val MovementNew = "movements/new?productId={productId}&type={type}"
    const val StockTake = "stocktake"
    const val More = "more"
    const val Data = "more/data"

    fun productEdit(id: ID) = "products/$id"

    /** کالاها با فیلتر آماده — کلیک روی ردیف‌های «مکان/برند/دسته» خانه به اینجا می‌رسد. */
    fun productsFiltered(locationId: String? = null, brandId: String? = null, categoryId: String? = null): String {
        val query = buildList {
            if (!locationId.isNullOrEmpty()) add("location=$locationId")
            if (!brandId.isNullOrEmpty()) add("brand=$brandId")
            if (!categoryId.isNullOrEmpty()) add("category=$categoryId")
        }
        return if (query.isEmpty()) Products else "products?" + query.joinToString("&")
    }

    fun movementNew(productId: ID? = null, type: String? = null): String {
        val query = buildList {
            if (!productId.isNullOrEmpty()) add("productId=$productId")
            if (!type.isNullOrEmpty()) add("type=$type")
        }
        return if (query.isEmpty()) "movements/new" else "movements/new?" + query.joinToString("&")
    }
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer تزریق نشده") }

/** پیام کوتاه پایین صفحه (همان توست نسخهٔ وب). */
val LocalShowMessage = staticCompositionLocalOf<(String) -> Unit> { {} }

private data class Tab(val route: String, val label: String, val icon: ImageVector)

@Composable
fun AppRoot(container: AppContainer) {
    val settings by container.hub.settings.collectAsStateWithLifecycle()
    val loaded by container.hub.loaded.collectAsStateWithLifecycle()
    var bootError by remember { mutableStateOf<Throwable?>(null) }

    LaunchedEffect(Unit) {
        try {
            container.boot()
        } catch (error: Throwable) {
            bootError = error
        }
    }

    // Same rule as the web provider: turning the lock off must also end the
    // unlocked session, so re-enabling it starts locked.
    LaunchedEffect(settings.costLockEnabled) {
        if (!settings.costLockEnabled) container.costLock.lock()
    }

    PlascoTheme(mode = settings.theme, textScale = settings.textScale) {
        // Save the chosen night mode in the OS too, so the *next* cold start's
        // launch window and Android 12+ splash use values-night (or values)
        // before Compose has read the settings row. Wait until the row is loaded;
        // otherwise the default "system" would overwrite a saved "dark" first.
        ApplyAppNightMode(mode = settings.theme, enabled = loaded)
        val navController = rememberNavController()
        val snackbar = remember { SnackbarHostState() }
        val scope = rememberCoroutineScope()
        val showMessage: (String) -> Unit = { message ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message)
            }
        }

        androidx.compose.runtime.CompositionLocalProvider(
            LocalAppContainer provides container,
            LocalShowMessage provides showMessage,
        ) {
            Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                val failure = bootError
                if (failure != null) {
                    BootErrorScreen(
                        error = failure,
                        canReset = container.canResetAfterBootFailure(failure),
                        onRecovered = { bootError = null },
                    )
                } else {
                    // پوسته (نوار پایین و Scaffold) از همان فریم اول می‌آید؛ فقط
                    // محتوا تا خواندن داده صبر می‌کند. قبلاً کل صفحه یک متن
                    // «در حال بارگذاری» بود و برنامه دیر شروع‌شده به نظر می‌رسید.
                    val backStackEntry by navController.currentBackStackEntryAsState()
                    val route = backStackEntry?.destination?.route
                    Scaffold(
                        snackbarHost = { SnackbarHost(snackbar) },
                        bottomBar = { BottomBar(navController, route) },
                    ) { padding ->
                        if (!loaded) {
                            BootSkeleton(Modifier.padding(padding))
                        } else {
                            NavHost(
                                navController = navController,
                                startDestination = Routes.Home,
                                // edge-to-edge means `adjustResize` no longer shrinks
                                // the window; without imePadding the soft keyboard
                                // covered the focused field and the save button. The
                                // padding from Scaffold is consumed first so the IME
                                // inset is not added on top of the bottom bar twice.
                                modifier = Modifier
                                    .padding(padding)
                                    .consumeWindowInsets(padding)
                                    .imePadding(),
                                // پیش‌فرضِ navigation-compose یک محو شدن ۷۰۰ میلی‌ثانیه‌ای است که
                                // جابه‌جایی بین تب‌ها را کند نشان می‌دهد؛ محو کوتاه ۱۵۰ms همان
                                // حس «فوری» را می‌دهد و هدفِ جابه‌جایی سریع بین صفحه‌ها را می‌رساند.
                                enterTransition = { fadeIn(tween(150)) },
                                exitTransition = { fadeOut(tween(150)) },
                                popEnterTransition = { fadeIn(tween(150)) },
                                popExitTransition = { fadeOut(tween(150)) },
                            ) {
                            composable(Routes.Home) {
                                HomeScreen(
                                    onOpenProduct = { id -> navController.navigate(Routes.productEdit(id)) },
                                    onNewProduct = { navController.navigate(Routes.ProductNew) },
                                    onNewMovement = { type -> navController.navigate(Routes.movementNew(type = type)) },
                                    onOpenMovements = { navController.navigate(Routes.Movements) },
                                    onOpenBackup = { navController.navigate(Routes.Data) },
                                    onOpenFiltered = { location, brand, category ->
                                        navController.navigate(Routes.productsFiltered(location, brand, category))
                                    },
                                )
                            }
                            composable(Routes.Products) {
                                ProductsScreen(
                                    onOpenProduct = { id -> navController.navigate(Routes.productEdit(id)) },
                                    onNewProduct = { navController.navigate(Routes.ProductNew) },
                                )
                            }
                            composable(
                                route = Routes.ProductsFiltered,
                                arguments = listOf(
                                    navArgument("locationId") { type = NavType.StringType; defaultValue = "" },
                                    navArgument("brandId") { type = NavType.StringType; defaultValue = "" },
                                    navArgument("categoryId") { type = NavType.StringType; defaultValue = "" },
                                ),
                            ) { entry ->
                                ProductsScreen(
                                    onOpenProduct = { id -> navController.navigate(Routes.productEdit(id)) },
                                    onNewProduct = { navController.navigate(Routes.ProductNew) },
                                    initialLocationId = entry.arguments?.getString("locationId").orEmpty(),
                                    initialBrandId = entry.arguments?.getString("brandId").orEmpty(),
                                    initialCategoryId = entry.arguments?.getString("categoryId").orEmpty(),
                                )
                            }
                            composable(Routes.ProductNew) {
                                ProductFormScreen(
                                    productId = null,
                                    onDone = { navController.popBackStack() },
                                )
                            }
                            composable(
                                route = Routes.ProductEdit,
                                arguments = listOf(navArgument("id") { type = NavType.StringType }),
                            ) { entry ->
                                ProductFormScreen(
                                    productId = entry.arguments?.getString("id"),
                                    onDone = { navController.popBackStack() },
                                )
                            }
                            composable(Routes.Movements) {
                                MovementsScreen(
                                    onNewMovement = { navController.navigate(Routes.movementNew()) },
                                    onOpenProduct = { id -> navController.navigate(Routes.productEdit(id)) },
                                )
                            }
                            composable(
                                route = Routes.MovementNew,
                                arguments = listOf(
                                    navArgument("productId") { type = NavType.StringType; defaultValue = "" },
                                    navArgument("type") { type = NavType.StringType; defaultValue = "" },
                                ),
                            ) { entry ->
                                MovementScreen(
                                    initialProductId = entry.arguments?.getString("productId").orEmpty(),
                                    initialType = entry.arguments?.getString("type").orEmpty(),
                                    onDone = { navController.popBackStack() },
                                )
                            }
                            composable(Routes.StockTake) {
                                StockTakeScreen(onBack = { navController.popBackStack() })
                            }
                            composable(Routes.More) {
                                MoreScreen(
                                    onOpenStockTake = { navController.navigate(Routes.StockTake) },
                                    onOpenData = { navController.navigate(Routes.Data) },
                                )
                            }
                            composable(Routes.Data) {
                                DataScreen(onBack = { navController.popBackStack() })
                            }
                        }
                    }
                }
            }
        }
    }
}
}

@Composable
private fun BottomBar(navController: NavHostController, route: String?) {
    val tabs = listOf(
        Tab(Routes.Home, Fa.nav.home, Icons.Filled.Home),
        Tab(Routes.Products, Fa.nav.products, Icons.Filled.ShoppingCart),
        Tab(Routes.MovementNew, Fa.nav.add, Icons.Filled.Add),
        Tab(Routes.Movements, Fa.nav.movements, Icons.AutoMirrored.Filled.List),
        Tab(Routes.More, Fa.nav.more, Icons.Filled.Menu),
    )
    NavigationBar {
        tabs.forEach { tab ->
            val selected = when (tab.route) {
                Routes.Products ->
                    route?.startsWith(Routes.Products) == true
                Routes.MovementNew -> route?.startsWith(Routes.MovementNew) == true
                Routes.More -> route == Routes.More || route == Routes.Data
                else -> route == tab.route
            }
            NavigationBarItem(
                selected = selected,
                onClick = {
                    // پوستهٔ فوری، نوار پایین را قبل از setGraph شدن NavHost نشان
                    // می‌دهد؛ تپ در همان فریم اول قبلاً با getGraph کرش می‌کرد.
                    val startId = runCatching {
                        navController.graph.findStartDestination().id
                    }.getOrNull() ?: return@NavigationBarItem
                    if (tab.route == Routes.MovementNew) {
                        // روی خود فرم حرکت، تپ دوباره نباید ورودی‌های نیمه‌کاره را
                        // پاک کند.
                        if (route?.startsWith(Routes.MovementNew) == true) return@NavigationBarItem
                        // «ثبت» مثل بقیهٔ تب‌ها اول پشتهٔ تب فعلی را با ذخیرهٔ
                        // وضعیتش کنار می‌گذارد. قبلاً این تب popUpTo نداشت و فرم
                        // حرکت را روی پشتهٔ «کالاها» سوار می‌کرد؛ بعد تپ «کالاها»
                        // همان پشتهٔ ذخیره‌شده را با فرم حرکت در بالا برمی‌گرداند
                        // و نوار پایین «قفل‌شده» به نظر می‌رسید. restoreState ندارد
                        // تا هر بار فرم تازه باز شود.
                        navController.navigate(Routes.movementNew()) {
                            popUpTo(startId) { saveState = true }
                            launchSingleTop = true
                        }
                    } else {
                        // هر تب وضعیت خودش (اسکرول و جست‌وجو) را نگه می‌دارد؛
                        // برگشت به تب قبلی همان لحظه می‌آید، نه از صفر.
                        navController.navigate(tab.route) {
                            popUpTo(startId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
                icon = { Icon(tab.icon, contentDescription = tab.label) },
                label = { Text(tab.label) },
            )
        }
    }
}

@Composable
private fun BootErrorScreen(error: Throwable, canReset: Boolean, onRecovered: () -> Unit) {
    val container = LocalAppContainer.current
    val scope = rememberCoroutineScope()
    var confirmReset by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var resetError by remember { mutableStateOf<String?>(null) }
    val message = when (error) {
        is ir.plasco.managing.data.DatabaseDowngradeException ->
            Fa.errors.downgrade
                .replace("{old}", error.oldVersion.toString())
                .replace("{new}", error.newVersion.toString())
        else -> error.message ?: Fa.errors.failed
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        Text(Fa.errors.title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (canReset) {
            Spacer(Modifier.height(16.dp))
            Text(
                Fa.errors.resetHint,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            androidx.compose.material3.OutlinedButton(
                enabled = !busy,
                onClick = { confirmReset = true },
            ) { Text(Fa.errors.resetData) }
            resetError?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
            if (busy) {
                Spacer(Modifier.height(8.dp))
                Text(Fa.errors.resetting, style = MaterialTheme.typography.labelMedium)
            }
        }
    }

    if (confirmReset) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { if (!busy) confirmReset = false },
            title = { Text(Fa.errors.resetTitle) },
            text = { Text(Fa.errors.resetBody) },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirmReset = false
                        busy = true
                        resetError = null
                        scope.launch {
                            try {
                                container.resetDatabaseAndBoot()
                                onRecovered()
                            } catch (recovery: Throwable) {
                                resetError = recovery.message ?: Fa.errors.failed
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text(Fa.errors.resetData) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { confirmReset = false }) { Text(Fa.common.cancel) }
            },
        )
    }
}

/**
 * اسکلتِ سادهٔ صفحه تا وقتی داده از دیتابیس خوانده می‌شود؛ نوار پایین و پوسته
 * همان موقع دیده می‌شوند، پس برنامه «زود باز شده» به نظر می‌رسد.
 */
@Composable
private fun BootSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().height(112.dp),
        ) {}
        repeat(3) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) {}
        }
    }
}
