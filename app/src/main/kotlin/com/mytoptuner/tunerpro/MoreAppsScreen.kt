package com.mytoptuner.tunerpro

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mytoptuner.tunerpro.platform.BackHandler
import com.mytoptuner.tunerpro.platform.ScrollbarLazyColumn

/**
 * Экран «Наши приложения»: другие приложения разработчика в Microsoft Store.
 * Открывается поверх тюнера во всё окно; Esc или стрелка — назад.
 */
@Composable
fun MoreAppsScreen(colors: ThemeColors, strings: Strings, languageCode: String, onBack: () -> Unit) {
    // null — ещё читаем, пустой список — показывать нечего.
    var apps by remember { mutableStateOf<List<StoreApp>?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshRequests by remember { mutableIntStateOf(0) }

    BackHandler(enabled = true, onBack = onBack)

    LaunchedEffect(refreshRequests, languageCode) {
        refreshing = true
        try {
            apps = MoreApps.load(languageCode, force = refreshRequests > 0)
        } finally {
            refreshing = false
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = colors.text)
                }
                Text(strings.moreApps, color = colors.text, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(start = 4.dp))
                IconButton(onClick = { refreshRequests++ }, enabled = !refreshing) {
                    if (refreshing) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = colors.accent, strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = null, tint = colors.textSecondary)
                    }
                }
            }
            val loaded = apps
            when {
                loaded == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                    CircularProgressIndicator(color = colors.accent)
                }
                loaded.isEmpty() -> Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
                    Text(strings.moreAppsEmpty, color = colors.textSecondary, textAlign = TextAlign.Center)
                }
                else -> ScrollbarLazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    items(loaded, key = { it.key }) { app ->
                        AppCard(colors, app) { MoreApps.openInStore(app) }
                    }
                }
            }
        }
    }
}

/** Карточка приложения: логотип, название и цена из магазина. */
@Composable
private fun AppCard(colors: ThemeColors, app: StoreApp, onClick: () -> Unit) {
    Row(
        Modifier.widthIn(max = 760.dp).fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(colors, app)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(app.title, color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            // Название магазина одинаково во всех языках, а цену магазин присылает уже переведённой.
            Text(if (app.subtitle.isEmpty()) "Microsoft Store" else "Microsoft Store  ·  ${app.subtitle}",
                color = colors.accent, fontSize = 12.sp)
        }
        Text("›", fontSize = 24.sp, color = colors.textSecondary)
    }
}

/** Логотип. Пока грузится — нейтральный квадрат, чтобы вёрстка не прыгала. */
@Composable
private fun AppIcon(colors: ThemeColors, app: StoreApp) {
    val icon by produceState(initialValue = MoreApps.cachedIcon(app.key), app.key) {
        if (value == null) value = MoreApps.icon(app)
    }
    val shape = RoundedCornerShape(14.dp)
    val bitmap: ImageBitmap? = icon
    if (bitmap != null) {
        Image(bitmap, app.title, Modifier.size(64.dp).clip(shape), contentScale = ContentScale.Crop)
    } else {
        Box(Modifier.size(64.dp).clip(shape).background(colors.card))
    }
}
