// Ported from ios/App/Features/DemoTV/DemoTVHome.swift.
package app.telemote.features.remote.demo

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoTvNames
import app.telemote.protocols.demotv.DemoTvState
import app.telemote.l10n.R as L10n

/**
 * The virtual TV's home screen: a banner for the focused app above a grid of app tiles. The focus
 * follows the remote's arrows; OK opens the focused app.
 */
@Composable
internal fun DemoTvHome(tv: DemoTvState, unit: TvUnit) {
    val apps = DemoApp.entries
    val focusedIndex = tv.homeFocus.coerceIn(0, apps.size - 1)
    val focused = apps[focusedIndex]
    Box(Modifier.fillMaxSize()) {
        DemoBackdrop(focused.palette)
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = unit * 7f, vertical = unit * 5f),
            verticalArrangement = Arrangement.spacedBy(unit * 3f),
        ) {
            Banner(focused, tv.names, unit)
            TvText(
                stringResource(L10n.string.demo_home_apps),
                unit,
                size = 4.6f,
                weight = FontWeight.SemiBold,
                color = Color.White.copy(alpha = 0.85f),
            )
            DemoAppGrid(apps, focusedIndex, tv.names, unit, tileHeight = 19f)
        }
    }
}

/** The focused app, large: it changes, fading, as the focus moves. */
@Composable
private fun Banner(app: DemoApp, names: DemoTvNames, unit: TvUnit) {
    Crossfade(app, Modifier.fillMaxWidth().height(unit * 33f), animationSpec = tween(FOCUS_MILLIS), label = "banner") { shown ->
        Box(
            Modifier
                .fillMaxSize()
                .background(shown.palette.gradient, unit.corners(3f)),
        ) {
            Icon(
                shown.icon,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.22f),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = unit * 8f)
                    .size(unit * 22f),
            )
            TvText(
                names.name(shown),
                unit,
                size = 7f,
                weight = FontWeight.Bold,
                minimumScale = 0.5f,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(unit * 4f),
            )
        }
    }
}

/** App tiles in rows of [DemoTvState.HOME_COLUMNS], as the home and search screens lay them out. */
@Composable
internal fun DemoAppGrid(apps: List<DemoApp>, focusedIndex: Int, names: DemoTvNames, unit: TvUnit, tileHeight: Float) {
    val columns = DemoTvState.HOME_COLUMNS
    Column(verticalArrangement = Arrangement.spacedBy(unit * 3.5f)) {
        apps.chunked(columns).forEachIndexed { row, rowApps ->
            Row(horizontalArrangement = Arrangement.spacedBy(unit * 3.5f)) {
                rowApps.forEachIndexed { column, app ->
                    DemoAppTile(
                        app = app,
                        name = names.name(app),
                        isFocused = row * columns + column == focusedIndex,
                        unit = unit,
                        modifier = Modifier.weight(1f).height(unit * tileHeight),
                    )
                }
                repeat(columns - rowApps.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** An app tile on the virtual TV; the focused one grows and gets a white outline. */
@Composable
internal fun DemoAppTile(app: DemoApp, name: String, isFocused: Boolean, unit: TvUnit, modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (isFocused) FOCUSED_SCALE else 1f, spring(), label = "tileScale")
    val outline by animateDpAsState(if (isFocused) unit * 0.7f else 0.dp, spring(), label = "tileOutline")
    val elevation by animateDpAsState(if (isFocused) unit * 2f else 0.dp, spring(), label = "tileShadow")
    val shape = unit.corners(2.4f)
    Box(
        modifier
            .zIndex(if (isFocused) 1f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(elevation, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .background(app.palette.gradient, shape)
            .then(if (outline > 0.dp) Modifier.border(outline, Color.White, shape) else Modifier),
    ) {
        Icon(
            app.icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = unit * 4f)
                .size(unit * 7.5f),
        )
        TvText(
            name,
            unit,
            size = 3.2f,
            weight = FontWeight.SemiBold,
            minimumScale = 0.6f,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = unit * 2f, end = unit * 2f, bottom = unit * 1.6f),
        )
    }
}

private const val FOCUSED_SCALE = 1.08f
private const val FOCUS_MILLIS = 300
