package com.mytoptuner.tunerpro

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.mytoptuner.tunerpro.platform.AppPaths
import com.mytoptuner.tunerpro.platform.PrefsFile
import java.io.File

/**
 * Настройки между запусками. В Android-версии всё жило только в памяти; на ПК
 * выбор инструмента, строя, языка и т. п. сохраняется в %LOCALAPPDATA%\TunerPro\config.
 *
 * Для снимков вне экрана store = null: берутся значения по умолчанию, файл владельца не трогается.
 */
object Stored {
    var store: PrefsFile? = null

    fun openDefault() {
        store = PrefsFile(File(AppPaths.configDir, "settings.json"))
    }
}

@Composable
fun <T> rememberStored(key: String, default: T, encode: (T) -> String, decode: (String) -> T?): MutableState<T> {
    val state = remember {
        mutableStateOf(Stored.store?.getString(key, null)?.let { runCatching { decode(it) }.getOrNull() } ?: default)
    }
    LaunchedEffect(state.value) {
        val value = encode(state.value)
        if (Stored.store?.getString(key, null) != value) Stored.store?.edit { putString(key, value) }
    }
    return state
}

@Composable
inline fun <reified E : Enum<E>> rememberStoredEnum(key: String, default: E): MutableState<E> =
    rememberStored(key, default, { it.name }, { name -> enumValues<E>().firstOrNull { it.name == name } })

@Composable
fun rememberStoredInt(key: String, default: Int): MutableState<Int> =
    rememberStored(key, default, { it.toString() }, { it.toIntOrNull() })

@Composable
fun rememberStoredFloat(key: String, default: Float): MutableState<Float> =
    rememberStored(key, default, { it.toString() }, { it.toFloatOrNull() })

@Composable
fun rememberStoredBoolean(key: String, default: Boolean): MutableState<Boolean> =
    rememberStored(key, default, { it.toString() }, { it.toBooleanStrictOrNull() })
