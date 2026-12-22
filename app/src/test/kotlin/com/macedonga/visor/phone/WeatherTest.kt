package com.macedonga.visor.phone

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Made-up answers, in the shape the National Weather Service documents. */
class WeatherTest {
    private val base = "https://api.weather.gov"
    private val point = """{"properties":{"forecast":"$base/g/forecast","forecastHourly":"$base/g/hourly",
        "relativeLocation":{"properties":{"city":"Topsham","state":"ME"}},"timeZone":"America/New_York"}}"""
    private val week = """{"properties":{"periods":[
        {"number":1,"name":"Tonight","isDaytime":false,"temperature":18,"temperatureUnit":"F","shortForecast":"Clear","detailedForecast":"Clear, with a low around 18."},
        {"number":2,"name":"Wednesday","isDaytime":true,"temperature":33,"temperatureUnit":"F","shortForecast":"Snow","detailedForecast":"Snow after noon."},
        {"number":3,"name":"Wednesday Night","isDaytime":false,"temperature":20,"shortForecast":"Snow","detailedForecast":"Snow, then clear."},
        {"number":4,"name":"Thursday","isDaytime":true,"temperature":30,"shortForecast":"Sunny","detailedForecast":"Sunny, with a high near 30."},
        {"number":5,"name":"Thursday Night","isDaytime":false,"temperature":12,"temperatureUnit":"F","shortForecast":"Clear","detailedForecast":"Not said in full."}]}}"""
    private val hourly = """{"properties":{"periods":[{"name":"","temperature":24,"temperatureUnit":"F","windSpeed":"5 mph","windDirection":"NW","shortForecast":"Mostly Clear"}]}}"""
    private val alerts = """{"features":[{"properties":{"event":"Winter Storm Watch","headline":"Winter Storm Watch from noon Wednesday"}}]}"""

    private fun answers(url: String): String = when (url) {
        "$base/points/43.93,-69.9" -> point
        "$base/g/forecast" -> week
        "$base/g/hourly" -> hourly
        "$base/alerts/active?point=43.93,-69.9" -> alerts
        else -> throw Weather.Refused(404)
    }

    private fun why(get: (String) -> String): String = runBlocking {
        try {
            Weather(get).at(43.93, -69.9, null)
            fail("no reason given")
            ""
        } catch (e: NoForecast) {
            e.message.orEmpty()
        }
    }

    @Test
    fun theForecastInWords() = runBlocking {
        val lines = Weather(::answers).at(43.9312, -69.9014, null).lines()
        assertEquals("The National Weather Service's forecast for Topsham, ME:", lines[0])
        assertEquals("Warnings: Winter Storm Watch from noon Wednesday", lines[1])
        assertEquals("This hour: 24°F, Mostly Clear, wind NW 5 mph", lines[2])
        assertEquals("Tonight: Clear, with a low around 18.", lines[3])
        assertEquals("Thursday Night: Clear, low 12°F", lines[7])
        assertTrue(Weather(::answers).at(43.93, -69.9, "Swans Island, Maine").startsWith("The National Weather Service's forecast for Swans Island, Maine:"))
    }

    /** The hour and the warnings only add to it. */
    @Test
    fun theForecastAloneIsEnough() = runBlocking {
        val said = Weather { if ("hourly" in it || "alerts" in it) throw IOException() else answers(it) }.at(43.93, -69.9, null)
        assertFalse("This hour" in said)
        assertTrue("Tonight: Clear" in said)
    }

    @Test
    fun anErrorOfTheirsIsAskedAgainOnce() = runBlocking {
        var asked = 0
        val said = Weather { if ("points" in it && asked++ == 0) throw Weather.Refused(503) else answers(it) }.at(43.93, -69.9, null)
        assertEquals(2, asked)
        assertTrue("Tonight" in said)
    }

    @Test
    fun whyThereIsNone() {
        assertTrue("only the United States" in why { throw Weather.Refused(404) })
        assertTrue("(503)" in why { throw Weather.Refused(503) })
        assertTrue("could not reach" in why { throw IOException() })
        assertTrue("could not be read" in why { "<html>" })
        assertTrue("no land forecast" in why { """{"properties":{}}""" })
    }

    @Test
    fun twoDecimalsAndNoZerosAtTheEnd() {
        assertEquals("44.14", Weather.short(44.1399))
        assertEquals("-69.9", Weather.short(-69.9014))
        assertEquals("44", Weather.short(44.001))
        assertEquals("70", Weather.short(69.999))
    }
}
