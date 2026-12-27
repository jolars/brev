package co.jolars.brev

import org.json.JSONObject

// A UID identifies mail only within an account, source folder and UIDVALIDITY.
internal data class Move(
    val owner: String,
    val folder: Folder,
    val validity: Long,
    val uid: Long,
    val action: SwipeAction,
) {
    init {
        require(action.availableIn(folder))
    }

    val key
        get() = "$owner/$folder/$validity/$uid"

    val destination
        get() = if (action == SwipeAction.Delete) Folder.Trash else Folder.Archive

    fun request() =
        JSONObject()
            .put("op", action.name.lowercase())
            .put(
                "id",
                JSONObject().put("folder", folder.name).put("validity", validity).put("uid", uid),
            )

    companion object {
        fun parse(owner: String, request: JSONObject): Move {
            val id = request.getJSONObject("id")
            val action =
                SwipeAction.entries.single { it.name.equals(request.getString("op"), true) }
            return Move(
                owner,
                Folder.valueOf(id.getString("folder")),
                id.getLong("validity"),
                id.getLong("uid"),
                action,
            )
        }
    }
}

internal data class MoveResult(val move: Move, val error: String? = null)

internal class MoveBatch(val moves: List<Move>) {
    val owner = moves.first().owner
    val action = moves.first().action
    val keys = moves.mapTo(hashSetOf()) { it.key }

    init {
        require(keys.size == moves.size && moves.all { it.owner == owner && it.action == action })
    }
}

// One undo window spans the selection. Each account still has its own durable queue.
internal class MoveGroup(letters: List<Letter>, val action: SwipeAction) {
    val batches =
        letters
            .groupBy { it.owner }
            .mapValues { (owner, messages) ->
                MoveBatch(messages.map { Move(owner, it.folder, it.validity, it.uid, action) })
            }
    val keys = batches.values.flatMapTo(hashSetOf()) { it.keys }

    init {
        require(letters.isNotEmpty())
    }
}
