package co.jolars.brev

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DraftTest {
    private val saved = SavedDraft("one", Draft("me@example.org", body = "first"))
    private val remote = RemoteDraft(saved.message.from, "Drafts", 10, 8)
    private val upload = DraftUpload(saved.message.from, saved.revision)

    @Test
    fun restartKeepsEditableFieldsAndServerIdentity() {
        val message =
            Draft(
                "me@example.org",
                to = "unfinished",
                cc = "a@b.org",
                subject = "Plan",
                body = "Draft  \n",
                quote = "> original",
                parent = "r@b.org",
                references = listOf("root@b.org", "r@b.org"),
                files = listOf(SelectedFile(null, "data.txt", "text/plain", 12, "local-file")),
            )
        val row = saved.copy(message = message, uploading = upload, remote = remote)
        assertEquals(row, SavedDraft.parse(JSONObject(row.json().toString())))
        assertFalse(row.json().toString().contains("content://"))
        assertEquals("Draft  \n", SavedDraft.parse(row.json()).message.body)
    }

    @Test
    fun editDuringUploadKeepsNewRevisionDirty() {
        val second =
            saved
                .copy(uploading = upload, remote = remote)
                .change(saved.message.copy(body = "second"))
        val next = remote.copy(uid = 9)
        val result = second.confirmed(upload, next)
        assertEquals("second", result.message.body)
        assertEquals(next, result.remote)
        assertTrue(result.dirty)
        assertEquals(listOf(remote), result.obsolete)
        val attempt = DraftUpload(result.message.from, result.revision)
        val final = result.copy(uploading = attempt).confirmed(attempt, next.copy(uid = 10))
        assertFalse(final.dirty)
        assertEquals(listOf(remote, next), final.obsolete)
    }

    @Test
    fun discardOrSendWhileAppendIsInFlightQueuesBothUidsForCleanup() {
        val retired = saved.copy(uploading = upload, remote = remote).retire()
        val restored = SavedDraft.parse(JSONObject(retired.json().toString()))
        assertTrue(restored.deleted)
        assertEquals("", restored.message.body)
        val pending = restored.confirmed(upload, remote.copy(uid = 9))
        assertTrue(pending.deleted)
        assertFalse(pending.dirty)
        assertNull(pending.remote)
        assertEquals(listOf(8L, 9L), pending.obsolete.map { it.uid })
        assertFalse(pending.copy(obsolete = emptyList()).pending)
    }

    @Test
    fun forwardingFromRemovedAccountKeepsTheSendingAccountsDraft() {
        val sender = "other@example.org"
        val source = Letter(saved.message.from, Folder.Inbox, 7, 9, "", "", "", "", "", 0, true, 0)
        val owners = setOf(sender)
        val base = Draft(sender, body = "offline text", forwardSource = source)
        val text = requireNotNull(saved.copy(message = base).forAccounts(owners))
        assertEquals("offline text", text.message.body)
        assertNull(text.message.forwardSource)

        val part = Attachment("2", "part.txt", "text/plain", 5, "")
        val pending = base.copy(forwarded = listOf(part))
        val partial = requireNotNull(saved.copy(message = pending).forAccounts(owners))
        assertEquals(source, partial.message.forwardSource)
        val cached = pending.copy(forwarded = listOf(part.copy(blob = "copy")))
        val ready = requireNotNull(saved.copy(message = cached).forAccounts(owners))
        assertNull(ready.message.forwardSource)
        assertEquals(listOf("copy"), ready.message.blobs())
        assertEquals(ready.message, pending.restoreCopies(ready.message))
        assertNull(ready.forAccounts(setOf(source.owner)))
    }

    @Test
    fun interruptedAppendKeepsOneEditorAcrossRestartAndSenderChange() {
        val original = saved.copy(uploading = upload)
        val after = original.change(saved.message.copy(from = "b@example.org")).defer(upload)
        val restarted = SavedDraft.parse(JSONObject(after.json().toString()))
        assertEquals(listOf(upload), restarted.unresolved)
        assertNull(restarted.uploading)
        val id = upload.revision + "@draft.brev"
        assertTrue(id in listOf(original).pendingMessageIds(upload.owner))
        assertTrue(id in listOf(restarted).pendingMessageIds(upload.owner))
        assertFalse(id in listOf(restarted).pendingMessageIds(restarted.message.from))
        val current = DraftUpload(restarted.message.from, restarted.revision)
        val destination = remote.copy(owner = current.owner)
        val synced = restarted.copy(uploading = current).confirmed(current, destination)
        assertFalse(synced.dirty)
        assertTrue(synced.pending)
        val resolved = synced.recovered(upload, remote)
        assertEquals(destination, resolved.remote)
        assertEquals(listOf(remote), resolved.obsolete)
        assertFalse(resolved.copy(obsolete = emptyList()).pending)
        assertTrue(listOf(resolved).pendingMessageIds(upload.owner).isEmpty())
    }

    @Test
    fun ambiguousUploadIsResolvedBeforeChangingSenders() {
        val next =
            saved
                .copy(remote = remote, uploading = upload)
                .change(saved.message.copy(from = "b@example.org"))
        val missing = next.confirmed(upload, null)
        assertEquals(remote, missing.remote)
        assertTrue(missing.dirty)
        val another = DraftUpload(next.message.from, next.revision)
        val result =
            missing.copy(uploading = another).confirmed(another, remote.copy(owner = another.owner))
        assertEquals(listOf(remote), result.obsolete)
        assertEquals(another.owner, result.remote?.owner)
        assertFalse(result.dirty)
    }

    @Test
    fun recoveryRequiresTheOriginalProofAndExposesAmbiguousCopies() {
        val attempt = upload.copy(digest = "original-wire-image")
        val row = saved.copy(uploading = attempt, remote = remote)
        val restored = SavedDraft.parse(JSONObject(row.json().toString()))
        assertEquals(attempt, restored.uploading)
        fun header(uid: Int) =
            JSONObject().put("uid", uid).put("parent", attempt.revision + "@draft.brev")
        val single = listOf(header(10))
        assertTrue(single.visibleDrafts(listOf(restored), attempt.owner).isEmpty())
        val pair = single + header(11)
        assertEquals(pair, pair.visibleDrafts(listOf(restored), attempt.owner))
        val replacement = restored.conflicted(attempt)
        assertEquals(single, single.visibleDrafts(listOf(replacement), attempt.owner))
        assertTrue(replacement.conflict)
        assertFalse(replacement.pending)
        assertEquals(remote, replacement.remote)
        assertTrue(replacement.obsolete.isEmpty())
        val edit = restored.change(saved.message.copy(body = "local change")).conflicted(attempt)
        assertTrue(edit.dirty)
        assertEquals("local change", edit.message.body)
        val deleted = restored.retire().conflicted(attempt)
        assertEquals(listOf(remote), deleted.obsolete)
        assertNull(deleted.remote)
    }

    @Test
    fun retirementCanDeferAnotherSendersAmbiguousAppend() {
        val b = remote.copy(owner = "other@example.org")
        val pending =
            saved
                .copy(uploading = upload)
                .change(saved.message.copy(from = b.owner))
                .copy(remote = b)
        val cleanup = pending.retire().defer(upload)
        assertEquals(listOf(b), cleanup.obsolete)
        assertNull(cleanup.uploading)
        val after =
            SavedDraft.parse(JSONObject(cleanup.copy(obsolete = emptyList()).json().toString()))
        assertTrue(after.pending)
        assertFalse(after.conflicted(upload).pending)
        assertEquals(listOf(remote), after.recovered(upload, remote).obsolete)
    }
}
