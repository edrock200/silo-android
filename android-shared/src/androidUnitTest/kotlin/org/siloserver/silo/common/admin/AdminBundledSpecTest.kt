package org.siloserver.silo.common.admin

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.siloserver.silo.admin.AdminCatalog
import org.siloserver.silo.admin.AdminCategory
import org.siloserver.silo.admin.AdminFieldKind
import org.siloserver.silo.admin.AdminForm
import org.siloserver.silo.admin.AdminSpec

/** Fork: the console must open every operation in the spec it ships with. */
class AdminBundledSpecTest {
    private val catalog = AdminCatalog(
        AdminSpec.parse(File("src/androidMain/assets/${AdminSpecLoader.ASSET}").readText()),
    )

    @Test
    fun everyOperationBuildsAForm() {
        val ops = catalog.spec.operations
        assertTrue(ops.size > 300, "expected the full admin surface, got ${ops.size}")
        for (op in ops) {
            val form = AdminForm(op)
            form.initialValues()
            form.build(emptyMap())
        }
    }

    @Test
    fun everyGroupHasAreasAndTheShortcutsResolve() {
        for (category in AdminCategory.entries) {
            assertTrue(catalog.resourcesIn(category).isNotEmpty(), "$category is empty")
        }
        assertTrue(catalog.quickActions.size >= 6, "shortcuts: ${catalog.quickActions.map { it.title }}")
    }

    @Test
    fun theServersLiveTvHasItsOwnGroupOfNamedAreas() {
        val live = catalog.operations.filter { it.relativePath.startsWith("tv/") }
        val areas = catalog.resourcesIn(AdminCategory.LiveTv)
        assertEquals(live.toSet(), areas.flatMap { it.operations }.toSet())
        assertTrue(areas.none { '/' in it.title }, "unnamed: ${areas.map { it.title }}")
        assertEquals("/api/v2/admin/tv/channels", catalog.resource("tv/channels")!!.primaryRead!!.path)
        val sources = catalog.operation("GET", "/api/v2/admin/tv/sources")!!
        val actions = catalog.itemActions(sources, emptyMap(), Json.parseToJsonElement("""{"id":"3","name":"Tuner"}"""))
        assertTrue(actions.any { it.operation.relativePath == "tv/sources/{source_id}/refresh" })
    }

    @Test
    fun downloadsUploadsAndTheLogSocketAreLeftOut() {
        assertTrue(catalog.operations.all { it.isSupported })
        assertTrue(catalog.operations.size < catalog.spec.operations.size, "the spec has uploads and downloads to leave out")
        assertTrue(catalog.operation("GET", "/api/v2/admin/logs/ws") == null)
        assertTrue(catalog.operation("POST", "/api/v2/admin/insights/wrapped/invitation") == null)
        assertTrue(catalog.spec.source != null, "admin-spec.py stamps the contract's source")
    }

    @Test
    fun aDeviceOpensWithItsReadAction() {
        val list = catalog.operation("GET", "/api/v2/admin/devices")!!
        val actions = catalog.itemActions(list, emptyMap(), Json.parseToJsonElement("""{"user_id":"7","device_id":"tv-1"}"""))
        val read = actions.single { it.operation.operationId == "getAdminDevice" }
        assertEquals(mapOf("user_id" to "7", "device_id" to "tv-1"), read.pathValues)
    }

    @Test
    fun guardedChangesNeedAVersionTagAndTheSettingsMapIsEditable() {
        val guarded = catalog.operation("PUT", "/api/v2/admin/nodes/{id}")!!
        assertTrue(guarded.needsIfMatch && guarded.guarded)
        val settings = AdminForm(catalog.operation("PUT", "/api/v2/admin/settings")!!)
        assertEquals(AdminFieldKind.KeyValues, settings.fields.single().kind)
    }

    private fun put(path: String) = catalog.operation("PUT", "/api/v2/admin/$path")!!

    @Test
    fun wholeSetReplacementsStartFromTheRecordTheyBelongTo() {
        val lists = listOf("tv/channels/{channel_id}/collections", "tv/collections/{collection_id}/channels", "tv/collections/{collection_id}/contents")
        for (path in lists) {
            val current = catalog.currentValues(put(path))!!
            assertEquals("/api/v2/admin/" + path.substringBeforeLast('/'), current.read.path)
            assertTrue(current.ofParent && current.member == null)
        }
        assertEquals("schedule_rule", catalog.currentValues(put("tv/channels/{channel_id}/schedule-rule"))!!.member)
        assertEquals(null, catalog.currentValues(put("tv/channels/{channel_id}/delay")), "the channel doesn't say its fixed delay")
    }

    @Test
    fun prefilledMembersTheServerRefusesAreLeftOut() {
        val profiles = AdminForm(put("tv/collections/{collection_id}/profiles"), mapOf("collection_id" to "c"))
        val read = Json.parseToJsonElement(
            """{"collection_id":"c","profiles":[{"user_id":"1","profile_id":"p","user_name":"Ann","profile_name":"Kid","is_child":true}]}""",
        )
        assertEquals(
            Json.parseToJsonElement("""{"profiles":[{"user_id":"1","profile_id":"p"}]}"""),
            profiles.build(profiles.initialValues(read)).getOrThrow().body,
        )
        val rule = AdminForm(put("tv/channels/{channel_id}/schedule-rule"), mapOf("channel_id" to "7"))
        val stored = Json.parseToJsonElement("""{"ordering":"shuffle","rotation":{},"seed":5}""")
        assertEquals(stored, rule.build(rule.initialValues(stored)).getOrThrow().body, "an empty rotation is a setting")
    }

    @Test
    fun readsNeverSendAVersionTag() {
        assertTrue(catalog.operations.filter { it.isRead }.let { reads -> reads.any { it.acceptsIfMatch } && reads.none { it.sendsIfMatch } })
        assertTrue(put("nodes/{id}").sendsIfMatch)
    }

    @Test
    fun collectionItemsKeepTheirTitlesThroughAnEdit() {
        val items = AdminForm(put("collections/{id}/items"), mapOf("id" to "c"))
        val read = Json.parseToJsonElement("""{"items":[{"collection_id":"c","media_item_id":"movie:1","position":0,"title":"One"}]}""")
        assertEquals(
            Json.parseToJsonElement("""{"items":[{"content_id":"movie:1"}]}"""),
            items.build(items.initialValues(read)).getOrThrow().body,
        )
        assertEquals("/api/v2/admin/collections/{id}/items/order", catalog.versionRead(put("collections/{id}/items"))!!.path)
        assertEquals("/api/v2/admin/settings", catalog.versionRead(put("settings/{key}"))!!.path)
    }
}
