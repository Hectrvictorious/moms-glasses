package com.macedonga.visor.phone

import java.math.BigDecimal
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Why there is no forecast, in words for the model. */
internal class NoForecast(message: String) : Exception(message)

/**
 * The National Weather Service's forecast (api.weather.gov): free, no key, the United States only. It gets the place to
 * two decimals, about a kilometre. [get] fetches an address, or throws [Refused].
 */
internal class Weather(private val get: (String) -> String = ::fetch) {
    /** The forecast in words for the model; [name] is the place's, else the nearest town's. Throws [NoForecast]. */
    suspend fun at(latitude: Double, longitude: Double, name: String?): String = coroutineScope {
        val point = "${short(latitude)},${short(longitude)}"
        val links = read(PointAnswer.serializer(), "$API/points/$point").properties
        val url = links.forecast ?: throw NoForecast("The National Weather Service has no land forecast for that spot.")
        // The hour's weather and the warnings only add to the forecast: without them it still answers.
        val hour = links.forecastHourly?.let { async(Dispatchers.IO) { runCatching { read(Forecast.serializer(), it) }.getOrNull() } }
        val alerts = async(Dispatchers.IO) { runCatching { read(Alerts.serializer(), "$API/alerts/active?point=$point") }.getOrNull() }
        val periods = async(Dispatchers.IO) { runCatching { read(Forecast.serializer(), url) } }.await().getOrThrow().properties.periods
        if (periods.isEmpty()) throw NoForecast("The National Weather Service sent an empty forecast.")
        val near = links.relativeLocation?.properties?.run { listOfNotNull(city, state).joinToString(", ") }
        words(name ?: near.orEmpty(), hour?.await()?.properties?.periods?.firstOrNull(), periods, alerts.await())
    }

    private fun <T> read(type: kotlinx.serialization.KSerializer<T>, url: String): T {
        val text = try {
            try {
                get(url)
            } catch (e: Refused) {
                // Its servers answer 500 and 503 now and then, and take the same question a moment later.
                if (e.code < 500) throw e
                get(url)
            }
        } catch (e: Refused) {
            throw NoForecast(
                if (e.code == 404) "The National Weather Service has no forecast there; it covers only the United States."
                else "The National Weather Service answered with an error (${e.code}). Try again in a few minutes.",
            )
        } catch (e: java.io.IOException) {
            throw NoForecast("The phone could not reach the National Weather Service.")
        }
        return runCatching { json.decodeFromString(type, text) }
            .getOrElse { throw NoForecast("The National Weather Service's answer could not be read.") }
    }

    class Refused(val code: Int) : Exception("answered $code")

    @Serializable
    private data class PointAnswer(val properties: Links)

    @Serializable
    private data class Links(val forecast: String? = null, val forecastHourly: String? = null, val relativeLocation: Near? = null)

    @Serializable
    private data class Near(val properties: Town)

    @Serializable
    private data class Town(val city: String? = null, val state: String? = null)

    @Serializable
    private data class Forecast(val properties: Periods)

    @Serializable
    private data class Periods(val periods: List<Period> = emptyList())

    /** One stretch of the forecast: an hour, or a day or a night by its name ("Tonight"). */
    @Serializable
    private data class Period(
        val name: String? = null,
        val isDaytime: Boolean = true,
        val temperature: Double? = null,
        val temperatureUnit: String? = null,
        val windSpeed: String? = null,
        val windDirection: String? = null,
        val shortForecast: String? = null,
        val detailedForecast: String? = null,
    ) {
        val degrees: String? get() = temperature?.let { "${Math.round(it)}°${temperatureUnit ?: "F"}" }
    }

    @Serializable
    private data class Alerts(val features: List<Alert> = emptyList())

    @Serializable
    private data class Alert(val properties: AlertText)

    @Serializable
    private data class AlertText(val headline: String? = null, val event: String? = null)

    private fun words(place: String, now: Period?, periods: List<Period>, alerts: Alerts?): String = buildString {
        append("The National Weather Service's forecast")
        if (place.isNotBlank()) append(" for ").append(place)
        append(":")
        val warnings = alerts?.features.orEmpty().mapNotNull { it.properties.headline ?: it.properties.event }.distinct().take(MAX_ALERTS)
        if (warnings.isNotEmpty()) append("\nWarnings: ").append(warnings.joinToString("; "))
        if (now != null) {
            val wind = now.windSpeed?.ifBlank { null }?.let { "wind ${listOfNotNull(now.windDirection?.ifBlank { null }, it).joinToString(" ")}" }
            append("\nThis hour: ").append(listOfNotNull(now.degrees, now.shortForecast, wind).joinToString(", "))
        }
        // The next two days in full, the rest of the week in short.
        periods.forEachIndexed { i, p ->
            val said = if (i < IN_FULL) p.detailedForecast?.ifBlank { null } else null
            append("\n").append(p.name.orEmpty()).append(": ")
            append(said ?: listOfNotNull(p.shortForecast, p.degrees?.let { "${if (p.isDaytime) "high" else "low"} $it" }).joinToString(", "))
        }
    }

    companion object {
        private const val API = "https://api.weather.gov"
        private const val IN_FULL = 4
        private const val MAX_ALERTS = 3
        private const val TIMEOUT_MS = 6_000
        private val json = Json { ignoreUnknownKeys = true }

        /** Two decimals, with no zeros at the end: the service redirects those. */
        internal fun short(degrees: Double): String =
            BigDecimal.valueOf(degrees).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

        private fun fetch(url: String): String {
            val http = URL(url).openConnection() as HttpURLConnection
            try {
                http.connectTimeout = TIMEOUT_MS
                http.readTimeout = TIMEOUT_MS
                // It asks every app for a name.
                http.setRequestProperty("User-Agent", "Super Twila")
                http.setRequestProperty("Accept", "application/geo+json")
                if (http.responseCode != 200) throw Refused(http.responseCode)
                return http.inputStream.use { it.readBytes().decodeToString() }
            } finally {
                http.disconnect()
            }
        }
    }
}
