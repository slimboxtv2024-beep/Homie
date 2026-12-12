package ru.iptvsimple.home

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

private const val WEATHER_TAG = "HomieWeather"
private const val WEATHER_REFRESH_INTERVAL_MS = 30 * 60 * 1000L

private sealed interface WeatherState {
    data object Loading : WeatherState
    data object Unavailable : WeatherState
    data class Current(val temperatureC: Int, val code: Int) : WeatherState
}

@Composable
fun WeatherSummary(
    fontSize: TextUnit = ts(13f),
    fontWeight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val cached = remember { readCachedWeather(context) }
    var state by remember { mutableStateOf<WeatherState>(cached ?: WeatherState.Loading) }
    val refreshRequests = remember { Channel<Unit>(Channel.CONFLATED) }

    DisposableEffect(context, refreshRequests) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refreshRequests.trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        onDispose {
            context.unregisterReceiver(receiver)
            refreshRequests.close()
        }
    }

    LaunchedEffect(context, refreshRequests) {
        // Delay the first request so the launcher screen is not blocked during startup.
        delay(5_000)
        while (true) {
            state = try {
                withContext(Dispatchers.IO) { fetchKokshetauWeather() }
                    .also { writeCachedWeather(context, it) }
            } catch (exception: IOException) {
                Log.w(WEATHER_TAG, "Weather request failed", exception)
                readCachedWeather(context) ?: WeatherState.Unavailable
            } catch (exception: JSONException) {
                Log.w(WEATHER_TAG, "Could not read weather response", exception)
                readCachedWeather(context) ?: WeatherState.Unavailable
            }
            // Some TVs send both screen-on and user-present on wake; coalesce them.
            withTimeoutOrNull(WEATHER_REFRESH_INTERVAL_MS) {
                refreshRequests.receive()
                delay(2_000)
                while (refreshRequests.tryReceive().isSuccess) Unit
            }
        }
    }

    val text = when (val weather = state) {
        WeatherState.Loading -> buildAnnotatedString {
            append(stringResource(R.string.weather_loading))
        }
        WeatherState.Unavailable -> buildAnnotatedString {
            append(stringResource(R.string.weather_unavailable))
        }
        is WeatherState.Current -> {
            val condition = stringResource(weatherConditionResource(weather.code))
            val temperature = stringResource(R.string.weather_temperature, weather.temperatureC)
            buildAnnotatedString {
                withStyle(SpanStyle(fontSize = fontSize, fontWeight = fontWeight)) {
                    append(temperature)
                }
                withStyle(SpanStyle(fontSize = ts(14f))) {
                    append(" · $condition")
                }
            }
        }
    }
    Text(
        text = text,
        color = Palette.InkSoft,
        fontSize = fontSize,
        fontWeight = fontWeight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun fetchKokshetauWeather(): WeatherState.Current {
    val url = URL(
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=53.2833&longitude=69.3833" +
            "&current=temperature_2m,weather_code&timezone=Asia%2FAlmaty",
    )
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json")
        if (connection.responseCode !in 200..299) {
            throw IOException("Weather service returned HTTP ${connection.responseCode}")
        }
        val response = connection.inputStream.bufferedReader().use { it.readText() }
        val current = JSONObject(response).getJSONObject("current")
        return WeatherState.Current(
            temperatureC = current.getDouble("temperature_2m").roundToInt(),
            code = current.getInt("weather_code"),
        )
    } finally {
        connection.disconnect()
    }
}

private fun weatherConditionResource(code: Int): Int = when (code) {
    0 -> R.string.weather_clear
    1 -> R.string.weather_mostly_clear
    2 -> R.string.weather_partly_cloudy
    3 -> R.string.weather_overcast
    45, 48 -> R.string.weather_fog
    in 51..57 -> R.string.weather_drizzle
    in 61..67 -> R.string.weather_rain
    in 71..77 -> R.string.weather_snow
    in 80..82 -> R.string.weather_showers
    85, 86 -> R.string.weather_snow_showers
    95, 96, 99 -> R.string.weather_thunderstorm
    else -> R.string.weather_unknown
}

private fun readCachedWeather(context: Context): WeatherState.Current? {
    val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    val temperature = prefs.getFloat("temperature", Float.NaN)
    val code = prefs.getInt("code", -1)
    val cachedAt = prefs.getLong("cached_at", 0)
    val freshFor = 2 * 60 * 60 * 1000L
    if (temperature.isNaN() || code < 0 || System.currentTimeMillis() - cachedAt > freshFor) return null
    return WeatherState.Current(temperature.roundToInt(), code)
}

private fun writeCachedWeather(context: Context, weather: WeatherState.Current) {
    context.getSharedPreferences("weather", Context.MODE_PRIVATE).edit()
        .putFloat("temperature", weather.temperatureC.toFloat())
        .putInt("code", weather.code)
        .putLong("cached_at", System.currentTimeMillis())
        .apply()
}
