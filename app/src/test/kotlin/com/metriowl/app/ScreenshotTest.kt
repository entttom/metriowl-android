package com.metriowl.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.metriowl.core.*
import com.metriowl.designsystem.*
import okhttp3.mockwebserver.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws the real screens with recorded sample data over loopback and writes PNGs, without an emulator:
 *
 *     METRIOWL_SCREENSHOT_FIXTURES=/dir/a:/dir/b METRIOWL_SCREENSHOTS=/out ./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest'
 *
 * Skipped unless both variables are set. Earlier directories win over later ones.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest {
    @get:Rule val ui = createComposeRule()
    @get:Rule val server = MockWebServer()
    private val output = System.getenv("METRIOWL_SCREENSHOTS").orEmpty()
    private val fixtures = System.getenv("METRIOWL_SCREENSHOT_FIXTURES").orEmpty().split(':').filter(String::isNotBlank).map(::File)

    @Before fun onlyOnRequest() = assumeTrue(output.isNotBlank() && fixtures.isNotEmpty())

    private fun record(op: Op) = fixtures.map { File(it, "${op.name}.json") }.firstOrNull(File::exists)
        ?.let { JSONObject(it.readText()) }

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty().substringBefore('?')
        if (path == "/api/oauth/token")
            return MockResponse().setBody("""{"access_token":"one","refresh_token":"two","expires_in":3600}""")
        val op = Op.entries.filter { it.method == request.method }.sortedBy { it.path.count { c -> c == '{' } }
            .firstOrNull { Regex(it.path.replace(Regex("\\{\\w+\\}"), "[^/]+")).matches(path) }
        val found = op?.let(::record) ?: return MockResponse().setResponseCode(404).setBody("{}")
        return MockResponse().setResponseCode(found.optInt("status", 200)).setBody(found.obj("response").toString())
    }

    private fun id(op: Op): String {
        val data = record(op)?.obj("response")?.opt("data")
        val row = if (data is JSONArray) data.optJSONObject(0) else data as? JSONObject
        return row?.str("id").orEmpty()
    }

    // captureToImage() waits for a frame callback that Robolectric never delivers here; draw the view instead.
    private fun draw(): Bitmap = ui.runOnIdle {
        val view = (ui.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    private fun shoot(name: String, theme: String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request)
        }
        val local = Sessions()
        local.save("session", json("site" to server.url("/").toString().trimEnd('/'), "refresh" to "fixture",
            "device" to record(Op.devices_self_get)!!.obj("response").obj("data"),
            "meta" to record(Op.meta_get)!!.obj("response").obj("data"),
            "rights" to (record(Op.permissions_me_get)!!.obj("response").obj("data").optJSONArray("effective") ?: JSONArray()),
            "checked" to System.currentTimeMillis()))
        val client = Client(local)
        kotlinx.coroutines.runBlocking { client.start() }
        val account = client.state.value!!
        var route by mutableStateOf("today")
        ui.setContent {
            val bar = remember { SnackbarHostState() }
            OwlTheme(theme) {
                Surface {
                    CompositionLocalProvider(Api provides client, Session provides account, Online provides true, Bar provides bar) {
                        if (route == "connect") { Connect(""); SnackbarHost(bar) }
                        else Shell(route, {}, {})
                    }
                }
            }
        }
        val routes = listOf("today", "reviews", "review/" + id(Op.reviews_review_get), "approvals", "support",
            "chat/" + id(Op.support_conversation_get), "numbers", "account", "inbox", "notifications", "feedback", "connect")
        routes.forEachIndexed { index, next ->
            ui.runOnIdle { route = next }
            var picture = draw()
            var still = 0
            // Loopback answers arrive from real threads: done once nothing has changed for a moment.
            for (attempt in 0 until 40) {
                Thread.sleep(50)
                ui.waitForIdle()
                val latest = draw()
                still = if (latest.sameAs(picture)) still + 1 else 0
                picture = latest
                if (still == 6) break
            }
            val file = File(output, "$name-%02d-%s.png".format(index + 1, next.substringBefore('/')))
            file.parentFile?.mkdirs()
            file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test @Config(sdk = [35], qualifiers = "de-rDE-w400dp-h1700dp-port-notnight-xhdpi")
    fun phoneLight() = shoot("phone-light", "light")

    @Test @Config(sdk = [35], qualifiers = "de-rDE-w400dp-h880dp-port-night-xhdpi")
    fun phoneDark() = shoot("phone-dark", "dark")

    /** English with the largest text size of the system settings. */
    @Test @Config(sdk = [35], qualifiers = "en-rUS-w400dp-h1700dp-port-notnight-xhdpi", fontScale = 2f)
    fun phoneLargeText() = shoot("phone-large", "light")

    @Test @Config(sdk = [35], qualifiers = "de-rDE-w1280dp-h800dp-land-notnight-hdpi")
    fun tabletLight() = shoot("tablet-light", "light")
}

private class Sessions : LocalData by ReportFixtures() {
    private val files = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun save(name: String, data: JSONObject?) { if (data == null) files.remove(name) else files[name] = data.toString() }
    override fun load(name: String) = files[name]?.let(::JSONObject)
}
