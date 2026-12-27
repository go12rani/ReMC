package dev.remc.app.server

import android.content.Context
import android.provider.DocumentsContract.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ServerDocumentsProviderTest {
    private lateinit var p: ServerDocumentsProvider
    private lateinit var dir: File

    @Before fun setUp() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        dir = Instances.create(ctx, "a", ServerType.PAPER, "26.3", null).dir
        Instances.create(ctx, "ab", ServerType.PAPER, "26.3", null)
        val info = android.content.pm.ProviderInfo().apply {
            authority = ServerDocumentsProvider.AUTHORITY; exported = true; grantUriPermissions = true
            readPermission = android.Manifest.permission.MANAGE_DOCUMENTS; writePermission = readPermission
        }
        p = Robolectric.buildContentProvider(ServerDocumentsProvider::class.java).create(info).get()
    }

    private fun names(id: String) = p.queryChildDocuments(id, null, null as String?).use { c ->
        buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME))) }
    }

    @Test fun createRenameDelete() {
        assertEquals(listOf("a", "ab"), names("root/servers"))
        assertEquals("root/servers/a/x.txt", p.createDocument("root/servers/a", "text/plain", "x.txt"))
        assertEquals("root/servers/a/x (1).txt", p.createDocument("root/servers/a", "text/plain", "x.txt"))
        assertEquals("root/servers/a/x (2).txt", p.createDocument("root/servers/a", "text/plain", "x.txt"))
        File(dir, "x.txt").writeText("keep me")
        try { p.renameDocument("root/servers/a/x (1).txt", "x.txt"); fail("must not replace another file") } catch (_: java.io.FileNotFoundException) {}
        assertEquals("keep me", File(dir, "x.txt").readText())
        assertEquals("root/servers/a/y.txt", p.renameDocument("root/servers/a/x (1).txt", "y.txt"))
        p.deleteDocument("root/servers/a/y.txt")
        assertFalse(File(dir, "y.txt").exists())
    }

    @Test fun staysInside() {
        assertTrue(p.isChildDocument("root/servers/a", "root/servers/a/world"))
        assertFalse("sibling with the same prefix", p.isChildDocument("root/servers/a", "root/servers/ab"))
        for (bad in listOf("root/../../shared_prefs", "other", "root/servers/../../..")) {
            try { p.queryDocument(bad, null); fail(bad) } catch (_: Exception) {}
        }
    }
}
