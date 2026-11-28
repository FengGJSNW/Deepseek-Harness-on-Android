package dev.deepseek.mobile

import java.io.File
import org.json.JSONObject

internal fun stickerTags(raw: String): List<String> =
    raw.split(Regex("[,，\\s]+")).filter { it.isNotEmpty() }.distinct()

internal data class LibrarySticker(
    val id: String,
    val hash: String,
    val name: String,
    val description: String,
    val collection: String,
    val tags: String,
    val thumbnail: File,
) {
    val tagSet = stickerTags(tags).toSet()

    fun metadata(): JSONObject =
        chatJson(
            "file" to id,
            "hash" to hash,
            "name" to name,
            "description" to description,
            "collection" to collection,
            "tags" to tags,
        )
}

/** Detached metadata: no database lookup, JSON parsing or image decoding during composition. */
internal data class StickerLibrarySnapshot(
    val entries: List<LibrarySticker>,
    val references: Map<String, Set<String>>,
) {
    val byId = entries.associateBy { it.id }
    val hashes = entries.mapTo(HashSet()) { it.hash }
    val collections = entries.map { it.collection }.distinct()
    val tags = entries.flatMap { it.tagSet }.distinct()

    fun filter(
        search: String,
        collection: String,
        tag: String,
        checkActive: () -> Unit = {},
    ): List<LibrarySticker> = entries.filter {
        checkActive()
        (collection.isEmpty() || it.collection == collection) &&
            (tag.isEmpty() || tag in it.tagSet) &&
            (it.name.contains(search, true) ||
                it.description.contains(search, true) ||
                it.tags.contains(search, true))
    }
}

internal fun loadStickerLibrary(
    store: ChatDatabase,
    checkActive: () -> Unit = {},
): StickerLibrarySnapshot {
    checkActive()
    val (entries, references) =
        synchronized(store) {
            val entries =
                store.db
                    .rawQuery(
                        "SELECT s.file,s.hash,s.name,s.description,s.collection,s.tags,f.hash " +
                            "FROM stickers s JOIN files f ON f.id=s.file ORDER BY s.rowid DESC",
                        null,
                    )
                    .use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                checkActive()
                                add(
                                    LibrarySticker(
                                        cursor.getString(0),
                                        cursor.getString(1),
                                        cursor.getString(2),
                                        cursor.getString(3),
                                        cursor.getString(4),
                                        cursor.getString(5),
                                        File(store.blobs, cursor.getString(6)),
                                    ),
                                )
                            }
                        }
                    }
            val references = linkedMapOf<String, MutableSet<String>>()
            store.db.rawQuery("SELECT file,role FROM role_stickers ORDER BY rowid", null).use {
                cursor ->
                while (cursor.moveToNext()) {
                    checkActive()
                    references
                        .getOrPut(cursor.getString(0)) { linkedSetOf() }
                        .add(cursor.getString(1))
                }
            }
            entries to references.mapValues { it.value.toSet() }
        }
    checkActive()
    return StickerLibrarySnapshot(entries, references)
}

/** Tracks only newly created files, so a cancelled import never deletes shared attachments. */
internal class StickerImportFiles(private val store: ChatDatabase) {
    private val created = linkedSetOf<String>()

    fun upload(item: StickerCandidate): JSONObject {
        check(store.db.inTransaction())
        require(item.hash.matches(Regex("[a-f0-9]{64}")))
        if (!File(store.blobs, item.hash).exists()) created.add(item.hash)
        return store.upload(item.bytes, item.name, item.mime)
    }

    fun finish() =
        synchronized(store) {
            check(!store.db.inTransaction())
            for (hash in created) {
                if (store.rows("SELECT 1 FROM files WHERE hash=? LIMIT 1", hash).isNotEmpty())
                    continue
                val root = store.blobs.canonicalFile
                val file = File(root, hash)
                check(
                    file.canonicalFile.parentFile == root &&
                        !java.nio.file.Files.isSymbolicLink(file.toPath()),
                )
                java.nio.file.Files.deleteIfExists(file.toPath())
            }
            created.clear()
        }
}
