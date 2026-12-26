package eu.bradshaw.seidr.data.db

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [OfflineSource::class, Claim::class, Download::class, PendingEdit::class, PendingScrobble::class, PlaylistVersion::class],
    version = 5,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 4, to = 5)],
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun offline(): OfflineDao
    abstract fun history(): HistoryDao

    companion object {
        /** [legacyOwner]: whose the rows from before there were several accounts are (see [Migrations.to4]). */
        fun build(context: Context, legacyOwner: () -> String) =
            Room.databaseBuilder(context, AppDatabase::class.java, "seidr.db")
                .addMigrations(object : Migration(3, 4) {
                    override fun migrate(db: SupportSQLiteDatabase) = Migrations.to4(legacyOwner()).forEach(db::execSQL)
                })
                .build()
    }
}

/** The hand-written migrations, as plain SQL so `MigrationTest` can read them. */
internal object Migrations {
    /**
     * Several accounts: every row gets its owner, and downloads their server's
     * pool. What was here belongs to [owner], the login signed in at the time;
     * "" if nobody was, for the next one on that server to adopt. New primary
     * keys mean new tables: children first out, last in.
     */
    fun to4(owner: String): List<String> {
        val o = "'" + owner.replace("'", "''") + "'"
        val pool = "'${Pools.MAIN}'"
        return listOf(
            "CREATE TABLE `claim_old` AS SELECT `trackId`, `sourceId` FROM `claim`",
            "DROP TABLE `claim`",
            "ALTER TABLE `offline_source` RENAME TO `offline_source_old`",
            "CREATE TABLE IF NOT EXISTS `offline_source` (`id` TEXT NOT NULL, `type` TEXT NOT NULL, `serverId` TEXT NOT NULL, " +
                "`name` TEXT NOT NULL, `changed` TEXT, `enabled` INTEGER NOT NULL, `lastFullFetch` INTEGER NOT NULL, `coverArt` TEXT, " +
                "`owner` TEXT NOT NULL DEFAULT '', `pool` TEXT NOT NULL DEFAULT $pool, PRIMARY KEY(`owner`, `id`))",
            "INSERT INTO `offline_source` SELECT `id`, `type`, `serverId`, `name`, `changed`, `enabled`, `lastFullFetch`, `coverArt`, $o, $pool FROM `offline_source_old`",
            "DROP TABLE `offline_source_old`",
            "CREATE TABLE IF NOT EXISTS `claim` (`trackId` TEXT NOT NULL, `sourceId` TEXT NOT NULL, `owner` TEXT NOT NULL DEFAULT '', " +
                "`pool` TEXT NOT NULL DEFAULT $pool, PRIMARY KEY(`owner`, `sourceId`, `trackId`), " +
                "FOREIGN KEY(`owner`, `sourceId`) REFERENCES `offline_source`(`owner`, `id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE INDEX IF NOT EXISTS `index_claim_pool_trackId` ON `claim` (`pool`, `trackId`)",
            "INSERT INTO `claim` SELECT `trackId`, `sourceId`, $o, $pool FROM `claim_old`",
            "DROP TABLE `claim_old`",
            "ALTER TABLE `download` RENAME TO `download_old`",
            "CREATE TABLE IF NOT EXISTS `download` (`trackId` TEXT NOT NULL, `state` TEXT NOT NULL, `path` TEXT, `size` INTEGER NOT NULL, " +
                "`suffix` TEXT NOT NULL, `bytesDone` INTEGER NOT NULL, `error` TEXT, `title` TEXT NOT NULL, `artist` TEXT NOT NULL, " +
                "`album` TEXT NOT NULL, `albumId` TEXT, `artistId` TEXT, `coverArt` TEXT, `duration` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "`pool` TEXT NOT NULL DEFAULT $pool, PRIMARY KEY(`pool`, `trackId`))",
            "INSERT INTO `download` SELECT `trackId`, `state`, `path`, `size`, `suffix`, `bytesDone`, `error`, `title`, `artist`, `album`, " +
                "`albumId`, `artistId`, `coverArt`, `duration`, `updatedAt`, $pool FROM `download_old`",
            "DROP TABLE `download_old`",
        ) + listOf("pending_edit", "pending_scrobble", "playlist_version").flatMap {
            listOf("ALTER TABLE `$it` ADD COLUMN `owner` TEXT NOT NULL DEFAULT ''", "UPDATE `$it` SET `owner` = $o")
        }
    }
}
