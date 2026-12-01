package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.UserPreferencesState
import com.example.model.SaathiLanguage
import com.example.model.SttProvider
import com.example.model.VoiceGender
import com.example.ui.components.SaathiCosmicBackground
import com.example.ui.components.SaathiGlassCard
import com.example.ui.theme.CharcoalElevated
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.CrimsonRose
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.SoftBlue
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarmAmber
import com.example.viewmodel.BackendHealthState
import com.example.viewmodel.CompanionUiState
import com.example.voice.AndroidTextToSpeechManager
import com.example.voice.DetectedVoiceGender
import com.example.voice.OnDeviceTtsSnapshot
import com.example.voice.TtsEngineInitState
import com.example.voice.TtsLanguageAvailability
import kotlin.math.roundToInt

@Composable
fun VoiceSelectionScreen(
    preferences: UserPreferencesState,
    uiState: CompanionUiState,
    onBack: () -> Unit,
    onSelectVoice: (String, VoiceGender) -> Unit,
    onPreviewVoice: (String) -> Unit,
    onSpeedChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onAutoPlayChange: (Boolean) -> Unit,
    onAutoTurnTakingChange: (Boolean) -> Unit,
    onAutoStartConversationChange: (Boolean) -> Unit = {},
    onSttProviderChange: (SttProvider) -> Unit,
    onTestBackend: (String) -> Unit,
    onTestVoiceConnection: (String) -> Unit = {},
    onSearchLibrary: (VoiceGender, String) -> Unit = { _, _ -> },
    onConfigureBackendVoice: (VoiceGender, String, String) -> Unit = { _, _, _ -> },
    onRefreshVoices: () -> Unit = {}
) {
    val context = LocalContext.current
    var backendUrlDraft by remember(preferences.voiceBackendUrl) {
        mutableStateOf(preferences.voiceBackendUrl)
    }

    LaunchedEffect(Unit) {
        onRefreshVoices()
    }

    val ttsSnapshot = uiState.onDeviceTtsSnapshot
    val activeLangAvailability = ttsSnapshot.forLanguage(preferences.preferredLanguage)

    SaathiCosmicBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = 640.dp)
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("voice_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("Voice & Speech", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                    Text(
                        text = "Free On-Device Speech • ${uiState.activeTtsModel} • No API keys needed",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Both Female & Male Voices displayed together for effortless preview-before-selecting
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                uiState.availableVoices.forEach { voice ->
                    val isSelected = preferences.selectedVoiceGender == voice.gender
                    val isPreviewing = uiState.previewingVoiceId == voice.slot
                    SaathiGlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectVoice(voice.configuredVoiceId.ifBlank { voice.slot }, voice.gender)
                            }
                            .testTag("voice_card_${voice.gender.slotKey}"),
                        borderBrush = if (isSelected) {
                            Brush.horizontalGradient(listOf(ElectricViolet, SoftBlue))
                        } else {
                            Brush.horizontalGradient(listOf(Color(0x22FFFFFF), Color(0x22FFFFFF)))
                        }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isSelected) Brush.linearGradient(listOf(ElectricViolet, SoftBlue))
                                            else Brush.linearGradient(listOf(CharcoalElevated, CharcoalElevated))
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.Check else Icons.Default.GraphicEq,
                                        contentDescription = null,
                                        tint = Color.White
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${voice.gender.displayName}: ${voice.name}",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = TextPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (isSelected) "Active" else "Tap to Select",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isSelected) OnlineGreen else TextSecondary
                                        )
                                    }
                                    Text(
                                        text = "${voice.accent} • ${voice.tone}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = SoftBlue
                                    )
                                    Text(
                                        text = voice.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TextSecondary
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { onPreviewVoice(voice.slot) },
                                    modifier = Modifier
                                        .height(44.dp)
                                        .testTag("preview_voice_${voice.gender.slotKey}")
                                ) {
                                    if (isPreviewing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = SoftBlue
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Speaking... (Tap to Stop)", color = SoftBlue)
                                    } else {
                                        Icon(
                                            Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            tint = SoftBlue,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            "Preview (${preferences.preferredLanguage.displayName})",
                                            color = TextPrimary
                                        )
                                    }
                                }
                            }

                            val (statusText, statusColor) = when (voice.source) {
                                "android_tts_offline" ->
                                    "Offline ready on this device (works without Wi-Fi or mobile data)" to OnlineGreen
                                "android_tts_online" ->
                                    "Detected online voice — install offline voice data below for offline speech" to SoftBlue
                                "android_tts_fallback" ->
                                    "No separate ${voice.gender.displayName} voice installed — uses available device voice" to WarmAmber
                                "android_tts_missing" ->
                                    "Voice data missing or unsupported on this device's TTS engine" to CrimsonRose
                                else -> if (voice.configured) {
                                    "Ready on device" to OnlineGreen
                                } else {
                                    "Checking installed device voices..." to WarmAmber
                                }
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = statusColor
                            )
                        }
                    }
                }
            }

            if (!uiState.voiceBackendNotice.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = uiState.voiceBackendNotice,
                    style = MaterialTheme.typography.bodyMedium,
                    color = CrimsonRose
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // On-Device Offline TTS Status, Installed Voices & Voice Data Installer Card
            SaathiGlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("on_device_tts_card")
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "On-Device Speech & Offline Voice Data",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            Text(
                                text = "${ttsSnapshot.engineLabel} • ${
                                    when (ttsSnapshot.initState) {
                                        TtsEngineInitState.READY -> "Engine Ready"
                                        TtsEngineInitState.INITIALIZING -> "Initializing..."
                                        TtsEngineInitState.ERROR -> "Engine Unavailable"
                                        TtsEngineInitState.SHUTDOWN -> "Stopped"
                                    }
                                }",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (ttsSnapshot.initState == TtsEngineInitState.READY) OnlineGreen else WarmAmber
                            )
                        }
                        IconButton(
                            onClick = onRefreshVoices,
                            modifier = Modifier.testTag("refresh_on_device_tts_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh installed Android TTS voices",
                                tint = SoftBlue
                            )
                        }
                    }

                    Text(
                        text = "${preferences.preferredLanguage.displayName}: ${activeLangAvailability.statusDetail}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = availabilityColor(activeLangAvailability.availability)
                    )

                    // Allow choosing a specific installed device voice when multiple are present
                    if (activeLangAvailability.installedVoices.size > 1) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Installed ${preferences.preferredLanguage.displayName} Device Voices (${activeLangAvailability.installedVoices.size})",
                                style = MaterialTheme.typography.labelLarge,
                                color = SoftBlue
                            )
                            activeLangAvailability.installedVoices.take(6).forEach { devVoice ->
                                val isChosen = preferences.selectedVoiceId.equals(devVoice.name, ignoreCase = true)
                                val mappedGender = when (devVoice.detectedGender) {
                                    DetectedVoiceGender.FEMALE -> VoiceGender.FEMALE
                                    DetectedVoiceGender.MALE -> VoiceGender.MALE
                                    DetectedVoiceGender.UNSPECIFIED -> preferences.selectedVoiceGender
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isChosen) CharcoalElevated else Color(0x16FFFFFF))
                                        .border(
                                            1.dp,
                                            if (isChosen) SoftBlue else Color(0x1FFFFFFF),
                                            RoundedCornerShape(12.dp)
                                        )
                                        .clickable { onSelectVoice(devVoice.name, mappedGender) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = devVoice.displayName,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${devVoice.localeTag} • ${if (devVoice.isOfflineReady) "Offline" else "Online"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (devVoice.isOfflineReady) OnlineGreen else WarmAmber
                                        )
                                    }
                                    IconButton(
                                        onClick = { onPreviewVoice(devVoice.name) },
                                        modifier = Modifier.size(40.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Preview ${devVoice.displayName}",
                                            tint = SoftBlue
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Test On-Device Speech directly (works offline without any backend URL)
                    OutlinedButton(
                        onClick = { onTestVoiceConnection(backendUrlDraft) },
                        enabled = uiState.voiceTestState !is BackendHealthState.Checking,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("test_voice_connection_button")
                    ) {
                        if (uiState.voiceTestState is BackendHealthState.Checking) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = SoftBlue, strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Testing On-Device Speech...", color = SoftBlue)
                        } else {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = SoftBlue,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Test On-Device Speech (${preferences.selectedVoiceGender.displayName} • ${preferences.preferredLanguage.isoCode.uppercase()})",
                                color = TextPrimary,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    when (val voiceTest = uiState.voiceTestState) {
                        is BackendHealthState.Ready -> Text(voiceTest.message, style = MaterialTheme.typography.bodyMedium, color = OnlineGreen)
                        is BackendHealthState.Failed -> Text(voiceTest.message, style = MaterialTheme.typography.bodyMedium, color = CrimsonRose)
                        else -> {}
                    }

                    // Offline voice data install & Android TTS settings shortcuts
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { AndroidTextToSpeechManager.openInstallVoiceData(context) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("install_offline_voice_data_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Install Voice Data", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        OutlinedButton(
                            onClick = { AndroidTextToSpeechManager.openSystemTtsSettings(context) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("open_tts_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = SoftBlue,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("TTS Settings", color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Text(
                        text = "How to enable offline speech:\n" +
                            "1. Tap \"Install Voice Data\" (or open Android Settings → System → Languages → Text-to-speech output → Speech Services by Google → Install voice data).\n" +
                            "2. Download the languages you want (Telugu, Hindi, Tamil, Malayalam, Kannada, Punjabi, Bengali, Marathi, Gujarati, English).\n" +
                            "3. Return here and tap Refresh — SAATHI will then speak replies completely offline with Wi-Fi and mobile data turned off.\n" +
                            "Note: Separate Female/Male voices and Bhojpuri support depend on what your phone's installed Android TTS engine provides.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )

                    // Compact 11-language dynamic availability overview
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Detected Device Language Support (11 Languages)",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary
                        )
                        SaathiLanguage.entries.forEach { lang ->
                            val info = ttsSnapshot.forLanguage(lang)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0x14FFFFFF))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${lang.displayName} (${lang.isoCode})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextPrimary
                                )
                                Text(
                                    text = availabilityBadgeLabel(info.availability, info.hasFemaleVoice, info.hasMaleVoice),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = availabilityColor(info.availability),
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Playback Speed, Volume, Auto-Play & Conversational Turn-Taking
            SaathiGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Expressive Delivery & Turn-Taking", style = MaterialTheme.typography.titleMedium, color = TextPrimary)

                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Speech Speed", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                            Text("${((preferences.speechSpeed * 100).roundToInt() / 100f)}x", style = MaterialTheme.typography.labelLarge, color = SoftBlue)
                        }
                        Slider(
                            value = preferences.speechSpeed,
                            onValueChange = onSpeedChange,
                            valueRange = 0.75f..1.25f,
                            colors = SliderDefaults.colors(thumbColor = SoftBlue, activeTrackColor = ElectricViolet)
                        )
                    }

                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Voice Volume", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                            Text("${(preferences.speechVolume * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, color = SoftBlue)
                        }
                        Slider(
                            value = preferences.speechVolume,
                            onValueChange = onVolumeChange,
                            valueRange = 0.0f..1.0f,
                            colors = SliderDefaults.colors(thumbColor = SoftBlue, activeTrackColor = ElectricViolet)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-play voice replies", style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                            Text("Speak SAATHI replies free on-device via Android Text-to-Speech", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        }
                        Switch(
                            checked = preferences.autoPlayVoice,
                            onCheckedChange = onAutoPlayChange,
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ElectricViolet)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Conversational turn-taking", style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                            Text("Automatically listen after natural speech pauses & replies", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        }
                        Switch(
                            checked = preferences.autoTurnTaking,
                            onCheckedChange = onAutoTurnTakingChange,
                            modifier = Modifier.testTag("auto_turn_taking_switch"),
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ElectricViolet)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Automatic voice conversation", style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                            Text("Greet you aloud and start listening when opening SAATHI", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        }
                        Switch(
                            checked = preferences.autoStartConversation,
                            onCheckedChange = onAutoStartConversationChange,
                            modifier = Modifier.testTag("auto_start_conversation_switch"),
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = ElectricViolet)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Speech Recognition Provider
            SaathiGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Speech Recognition (Voice Input)", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    SttProvider.entries.forEach { provider ->
                        val selected = preferences.sttProvider == provider
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (selected) CharcoalElevated else Color.Transparent)
                                .border(
                                    1.dp,
                                    if (selected) SoftBlue else Color(0x22FFFFFF),
                                    RoundedCornerShape(14.dp)
                                )
                                .clickable { onSttProviderChange(provider) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(provider.displayName, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                                Text(provider.subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                            }
                            if (selected) {
                                Icon(Icons.Default.CheckCircle, contentDescription = "Active", tint = SoftBlue)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Secure SAATHI Gemini AI Backend Setup Card
            SaathiGlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (preferences.voiceBackendUrl.isNotBlank()) Icons.Default.CloudDone else Icons.Default.CloudOff,
                            contentDescription = null,
                            tint = if (preferences.voiceBackendUrl.isNotBlank()) OnlineGreen else SoftBlue
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("SAATHI Secure AI Backend", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                    }
                    Text(
                        text = "Used for Gemini AI conversation (and optional cloud STT). Spoken replies run 100% free on-device via Android Text-to-Speech — chat text is never sent to ElevenLabs, VEXYL, or any third-party TTS service.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = backendUrlDraft,
                        onValueChange = { backendUrlDraft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_backend_url_input"),
                        label = { Text("SAATHI Backend HTTPS URL") },
                        placeholder = { Text("https://saathi-backend-xxxx.onrender.com") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ElectricViolet,
                            unfocusedBorderColor = Color(0x33FFFFFF),
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                    Button(
                        onClick = { onTestBackend(backendUrlDraft) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("test_backend_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = ElectricViolet)
                    ) {
                        if (uiState.healthState is BackendHealthState.Checking) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Text("Save & Test AI Backend", fontWeight = FontWeight.Bold)
                        }
                    }
                    when (val health = uiState.healthState) {
                        is BackendHealthState.Ready -> Text(health.message, style = MaterialTheme.typography.bodyMedium, color = OnlineGreen)
                        is BackendHealthState.Failed -> Text(health.message, style = MaterialTheme.typography.bodyMedium, color = CrimsonRose)
                        else -> {}
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
fun LanguageSelectionScreen(
    selectedLanguage: SaathiLanguage,
    onSelectLanguage: (SaathiLanguage) -> Unit,
    onBack: () -> Unit,
    onDeviceTtsSnapshot: OnDeviceTtsSnapshot = OnDeviceTtsSnapshot()
) {
    SaathiCosmicBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .widthIn(max = 600.dp)
                .align(Alignment.Center)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack, modifier = Modifier.testTag("language_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("Conversation Language", style = MaterialTheme.typography.headlineMedium, color = TextPrimary)
                    Text("11 languages • Live Android TTS device status", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SaathiLanguage.entries.forEach { lang ->
                    val selected = selectedLanguage == lang
                    val ttsInfo = onDeviceTtsSnapshot.forLanguage(lang)
                    SaathiGlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectLanguage(lang)
                                onBack()
                            }
                            .testTag("select_language_${lang.name.lowercase()}"),
                        borderBrush = if (selected) {
                            Brush.horizontalGradient(listOf(ElectricViolet, SoftBlue))
                        } else {
                            Brush.horizontalGradient(listOf(Color(0x22FFFFFF), Color(0x22FFFFFF)))
                        }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${lang.displayName}  •  ${lang.nativeName} (${lang.isoCode})",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = TextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (selected) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = "Selected", tint = SoftBlue)
                                }
                            }
                            Text(
                                text = availabilityBadgeLabel(
                                    ttsInfo.availability,
                                    ttsInfo.hasFemaleVoice,
                                    ttsInfo.hasMaleVoice
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = availabilityColor(ttsInfo.availability),
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "You: \"${lang.sampleUserPrompt}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                            Text(
                                text = "SAATHI: \"${lang.sampleReply}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SoftBlue
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun availabilityBadgeLabel(
    availability: TtsLanguageAvailability,
    hasFemale: Boolean,
    hasMale: Boolean
): String = when (availability) {
    TtsLanguageAvailability.AVAILABLE_OFFLINE -> when {
        hasFemale && hasMale -> "Offline Ready (F / M)"
        hasFemale -> "Offline Ready (Female)"
        hasMale -> "Offline Ready (Male)"
        else -> "Offline Ready"
    }
    TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY -> "Online Only (Install Offline)"
    TtsLanguageAvailability.MISSING_DATA -> "Install Voice Data"
    TtsLanguageAvailability.NOT_SUPPORTED -> "Not Supported on Engine"
    TtsLanguageAvailability.ENGINE_UNAVAILABLE -> "Checking TTS Engine..."
}

private fun availabilityColor(availability: TtsLanguageAvailability): Color = when (availability) {
    TtsLanguageAvailability.AVAILABLE_OFFLINE -> OnlineGreen
    TtsLanguageAvailability.AVAILABLE_ONLINE_ONLY -> SoftBlue
    TtsLanguageAvailability.MISSING_DATA -> WarmAmber
    TtsLanguageAvailability.NOT_SUPPORTED -> CrimsonRose
    TtsLanguageAvailability.ENGINE_UNAVAILABLE -> TextSecondary
}
