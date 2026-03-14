package com.example.myapplication.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import kotlin.math.roundToInt
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Skeleton for complication data source that returns short text.
 */
class MainComplicationService : SuspendingComplicationDataSourceService() {
    private val client = OkHttpClient()
    private val xmlUrl = "https://www.arso.gov.si/xml/zrak/ones_zrak_urni_podatki_zadnji.xml"

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) {
            return null
        }
        return createComplicationData("DOB", "Dobra")
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        // Fetch AQI data asynchronously
        //val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        //CoroutineScope(Dispatchers.IO).launch {
        return withContext(Dispatchers.IO) {
            try {
                val xml = fetchXml(xmlUrl)
                val primary = xml?.let { parsePollutantsForStation(it, "E405") }
                val secondary = xml?.let { parsePollutantsForStation(it, "E403") }
                val aqi = calculateAQI(
                    primary?.get("pm2.5") ?: secondary?.get("pm2.5"),
                    primary?.get("pm10") ?: secondary?.get("pm10"),
                    primary?.get("no2") ?: secondary?.get("no2"),
                    primary?.get("o3") ?: secondary?.get("o3")
                )

                val display = if (aqi == null || aqi == -1) {
                    "—"
                } else {
                    arrayOf("Z DOB", "DOB", "SPR", "SLA", "Z SLA", "I SLA")[aqi]
                }
                Log.i("ComplicationProvider", "Updated complication: $display")
                withContext(Dispatchers.IO) {
                    createComplicationData(display, display)
                }
            } catch (e: Exception) {
                Log.e("ComplicationProvider", "Error updating complication", e)
                withContext(Dispatchers.IO) {
                    createComplicationData("—", "—")
                }
            }
        }
    }

    private fun createComplicationData(text: String, contentDescription: String) =
        ShortTextComplicationData.Builder(
            text = PlainComplicationText.Builder(text).build(),
            contentDescription = PlainComplicationText.Builder(contentDescription).build()
        ).build()

    private fun fetchXml(url: String): String? {
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()?.trim()
            }
        } catch (e: Exception) {
            Log.e("ComplicationProvider", "XML fetch failed", e)
            null
        }
    }

    private fun parsePollutantsForStation(xml: String, targetSifra: String): Map<String, Double?> {
        val result = mutableMapOf<String, Double?>()
        var insideTarget = false

        val parser: XmlPullParser = Xml.newPullParser()
        parser.setInput(StringReader(xml))
        var eventType = parser.eventType

        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name
                    if (name == "postaja") {
                        val sifra = parser.getAttributeValue(null, "sifra")
                        insideTarget = (sifra == targetSifra)
                    } else if (insideTarget) {
                        // capture tags of interest: no2, pm10, pm2.5, nox
                        when (name?.lowercase()) {
                            "no2", "pm10", "pm2.5", "nox", "o3" -> {
                                val text = parser.nextText().trim()
                                val num = text.toDoubleOrNull()
                                result[name.lowercase()] = num
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "postaja" && insideTarget) {
                        // finished reading target station
                        break
                    }
                }
            }
            eventType = parser.next()
        }

        return result
    }

    private fun calculateAQI(pm25: Double?, pm10: Double?, no2: Double?, o3: Double?): Int {
        fun getPM25AQI(value: Double?): Int {
            val thresholds = arrayOf(0, 5, 15, 50, 90, 140)
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        fun getPM10AQI(value: Double?): Int {
            val thresholds = arrayOf(0, 15, 45, 120, 195, 270)
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        fun getNO2AQI(value: Double?): Int {
            val thresholds = arrayOf(0, 10, 25, 60, 100, 150)
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        fun getO3AQI(value: Double?): Int {
            val thresholds = arrayOf(0, 60, 100, 120, 160, 180)
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        fun getSO2AQI(value: Double?): Int {
            val thresholds = arrayOf(0, 20, 40, 125, 190, 275)
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        // Calculate AQIs for each pollutant
        val pm25AQI = getPM25AQI(pm25)
        val pm10AQI = getPM10AQI(pm10)
        val no2AQI = getNO2AQI(no2)
        val o3AQI = getO3AQI(o3)
        Log.i("calculateAQI", "PM2.5 $pm25 $pm25AQI PM10 $pm10 $pm10AQI NO2 $no2 $no2AQI O3 $o3 $o3AQI")

        return maxOf(pm25AQI, pm10AQI, no2AQI, o3AQI)
    }
}