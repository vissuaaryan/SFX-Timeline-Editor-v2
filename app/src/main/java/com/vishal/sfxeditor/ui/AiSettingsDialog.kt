package com.vishal.sfxeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vishal.sfxeditor.AiApiClient
import com.vishal.sfxeditor.AiApiConfig
import com.vishal.sfxeditor.AiApiResult
import kotlinx.coroutines.launch

/**
 * Universal AI API Settings + Performance Diagnostics Sheet/Dialog.
 * Users can plug in ANY AI provider (Gemini, OpenAI, OpenRouter, Groq, DeepSeek, or Custom Base URL)
 * for lightweight helper tasks (JSON syntax repair, Mix Coach tips, Smart Missing-SFX matching).
 */
@Composable
fun AiApiSettingsDialog(
    currentConfig: AiApiConfig,
    onSave: (AiApiConfig) -> Unit,
    onClearKey: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(currentConfig.enabled) }
    var provider by remember { mutableStateOf(currentConfig.provider) }
    var apiKey by remember { mutableStateOf(currentConfig.apiKey) }
    var baseUrl by remember { mutableStateOf(currentConfig.baseUrl) }
    var model by remember { mutableStateOf(currentConfig.model) }
    var showKey by remember { mutableStateOf(false) }

    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    val runtime = Runtime.getRuntime()
    val usedRamMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)).coerceAtLeast(1)
    val maxRamMb = (runtime.maxMemory() / (1024 * 1024)).coerceAtLeast(1)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.SurfaceElevated,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.SmartToy, null, tint = StudioColors.ElectricCyan)
                Column {
                    Text("AI API & Studio Settings", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextPrimary)
                    Text(
                        if (enabled && apiKey.isNotBlank()) "Connected Mode (Light Helper Tasks Only)" else "100% Local-Only Offline Mode",
                        fontSize = 11.sp,
                        color = if (enabled && apiKey.isNotBlank()) StudioColors.SuccessGreen else StudioColors.TextSecondary
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Enable / Disable Switch
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Enable AI Helper API", color = StudioColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                // 1-Tap Provider Presets
                Text("1-TAP PROVIDER PRESETS", color = StudioColors.NeonPinkSoft, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AssistChip(
                        onClick = {
                            provider = "gemini"
                            baseUrl = "https://generativelanguage.googleapis.com/v1beta/models"
                            model = "gemini-2.5-flash"
                        },
                        label = { Text("Gemini", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = {
                            provider = "openai_compat"
                            baseUrl = "https://api.openai.com/v1"
                            model = "gpt-4o-mini"
                        },
                        label = { Text("OpenAI", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = {
                            provider = "openai_compat"
                            baseUrl = "https://openrouter.ai/api/v1"
                            model = "google/gemini-2.0-flash-001"
                        },
                        label = { Text("OpenRouter", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = {
                            provider = "openai_compat"
                            baseUrl = "https://api.groq.com/openai/v1"
                            model = "llama-3.3-70b-versatile"
                        },
                        label = { Text("Groq", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = {
                            provider = "openai_compat"
                            baseUrl = "https://api.deepseek.com/v1"
                            model = "deepseek-chat"
                        },
                        label = { Text("DeepSeek", fontSize = 11.sp) }
                    )
                }

                // API Key Input
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("API Key") },
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility, null, modifier = Modifier.size(18.dp))
                        }
                    }
                )

                // Base URL Input
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("Base URL / Endpoint") }
                )

                // Model Name Input
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    label = { Text("Model Name (e.g. gemini-2.5-flash)") }
                )

                // Test Connection Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                testing = true
                                testMessage = "Testing..."
                                val cfg = AiApiConfig(true, provider, apiKey, baseUrl, model)
                                when (val res = AiApiClient.testConnection(cfg)) {
                                    is AiApiResult.Success -> {
                                        testOk = true
                                        testMessage = "Connected! Ready for helper tasks."
                                        enabled = true
                                    }
                                    is AiApiResult.Error -> {
                                        testOk = false
                                        testMessage = res.message
                                    }
                                }
                                testing = false
                            }
                        },
                        enabled = !testing && apiKey.isNotBlank() && baseUrl.isNotBlank(),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(if (testing) "Testing..." else "Test Connection", fontSize = 12.sp)
                    }

                    if (apiKey.isNotBlank()) {
                        TextButton(onClick = {
                            apiKey = ""; enabled = false; testMessage = "Key cleared (Local-Only mode)"
                            onClearKey()
                        }) {
                            Text("Clear Key", fontSize = 11.sp, color = StudioColors.DangerRed)
                        }
                    }
                }

                if (testMessage != null) {
                    Text(
                        testMessage!!,
                        fontSize = 11.sp,
                        color = if (testOk) StudioColors.SuccessGreen else StudioColors.AmberWarn
                    )
                }

                // Performance & Privacy Card
                Card(
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = StudioColors.CardGlass),
                    border = BorderStroke(1.dp, StudioColors.BorderSubtle)
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("PERFORMANCE & PRIVACY", color = StudioColors.ElectricCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text("Heap RAM: $usedRamMb MB / $maxRamMb MB max", color = StudioColors.TextSecondary, fontSize = 11.sp)
                        Text("API key stays strictly on your phone. Core editing & export work 100% offline.", color = StudioColors.TextDim, fontSize = 10.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(AiApiConfig(enabled, provider, apiKey.trim(), baseUrl.trim(), model.trim()))
                    onDismiss()
                },
                shape = RoundedCornerShape(10.dp)
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
