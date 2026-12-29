package com.walkingtogether.features.media.table

import com.walkingtogether.features.auth.table.Users
import com.walkingtogether.features.routes.table.RoutesTable
import com.walkingtogether.features.walks.table.WalksTable
import org.jetbrains.exposed.dao.id.LongIdTable
import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

/**
 * `user_media` mapping. Schema is owned by Flyway (`V5__user_media.sql`, `V30__direct_message_photos.sql`);
 * Exposed only reads/writes rows. The file itself lives on disk under MEDIA_ROOT,
 * `storage_path` is the relative path (`{userId}/{uuid}.{ext}`).
 */
object UserMediaTable : LongIdTable("user_media", "id") {
    val userId = reference("user_id", Users, onDelete = ReferenceOption.CASCADE)
    val routeId = optReference("route_id", RoutesTable, onDelete = ReferenceOption.SET_NULL)
    val walkId = optReference("walk_id", WalksTable, onDelete = ReferenceOption.SET_NULL)
    /** Direct-chat recipient: the owner is the sender, this user may read the content. */
    val directPeerId = optReference("direct_peer_id", Users, onDelete = ReferenceOption.SET_NULL)
    val kind = varchar("kind", 16)
    val storagePath = text("storage_path")
    val mimeType = varchar("mime_type", 100).nullable()
    val sizeBytes = long("size_bytes").nullable()
    val latitude = double("latitude").nullable()
    val longitude = double("longitude").nullable()
    val createdAt = timestampWithTimeZone("created_at")
    val deletedAt = timestampWithTimeZone("deleted_at").nullable()
}
