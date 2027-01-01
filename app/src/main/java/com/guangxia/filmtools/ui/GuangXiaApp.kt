package com.guangxia.filmtools.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.guangxia.filmtools.ui.screens.FilmScreen
import com.guangxia.filmtools.ui.screens.FlashScreen
import com.guangxia.filmtools.ui.screens.MeterScreen
import com.guangxia.filmtools.ui.screens.ReciprocityScreen
import com.guangxia.filmtools.ui.theme.Carbon
import com.guangxia.filmtools.ui.theme.FilmAccent
import com.guangxia.filmtools.ui.theme.FlashAccent
import com.guangxia.filmtools.ui.theme.LeicaRed
import com.guangxia.filmtools.ui.theme.MeterAccent
import com.guangxia.filmtools.ui.theme.MutedDim
import com.guangxia.filmtools.ui.theme.PanelSoft
import com.guangxia.filmtools.ui.theme.Paper
import com.guangxia.filmtools.ui.theme.ToolAccent

private data class Destination(val route: String, val label: String)

private val destinations = listOf(
    Destination("meter", "测光"),
    Destination("flash", "闪光"),
    Destination("reciprocity", "倒易律"),
    Destination("film", "胶卷"),
)

@Composable
fun GuangXiaApp(viewModel: MainViewModel) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val cameras by viewModel.cameras.collectAsStateWithLifecycle()
    val currentRoute = backStack?.destination?.route ?: "meter"

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Carbon,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            LeicaBottomBar(
                currentRoute = currentRoute,
                onSelect = { route ->
                    if (route != currentRoute) {
                        navController.navigate(route) {
                            launchSingleTop = true
                            popUpTo("meter") { saveState = true }
                            restoreState = true
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            NavHost(
                navController = navController,
                startDestination = "meter",
                enterTransition = { fadeIn(animationSpec = tween(180)) },
                exitTransition = { fadeOut(animationSpec = tween(150)) },
            ) {
                composable("meter") {
                    val reading by viewModel.meterReading.collectAsStateWithLifecycle()
                    val cameraError by viewModel.cameraError.collectAsStateWithLifecycle()
                    ToolAccent(MeterAccent) {
                        MeterScreen(viewModel, settings, reading, cameraError)
                    }
                }
                composable("flash") {
                    ToolAccent(FlashAccent) {
                        FlashScreen(settings.distanceUnit, viewModel::setDistanceUnit)
                    }
                }
                composable("reciprocity") {
                    ToolAccent(MeterAccent) {
                        ReciprocityScreen()
                    }
                }
                composable("film") {
                    ToolAccent(FilmAccent) {
                        FilmScreen(cameras, viewModel)
                    }
                }
            }
        }
    }
}

@Composable
private fun LeicaBottomBar(
    currentRoute: String,
    onSelect: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Carbon)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 0.5.dp, color = PanelSoft)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEach { destination ->
                val isSelected = currentRoute == destination.route
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .semantics { selected = isSelected }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(destination.route) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = destination.label,
                            color = if (isSelected) Paper else MutedDim,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.sp,
                                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                letterSpacing = 1.2.sp,
                            ),
                        )
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .alpha(if (isSelected) 1f else 0f)
                                .background(LeicaRed, CircleShape),
                        )
                    }
                }
            }
        }
    }
}
