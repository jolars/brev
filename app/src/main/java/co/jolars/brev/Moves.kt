package co.jolars.brev

import org.json.JSONObject

// A UID identifies mail only within an account, source folder and UIDVALIDITY.
internal data class Move(
    val owner: String,
    val folder: Folder,
    val validity: Long,
    val uid: Long,
    val destination: Folder,
) {
    init {
        require(destination != folder)
    }

    val key
        get() = "$owner/$folder/$validity/$uid"

    fun request() =
        JSONObject()
            .apply {
                when (destination) {
                    Folder.Archive -> put("op", "archive")
                    Folder.Trash -> put("op", "delete")
                    else -> put("op", "move").put("destination", destination.name)
                }
            }
            .put(
                "id",
                JSONObject().put("folder", folder.name).put("validity", validity).put("uid", uid),
            )

    companion object {
        fun parse(owner: String, request: JSONObject): Move {
            val id = request.getJSONObject("id")
            val destination =
                when (request.getString("op")) {
                    "archive" -> Folder.Archive
                    "delete" -> Folder.Trash
                    "move" -> Folder.valueOf(request.getString("destination"))
                    else -> error("Invalid move")
                }
            return Move(
                owner,
                Folder.valueOf(id.getString("folder")),
                id.getLong("validity"),
                id.getLong("uid"),
                destination,
            )
        }
    }
}

internal data class MoveResult(val move: Move, val error: String? = null)

internal class MoveBatch(val moves: List<Move>) {
    val owner = moves.first().owner
    val destination = moves.first().destination
    val keys = moves.mapTo(hashSetOf()) { it.key }

    init {
        require(
            keys.size == moves.size &&
                moves.all { it.owner == owner && it.destination == destination }
        )
    }
}

// One undo window spans the selection. Each account still has its own durable queue.
internal class MoveGroup(letters: List<Letter>, val destination: Folder) {
    val batches =
        letters
            .groupBy { it.owner }
            .mapValues { (owner, messages) ->
                MoveBatch(messages.map { Move(owner, it.folder, it.validity, it.uid, destination) })
            }
    val keys = batches.values.flatMapTo(hashSetOf()) { it.keys }

    init {
        require(letters.isNotEmpty())
    }
}

internal fun sharedFolders(folders: Collection<List<Folder>>): List<Folder> =
    folders.firstOrNull().orEmpty().filter { folder -> folders.all { folder in it } }
