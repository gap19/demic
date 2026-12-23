package io.github.gap19.demic

import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Exercises reader.js inside a real WebView attached to the activity window:
 * chapter loading, pagination, position restoration by character offset, and search.
 */
@RunWith(AndroidJUnit4::class)
class ReaderJavascriptTest {

    private data class Viewport(val page: Int, val total: Int, val anchor: String, val charOffset: Int)

    private class Bridge {
        val viewport = AtomicReference<Viewport?>(null)
        val search = AtomicReference<Pair<Int, Int>?>(null)

        @JavascriptInterface
        fun onViewportState(page: Int, total: Int, ratio: Float, anchor: String, pdfPage: Int, charOffset: Int, remMin: Int) {
            viewport.set(Viewport(page, total, anchor, charOffset))
        }

        @JavascriptInterface
        fun onSearchResults(current: Int, total: Int) {
            search.set(current to total)
        }
    }

    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var webView: WebView
    private val bridge = Bridge()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val loaded = CountDownLatch(1)
        scenario.onActivity { activity ->
            val loader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(activity))
                .build()
            webView = WebView(activity).apply {
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                addJavascriptInterface(bridge, "DemicBridge")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                        loader.shouldInterceptRequest(request.url)

                    override fun onPageFinished(view: WebView, url: String) {
                        loaded.countDown()
                    }
                }
            }
            activity.addContentView(
                webView,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            webView.loadUrl("https://appassets.androidplatform.net/assets/reader/reader.html?theme=cream&font=literata&mode=paginated")
        }
        assertTrue("reader.html did not finish loading", loaded.await(20, TimeUnit.SECONDS))
    }

    @After
    fun tearDown() {
        scenario.onActivity { webView.destroy() }
        scenario.close()
    }

    @Test
    fun paginatesRestoresPositionAndSearches() {
        loadChapter(anchor = "", charOffset = 0)
        val first = awaitViewport { it.total > 2 }
        assertEquals(0, first.page)

        js("window.DemicReader.nextPage();")
        awaitViewport { it.page == 1 }
        js("window.DemicReader.nextPage();")
        val third = awaitViewport { it.page == 2 }
        assertTrue("location anchor missing", third.anchor.isNotEmpty())

        // Reloading at the captured anchor and offset must land on the same page.
        bridge.viewport.set(null)
        loadChapter(anchor = third.anchor, charOffset = third.charOffset)
        val restored = awaitViewport { true }
        assertEquals(third.page, restored.page)

        js("window.DemicReader.search('singularterm', 'first');")
        val deadline = System.currentTimeMillis() + 10_000
        while (bridge.search.get()?.second != 1 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals(1, bridge.search.get()?.second)
    }

    @Test
    fun fullPageStructuredTableFragmentsAcrossPaginatedPagesAndTurnsCleanly() {
        val tableHtml = buildString {
            append("<article class=\"demic-chapter\" lang=\"en\" data-chapter=\"0\">")
            append("<figure id=\"tbl1\" class=\"academic-table\" data-anchor=\"tbl1\" data-pdf-page=\"5\">")
            append("<figcaption class=\"table-caption\">Table 1. Multi-row full-page table</figcaption>")
            append("<div class=\"table-scroll-wrap\"><table class=\"reflow-table\">")
            append("<colgroup><col style=\"width:22%;\" /><col style=\"width:44%;\" /><col style=\"width:12%;\" /><col style=\"width:22%;\" /></colgroup>")
            append("<thead><tr><th>Author</th><th>Title</th><th>Year</th><th>Source</th></tr></thead><tbody>")
            for (r in 1..40) {
                append("<tr><td>Author $r</td><td>Systematic mapping of interorganizational systems study $r</td><td>${1985 + r}</td><td>IEEEXplore</td></tr>")
            }
            append("</tbody></table></div></figure></article>")
        }
        val prefs = JSONObject().apply {
            put("theme", "cream"); put("font", "literata"); put("mode", "paginated")
            put("fontSizeSp", 18); put("lineHeight", 1.58); put("marginDp", 18)
            put("justify", true); put("harmonizeFigures", true)
        }
        bridge.viewport.set(null)
        js("window.DemicReader.loadChapter(${JSONObject.quote(tableHtml)}, 500, 0, '', 0, '[]', $prefs, '', 'none');")
        val initial = awaitViewport { it.total >= 2 }
        assertEquals(0, initial.page)

        js("window.DemicReader.nextPage();")
        val afterNext = awaitViewport { it.page == 1 }
        assertEquals(1, afterNext.page)
    }

    private fun loadChapter(anchor: String, charOffset: Int) {
        val html = buildString {
            append("<article class=\"demic-chapter\" lang=\"en\" data-chapter=\"0\">")
            for (i in 1..60) {
                append("<p id=\"p$i\" class=\"body-para\" data-anchor=\"p$i\" data-pdf-page=\"${i / 10}\">")
                append("Paragraph $i examines how compact screens alter sustained academic reading. ")
                if (i == 37) append("This sentence contains the singularterm used by the search test. ")
                append("Typographic reflow keeps line length comfortable while preserving citations and figures.")
                append("</p>")
            }
            append("</article>")
        }
        val prefs = JSONObject().apply {
            put("theme", "cream"); put("font", "literata"); put("mode", "paginated")
            put("fontSizeSp", 18); put("lineHeight", 1.58); put("marginDp", 18)
            put("justify", true); put("harmonizeFigures", true)
        }
        js(
            "window.DemicReader.loadChapter(${JSONObject.quote(html)}, 3000, 0, ${JSONObject.quote(anchor)}, " +
                "$charOffset, '[]', $prefs, '', 'none');"
        )
    }

    private fun js(script: String) {
        instrumentation.runOnMainSync { webView.evaluateJavascript(script, null) }
    }

    private fun awaitViewport(condition: (Viewport) -> Boolean): Viewport {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            bridge.viewport.get()?.let { if (condition(it)) return it }
            Thread.sleep(50)
        }
        throw AssertionError("Viewport condition not met; last state: ${bridge.viewport.get()}")
    }
}
