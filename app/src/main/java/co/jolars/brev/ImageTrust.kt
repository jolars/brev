package co.jolars.brev

import org.json.JSONObject

// In Sent the list address is the recipient, not the sender.
internal val Letter.imageSender: String?
    get() = address.takeIf { folder != Folder.Sent && validRecipientAddress(it) }?.lowercase()

internal data class ImageTrust(private val entries: Map<String, Set<String>> = emptyMap()) {
    fun senders(owner: String) = entries[owner].orEmpty()

    fun allows(letter: Letter) = letter.imageSender in senders(letter.owner)

    fun without(owner: String) = ImageTrust(entries - owner)

    fun change(owner: String, sender: String, allow: Boolean): ImageTrust {
        require(validRecipientAddress(sender))
        val address = sender.lowercase()
        val updated = if (allow) senders(owner) + address else senders(owner) - address
        return if (updated.isEmpty()) without(owner) else ImageTrust(entries + (owner to updated))
    }

    fun json() = JSONObject(entries.mapValues { it.value.toList() })

    companion object {
        fun parse(json: JSONObject) =
            ImageTrust(
                json.keys().asSequence().associateWith { owner ->
                    val addresses = json.getJSONArray(owner)
                    List(addresses.length()) { addresses.getString(it) }.toSet()
                }
            )
    }
}
