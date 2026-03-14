package si.steblaj.sloveniaairquality.complication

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
import android.util.Log
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.format.char

/**
 * Skeleton for complication data source that returns short text.
 */
class MainComplicationService : SuspendingComplicationDataSourceService() {
    private val client = OkHttpClient()
    private val xmlUrl = "https://www.arso.gov.si/xml/zrak/ones_zrak_urni_podatki_zadnji.xml"
    private val timeFormat = LocalDateTime.Format {
        date(LocalDate.Formats.ISO)
        char(' ')
        hour(); char(':'); minute();
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        if (type != ComplicationType.SHORT_TEXT) {
            return null
        }
        return createComplicationData("DOB", "Dobra")
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData {
        // Fetch AQI data asynchronously
        return withContext(Dispatchers.IO) {
            try {
                val xml = fetchXml(xmlUrl)
                val (time, aqi) = if (xml == null) {
                    Pair(null, null)
                }
                else {
                    val (time, primary) = parsePollutantsForStation(xml, "E405")
                    val secondary = parsePollutantsForStation(xml, "E403").component2()
                    Pair(time, calculateAQI(
                        primary["pm2.5"] ?: secondary["pm2.5"],
                        primary["pm10"] ?: secondary["pm10"],
                        primary["no2"] ?: secondary["no2"],
                        primary["o3"] ?: secondary["o3"]
                    ))
                }

                val display = if (aqi == null || time == null || aqi == -1) {
                    "—"
                } else {
                    arrayOf("Z DOB", "DOB", "SPR", "SLA", "Z SLA", "I SLA")[aqi] + " @" + time.hour.toString()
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

    private fun parsePollutantsForStation(xml: String, targetSifra: String): Pair<LocalDateTime?, MutableMap<String, Double?>> {
        val result = mutableMapOf<String, Double?>()
        var measurementTime: LocalDateTime? = null;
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
                        when (name?.lowercase()) {
                            "no2", "pm10", "pm2.5", "nox", "o3" -> {
                                val text = parser.nextText().trim()
                                val num = text.toDoubleOrNull()
                                result[name.lowercase()] = num
                            }
                            "datum_do" -> {
                                measurementTime = timeFormat.parse(parser.nextText().trim())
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

        return Pair(measurementTime, result)
    }

    private fun calculateAQI(pm25: Double?, pm10: Double?, no2: Double?, o3: Double?): Int {
        fun getPollutantAQI(value: Double?, thresholds: Array<Int>): Int {
            return if (value == null) {
                -1
            } else {
                thresholds.indexOfLast { it <= value }
            }
        }

        // Calculate AQIs for each pollutant
        val pm25AQI = getPollutantAQI(pm25, arrayOf(0, 5, 15, 50, 90, 140))
        val pm10AQI = getPollutantAQI(pm10, arrayOf(0, 15, 45, 120, 195, 270))
        val no2AQI = getPollutantAQI(no2, arrayOf(0, 10, 25, 60, 100, 150))
        val o3AQI = getPollutantAQI(o3, arrayOf(0, 60, 100, 120, 160, 180))
        val so2AQI = getPollutantAQI(null, arrayOf(0, 20, 40, 125, 190, 275))
        Log.i("calculateAQI", "PM2.5 $pm25 $pm25AQI PM10 $pm10 $pm10AQI NO2 $no2 $no2AQI O3 $o3 $o3AQI")

        return maxOf(pm25AQI, pm10AQI, no2AQI, o3AQI, so2AQI)
    }
}