package com.forum.randomalarm

/**
 * Pure helpers for the SAF tree-URI grant behind each alarm's music
 * folder. Kept free of Android imports so the matching logic can be
 * unit-tested on the JVM without framework classes (see build-notes
 * v2.6): a clone (same package, another user space) that also holds a
 * grant for the same folder shares that grant with this app — deleting
 * the clone drops the grant, and the folder string stored in the alarm
 * still looks fine while the folder is in fact unreadable.
 */
object FolderPermission {
    /**
     * True when [treeUri] is in [persisted] with a read grant.
     * [persisted] is (uri string, has-read-grant) pairs, as read from
     * ContentResolver.persistedUriPermissions. Matching is exact: a
     * grant for a parent folder or a similarly-named tree does not
     * count, and a write-only grant does not count either.
     */
    fun isUriAuthorized(
        persisted: List<Pair<String, Boolean>>, treeUri: String
    ): Boolean = persisted.any { it.first == treeUri && it.second }
}
