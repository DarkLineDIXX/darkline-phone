package com.darkline.phone.media

/**
 * One authorized restore's metadata index and verified content hashes.
 * Every entry is decrypted/hashed at most once in an unchanged archive generation.
 */
internal class PortableDedupCache {
    private var revision: Long? = null
    private var groups: MutableMap<RecordingEntry, MutableList<RecordingEntry>>? = null
    private val hashes = mutableMapOf<RecordingEntry, MutableMap<String, RecordingEntry>>()

    private fun key(entry: RecordingEntry) = portableIdentity(entry)

    fun find(currentRevision: Long, wanted: RecordingEntry, digest: String,
             snapshot: () -> List<RecordingEntry>, digestOf: (RecordingEntry) -> String): RecordingEntry? {
        if (revision != currentRevision) {
            revision = currentRevision
            groups = null
            hashes.clear()
        }
        val index = groups ?: snapshot().groupBy(::key).mapValues { (_, entries) -> entries.toMutableList() }
            .toMutableMap().also { groups = it }
        val metadata = key(wanted)
        val hashGroup = hashes[metadata] ?: mutableMapOf<String, RecordingEntry>().also { fresh ->
            index[metadata].orEmpty().forEach { candidate ->
                fresh.putIfAbsent(digestOf(candidate), candidate)
            }
            // Publish only after every candidate was successfully authenticated and hashed.
            hashes[metadata] = fresh
        }
        return hashGroup[digest]
    }

    /** An insertion by this same session already has a verified digest; do not rebuild the cache. */
    fun recordCreated(oldRevision: Long, newRevision: Long, entry: RecordingEntry, digest: String) {
        if (revision != oldRevision) {
            revision = null
            groups = null
            hashes.clear()
            return
        }
        revision = newRevision
        val metadata = key(entry)
        groups?.getOrPut(metadata) { mutableListOf() }?.add(entry)
        hashes[metadata]?.putIfAbsent(digest, entry)
    }
}
