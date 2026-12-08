package com.mytoptuner.tunerpro

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Другие приложения разработчика. Сам список — это ссылки на Google Play
 * (assets/more_apps.txt); название и логотип каждой строки берутся из данных,
 * запечённых в сборку задачей prefetchPlayApps.
 *
 * Экран рисуется в два шага: сначала известное — мгновенно и без интернета, —
 * а затем, не чаще раза в сутки, список и строки молча подменяются свежими
 * данными из Google Play. Ожидания это не добавляет: пока идёт обновление,
 * человек уже видит прежний список.
 */
@Composable
fun MoreAppsScreen(
    colors: ThemeColors,
    strings: Strings,
    modifier: Modifier = Modifier,
    onClose: () -> Unit
) {
    val context = LocalContext.current

    // Сначала рисуем то, что уже есть — запечённое сборкой или прошлый кеш, — и
    // только потом, раз в сутки, подменяем свежим списком из Google Play.
    var links by remember { mutableStateOf<List<PlayAppLink>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        links = MoreApps.knownLinks(context)
        MoreApps.refreshedLinks(context)?.let { links = it }
        loading = false
    }

    // Системная «назад» закрывает экран, а не приложение.
    BackHandler(onBack = onClose)

    Surface(modifier = modifier.fillMaxSize(), color = colors.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Шапка повторяет верхнюю строку главного экрана — тот же отступ под статус-бар.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 40.dp, start = 4.dp, end = 16.dp, bottom = 4.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = strings.done,
                        tint = colors.text
                    )
                }
                Text(
                    text = strings.moreApps,
                    color = colors.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (links.isEmpty() && !loading) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .clip(CircleShape)
                                .background(colors.accent.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.ShoppingCart,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(46.dp)
                            )
                        }
                        Spacer(Modifier.height(20.dp))
                        Text(
                            text = strings.moreAppsEmpty,
                            color = colors.textSecondary,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(links, key = { it.packageId }) { link ->
                        PlayAppRow(link = link, colors = colors, strings = strings) {
                            openInPlay(context, link)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayAppRow(
    link: PlayAppLink,
    colors: ThemeColors,
    strings: Strings,
    onClick: () -> Unit
) {
    val context = LocalContext.current

    // Данные запрашиваются на строку, а не на весь список: длинный список стоит
    // одного небольшого запроса на видимую строку, и то не чаще раза в сутки.
    // Сначала показывается известное, потом молча подменяется обновлённым.
    var details by remember(link.packageId) { mutableStateOf<PlayAppDetails?>(null) }
    var loading by remember(link.packageId) { mutableStateOf(true) }
    LaunchedEffect(link.packageId) {
        details = MoreApps.known(context, link)
        MoreApps.refreshedDetails(context, link)?.let { details = it }
        loading = false
    }

    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        color = colors.card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(0.5.dp, colors.divider)
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surface),
                contentAlignment = Alignment.Center
            ) {
                val icon = details?.icon
                when {
                    icon != null -> Image(
                        bitmap = icon,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )

                    loading -> CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = colors.accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = details?.title ?: link.packageId,
                    color = colors.text,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = strings.openInPlay,
                    color = colors.accent,
                    fontSize = 13.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textSecondary
            )
        }
    }
}

/**
 * Пакет магазина. Привязка интента к нему важна на устройствах, где стоит ещё и
 * Play Console: иначе ссылки market:// перехватывает он.
 */
private const val PLAY_STORE_PACKAGE = "com.android.vending"

/** Открывает Play Маркет, если он установлен, иначе — страницу в браузере. */
private fun openInPlay(context: Context, link: PlayAppLink) {
    val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + link.packageId))
        .setPackage(PLAY_STORE_PACKAGE)
    try {
        context.startActivity(market)
    } catch (e: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
        } catch (e2: ActivityNotFoundException) {
            // ни магазина, ни браузера — сделать больше нечего
        }
    }
}
