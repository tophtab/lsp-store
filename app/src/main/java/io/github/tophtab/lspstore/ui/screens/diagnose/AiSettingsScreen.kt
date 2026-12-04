package io.github.tophtab.lspstore.ui.screens.diagnose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.tophtab.lspstore.R
import io.github.tophtab.lspstore.data.ai.AiClient
import io.github.tophtab.lspstore.data.ai.AiConfigStore
import io.github.tophtab.lspstore.ui.LocalAppContainer
import io.github.tophtab.lspstore.ui.design.KomiButton
import io.github.tophtab.lspstore.ui.design.KomiButtonVariant
import io.github.tophtab.lspstore.ui.design.KomiConstrainedContent
import io.github.tophtab.lspstore.ui.design.KomiText
import io.github.tophtab.lspstore.ui.design.KomiTopBar
import io.github.tophtab.lspstore.ui.theme.KomiTextRole
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val store = container.aiConfig
    val initial = remember { store.load() }
    var base by remember { mutableStateOf(initial.baseUrl) }
    var model by remember { mutableStateOf(initial.model) }
    // The stored key is never shown; an empty field keeps it.
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(if (initial.ready) "已配置：${initial.maskedKey}" else "未配置") }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save(): AiConfigStore.Config {
        val current = store.load()
        val config = AiConfigStore.Config(
            baseUrl = base.ifBlank { AiConfigStore.DEFAULT_BASE },
            model = model.ifBlank { AiConfigStore.DEFAULT_MODEL },
            key = key.ifBlank { current.key },
        )
        store.save(config)
        key = ""
        status = if (config.ready) "已保存：${config.maskedKey}" else "已保存（还没有 Key）"
        return config
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            KomiTopBar(
                title = "AI 设置",
                onBack = onBack,
                backContentDescription = stringResource(R.string.action_back),
            )
        },
    ) { innerPadding ->
        KomiConstrainedContent(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KomiText(
                    text = "模块页的「通俗解释」「适合我的手机吗」「AI 总结反馈」都用这里的大模型。默认 DeepSeek；任何兼容 OpenAI 接口的服务都能填（通义、Kimi、OpenAI…）。在群星面板「密钥」里保存 DeepSeek Key 也会自动推到这里。",
                    role = KomiTextRole.Body,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KomiText(text = status, role = KomiTextRole.Label)
                OutlinedTextField(
                    value = base,
                    onValueChange = { base = it },
                    label = { Text("接口地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("API Key（留空 = 不修改）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KomiButton(onClick = { save() }, label = "保存")
                    KomiButton(
                        onClick = {
                            save()
                            scope.launch {
                                testing = true
                                status = "测试中…"
                                try {
                                    val started = System.currentTimeMillis()
                                    AiClient(store).chat("你是测试助手。", "只回复两个字：能用", maxTokens = 10)
                                    status = "能用（${System.currentTimeMillis() - started} ms）"
                                } catch (c: CancellationException) {
                                    throw c
                                } catch (e: Exception) {
                                    status = e.message ?: "测试失败"
                                } finally {
                                    testing = false
                                }
                            }
                        },
                        label = "保存并测试",
                        variant = KomiButtonVariant.Outline,
                        loading = testing,
                        enabled = !testing,
                    )
                }
            }
        }
    }
}
