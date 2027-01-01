package com.ebook.me.library

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.ebook.api.config.ServerAddress
import com.ebook.api.library.LibraryKey
import com.ebook.api.service.user.MissingPayloadException
import com.ebook.common.R as CommonR
import com.ebook.common.event.KeyCode
import com.ebook.common.ui.CommonCard
import com.ebook.common.ui.CommonItemCard
import com.ebook.common.ui.CommonUiTokens
import com.ebook.common.ui.EmptyState
import com.ebook.common.ui.SectionLabel
import com.ebook.common.ui.preview.AppPreview
import com.ebook.common.util.reportFailure
import com.ebook.me.R
import com.therouter.TheRouter
import com.therouter.router.Route
import com.xrn1997.common.mvi.compose.BaseMviComposeActivity
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
@Route(path = KeyCode.Me.LIBRARY_ACCESS_PATH)
class LibraryAccessActivity :
    BaseMviComposeActivity<LibraryAccessState, LibraryAccessIntent, LibraryAccessEffect, LibraryAccessViewModel>() {
    override val viewModel: LibraryAccessViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        toolbarTitle.value = getString(R.string.library_access_title)
    }

    @Composable
    override fun PageContent(state: LibraryAccessState) {
        key(state.sessionId) { SessionContent(state) }
    }

    @Composable
    private fun SessionContent(state: LibraryAccessState) {
        // 仅保留一次选择对应的会话标识，进程重建和同账号重登都不能复用旧的输出位置。
        var pickerSession by rememberSaveable { mutableStateOf<String?>(null) }
        val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val session = pickerSession
            pickerSession = null
            if (uri != null && session == state.sessionId) {
                viewModel.dispatch(LibraryAccessIntent.Export(session, uri))
            }
        }
        LibraryAccessScreen(
            state = state,
            send = viewModel::dispatch,
            onConfigure = { TheRouter.build(KeyCode.Me.SERVER_ADDRESS_PATH).navigation(this) },
            onLogin = { TheRouter.build(KeyCode.Login.LOGIN_PATH).navigation(this) },
            onExport = export@{
                if (state.sessionId != viewModel.uiState.value.sessionId || pickerSession != null) return@export
                pickerSession = state.sessionId
                try {
                    create.launch("ebook-library.zip")
                } catch (failure: Exception) {
                    pickerSession = null
                    reportFailure(TAG, failure, getString(R.string.library_access_picker_failed)) { showToast(it) }
                }
            },
        )
    }

    override suspend fun handleEffect(effect: LibraryAccessEffect) {
        when (effect) {
            LibraryAccessEffect.Revoked -> showToast(getString(R.string.library_access_revoked))
            LibraryAccessEffect.MissingPassword -> showToast(getString(R.string.library_access_missing_password))
            LibraryAccessEffect.Exported -> showToast(getString(R.string.library_access_exported))
            is LibraryAccessEffect.Failure -> {
                val message = when (effect.operation) {
                    AccessOperation.LOAD -> R.string.library_access_load_failed
                    AccessOperation.ISSUE -> if (effect.cause is MissingPayloadException) {
                        R.string.library_access_missing_password
                    } else {
                        R.string.library_access_issue_failed
                    }
                    AccessOperation.REVOKE -> R.string.library_access_revoke_failed
                    AccessOperation.EXPORT -> R.string.library_access_export_failed
                }
                reportFailure(TAG, effect.cause, getString(message)) { showToast(it) }
            }
        }
    }
}

@Composable
private fun LibraryAccessScreen(
    state: LibraryAccessState,
    send: (LibraryAccessIntent) -> Unit,
    onConfigure: () -> Unit,
    onLogin: () -> Unit,
    onExport: () -> Unit,
) {
    val catalog = state.catalog
    if (state.needsServer || state.userId <= 0L) {
        EmptyState(
            icon = Icons.Outlined.Key,
            title = stringResource(if (state.needsServer) R.string.library_access_setup else R.string.library_access_login),
            modifier = Modifier.fillMaxSize().padding(CommonUiTokens.pagePadding),
            actionText = stringResource(if (state.needsServer) R.string.setting_server_address else R.string.me_login_now),
            onAction = if (state.needsServer) onConfigure else onLogin,
        )
        return
    }
    var creating by remember(state.sessionId) { mutableStateOf(false) }
    var revoking by remember(state.sessionId) { mutableStateOf<LibraryKey?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(CommonUiTokens.pagePadding),
        verticalArrangement = Arrangement.spacedBy(CommonUiTokens.sectionSpacing),
    ) {
        item {
            SectionLabel(stringResource(R.string.library_access_opds))
            CommonCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(CommonUiTokens.pagePadding),
                    verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
                ) {
                    if (catalog == null) {
                        Hint(R.string.library_access_simulated)
                    } else {
                        SelectionContainer { Text(catalog, color = MaterialTheme.colorScheme.primary) }
                        Text(stringResource(R.string.library_access_basic), style = MaterialTheme.typography.bodyMedium)
                        Hint(R.string.library_access_scope)
                    }
                    if (state.address?.isCleartextToRemoteHost == true) {
                        Text(
                            stringResource(R.string.library_access_cleartext),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(onClick = { creating = true }, enabled = !state.keyBusy && !state.loadFailed) {
                        Text(stringResource(R.string.library_access_create))
                    }
                }
            }
        }
        item {
            SectionLabel(stringResource(R.string.library_access_backup))
            CommonCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(CommonUiTokens.pagePadding),
                    verticalArrangement = Arrangement.spacedBy(CommonUiTokens.listSpacing),
                ) {
                    Text(stringResource(R.string.library_access_contents), style = MaterialTheme.typography.bodyMedium)
                    Hint(R.string.library_access_private)
                    if (state.exporting) LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = onExport, enabled = !state.exporting) {
                        Text(stringResource(if (state.exporting) R.string.library_access_exporting else R.string.library_access_export))
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(stringResource(R.string.library_access_keys), Modifier.weight(1f))
                TextButton(onClick = { send(LibraryAccessIntent.Refresh) }, enabled = !state.keyBusy) {
                    Text(stringResource(R.string.library_access_refresh))
                }
            }
            if (state.keyBusy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (state.loadFailed || state.keys.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.Key,
                    title = stringResource(if (state.loadFailed) R.string.library_access_load_failed else R.string.library_access_empty),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        items(state.keys, key = { it.id }) { key ->
            CommonItemCard(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(key.name, style = MaterialTheme.typography.titleMedium)
                        Text(key.createdAt, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { revoking = key }, enabled = !state.keyBusy) {
                        Text(stringResource(R.string.library_access_revoke), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    if (creating) {
        IssueDialog(
            onDismiss = { creating = false },
            onIssue = {
                creating = false
                send(LibraryAccessIntent.Issue(state.sessionId, it))
            },
        )
    }
    revoking?.let { key ->
        AlertDialog(
            onDismissRequest = { revoking = null },
            title = { Text(stringResource(R.string.library_access_revoke_title, key.name)) },
            text = { Text(stringResource(R.string.library_access_revoke_message)) },
            confirmButton = {
                TextButton(onClick = {
                    revoking = null
                    send(LibraryAccessIntent.Revoke(state.sessionId, key.id))
                }) { Text(stringResource(R.string.library_access_revoke), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { revoking = null }) { Text(stringResource(CommonR.string.cancel)) }
            },
        )
    }
    state.password?.let { password ->
        val dismiss = { send(LibraryAccessIntent.DismissPassword(password)) }
        AlertDialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn, dismissOnClickOutside = false),
            title = { Text(stringResource(R.string.library_access_password)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(CommonUiTokens.sectionSpacing),
                ) {
                    Text(stringResource(R.string.library_access_password_hint))
                    SelectionContainer {
                        Text(password.value, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.library_access_close)) }
            },
        )
    }
}

@Composable
private fun Hint(text: Int) {
    Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun IssueDialog(onDismiss: () -> Unit, onIssue: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    val name = opdsKeyName(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_access_create)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.library_access_name)) },
                supportingText = { Text(stringResource(R.string.library_access_name_hint)) },
                singleLine = true,
                isError = input.isNotEmpty() && name == null,
            )
        },
        confirmButton = {
            TextButton(onClick = { name?.let(onIssue) }, enabled = name != null) {
                Text(stringResource(R.string.library_access_create))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CommonR.string.cancel)) }
        },
    )
}

@PreviewLightDark
@Composable
private fun LibraryAccessPreview() {
    AppPreview {
        LibraryAccessScreen(
            state = LibraryAccessState(
                userId = 1,
                address = ServerAddress("https", "books.example.org", 443),
                keys = listOf(LibraryKey(1, "墨水屏阅读器", "2026-12-01")),
            ),
            send = {}, onConfigure = {}, onLogin = {}, onExport = {},
        )
    }
}
