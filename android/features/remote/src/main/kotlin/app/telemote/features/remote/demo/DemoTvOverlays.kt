// Ported from ios/App/Features/DemoTV/DemoTVOverlays.swift.
package app.telemote.features.remote.demo

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.SettingsInputHdmi
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.telemote.protocols.demotv.DemoHud
import app.telemote.protocols.demotv.DemoMenu
import app.telemote.protocols.demotv.DemoTvState
import app.telemote.l10n.R as L10n

/**
 * The on-screen display a key brings up for a moment: the volume, the channel banner or the input's
 * name. Playback controls belong to the players.
 */
@Composable
internal fun DemoHudView(kind: DemoHud.Kind, tv: DemoTvState, unit: TvUnit) {
    when (kind) {
        DemoHud.Kind.Volume -> Box(Modifier.fillMaxSize().padding(bottom = unit * 7f), contentAlignment = Alignment.BottomCenter) {
            VolumeDisplay(tv, unit)
        }
        DemoHud.Kind.Channel -> Box(Modifier.fillMaxSize().padding(unit * 5f), contentAlignment = Alignment.BottomStart) {
            ChannelBanner(tv, unit)
        }
        DemoHud.Kind.Input -> Box(Modifier.fillMaxSize().padding(unit * 5f), contentAlignment = Alignment.TopStart) {
            InputBanner(tv, unit)
        }
        DemoHud.Kind.Playback -> Unit
    }
}

@Composable
private fun VolumeDisplay(tv: DemoTvState, unit: TvUnit) {
    Row(
        Modifier
            .background(HUD_BACKGROUND, CircleShape)
            .padding(horizontal = unit * 4f, vertical = unit * 2.5f),
        horizontalArrangement = Arrangement.spacedBy(unit * 2.5f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (tv.isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(unit * 5f),
        )
        if (tv.isMuted) {
            TvText(stringResource(L10n.string.demo_hud_muted), unit, size = 4f, weight = FontWeight.SemiBold)
        } else {
            DemoProgressBar(tv.volume.toDouble() / DemoTvState.MAXIMUM_VOLUME, unit, Modifier.width(unit * 42f))
            TvText(
                tvNumber(tv.volume),
                unit,
                size = 4f,
                weight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                tabularDigits = true,
                modifier = Modifier.widthIn(min = unit * 6f),
            )
        }
    }
}

@Composable
private fun ChannelBanner(tv: DemoTvState, unit: TvUnit) {
    Row(
        Modifier
            .background(HUD_BACKGROUND, unit.corners(2.5f))
            .padding(horizontal = unit * 5f, vertical = unit * 3f),
        horizontalArrangement = Arrangement.spacedBy(unit * 4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvText(tvNumber(tv.channel.number), unit, size = 10f, weight = FontWeight.Bold, tabularDigits = true)
        Box(
            Modifier
                .width(unit * 0.4f)
                .height(unit * 9f)
                .background(Color.White.copy(alpha = 0.4f)),
        )
        Icon(tv.channel.genre.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(unit * 6f))
        TvText(tv.names.name(tv.channel.genre), unit, size = 5f, weight = FontWeight.SemiBold, minimumScale = 0.6f)
    }
}

@Composable
private fun InputBanner(tv: DemoTvState, unit: TvUnit) {
    val input = tv.input ?: return
    Row(
        Modifier
            .background(HUD_BACKGROUND, CircleShape)
            .padding(horizontal = unit * 4f, vertical = unit * 2.5f),
        horizontalArrangement = Arrangement.spacedBy(unit * 2f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.SettingsInputHdmi, contentDescription = null, tint = Color.White, modifier = Modifier.size(unit * 5f))
        TvText(tv.names.name(input), unit, size = 4.5f, weight = FontWeight.SemiBold)
    }
}

/**
 * The quick settings panel the Menu key opens: picture mode, input and picture off. The remote's up
 * and down arrows move the focus, left and right change the picture mode, OK picks.
 */
@Composable
internal fun DemoMenuPanel(menu: DemoMenu, tv: DemoTvState, unit: TvUnit, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxHeight()
            .width(unit * 70f)
            .background(Color.Black.copy(alpha = 0.78f))
            .padding(unit * 5f),
        verticalArrangement = Arrangement.spacedBy(unit * 2f),
    ) {
        TvText(
            stringResource(L10n.string.demo_menu_title),
            unit,
            size = 5f,
            weight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = unit * 2f),
        )
        MenuRow(
            isFocused = menu.focus == DemoMenu.Item.PictureMode,
            title = stringResource(L10n.string.demo_menu_picture_mode),
            value = stringResource(tv.pictureMode.title),
            unit = unit,
        )
        MenuRow(
            isFocused = menu.focus == DemoMenu.Item.Input,
            title = stringResource(L10n.string.demo_menu_input),
            value = tv.input?.let { tv.names.name(it) },
            unit = unit,
        )
        MenuRow(
            isFocused = menu.focus == DemoMenu.Item.PictureOff,
            title = stringResource(L10n.string.demo_menu_picture_off),
            value = null,
            unit = unit,
        )
    }
}

@Composable
private fun MenuRow(isFocused: Boolean, title: String, value: String?, unit: TvUnit) {
    val background by animateColorAsState(
        if (isFocused) Color.White else Color.White.copy(alpha = 0.08f),
        tween(MENU_FOCUS_MILLIS),
        label = "menuRow",
    )
    val titleColor by animateColorAsState(if (isFocused) Color.Black else Color.White, tween(MENU_FOCUS_MILLIS), label = "menuTitle")
    val valueColor by animateColorAsState(
        if (isFocused) Color.Black.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.7f),
        tween(MENU_FOCUS_MILLIS),
        label = "menuValue",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .background(background, unit.corners(1.6f))
            .padding(horizontal = unit * 3f, vertical = unit * 2.4f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvText(
            title,
            unit,
            size = 3.8f,
            weight = FontWeight.SemiBold,
            color = titleColor,
            minimumScale = 0.6f,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Spacer(Modifier.width(unit * 2f))
            TvText(value, unit, size = 3.8f, weight = FontWeight.SemiBold, color = valueColor)
        }
    }
}

/** The channel number being typed on the number pad, in the corner until the TV tunes it. */
@Composable
internal fun DemoTypedDigits(digits: String, unit: TvUnit) {
    Box(Modifier.fillMaxSize().padding(unit * 5f), contentAlignment = Alignment.TopEnd) {
        TvText(
            digits,
            unit,
            size = 10f,
            weight = FontWeight.Bold,
            tabularDigits = true,
            modifier = Modifier
                .background(HUD_BACKGROUND, unit.corners(2f))
                .padding(horizontal = unit * 4f, vertical = unit * 1.5f),
        )
    }
}

private val HUD_BACKGROUND = Color.Black.copy(alpha = 0.6f)
private const val MENU_FOCUS_MILLIS = 150
