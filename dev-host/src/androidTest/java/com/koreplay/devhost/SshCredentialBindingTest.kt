@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE") // The dev-host depends on the actual SSH plugin module.

package com.koreplay.devhost

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import com.github.tvbox.osc.mobile.ext.ssh.HostPasswords
import com.github.tvbox.osc.mobile.ext.ssh.HostProfile
import com.github.tvbox.osc.mobile.ext.ssh.HostStore
import com.github.tvbox.osc.mobile.ext.ssh.SshTab
import com.github.tvbox.osc.mobile.ext.ssh.SshWorkspace
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runners.model.MultipleFailureException
import java.io.File
import java.security.KeyStore
import java.util.UUID

class SshCredentialBindingTest {
    private val id = UUID.randomUUID().toString()
    private val original = HostProfile(id, "test-$id", "127.0.0.1", 52222, "user-${id.take(8)}")
    private val profiles = mutableSetOf(original)
    private val preferenceNames = mutableSetOf<String>()
    private val aliases = mutableSetOf<String>()
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(base.noBackupFilesDir, "ssh-credential-test-$id")
    private val context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = "ssh-credential-test-$id.$name"
            preferenceNames.add(scoped)
            return base.getSharedPreferences(scoped, mode)
        }
    }
    private var ownsRoot = false
    private lateinit var workspace: SshWorkspace

    @Before fun setUp() {
        check(root.mkdir()) { "Could not create a fresh credential test directory" }
        ownsRoot = true
        workspace = SshWorkspace(context)
    }

    @After fun tearDown() {
        if (!ownsRoot) return
        val failures = mutableListOf<Throwable>()
        fun clean(action: () -> Unit) {
            try { action() } catch (e: Exception) { failures.add(e) }
        }
        if (::workspace.isInitialized) clean { workspace.close() }
        for (profile in profiles) clean { HostPasswords(context).remove(profile) }
        // Also clean up this test's observed aliases if a broken remove() only deleted the ciphertext.
        for (alias in aliases) clean { keyStore().run { if (containsAlias(alias)) deleteEntry(alias) } }
        for (name in preferenceNames) clean { check(base.deleteSharedPreferences(name)) }
        clean { check(!root.exists() || root.deleteRecursively()) }
        MultipleFailureException.assertEmpty(failures)
    }

    @Test fun changingAddressCannotReuseTheSavedOrOneTimePassword() =
        checkChangedLogin(original.copy(host = "127.0.0.2"))

    @Test fun changingPortCannotReuseTheSavedOrOneTimePassword() =
        checkChangedLogin(original.copy(port = original.port + 1))

    @Test fun changingCaseSensitiveUserCannotReuseTheSavedOrOneTimePassword() =
        checkChangedLogin(original.copy(user = original.user.uppercase(java.util.Locale.ROOT)))

    private fun checkChangedLogin(changed: HostProfile) {
        profiles.add(changed)
        val password = fakePassword()
        save(original, password, true)
        val oldAlias = savedAlias()
        assertSecret(original, password)
        assertNoSavedSecret(changed)
        expectReconnect(changed, hasPassword = false)

        // Editing the profile in place with an empty password must also remove the old binding.
        save(changed, "", true)
        reopenWorkspace()
        assertEquals(changed, workspace.hosts.single())
        assertNoSavedSecret(original)
        assertNoSavedSecret(changed)
        assertFalse(keyStore().containsAlias(oldAlias))
        expectReconnect(original, hasPassword = false)
        expectReconnect(changed, hasPassword = false)

        // Bypass the edit screen and reconnect a stale/changed profile while a one-time value is queued.
        save(original, fakePassword(), false)
        expectReconnect(changed, hasPassword = false)
        save(original, fakePassword(), false)
        save(changed, "", true)
        expectReconnect(original, hasPassword = false)
        expectReconnect(changed, hasPassword = false)
    }

    @Test fun emptyRememberedInputKeepsExactUtf8PasswordAfterMetadataEditAndReopen() {
        val password = fakePassword()
        save(original, password, true)
        savedAlias()
        val renamed = original.copy(name = "renamed-$id", group = "group-$id", favorite = true)
        save(renamed, "", true)
        reopenWorkspace()
        assertEquals(renamed, workspace.hosts.single())
        assertSecret(renamed, password)
        expectReconnect(renamed, hasPassword = true)
        expectReconnect(renamed, hasPassword = true)
    }

    @Test fun uncheckingRememberRemovesTheKeyAndMakesNewInputAvailableOnlyOnce() {
        save(original, fakePassword(), true)
        val alias = savedAlias()
        save(original, fakePassword(), false)
        assertNoSavedSecret(original)
        assertFalse(keyStore().containsAlias(alias))
        expectReconnect(original, hasPassword = true)
        expectReconnect(original, hasPassword = false)

        save(original, fakePassword(), false)
        reopenWorkspace()
        expectReconnect(original, hasPassword = false)
    }

    @Test fun uncheckingRememberWithEmptyInputForgetsTheSavedPassword() {
        save(original, fakePassword(), true)
        val alias = savedAlias()
        save(original, "", false)
        assertNoSavedSecret(original)
        assertFalse(keyStore().containsAlias(alias))
        expectReconnect(original, hasPassword = false)
    }

    @Test fun deletingProfileClearsPersistedAndPendingCredentialsEvenIfItsIdIsReused() {
        save(original, fakePassword(), true)
        val alias = savedAlias()
        workspace.remove(original)
        assertNoSavedSecret(original)
        assertFalse(keyStore().containsAlias(alias))
        reopenWorkspace()
        assertTrue(workspace.hosts.isEmpty())
        expectReconnect(original, hasPassword = false)

        save(original, fakePassword(), false)
        workspace.remove(original)
        assertNull(workspace.libraryError)
        assertTrue(workspace.hosts.isEmpty())
        // Saving credentials here would itself clear a stale one-time value and could mask a deletion bug.
        workspace.save(original)
        assertEquals(original, workspace.hosts.single())
        expectReconnect(original, hasPassword = false)
    }

    private fun save(profile: HostProfile, input: String, persist: Boolean) {
        profiles.add(profile)
        assertTrue("Could not save the generated test profile", workspace.saveCredentials(profile, input, persist))
        assertNull(workspace.libraryError)
    }

    private fun reopenWorkspace() {
        workspace.close()
        workspace = SshWorkspace(context)
    }

    private fun assertNoSavedSecret(profile: HostProfile) {
        assertFalse(workspace.hasSavedPassword(profile))
        assertNull(workspace.libraryError)
        val bytes = HostPasswords(context).get(profile)
        try { assertTrue("Unexpected saved password for this login", bytes == null) }
        finally { bytes?.fill(0) }
    }

    private fun assertSecret(profile: HostProfile, password: String) {
        assertTrue(workspace.hasSavedPassword(profile))
        val expected = password.toByteArray(Charsets.UTF_8)
        val actual = HostPasswords(context).get(profile)
        try {
            // Avoid including password bytes in assertion failure output.
            assertTrue("Saved password changed during the UTF-8 round trip", actual != null && expected.contentEquals(actual))
        } finally { expected.fill(0); actual?.fill(0) }
    }

    private fun expectReconnect(profile: HostProfile, hasPassword: Boolean) {
        // A matching closed tab is still selectable by reconnect(). Its connect() immediately
        // returns before creating a transport, even if a regression supplies an unexpected secret.
        val tab = SshTab(profile, HostStore(context), context)
        tab.close()
        workspace.tabs.add(tab)
        workspace.active = null
        workspace.credentialsFor = null
        try {
            workspace.reconnect(profile)
            assertNull(workspace.libraryError)
            if (hasPassword) {
                assertSame(tab, workspace.active)
                assertNull(workspace.credentialsFor)
            } else {
                assertNull(workspace.active)
                assertEquals(profile, workspace.credentialsFor)
            }
        } finally { workspace.disconnect(tab) }
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun savedAlias(): String {
        // Read only this test's newly written record. The production alias is <namespace>.<record name>.
        val record = root.walkTopDown().single { it.isFile && it.name != ".lock" && !it.name.endsWith(".tmp") }
        val alias = "${record.parentFile!!.name}.${record.name}"
        aliases.add(alias)
        val key = keyStore().getKey(alias, null)
        assertNotNull("Missing Android Keystore key for the test record", key)
        assertEquals("AES", key!!.algorithm)
        return alias
    }

    private fun fakePassword() = " \t雪!\$'\"\\/#:${UUID.randomUUID()}=+%\t  "
}
