package ru.iptvsimple.home

import android.util.Log
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
fun WeatherSummary() {
    var state by remember { mutableStateOf<WeatherState>(WeatherState.Loading) }

    LaunchedEffect(Unit) {
        while (true) {
            state = try {
                withContext(Dispatchers.IO) { fetchKokshetauWeather() }
            } catch (exception: IOException) {
                Log.w(WEATHER_TAG, "Weather request failed", exception)
                WeatherState.Unavailable
            } catch (exception: JSONException) {
                Log.w(WEATHER_TAG, "Could not read weather response", exception)
                WeatherState.Unavailable
            }
            delay(WEATHER_REFRESH_INTERVAL_MS)
        }
    }

    val text = when (val weather = state) {
        WeatherState.Loading -> stringResource(R.string.weather_loading)
        WeatherState.Unavailable -> stringResource(R.string.weather_unavailable)
        is WeatherState.Current -> stringResource(
            R.string.weather_summary,
            weather.temperatureC,
            stringResource(weatherConditionResource(weather.code)),
        )
    }
    Text(
        text = text,
        color = Palette.InkSoft,
        fontSize = ts(13f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 8.dp),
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
