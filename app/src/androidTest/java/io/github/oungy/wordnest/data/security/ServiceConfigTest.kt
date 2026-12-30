package io.github.oungy.wordnest.data.security

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServiceConfigTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "wordnest.test.catalog." + UUID.randomUUID()
    private val store = ApiKeyStore(context, alias)
    private val prefs = context.getSharedPreferences(alias, Context.MODE_PRIVATE)
    private val fakeKey = UUID.randomUUID().toString()
    private val flash = "deepseek-flash"
    private val pro = "deepseek-v4-pro"

    @After fun close() {
        store.clear()
        context.deleteSharedPreferences(alias)
        context.deleteSharedPreferences("$alias.preferences")
    }

    private fun reopen() = ApiKeyStore(context, alias).config()

    @Test fun preferredEffortIsIndependentOfAccountSelectionAndRemovingTheKey() {
        val credentials = store.replace(fakeKey, listOf(flash, "fixture-unknown"))
        val another = ApiKeyStore(context, alias)
        assertEquals(Effort.Quick, another.preferredEffort())
        store.preferEffort(Effort.High)
        assertEquals(credentials, another.config())
        assertEquals(Effort.High, another.preferredEffort())
        store.choose("fixture-unknown")
        assertEquals(setOf(Effort.Quick), another.config().supported)
        assertEquals(Effort.High, another.preferredEffort())
        store.clear()
        assertFalse(another.config().hasKey)
        assertEquals(Effort.High, ApiKeyStore(context, alias).preferredEffort())
        assertEquals(mapOf("effort" to "High"),
            context.getSharedPreferences("$alias.preferences", Context.MODE_PRIVATE).all)
        val isolated = "$alias.other"
        try {
            assertEquals(Effort.Quick, ApiKeyStore(context, isolated).preferredEffort())
        } finally {
            context.deleteSharedPreferences(isolated)
            context.deleteSharedPreferences("$isolated.preferences")
        }
        another.preferEffort(Effort.Quick)
        assertEquals(Effort.Quick, store.preferredEffort())
    }

    @Test fun unreadableOrFuturePreferenceDefaultsToQuick() {
        val options = context.getSharedPreferences("$alias.preferences", Context.MODE_PRIVATE)
        options.edit().putString("effort", "Unrecognized").apply()
        assertEquals(Effort.Quick, store.preferredEffort())
        options.edit().putInt("effort", 2).apply()
        assertEquals(Effort.Quick, store.preferredEffort())
        store.preferEffort(Effort.Max)
        assertEquals(Effort.Max, store.preferredEffort())
    }

    @Test fun oldIdOnlyCacheKeepsTheSelectedModelAndDoesNotElevateUnknownModels() {
        assertEquals(ServiceConfig(), store.config())
        assertFalse(store.config().hasKey)
        val ids = listOf("fixture-unknown", flash)
        assertEquals(flash, store.replace(fakeKey, ids).model)
        // Simulate the exact old preference layout, keeping this test's encrypted payload.
        check(prefs.edit().remove("capabilities").commit())
        assertEquals(ServiceConfig(flash, ids), reopen())
        assertEquals(Effort.entries.toSet(), reopen().supported)
        store.choose(ids.first())
        assertEquals(setOf(Effort.Quick), reopen().supported)
        assertNull(reopen().selected?.maxOutputTokens)
        assertTrue(fakeKey == store.secret())
    }

    @Test fun refreshKeepsSelectionButReplacesThePerModelRestrictions() {
        val limited = ModelInfo(flash, setOf(Effort.Quick, Effort.Low), 1500)
        val other = ModelInfo(pro, setOf(Effort.Quick, Effort.High), 7000)
        val saved = store.replaceCatalog(fakeKey, listOf(other, limited))
        assertTrue(saved.ready && saved.hasKey)
        assertEquals(limited, reopen().selected)
        store.choose(pro)
        assertEquals(other, reopen().selected)
        val updated = ModelInfo(pro, setOf(Effort.Quick), 800)
        store.replaceCatalog(fakeKey, listOf(ModelInfo(flash), updated))
        assertEquals(updated, reopen().selected)
        assertEquals(updated.supported, reopen().supported)
        assertFalse(prefs.all.values.any { it.toString().contains(fakeKey) })
        assertFalse(saved.toString().contains(fakeKey))
        store.clear()
        assertEquals(ServiceConfig(), reopen())
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun removalRequiresExplicitReselectionEvenIfAFlashAlternativeIsAvailable() {
        store.replace(fakeKey, listOf(pro))
        val limited = ModelInfo(flash, setOf(Effort.Quick, Effort.Max), 4800)
        val available = listOf(limited, ModelInfo("fixture-other"))
        val reset = store.replaceCatalog(fakeKey, available)
        assertTrue(reset.hasKey)
        assertFalse(reset.ready)
        assertEquals("", reset.model)
        assertNull(reset.selected)
        assertEquals(available.map { it.id }, reset.choices)
        assertEquals(reset, reopen())
        assertTrue(runCatching { store.choose(pro) }.isFailure)
        assertFalse(store.replaceCatalog(fakeKey, available).ready)
        assertTrue(fakeKey == store.secret())
        store.choose(flash)
        assertEquals(limited, reopen().selected)
        assertTrue(reopen().ready)
    }

    @Test fun invalidCapabilitiesCannotExpandAccessOrReplaceAGoodConfiguration() {
        val unknown = ModelInfo("fixture-unknown", Effort.entries.toSet(), 1200)
        val original = store.replaceCatalog(fakeKey, listOf(unknown, ModelInfo(pro)))
        assertEquals(setOf(Effort.Quick), original.supported)
        assertTrue(runCatching { store.replaceCatalog("replacement", emptyList()) }.isFailure)
        assertTrue(runCatching { store.replaceCatalog("replacement", listOf(ModelInfo("bad\nid"))) }.isFailure)
        assertTrue(runCatching { store.replaceCatalog(fakeKey, listOf(ModelInfo("echo-$fakeKey"))) }.isFailure)
        assertTrue(runCatching { store.replaceCatalog(fakeKey, listOf(unknown, unknown)) }.isFailure)
        assertEquals(original, reopen())
        assertTrue(fakeKey == store.secret())
        store.choose(pro)
        check(prefs.edit().putString("capabilities", "{").commit())
        assertEquals(pro, reopen().model)
        assertEquals(setOf(Effort.Quick), reopen().supported)
    }
}
