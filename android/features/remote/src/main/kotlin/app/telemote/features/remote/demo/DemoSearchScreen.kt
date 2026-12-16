// Ported from ios/App/Features/DemoTV/DemoSearchScreen.swift.
package app.telemote.features.remote.demo

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import app.telemote.protocols.demotv.DemoApp
import app.telemote.protocols.demotv.DemoTvState
import app.telemote.l10n.R as L10n

/**
 * The virtual TV's search: a field the phone's keyboard types into and the apps that match. The
 * remote's left and right arrows move along the results; OK opens the focused one.
 */
@Composable
internal fun DemoSearchScreen(tv: DemoTvState, unit: TvUnit) {
    Box(Modifier.fillMaxSize()) {
        DemoBackdrop(DemoApp.Search.palette)
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = unit * 7f, vertical = unit * 6f),
            verticalArrangement = Arrangement.spacedBy(unit * 4f),
        ) {
            SearchField(tv, unit)
            TvText(
                stringResource(if (tv.searchText.isEmpty()) L10n.string.demo_search_suggestions else L10n.string.demo_search_results),
                unit,
                size = 4.4f,
                weight = FontWeight.SemiBold,
                color = Color.White.copy(alpha = 0.85f),
            )
            val apps = tv.searchResults
            if (apps.isEmpty()) {
                TvText(
                    stringResource(L10n.string.demo_search_no_results, tv.searchText),
                    unit,
                    size = 4f,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 2,
                    modifier = Modifier.padding(top = unit * 2f),
                )
            } else {
                DemoAppGrid(apps, tv.searchFocus, tv.names, unit, tileHeight = 18f)
            }
        }
    }
}

@Composable
private fun SearchField(tv: DemoTvState, unit: TvUnit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(unit * 11f)
            .background(Color.White.copy(alpha = 0.12f), unit.corners(2.5f))
            .padding(horizontal = unit * 4f),
        horizontalArrangement = Arrangement.spacedBy(unit * 2.5f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Search,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(unit * 5f),
        )
        if (tv.searchText.isEmpty()) {
            TvText(
                stringResource(L10n.string.demo_search_placeholder),
                unit,
                size = 4.6f,
                weight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.weight(1f, fill = false),
            )
        } else {
            TvText(tv.searchText, unit, size = 4.6f, weight = FontWeight.Medium, modifier = Modifier.weight(1f, fill = false))
        }
        if (tv.isTextFieldFocused) {
            DemoCursor(unit * 5.5f)
        }
    }
}

/** The blinking text cursor of a focused field. */
@Composable
private fun DemoCursor(height: Dp) {
    val seconds by tvClockSeconds(isRunning = true, intervalMillis = SLOW_FRAME_MILLIS)
    val isVisible = (seconds * 2).toLong() % 2 == 0L
    Box(
        Modifier
            .width(max(1.dp, height / CURSOR_ASPECT))
            .height(height)
            .background(if (isVisible) Color.White else Color.Transparent),
    )
}

private const val CURSOR_ASPECT = 9f
