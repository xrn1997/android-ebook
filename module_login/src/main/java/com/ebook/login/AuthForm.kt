package com.ebook.login

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp

internal val AuthButtonHeight = 52.dp

@Composable
internal fun AuthForm(
    @StringRes subtitle: Int,
    @StringRes submitLabel: Int,
    onSubmit: () -> Unit,
    fields: @Composable () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        ) {
            Text(
                text = stringResource(subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { fields() }
            Spacer(Modifier.height(32.dp))
            Button(onClick = onSubmit, modifier = Modifier.fillMaxWidth().heightIn(min = AuthButtonHeight)) {
                Text(stringResource(submitLabel), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun EmailVerificationForm(
    @StringRes subtitle: Int,
    @StringRes submitLabel: Int,
    countdownSeconds: Int,
    onSendCode: (String) -> Unit,
    onSubmit: (String, String) -> Unit,
    extraFields: @Composable () -> Unit = {},
) {
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    AuthForm(subtitle, submitLabel, onSubmit = { onSubmit(email, code) }) {
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text(stringResource(R.string.print_email)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it },
            label = { Text(stringResource(R.string.print_verify_code)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            trailingIcon = {
                TextButton(onClick = { onSendCode(email) }, enabled = countdownSeconds <= 0) {
                    Text(
                        if (countdownSeconds > 0) stringResource(R.string.code_countdown, countdownSeconds)
                        else stringResource(R.string.get_verify_code),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        extraFields()
    }
}

@Composable
internal fun AuthPasswordField(@StringRes label: Int, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

internal class CodeCountdownProvider : PreviewParameterProvider<Int> {
    override val values = sequenceOf(0, 37)
    override fun getDisplayName(index: Int) = if (index == 0) "可发码" else "倒计时中"
}
