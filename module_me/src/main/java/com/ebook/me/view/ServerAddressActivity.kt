package com.ebook.me.view

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ebook.api.config.ServerAddress
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonUiTokens
import com.ebook.me.R
import com.ebook.me.mvvm.viewmodel.AddressError
import com.ebook.me.mvvm.viewmodel.ServerAddressUi
import com.ebook.me.mvvm.viewmodel.SettingEffect
import com.ebook.me.mvvm.viewmodel.SettingIntent
import com.ebook.me.mvvm.viewmodel.SettingUiState
import com.ebook.me.mvvm.viewmodel.SettingViewModel
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

/** 地址变更后由进程级状态驱动重启提示，重建页面也不能绕过。 */
@AndroidEntryPoint
@Route(path = KeyCode.Me.SERVER_ADDRESS_PATH)
class ServerAddressActivity :
    BaseMviComposeActivity<SettingUiState, SettingIntent, SettingEffect, SettingViewModel>() {
    override val viewModel: SettingViewModel by viewModels()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.setting_server_address)
    }

    @Composable
    override fun PageContent(state: SettingUiState) {
        ServerAddressScreen(
            state = state.serverAddressState,
            onIntent = viewModel::dispatch,
            onRestartApp = { restartApp(this) },
        )
    }

    override suspend fun handleEffect(effect: SettingEffect) {
        when (effect) {
            is SettingEffect.ShowToast -> showToast(effect.text)
            SettingEffect.Finish -> finish()
        }
    }
}

@Composable
internal fun ServerAddressScreen(
    state: ServerAddressUi,
    onIntent: (SettingIntent) -> Unit,
    onRestartApp: () -> Unit,
) {
    var input by rememberSaveable(state.display) { mutableStateOf(state.display.orEmpty()) }
    var showResetConfirm by rememberSaveable { mutableStateOf(false) }
    val isBusy = state.saving
    val cleartextWarning = remember(input) { ServerAddress.parse(input)?.isCleartextToRemoteHost == true }

    BackHandler(enabled = isBusy || state.pendingRestart) { }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CommonUiTokens.pagePadding, vertical = 16.dp)
        ) {
            Text(
                text = stringResource(R.string.setting_server_address_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = input,
                onValueChange = {
                    input = it
                    if (state.error != null) onIntent(SettingIntent.DismissAddressNotice)
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = state.error != null,
                enabled = !isBusy,
                placeholder = { Text(stringResource(R.string.setting_server_address_placeholder)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                label = { Text(stringResource(R.string.setting_server_address)) },
                supportingText = {
                    Text(
                        when {
                            state.error == AddressError.WriteFailed -> stringResource(R.string.setting_server_address_save_failed)
                            state.error == AddressError.Invalid -> stringResource(R.string.setting_server_address_invalid)
                            isBusy -> stringResource(R.string.setting_server_address_saving)
                            else -> stringResource(R.string.setting_server_address_lan_note)
                        }
                    )
                },
            )
            if (cleartextWarning && state.error == null && !isBusy) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.setting_server_address_cleartext_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            LocalNetworkAccess(enabled = !isBusy)
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = { onIntent(SettingIntent.SaveServerAddress(input)) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !isBusy,
            ) {
                Text(stringResource(R.string.setting_server_address_save))
            }
            if (state.display != null) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showResetConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isBusy,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                ) {
                    Text(stringResource(R.string.setting_server_address_reset))
                }
            }
        }
    }

    if (state.confirmHttp != null) {
        ServerAddressConfirmDialog(
            title = stringResource(R.string.setting_server_address_confirm_http),
            message = stringResource(R.string.setting_server_address_cleartext_warning),
            action = stringResource(R.string.setting_server_address_accept_http),
            isBusy = isBusy,
            onConfirm = { onIntent(SettingIntent.ConfirmHttp) },
            onDismiss = { onIntent(SettingIntent.DismissAddressNotice) },
        )
    }
    if (showResetConfirm) {
        ServerAddressConfirmDialog(
            title = stringResource(R.string.setting_server_address_reset_confirm_title),
            message = stringResource(R.string.setting_server_address_reset_confirm_message),
            action = stringResource(R.string.setting_server_address_reset_confirm_action),
            isBusy = isBusy,
            onConfirm = {
                showResetConfirm = false
                onIntent(SettingIntent.ResetServerAddress)
            },
            onDismiss = { showResetConfirm = false },
        )
    }

    // 不可取消：旧地址下重新登录会把旧服务器的凭证带到新地址，没有「稍后」可言
    if (state.pendingRestart) {
        ServerAddressRestartDialog(onRestart = onRestartApp)
    }
}

/** 仅在用户选择访问局域网时申请，拒绝也不影响保存地址。 */
@Composable
private fun LocalNetworkAccess(enabled: Boolean) {
    if (Build.VERSION.SDK_INT < 37) return
    val context = LocalContext.current
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) Toast.makeText(context, R.string.setting_lan_denied, Toast.LENGTH_LONG).show()
    }
    if (!granted) {
        TextButton(onClick = { request.launch(permission) }, enabled = enabled) {
            Text(stringResource(R.string.setting_lan_allow))
        }
    }
}
