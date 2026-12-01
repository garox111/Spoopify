package com.spoopify.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.ui.theme.CustomColorRole
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.ui.theme.SpoopifyPalette
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import com.spoopify.music.ui.theme.ThemeColorMath
import com.spoopify.music.ui.theme.resolveSpoopifyPalette

@Composable
fun ThemeSettingsSection(
    activePreset: SpoopifyThemePreset,
    customTheme: CustomThemeConfig,
    onSelectPreset: (SpoopifyThemePreset) -> Unit,
    onUpdateCustomTheme: (CustomThemeConfig, Boolean) -> Unit,
    onResetCustomTheme: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalSpoopifyPalette.current
    var showCustomEditor by rememberSaveable {
        mutableStateOf(activePreset == SpoopifyThemePreset.CUSTOM)
    }
    LaunchedEffect(activePreset) {
        if (activePreset == SpoopifyThemePreset.CUSTOM) {
            showCustomEditor = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Active Theme Hero Preview Banner
        ActiveThemeSummaryCard(
            activePreset = activePreset,
            palette = palette,
            onToggleCustomEditor = {
                if (activePreset != SpoopifyThemePreset.CUSTOM) {
                    onSelectPreset(SpoopifyThemePreset.CUSTOM)
                }
                showCustomEditor = !showCustomEditor
            }
        )

        // 1. Default (Original Spoopify Theme)
        Text(
            text = "ORIGINAL THEME",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = palette.textMuted
        )
        val defaultPreview = remember { resolveSpoopifyPalette(SpoopifyThemePreset.DEFAULT, customTheme) }
        ThemePresetPreviewCard(
            preset = SpoopifyThemePreset.DEFAULT,
            preview = defaultPreview,
            selected = activePreset == SpoopifyThemePreset.DEFAULT,
            onClick = { onSelectPreset(SpoopifyThemePreset.DEFAULT) },
            modifier = Modifier.fillMaxWidth()
        )

        // 2. Curated Predefined Themes (2-column grid avoids nested scrolling inside LazyColumn)
        Text(
            text = "PREDEFINED THEMES",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = palette.textMuted
        )
        val curatedPresets = remember {
            SpoopifyThemePreset.entries.filter {
                it != SpoopifyThemePreset.DEFAULT && it != SpoopifyThemePreset.CUSTOM
            }
        }
        val rows = remember(curatedPresets) { curatedPresets.chunked(2) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { preset ->
                        val previewPalette = remember(preset) {
                            resolveSpoopifyPalette(preset, customTheme)
                        }
                        val isSelected = preset == activePreset
                        ThemePresetPreviewCard(
                            preset = preset,
                            preview = previewPalette,
                            selected = isSelected,
                            onClick = { onSelectPreset(preset) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 3. Custom Theme
        Text(
            text = "CUSTOM THEME",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = palette.textMuted
        )
        val customPreview = remember(customTheme) {
            resolveSpoopifyPalette(SpoopifyThemePreset.CUSTOM, customTheme)
        }
        ThemePresetPreviewCard(
            preset = SpoopifyThemePreset.CUSTOM,
            preview = customPreview,
            selected = activePreset == SpoopifyThemePreset.CUSTOM,
            onClick = {
                onSelectPreset(SpoopifyThemePreset.CUSTOM)
                showCustomEditor = true
            },
            modifier = Modifier.fillMaxWidth()
        )

        // Custom Theme Studio
        AnimatedVisibility(visible = showCustomEditor || activePreset == SpoopifyThemePreset.CUSTOM) {
            CustomThemeEditorCard(
                customTheme = customTheme,
                activePreset = activePreset,
                onUpdateCustomTheme = onUpdateCustomTheme,
                onResetCustomTheme = onResetCustomTheme
            )
        }
    }
}

@Composable
private fun ActiveThemeSummaryCard(
    activePreset: SpoopifyThemePreset,
    palette: SpoopifyPalette,
    onToggleCustomEditor: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgElevated,
        border = BorderStroke(1.dp, palette.border)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            palette.headerGlow.copy(alpha = 0.72f),
                            palette.bgElevated
                        )
                    )
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(listOf(palette.accent, palette.miniPlayerBg))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Palette,
                    contentDescription = null,
                    tint = palette.onAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = activePreset.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = palette.accentSubtle
                    ) {
                        Text(
                            text = if (palette.isDark) "Dark" else "Light",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = activePreset.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onToggleCustomEditor,
                shape = RoundedCornerShape(20.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, palette.accent.copy(alpha = 0.65f))
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = palette.accent,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = "Customize",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun ThemePresetPreviewCard(
    preset: SpoopifyThemePreset,
    preview: SpoopifyPalette,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activePalette = LocalSpoopifyPalette.current
    val strokeColor = if (selected) activePalette.accent else activePalette.border

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = activePalette.bgSecondary,
        border = BorderStroke(if (selected) 2.dp else 1.dp, strokeColor)
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Miniature Spoopify app canvas preview
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(preview.headerGlow, preview.bgMain)
                        )
                    )
                    .border(0.75.dp, preview.border.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(7.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                // Top chips row sample
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(preview.accent)
                    )
                    Box(
                        modifier = Modifier
                            .width(30.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(preview.cardBg)
                            .border(0.6.dp, preview.border, RoundedCornerShape(5.dp))
                    )
                }

                // Sample card / track tile
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(preview.cardBg)
                        .padding(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(preview.likedTileStart, preview.likedTileEnd)
                                )
                            )
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.78f)
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(preview.textPrimary)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.52f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(preview.textSecondary.copy(alpha = 0.78f))
                        )
                    }
                }

                // Sample mini-player bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(preview.miniPlayerBg)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.55f)
                            .height(3.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(preview.onMiniPlayer)
                    )
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(preview.miniPlayerAccent)
                    )
                }
            }

            // Card label & active indicator
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = preset.displayName,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = activePalette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (preset == SpoopifyThemePreset.DEFAULT) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = preview.accent.copy(alpha = 0.22f)
                            ) {
                                Text(
                                    text = "ORIGINAL",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) activePalette.accent else activePalette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = preset.subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = activePalette.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Active theme",
                        tint = activePalette.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomThemeEditorCard(
    customTheme: CustomThemeConfig,
    activePreset: SpoopifyThemePreset,
    onUpdateCustomTheme: (CustomThemeConfig, Boolean) -> Unit,
    onResetCustomTheme: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var selectedRole by remember { mutableStateOf(CustomColorRole.ACCENT) }
    var showHexDialog by remember { mutableStateOf(false) }

    // Local draft keeps 60fps UI updates without DataStore round-trip lag or HSL snap-back on grayscale colors.
    var draftConfig by remember { mutableStateOf(customTheme) }
    var lastCommittedConfig by remember { mutableStateOf(customTheme) }
    var isScrubbing by remember { mutableStateOf(false) }

    var roleHue by remember { mutableFloatStateOf(0f) }
    var roleSat by remember { mutableFloatStateOf(0f) }
    var roleLight by remember { mutableFloatStateOf(0f) }

    fun roleArgbFrom(cfg: CustomThemeConfig, role: CustomColorRole): Long = when (role) {
        CustomColorRole.ACCENT -> cfg.accentArgb
        CustomColorRole.BACKGROUND -> cfg.backgroundArgb
        CustomColorRole.SURFACE -> cfg.surfaceArgb
        CustomColorRole.TEXT -> cfg.textArgb
    }

    fun loadHslFromColor(argb: Long) {
        val parsed = ThemeColorMath.argbToHsl(argb)
        roleHue = parsed[0]
        roleSat = parsed[1]
        roleLight = parsed[2]
    }

    // Sync external resets/changes cleanly without clobbering active slider drags.
    LaunchedEffect(customTheme) {
        if (!isScrubbing && customTheme != lastCommittedConfig) {
            draftConfig = customTheme
            lastCommittedConfig = customTheme
            loadHslFromColor(roleArgbFrom(customTheme, selectedRole))
        }
    }

    LaunchedEffect(selectedRole) {
        loadHslFromColor(roleArgbFrom(draftConfig, selectedRole))
    }

    // Debounce slider writes so DataStore persists smoothly once user pauses or releases.
    LaunchedEffect(draftConfig, isScrubbing) {
        if (draftConfig != lastCommittedConfig && !isScrubbing) {
            lastCommittedConfig = draftConfig
            onUpdateCustomTheme(draftConfig, true)
        } else if (draftConfig != lastCommittedConfig) {
            kotlinx.coroutines.delay(140L)
            lastCommittedConfig = draftConfig
            onUpdateCustomTheme(draftConfig, true)
        }
    }

    val currentRoleArgb = roleArgbFrom(draftConfig, selectedRole)

    fun withRoleColor(cfg: CustomThemeConfig, role: CustomColorRole, newArgb: Long): CustomThemeConfig {
        val opaque = ThemeColorMath.withOpaqueAlpha(newArgb)
        return when (role) {
            CustomColorRole.ACCENT -> cfg.copy(accentArgb = opaque)
            CustomColorRole.BACKGROUND -> cfg.copy(backgroundArgb = opaque)
            CustomColorRole.SURFACE -> cfg.copy(surfaceArgb = opaque)
            CustomColorRole.TEXT -> cfg.copy(textArgb = opaque)
        }
    }

    fun applyImmediateRoleColor(newArgb: Long) {
        val opaque = ThemeColorMath.withOpaqueAlpha(newArgb)
        loadHslFromColor(opaque)
        val next = withRoleColor(draftConfig, selectedRole, opaque)
        draftConfig = next
        lastCommittedConfig = next
        onUpdateCustomTheme(next, true)
    }

    val contrastRatio = remember(draftConfig.textArgb, draftConfig.backgroundArgb) {
        ThemeColorMath.contrastRatio(draftConfig.textArgb, draftConfig.backgroundArgb)
    }
    val draftPreviewPalette = remember(draftConfig) {
        resolveSpoopifyPalette(SpoopifyThemePreset.CUSTOM, draftConfig)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.bgSecondary,
        border = BorderStroke(1.dp, palette.border)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Custom Theme Studio",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = if (activePreset == SpoopifyThemePreset.CUSTOM) {
                            "Changes apply live across the entire app"
                        } else {
                            "Editing activates Custom Theme immediately"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
                TextButton(
                    onClick = {
                        val reset = CustomThemeConfig()
                        draftConfig = reset
                        lastCommittedConfig = reset
                        loadHslFromColor(roleArgbFrom(reset, selectedRole))
                        onResetCustomTheme()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Reset", color = palette.accent)
                }
            }

            // Live miniature preview reflecting unsaved/in-drag draft colors at 60fps
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = draftPreviewPalette.bgMain,
                border = BorderStroke(1.dp, draftPreviewPalette.border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(draftPreviewPalette.cardBg)
                            .border(1.dp, draftPreviewPalette.border, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = draftPreviewPalette.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live Custom Preview",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = draftPreviewPalette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Cards, text, and player tint",
                            style = MaterialTheme.typography.labelSmall,
                            color = draftPreviewPalette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = draftPreviewPalette.accent
                    ) {
                        Text(
                            text = "Sample",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = draftPreviewPalette.onAccent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Role Selector Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CustomColorRole.entries.forEach { role ->
                    val roleArgb = roleArgbFrom(draftConfig, role)
                    val isRoleSelected = role == selectedRole
                    FilterChip(
                        selected = isRoleSelected,
                        onClick = { selectedRole = role },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(Color(roleArgb))
                                    .border(1.dp, palette.textPrimary.copy(alpha = 0.4f), CircleShape)
                            )
                        },
                        label = { Text(role.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = palette.accent,
                            selectedLabelColor = palette.onAccent,
                            containerColor = palette.bgElevated,
                            labelColor = palette.textPrimary
                        ),
                        border = null
                    )
                }
            }

            // Selected role hex + hint + edit button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedRole.label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = selectedRole.hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textMuted
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.bgElevated,
                    border = BorderStroke(1.dp, palette.border),
                    modifier = Modifier.clickable { showHexDialog = true }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(Color(currentRoleArgb))
                                .border(0.75.dp, palette.border, CircleShape)
                        )
                        Text(
                            text = ThemeColorMath.formatHex(currentRoleArgb),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary
                        )
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Enter hex color",
                            tint = palette.textSecondary,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }

            // Quick Swatches tailored to the chosen color role
            val swatches = remember(selectedRole) { swatchesForRole(selectedRole) }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                swatches.forEach { swatchArgb ->
                    val active = (swatchArgb and 0x00FFFFFFL) == (currentRoleArgb and 0x00FFFFFFL)
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(swatchArgb))
                            .border(
                                width = if (active) 2.5.dp else 1.dp,
                                color = if (active) palette.accent else palette.border,
                                shape = CircleShape
                            )
                            .clickable { applyImmediateRoleColor(swatchArgb) }
                    )
                }
            }

            // HSL Sliders (driven by persistent roleHue/roleSat/roleLight state so grayscale targets never snap Hue to 0°)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                HslSliderRow(
                    label = "Hue",
                    valueText = "${roleHue.toInt()}°",
                    value = roleHue,
                    valueRange = 0f..360f,
                    onValueChange = { newHue ->
                        isScrubbing = true
                        roleHue = newHue
                        if (roleSat < 0.04f) {
                            roleSat = if (selectedRole == CustomColorRole.TEXT) 0.25f else 0.38f
                        }
                        if (roleLight < 0.06f) {
                            roleLight = 0.14f
                        } else if (roleLight > 0.94f) {
                            roleLight = 0.85f
                        }
                        draftConfig = withRoleColor(
                            draftConfig,
                            selectedRole,
                            ThemeColorMath.hslToArgb(roleHue, roleSat, roleLight)
                        )
                    },
                    onValueChangeFinished = {
                        isScrubbing = false
                        lastCommittedConfig = draftConfig
                        onUpdateCustomTheme(draftConfig, true)
                    }
                )
                HslSliderRow(
                    label = "Saturation",
                    valueText = "${(roleSat * 100).toInt()}%",
                    value = roleSat,
                    valueRange = 0f..1f,
                    onValueChange = { newSat ->
                        isScrubbing = true
                        roleSat = newSat
                        draftConfig = withRoleColor(
                            draftConfig,
                            selectedRole,
                            ThemeColorMath.hslToArgb(roleHue, roleSat, roleLight)
                        )
                    },
                    onValueChangeFinished = {
                        isScrubbing = false
                        lastCommittedConfig = draftConfig
                        onUpdateCustomTheme(draftConfig, true)
                    }
                )
                HslSliderRow(
                    label = "Lightness",
                    valueText = "${(roleLight * 100).toInt()}%",
                    value = roleLight,
                    valueRange = 0.03f..0.97f,
                    onValueChange = { newLight ->
                        isScrubbing = true
                        roleLight = newLight
                        draftConfig = withRoleColor(
                            draftConfig,
                            selectedRole,
                            ThemeColorMath.hslToArgb(roleHue, roleSat, roleLight)
                        )
                    },
                    onValueChangeFinished = {
                        isScrubbing = false
                        lastCommittedConfig = draftConfig
                        onUpdateCustomTheme(draftConfig, true)
                    }
                )
            }

            // Helper actions + Contrast check badge
            val isGoodContrast = contrastRatio >= 4.5
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.bgElevated
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Contrast,
                            contentDescription = null,
                            tint = if (isGoodContrast) palette.success else palette.warning,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isGoodContrast) {
                                "Contrast ${String.format("%.1f", contrastRatio)}:1 · Readable"
                            } else {
                                "Raw ${String.format("%.1f", contrastRatio)}:1 · Auto-boosted in UI"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    TextButton(
                        onClick = {
                            val bg = draftConfig.backgroundArgb
                            val isBgDark = ThemeColorMath.relativeLuminance(bg) < 0.25
                            val autoSurface = ThemeColorMath.blendArgb(
                                bg,
                                if (isBgDark) 0xFFFFFFFFL else 0xFF140B07L,
                                if (isBgDark) 0.09f else 0.06f
                            )
                            val autoText = if (isBgDark) 0xFFFAF5F2L else 0xFF1A1310L
                            val next = draftConfig.copy(surfaceArgb = autoSurface, textArgb = autoText)
                            draftConfig = next
                            lastCommittedConfig = next
                            loadHslFromColor(roleArgbFrom(next, selectedRole))
                            onUpdateCustomTheme(next, true)
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("Auto-Match", style = MaterialTheme.typography.labelMedium, color = palette.accent)
                    }
                }
            }
        }
    }

    if (showHexDialog) {
        HexColorInputDialog(
            roleLabel = selectedRole.label,
            initialArgb = currentRoleArgb,
            onDismiss = { showHexDialog = false },
            onApply = { parsedArgb ->
                applyImmediateRoleColor(parsedArgb)
                showHexDialog = false
            }
        )
    }
}

@Composable
private fun HslSliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null
) {
    val palette = LocalSpoopifyPalette.current
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = palette.textSecondary)
            Text(valueText, style = MaterialTheme.typography.labelMedium, color = palette.textPrimary, fontWeight = FontWeight.SemiBold)
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
                inactiveTrackColor = palette.divider
            )
        )
    }
}

@Composable
private fun HexColorInputDialog(
    roleLabel: String,
    initialArgb: Long,
    onDismiss: () -> Unit,
    onApply: (Long) -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var text by remember(initialArgb) { mutableStateOf(ThemeColorMath.formatHex(initialArgb).removePrefix("#")) }
    val cleanHex = text.trim().removePrefix("#")
    val parsed = cleanHex.takeIf { it.length == 6 && it.all { c -> c.isDigit() || c.uppercaseChar() in 'A'..'F' } }
        ?.toLongOrNull(16)
        ?.let { 0xFF000000L or it }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.bgElevated,
        title = { Text("Enter $roleLabel Hex", color = palette.textPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(parsed ?: initialArgb))
                            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                    )
                    OutlinedTextField(
                        value = text,
                        onValueChange = { raw ->
                            if (raw.length <= 7) text = raw.uppercase()
                        },
                        singleLine = true,
                        prefix = { Text("#", color = palette.textSecondary) },
                        placeholder = { Text("ED7534") },
                        label = { Text("6-digit RGB hex") }
                    )
                }
                if (cleanHex.isNotEmpty() && parsed == null) {
                    Text(
                        text = "Enter 6 hex characters (0–9, A–F)",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { parsed?.let(onApply) },
                enabled = parsed != null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.onAccent
                )
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}

private fun swatchesForRole(role: CustomColorRole): List<Long> = when (role) {
    CustomColorRole.ACCENT -> listOf(
        0xFFED7534L, // Sunset Orange
        0xFF1ED760L, // Emerald Green
        0xFF38A3F1L, // Ocean Blue
        0xFFA875FFL, // Midnight Purple
        0xFFF25464L, // Crimson Red
        0xFFF06292L, // Rose Pink
        0xFFF5B041L, // Amber Gold
        0xFF2DD4BFL, // Teal Cyan
        0xFFF2F2F2L  // Monochrome Silver
    )
    CustomColorRole.BACKGROUND -> listOf(
        0xFF140B07L, // Warm Espresso
        0xFF121212L, // Classic Charcoal
        0xFF090909L, // Obsidian Black
        0xFF0E0A17L, // Midnight Violet
        0xFF07111CL, // Deep Navy
        0xFF08120DL, // Forest Night
        0xFF120A0BL, // Dark Wine
        0xFF140B11L, // Velvet Plum
        0xFFFAF7F4L  // Clean Daylight
    )
    CustomColorRole.SURFACE -> listOf(
        0xFF291912L, // Warm Cocoa
        0xFF242424L, // Neutral Elevated
        0xFF1C1C1CL, // Ash Card
        0xFF211834L, // Violet Surface
        0xFF14263BL, // Steel Navy
        0xFF16291EL, // Deep Pine
        0xFF261619L, // Burgundy Slate
        0xFF291722L, // Plum Surface
        0xFFFFFFFFL  // Crisp White
    )
    CustomColorRole.TEXT -> listOf(
        0xFFFAF5F2L, // Warm Soft White
        0xFFFFFFFFL, // Pure White
        0xFFEAD7C9L, // Warm Cream
        0xFFCBE7FFL, // Ice Tint
        0xFFDDF7E6L, // Mint Tint
        0xFF1A1310L, // Espresso Ink (for light mode)
        0xFF111827L  // Slate Ink (for light mode)
    )
}
