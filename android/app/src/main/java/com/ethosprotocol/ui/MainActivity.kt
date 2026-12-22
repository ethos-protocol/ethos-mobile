package com.ethosprotocol.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ethosprotocol.BuildConfig
import com.ethosprotocol.security.SessionLockManager
import com.ethosprotocol.security.SignatureVerifier
import com.ethosprotocol.security.TamperWarningDialog
import com.ethosprotocol.security.shouldShowTamperWarning
import com.ethosprotocol.services.BiometricHelper
import com.ethosprotocol.services.PushTokenRegistrar
import com.ethosprotocol.services.VaultDeepLink
import com.ethosprotocol.services.VaultDeepLinkParser
import com.ethosprotocol.ui.screens.AuthScreen
import com.ethosprotocol.ui.screens.BeneficiaryAcceptanceScreen
import com.ethosprotocol.ui.screens.DebugInfoScreen
import com.ethosprotocol.ui.screens.DepositScreen
import com.ethosprotocol.ui.screens.NotificationDebugScreen
import com.ethosprotocol.ui.screens.NotificationPreferencesScreen
import com.ethosprotocol.ui.screens.VaultDeepLinkScreen
import com.ethosprotocol.ui.screens.VaultDetailScreen
import com.ethosprotocol.ui.screens.VaultListScreen
import com.ethosprotocol.ui.screens.WithdrawScreen
import com.ethosprotocol.ui.theme.EthosProtocolTheme
import com.ethosprotocol.ui.theme.SystemUiAppearance
import com.ethosprotocol.utils.StartupPerformance
import dagger.hilt.android.AndroidEntryPoint
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    // DeepLinkViewModel is scoped to this Activity and backed by SavedStateHandle, so both
    // pending deep-link fields survive configuration changes and process death/recreation.
    // Previously these were plain mutableStateOf fields on the Activity itself, which meant
    // a deep-link tap during authentication would be silently lost on process recreation. (#93)
    private val deepLinkViewModel: DeepLinkViewModel by viewModels()

    private var showPermissionRationale by mutableStateOf(false)
    private var showTamperWarning by mutableStateOf(false)

    private val firstFrameRendered = AtomicBoolean(false)

    private val authVm: AuthViewModel by viewModels()

    // Runs AppVersionChecker on startup (via its init block) and again on every
    // foreground resume below, so a forced-update gate published by the server
    // actually takes effect instead of only being reachable from AppModule's
    // provider with nothing ever calling check() (#920).
    private val appVersionVm: AppVersionCheckViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* result handled gracefully — denial does not break the app */ }

    @Inject lateinit var pushTokenRegistrar: PushTokenRegistrar

    // #234: retry a push-token registration that failed even after
    // PushTokenRegistrar's initial retries, rather than waiting indefinitely
    // for Firebase to redeliver the token.
    override fun onResume() {
        super.onResume()
        pushTokenRegistrar.retryPendingIfNeeded()
        appVersionVm.recheck()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        splashScreen.setKeepOnScreenCondition { !firstFrameRendered.get() }
        showTamperWarning = shouldShowTamperWarning(SignatureVerifier().verify(this))

        // Only handle the launch intent on a fresh start (savedInstanceState == null).
        // On recreation (config change or process death), SavedStateHandle already holds
        // the pending state — re-parsing the original launch intent would overwrite it.
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }

        setContent {
            val darkTheme = isSystemInDarkTheme()
            EthosProtocolTheme(darkTheme = darkTheme) {
                SystemUiAppearance(darkTheme = darkTheme)
                LaunchedEffect(Unit) {
                    StartupPerformance.markFirstFrame(this@MainActivity)
                    firstFrameRendered.set(true)
                }

                val beneficiaryAccept by deepLinkViewModel.pendingBeneficiaryAccept
                    .collectAsStateWithLifecycle()
                val vaultDeepLink by deepLinkViewModel.pendingVaultDeepLink
                    .collectAsStateWithLifecycle()
                val recoveryDeepLink by deepLinkViewModel.pendingRecoveryDeepLink
                    .collectAsStateWithLifecycle()

                if (showTamperWarning) {
                    TamperWarningDialog(onDismiss = { showTamperWarning = false })
                }

                NotificationPermissionEffect(
                    showRationale = showPermissionRationale,
                    onRationaleShown = { showPermissionRationale = false },
                    onRequestPermission = {
                        showPermissionRationale = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                )
                val versionStatus by appVersionVm.status.collectAsStateWithLifecycle()
                if (versionStatus is com.ethosprotocol.services.UpdateStatus.ForcedUpdate) {
                    // Forced update blocks the entire app — don't render navigation underneath.
                    AppVersionGate(vm = appVersionVm)
                } else {
                    Column(Modifier.fillMaxSize()) {
                        AppVersionGate(vm = appVersionVm)
                        Box(Modifier.weight(1f)) {
                            AppNavigation(
                                beneficiaryAccept = beneficiaryAccept,
                                vaultDeepLink = vaultDeepLink,
                                recoveryDeepLink = recoveryDeepLink,
                                onBeneficiaryAcceptConsumed = { deepLinkViewModel.consumeBeneficiaryAccept() },
                                onVaultDeepLinkConsumed = { deepLinkViewModel.consumeVaultDeepLink() },
                                onRecoveryDeepLinkConsumed = { deepLinkViewModel.consumeRecoveryDeepLink() }
                            )
                        }
                    }
                }
            }
        }

        requestNotificationPermissionIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    internal fun handleIncomingIntent(intent: Intent) {
        intent.data?.let { uri ->
            VaultDeepLinkParser.parseBeneficiaryAccept(uri)?.let {
                deepLinkViewModel.setPendingBeneficiaryAccept(it.vaultId to it.token)
                deepLinkViewModel.setPendingVaultDeepLink(null)
                deepLinkViewModel.consumeRecoveryDeepLink()
                return
            }
            VaultDeepLinkParser.parseRecoveryLink(uri)?.let {
                deepLinkViewModel.setPendingRecoveryDeepLink(it)
                deepLinkViewModel.setPendingBeneficiaryAccept(null)
                deepLinkViewModel.setPendingVaultDeepLink(null)
                return
            }
            VaultDeepLinkParser.parse(uri)?.let {
                deepLinkViewModel.setPendingVaultDeepLink(it)
                deepLinkViewModel.setPendingBeneficiaryAccept(null)
                deepLinkViewModel.consumeRecoveryDeepLink()
                return
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        when {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED -> Unit
            shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) ->
                showPermissionRationale = true
            else ->
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun NotificationPermissionEffect(
    showRationale: Boolean,
    onRationaleShown: () -> Unit,
    onRequestPermission: () -> Unit
) {
    if (showRationale) {
        AlertDialog(
            onDismissRequest = onRationaleShown,
            title = { Text("Stay Notified") },
            text = {
                Text(
                    "Ethos-Protocol needs notification permission to alert you before your vault " +
                    "expires and remind you to check in. Without it, reminders will not be delivered."
                )
            },
            confirmButton = {
                TextButton(onClick = onRequestPermission) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = onRationaleShown) { Text("Not now") }
            }
        )
    }
}

@Composable
private fun AppNavigation(
    beneficiaryAccept: Pair<String, String>?,
    vaultDeepLink: VaultDeepLink?,
    recoveryDeepLink: com.ethosprotocol.services.RecoveryDeepLink?,
    onBeneficiaryAcceptConsumed: () -> Unit,
    onVaultDeepLinkConsumed: () -> Unit,
    onRecoveryDeepLinkConsumed: () -> Unit
) {
    val navController = rememberNavController()
    val authVm: AuthViewModel = hiltViewModel()
    val authState by authVm.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current as FragmentActivity

    fun promptUnlock() {
        BiometricHelper(activity).authenticate(
            title = "Unlock Ethos-Protocol",
            subtitle = "Confirm it's you to continue",
            onSuccess = { authVm.unlock() },
            onError = { /* stays locked — the overlay's button lets the user retry */ }
        )
    }

    LaunchedEffect(authState.isLocked) {
        if (authState.isLocked) promptUnlock()
    }

    LaunchedEffect(authState.isAuthenticated) {
        if (authState.isAuthenticated) navController.navigate("vaults") { popUpTo("auth") { inclusive = true } }
        else navController.navigate("auth") { popUpTo("vaults") { inclusive = true } }
    }

    LaunchedEffect(beneficiaryAccept, authState.isAuthenticated) {
        if (beneficiaryAccept != null && authState.isAuthenticated) {
            val (vaultId, token) = beneficiaryAccept
            navController.navigate("accept/$vaultId/$token")
            onBeneficiaryAcceptConsumed()
        }
    }

    LaunchedEffect(vaultDeepLink, authState.isAuthenticated) {
        if (vaultDeepLink != null && authState.isAuthenticated) {
            navController.navigate(
                "vault/${vaultDeepLink.vaultId}/${vaultDeepLink.action.pathSegment}"
            )
            onVaultDeepLinkConsumed()
        }
    }

    LaunchedEffect(recoveryDeepLink) {
        if (recoveryDeepLink != null) {
            authVm.applyRecoveryDeepLinkToken(recoveryDeepLink.token)
            onRecoveryDeepLinkConsumed()
        }
    }

    // #964: Touch activity is tracked via the root composable pointer-input handler below.
    // Every screen in the NavHost benefits automatically — no per-screen handler needed.
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                // awaitPointerEventScope loops indefinitely; on any pointer down event
                // (tap, scroll, drag) record the activity to reset the inactivity clock.
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent()
                        SessionLockManager.recordActivity()
                    }
                }
            }
    ) {
        // #964: Any touch on the root composable resets the session inactivity clock.
        // Touch activity is tracked here so every screen benefits without each screen
        // needing its own handler. API request successes also call recordActivity() via
        // SessionLockManager.onRequestSucceeded() in ApiClient.
        NavHost(navController, startDestination = if (authState.isAuthenticated) "vaults" else "auth") {
            composable("auth") { AuthScreen(vm = authVm) }
            composable("vaults") {
                VaultListScreen(
                    onVaultClick = { vaultId -> navController.navigate("vault-detail/$vaultId") },
                    onDebugLogClick = if (BuildConfig.DEBUG) {
                        { navController.navigate("debug/notifications") }
                    } else null,
                    // #966: navigate to notification preferences from the Settings icon.
                    onNotificationPreferencesClick = { navController.navigate("settings/notifications") }
                )
            }
            composable("vault-detail/{vaultId}") { backStack ->
                val vaultId = backStack.arguments?.getString("vaultId") ?: return@composable
                VaultDetailScreen(
                    vaultId = vaultId,
                    onBack = { navController.popBackStack() }
                )
            }
            if (BuildConfig.DEBUG) {
                composable("debug/notifications") {
                    NotificationDebugScreen(onBack = { navController.popBackStack() })
                }
                composable("debug/info") {
                    DebugInfoScreen(onDismiss = { navController.popBackStack() })
                }
            }
            // #966: Notification preferences route — reachable from the Settings icon on the
            // vault list screen. Available in all build variants (not debug-only).
            composable("settings/notifications") {
                NotificationPreferencesScreen(onBack = { navController.popBackStack() })
            }
            composable("accept/{vaultId}/{token}") { backStack ->
                val vaultId = backStack.arguments?.getString("vaultId") ?: return@composable
                val token = backStack.arguments?.getString("token") ?: return@composable
                BeneficiaryAcceptanceScreen(
                    vaultId = vaultId,
                    token = token,
                    onAccepted = { navController.popBackStack() },
                    onDecline = { navController.popBackStack() }
                )
            }
            composable("vault/{vaultId}/{action}") { backStack ->
                val vaultId = backStack.arguments?.getString("vaultId") ?: return@composable
                val action = backStack.arguments?.getString("action") ?: return@composable
                VaultDeepLinkScreen(
                    vaultId = vaultId,
                    actionPath = action,
                    onDone = { navController.popBackStack() },
                    onDeposit = { id -> navController.navigate("deposit/$id") },
                    onWithdraw = { id -> navController.navigate("withdraw/$id/0") }
                )
            }
            // Deposit route: reached from VaultDeepLinkScreen (deposit action) or directly.
            composable("deposit/{vaultId}") { backStack ->
                val vaultId = backStack.arguments?.getString("vaultId") ?: return@composable
                DepositScreen(
                    vaultId = vaultId,
                    onDone = { navController.popBackStack() }
                )
            }
            // Withdraw route: vaultBalance is passed as a stroop-encoded Long string so the
            // WithdrawScreen can enforce the client-side balance guard without a separate
            // ViewModel load. The deep-link entry point passes 0 (balance unknown from the
            // push notification context); the UI displays the field but the server always
            // enforces the real balance server-side.
            composable("withdraw/{vaultId}/{vaultBalance}") { backStack ->
                val vaultId = backStack.arguments?.getString("vaultId") ?: return@composable
                val vaultBalance = backStack.arguments?.getString("vaultBalance")?.toLongOrNull() ?: 0L
                WithdrawScreen(
                    vaultId = vaultId,
                    vaultBalanceStroops = vaultBalance,
                    onDone = { navController.popBackStack() }
                )
            }
        }
    }
}
