package com.github.tvbox.osc.mobile.ext.ssh

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
internal fun HostEditor(
    profile: HostProfile?,
    hasSavedPassword: Boolean,
    onDismiss: () -> Unit,
    onSave: (HostProfile, String, Boolean) -> Boolean,
) {
    val id = rememberSaveable { profile?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable { mutableStateOf(profile?.name.orEmpty()) }
    var host by rememberSaveable { mutableStateOf(profile?.host.orEmpty()) }
    var port by rememberSaveable { mutableStateOf((profile?.port ?: 22).toString()) }
    var user by rememberSaveable { mutableStateOf(profile?.user.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var rememberPassword by rememberSaveable { mutableStateOf(true) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var group by rememberSaveable { mutableStateOf(profile?.group.orEmpty()) }
    var macAddress by rememberSaveable { mutableStateOf(profile?.macAddress.orEmpty()) }
    var favorite by rememberSaveable { mutableStateOf(profile?.favorite ?: false) }
    var attemptedSave by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val dirty = name != profile?.name.orEmpty() || host != profile?.host.orEmpty() ||
        port != (profile?.port ?: 22).toString() || user != profile?.user.orEmpty() ||
        group != profile?.group.orEmpty() || macAddress != profile?.macAddress.orEmpty() ||
        favorite != (profile?.favorite ?: false) || password.isNotEmpty() || !rememberPassword
    fun validationError(): String? = profileError(name, host, port, user)
        ?: (if (group.any(Char::isISOControl)) "分组不能包含控制字符" else null)
        ?: macAddressError(macAddress)
    val error = if (attemptedSave) validationError() ?: saveError else null
    val back = {
        focus.clearFocus()
        if (dirty) confirmDiscard = true else onDismiss()
    }
    val save = {
        focus.clearFocus()
        attemptedSave = true
        if (validationError() == null) {
            val draft = HostProfile(
                id = id, name = name.trim(), host = host.trim(), port = port.trim().toInt(),
                user = user.trim(), group = group.trim(), macAddress = macAddress.trim(), favorite = favorite,
            )
            if (onSave(draft, password, rememberPassword)) {
                password = ""
                onDismiss()
            } else {
                saveError = "上次保存失败，请重试"
            }
        }
    }
    BackHandler(onBack = back)
    val palette = sshPalette()
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        HostToolbar(if (profile == null) "添加主机" else "编辑主机", back) {
            SshButton(text = "保存", onClick = save, enabled = profile == null || dirty || saveError != null, height = 40.dp)
        }
        if (error != null) {
            Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, horizontalArrangement = Arrangement.Center) {
                Text(error, Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    color = palette.bad, style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SshSectionTitle("基本信息")
            SshCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HostField("主机名称", name, { name = it }, icon = Icons.Rounded.Dns)
                    HostField("主机地址", host, { host = it }, keyboardType = KeyboardType.Uri, icon = Icons.Rounded.Hub)
                    HostField("端口", port, { port = it }, keyboardType = KeyboardType.Number, icon = Icons.Rounded.Numbers)
                }
            }
            SshSectionTitle("登录凭据")
            SshCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HostField("用户名", user, { user = it }, placeholder = "例如 root", icon = Icons.Rounded.Person)
                    PasswordField(password, onChange = { password = it }, hasSavedPassword = hasSavedPassword && rememberPassword && profile != null &&
                        profile.user == user.trim() && profile.port == port.trim().toIntOrNull() && hostKey(profile.host) == hostKey(host))
                    HostSwitch("在此设备保存密码", rememberPassword, { rememberPassword = it },
                        hint = if (rememberPassword) null else "保存后，输入的密码仅供下一次连接使用。")
                }
            }
            SshSectionTitle("其他")
            SshCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HostField("分组（可选）", group, { group = it }, icon = Icons.Rounded.Category)
                    HostField("MAC 地址（可选，用于网络唤醒）", macAddress, { macAddress = it },
                        placeholder = "AA:BB:CC:DD:EE:FF", imeAction = ImeAction.Done, icon = Icons.Rounded.Hub)
                    HostSwitch("收藏主机", favorite, { favorite = it },
                        icon = if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃未保存的更改？") },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") } },
            confirmButton = { TextButton(onClick = onDismiss) { Text("放弃更改", color = MaterialTheme.colorScheme.error) } },
        )
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, hasSavedPassword: Boolean) {
    var visible by remember { mutableStateOf(false) }
    val mask = remember { PasswordVisualTransformation() }
    // Keep the text field's internal editing state out of Android's saved instance state as well.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        OutlinedTextField(
            value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
            label = { Text("密码") }, shape = RoundedCornerShape(12.dp), singleLine = true,
            supportingText = if (hasSavedPassword) ({ Text("留空保留已保存密码") }) else null,
            visualTransformation = if (visible) VisualTransformation.None else mask,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next,
                autoCorrectEnabled = false),
            trailingIcon = {
                androidx.compose.material3.IconButton(onClick = { visible = !visible }, modifier = Modifier.size(48.dp)) {
                    Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        if (visible) "隐藏密码" else "显示密码")
                }
            },
        )
    }
}

@Composable
private fun HostSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null, icon: ImageVector? = null) {
    val palette = sshPalette()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .sshRowClick(onClick = { onChange(!checked) })
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = palette.secondary, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, color = palette.label, style = MaterialTheme.typography.bodyLarge)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall, color = palette.secondary)
        }
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun HostField(
    label: String, value: String, onChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Next,
    placeholder: String? = null, hint: String? = null, icon: ImageVector? = null,
) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = Modifier.fillMaxWidth(),
        label = { Text(label) }, shape = RoundedCornerShape(12.dp), singleLine = true,
        placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = icon?.let { { Icon(it, null, modifier = Modifier.size(18.dp)) } },
        supportingText = hint?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
    )
}
