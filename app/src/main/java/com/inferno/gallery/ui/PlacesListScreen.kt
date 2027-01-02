package com.inferno.gallery.ui

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.inferno.gallery.R
import com.inferno.gallery.data.db.BucketInfo
import com.inferno.gallery.ui.components.ExpressiveFilledIconButton
import com.inferno.gallery.ui.theme.IconSizeTokens
import com.inferno.gallery.ui.theme.ShapeFull
import com.inferno.gallery.ui.utils.pressScale
import java.text.NumberFormat

private enum class PlacesSortMode { MOST_PHOTOS, NAME, FEWEST_PHOTOS }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlacesListScreen(
    onNavigateUp: () -> Unit,
    onNavigateToMap: () -> Unit,
    onPlaceClick: (String) -> Unit,
    viewModel: GalleryViewModel = viewModel()
) {
    val placesClusters by viewModel.placesClusters.collectAsState()
    val placesClustersLoaded by viewModel.placesClustersLoaded.collectAsState()
    val gpsScanState by viewModel.gpsScanState.collectAsState()
    val haptic = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }
    val numberFormat = remember { NumberFormat.getIntegerInstance() }
    var sortMode by rememberSaveable { mutableStateOf(PlacesSortMode.MOST_PHOTOS) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var isPlaceSearchActive by rememberSaveable { mutableStateOf(false) }
    var placeSearchQuery by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(isPlaceSearchActive) {
        if (isPlaceSearchActive) {
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    // Load map media on entry. Place clusters are observed independently from Room;
    // wait for their first query result before deciding whether a GPS scan is needed.
    LaunchedEffect(Unit) {
        viewModel.loadGeotaggedMedia()
    }
    var hasAttemptedAutoGpsScan by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(placesClustersLoaded, placesClusters.isEmpty(), gpsScanState) {
        if (
            placesClustersLoaded &&
            placesClusters.isEmpty() &&
            gpsScanState is GalleryViewModel.GpsScanState.Idle &&
            !hasAttemptedAutoGpsScan
        ) {
            hasAttemptedAutoGpsScan = true
            viewModel.scanGpsMetadata()
        }
    }

    val sortedPlaces = remember(placesClusters, sortMode) {
        when (sortMode) {
            PlacesSortMode.MOST_PHOTOS -> placesClusters.sortedWith(
                compareByDescending<BucketInfo> { it.itemCount }.thenBy { it.bucketName.lowercase() }
            )
            PlacesSortMode.NAME -> placesClusters.sortedBy { it.bucketName.lowercase() }
            PlacesSortMode.FEWEST_PHOTOS -> placesClusters.sortedWith(
                compareBy<BucketInfo> { it.itemCount }.thenBy { it.bucketName.lowercase() }
            )
        }
    }
    val visiblePlaces = remember(sortedPlaces, placeSearchQuery) {
        val query = placeSearchQuery.trim()
        if (query.isEmpty()) sortedPlaces
        else sortedPlaces.filter { it.bucketName.contains(query, ignoreCase = true) }
    }
    val scanState = gpsScanState as? GalleryViewModel.GpsScanState.Scanning
    val isScanning = scanState != null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    if (isPlaceSearchActive) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.foundation.text.BasicTextField(
                                value = placeSearchQuery,
                                onValueChange = { placeSearchQuery = it },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = { keyboardController?.hide() }
                                ),
                                textStyle = MaterialTheme.typography.titleMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurface
                                ),
                                modifier = Modifier.weight(1f).focusRequester(searchFocusRequester),
                                decorationBox = { innerTextField ->
                                    Box(contentAlignment = Alignment.CenterStart) {
                                        if (placeSearchQuery.isEmpty()) {
                                            Text(
                                                stringResource(R.string.places_search_hint),
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        innerTextField()
                                    }
                                }
                            )
                            if (placeSearchQuery.isNotEmpty()) {
                                FilledTonalIconButton(
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        placeSearchQuery = ""
                                        searchFocusRequester.requestFocus()
                                        keyboardController?.show()
                                    },
                                    modifier = Modifier.size(48.dp),
                                    shape = CircleShape,
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_close),
                                        contentDescription = stringResource(R.string.action_clear),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            stringResource(R.string.places_title),
                            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Normal)
                        )
                    }
                },
                navigationIcon = {
                    ExpressiveFilledIconButton(
                        onClick = onNavigateUp,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_arrow_back),
                            contentDescription = stringResource(R.string.action_back),
                            modifier = Modifier.size(IconSizeTokens.L)
                        )
                    }
                },
                actions = {
                    if (placesClusters.isNotEmpty()) {
                        FilledTonalIconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (isPlaceSearchActive) {
                                    keyboardController?.hide()
                                    placeSearchQuery = ""
                                    isPlaceSearchActive = false
                                } else {
                                    isPlaceSearchActive = true
                                }
                            },
                            shape = CircleShape,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            modifier = Modifier.padding(end = 8.dp).size(48.dp)
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(
                                    if (isPlaceSearchActive) R.drawable.ic_ms_close else R.drawable.ic_ms_search
                                ),
                                contentDescription = stringResource(
                                    if (isPlaceSearchActive) R.string.action_close else R.string.places_search_cd
                                ),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    FilledTonalIconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.scanGpsMetadata()
                        },
                        enabled = !isScanning,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (isScanning) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = if (isScanning) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        ),
                        modifier = Modifier
                            .padding(end = 10.dp)
                            .size(48.dp)
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        } else {
                            Icon(
                                imageVector = ImageVector.vectorResource(R.drawable.ic_ms_refresh),
                                contentDescription = stringResource(R.string.places_rescan_cd),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = Modifier.fillMaxSize()
    ) { paddingValues ->
        if (sortedPlaces.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(64.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(
                                        if (isScanning) R.drawable.ic_ms_location_on else R.drawable.ic_ms_location_off
                                    ),
                                    contentDescription = null,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (isScanning) R.string.map_scanning_gps
                                    else R.string.places_no_geotag_title
                                ),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = if (scanState != null && scanState.total > 0) {
                                    stringResource(R.string.map_scanning_progress, scanState.processed, scanState.total)
                                } else {
                                    stringResource(R.string.places_no_geotag_desc)
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.scanGpsMetadata()
                                },
                                enabled = !isScanning,
                                shape = ShapeFull
                            ) {
                                if (isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                } else {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_refresh),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = stringResource(R.string.places_scan_cta),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
                                )
                            }

                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onNavigateToMap()
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                shape = ShapeFull,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(R.drawable.ic_ms_map),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.places_open_map),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val totalPhotos = remember(sortedPlaces) { sortedPlaces.sumOf { it.itemCount } }
            val placesGridState = rememberLazyGridState()
            val showProgressBanner = isScanning && scanState != null && scanState.total > 0
            val headerItemCount = if (showProgressBanner) 3 else 2
            val screenWidthDp = com.inferno.gallery.ui.utils.rememberScreenWidthDp()
            val placeColumns = when {
                screenWidthDp >= 840 -> 4
                screenWidthDp >= 600 -> 3
                else -> 2
            }

            Box(modifier = Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    state = placesGridState,
                    columns = GridCells.Fixed(placeColumns),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = paddingValues.calculateTopPadding() + 6.dp,
                        bottom = paddingValues.calculateBottomPadding() + 28.dp
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (showProgressBanner && scanState != null) {
                        item(span = { GridItemSpan(placeColumns) }) {
                            val progress = (scanState.processed.toFloat() / scanState.total.toFloat()).coerceIn(0f, 1f)
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = stringResource(R.string.places_scanning_gps_sub),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "${numberFormat.format(scanState.processed)} / ${numberFormat.format(scanState.total)}",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.Medium,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { progress },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp),
                                        color = MaterialTheme.colorScheme.primary,
                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        strokeCap = StrokeCap.Round
                                    )
                                }
                            }
                        }
                    }

                    // ── Tonal Vector Cartography Map View Card ──
                    item(span = { GridItemSpan(placeColumns) }) {
                        val placesCountText = stringResource(
                            if (sortedPlaces.size == 1) R.string.collections_places_count_one
                            else R.string.collections_places_count_many,
                            sortedPlaces.size
                        )
                        val itemsCountText = if (totalPhotos == 1) {
                            stringResource(R.string.places_items_count_one)
                        } else {
                            stringResource(R.string.places_items_count_many, numberFormat.format(totalPhotos))
                        }

                        MapHeroTonalCard(
                            title = stringResource(R.string.places_map_view_title),
                            subtitle = stringResource(R.string.map_photos_places_summary, placesCountText, itemsCountText),
                            actionLabel = stringResource(R.string.places_open_map),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onNavigateToMap()
                            }
                        )
                    }

                    // ── Places Count + Sort Toggle Row ──
                    item(span = { GridItemSpan(placeColumns) }) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 2.dp, top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(
                                    if (visiblePlaces.size == 1) R.string.collections_places_count_one
                                    else R.string.collections_places_count_many,
                                    visiblePlaces.size
                                ),
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = MaterialTheme.colorScheme.primary
                            )

                            Box {
                                Surface(
                                    onClick = { sortMenuExpanded = true },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    shape = ShapeFull,
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    contentColor = MaterialTheme.colorScheme.onSurface
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_sort),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = stringResource(
                                                when (sortMode) {
                                                    PlacesSortMode.MOST_PHOTOS -> R.string.places_sort_most_short
                                                    PlacesSortMode.NAME -> R.string.places_sort_az
                                                    PlacesSortMode.FEWEST_PHOTOS -> R.string.places_sort_fewest_short
                                                }
                                            ),
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
                                        )
                                        Icon(
                                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_keyboard_arrow_down),
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                DropdownMenu(
                                    expanded = sortMenuExpanded,
                                    onDismissRequest = { sortMenuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.places_sort_most)) },
                                        trailingIcon = {
                                            if (sortMode == PlacesSortMode.MOST_PHOTOS) Text("✓")
                                        },
                                        onClick = {
                                            sortMode = PlacesSortMode.MOST_PHOTOS
                                            sortMenuExpanded = false
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.places_sort_az)) },
                                        trailingIcon = {
                                            if (sortMode == PlacesSortMode.NAME) Text("✓")
                                        },
                                        onClick = {
                                            sortMode = PlacesSortMode.NAME
                                            sortMenuExpanded = false
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.places_sort_fewest)) },
                                        trailingIcon = {
                                            if (sortMode == PlacesSortMode.FEWEST_PHOTOS) Text("✓")
                                        },
                                        onClick = {
                                            sortMode = PlacesSortMode.FEWEST_PHOTOS
                                            sortMenuExpanded = false
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // ── Scrim-Free Frame-and-Caption Place Cards ──
                    if (visiblePlaces.isEmpty()) {
                        item(span = { GridItemSpan(placeColumns) }) {
                            val isSearchingPlaces = placeSearchQuery.isNotBlank()
                            val isScanningPlaces = gpsScanState is GalleryViewModel.GpsScanState.Scanning
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp, horizontal = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = when {
                                        isSearchingPlaces -> stringResource(R.string.places_search_empty_title)
                                        isScanningPlaces -> stringResource(R.string.places_scanning_title)
                                        else -> stringResource(R.string.places_empty_title)
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = when {
                                        isSearchingPlaces -> stringResource(R.string.places_search_empty_subtitle)
                                        isScanningPlaces -> stringResource(R.string.places_scanning_subtitle)
                                        else -> stringResource(R.string.places_empty_subtitle)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                if (isSearchingPlaces) {
                                    FilledTonalButton(
                                        onClick = {
                                            placeSearchQuery = ""
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    ) {
                                        Text(stringResource(R.string.action_clear))
                                    }
                                }
                            }
                        }
                    } else {
                        items(visiblePlaces, key = { it.bucketName }) { place ->
                            PlaceGridCard(
                                place = place,
                                numberFormat = numberFormat,
                                onClick = { onPlaceClick(place.bucketName) }
                            )
                        }
                    }
                }

                com.inferno.gallery.ui.components.ExpressiveScrollBar(
                    gridState = placesGridState,
                    totalItemsCount = visiblePlaces.size + headerItemCount,
                    labelProvider = { index ->
                        visiblePlaces.getOrNull((index - headerItemCount).coerceAtLeast(0))?.bucketName
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(
                            top = paddingValues.calculateTopPadding(),
                            bottom = paddingValues.calculateBottomPadding()
                        )
                )
            }
        }
    }
}

@Composable
private fun MapHeroTonalCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    val containerColor = MaterialTheme.colorScheme.surfaceContainer
    val contourHighColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val routeColor = MaterialTheme.colorScheme.primaryContainer
    val pinColor = MaterialTheme.colorScheme.primary
    val pinInnerColor = MaterialTheme.colorScheme.onPrimary

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp)
            .pressScale()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Right-anchored bespoke M3 contour cartography leaving calm left space for text
            Canvas(
                modifier = Modifier
                    .fillMaxWidth(0.56f)
                    .fillMaxHeight()
                    .align(Alignment.CenterEnd)
            ) {
                val w = size.width
                val h = size.height

                val contour1 = Path().apply {
                    moveTo(w * 0.14f, h)
                    cubicTo(w * 0.28f, h * 0.56f, w * 0.58f, h * 0.42f, w * 0.72f, -h * 0.08f)
                    lineTo(w, -h * 0.08f)
                    lineTo(w, h)
                    close()
                }
                drawPath(path = contour1, color = containerColor)

                val contour2 = Path().apply {
                    moveTo(w * 0.40f, h)
                    cubicTo(w * 0.54f, h * 0.62f, w * 0.78f, h * 0.50f, w, h * 0.22f)
                    lineTo(w, h)
                    close()
                }
                drawPath(path = contour2, color = contourHighColor.copy(alpha = 0.72f))

                val routePath = Path().apply {
                    moveTo(w * 0.22f, h * 1.04f)
                    cubicTo(w * 0.44f, h * 0.58f, w * 0.68f, h * 0.48f, w * 0.96f, h * 0.08f)
                }
                drawPath(
                    path = routePath,
                    color = routeColor.copy(alpha = 0.85f),
                    style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round)
                )

                val pinCx = w * 0.72f
                val pinCy = h * 0.34f
                val pinRadius = 15.dp.toPx()

                drawCircle(
                    color = routeColor.copy(alpha = 0.50f),
                    radius = pinRadius * 1.45f,
                    center = Offset(pinCx, pinCy + pinRadius * 0.35f)
                )

                val pinBody = Path().apply {
                    moveTo(pinCx, pinCy + pinRadius * 1.55f)
                    cubicTo(
                        pinCx - pinRadius * 0.9f, pinCy + pinRadius * 0.75f,
                        pinCx - pinRadius, pinCy + pinRadius * 0.25f,
                        pinCx - pinRadius, pinCy
                    )
                    cubicTo(
                        pinCx - pinRadius, pinCy - pinRadius * 0.85f,
                        pinCx + pinRadius, pinCy - pinRadius * 0.85f,
                        pinCx + pinRadius, pinCy
                    )
                    cubicTo(
                        pinCx + pinRadius, pinCy + pinRadius * 0.25f,
                        pinCx + pinRadius * 0.9f, pinCy + pinRadius * 0.75f,
                        pinCx, pinCy + pinRadius * 1.55f
                    )
                    close()
                }
                drawPath(path = pinBody, color = pinColor)
                drawCircle(
                    color = pinInnerColor,
                    radius = pinRadius * 0.36f,
                    center = Offset(pinCx, pinCy)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth(0.64f)
                    .fillMaxHeight()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = ShapeFull,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = actionLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium)
                        )
                        Icon(
                            imageVector = ImageVector.vectorResource(R.drawable.ic_ms_chevron_right),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaceGridCard(
    place: BucketInfo,
    numberFormat: NumberFormat,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier
            .fillMaxWidth()
            .pressScale()
    ) {
        Column(modifier = Modifier.padding(6.dp)) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(Uri.parse(place.representativeUri))
                        .size(420)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .crossfade(false)
                        .build(),
                    contentDescription = place.bucketName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = place.bucketName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (place.itemCount == 1) {
                            stringResource(R.string.places_items_count_one)
                        } else {
                            stringResource(R.string.places_items_count_many, numberFormat.format(place.itemCount))
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                Icon(
                    imageVector = ImageVector.vectorResource(R.drawable.ic_ms_chevron_right),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
