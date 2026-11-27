package vn.asis.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import vn.asis.core.common.AsisLog

@Database(
    entities = [
        ChatMessageEntity::class,
        AppRuleEntity::class,
        MemberEntity::class,
        FaceEmbeddingEntity::class,
        MemoryNoteEntity::class,
        ConversationSummaryEntity::class,
        PendingFaceEntity::class,
        UsageSessionEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class AsisDatabase : RoomDatabase() {
    abstract fun chatDao(): ChatDao
    abstract fun appRuleDao(): AppRuleDao
    abstract fun memberDao(): MemberDao
    abstract fun faceEmbeddingDao(): FaceEmbeddingDao
    abstract fun memoryDao(): MemoryDao
    abstract fun pendingFaceDao(): PendingFaceDao
    abstract fun usageSessionDao(): UsageSessionDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `members` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `honorific` TEXT NOT NULL, `assistantPronoun` TEXT NOT NULL, `role` TEXT NOT NULL, `birthYear` INTEGER, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `face_embeddings` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` INTEGER NOT NULL, `vector` BLOB NOT NULL, `dim` INTEGER NOT NULL, `lightingBucket` TEXT NOT NULL, `meanLuma` REAL NOT NULL, `source` TEXT NOT NULL, `quality` REAL NOT NULL, `createdAt` INTEGER NOT NULL, FOREIGN KEY(`memberId`) REFERENCES `members`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_face_embeddings_memberId` ON `face_embeddings` (`memberId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `memory_notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` INTEGER NOT NULL, `category` TEXT NOT NULL, `content` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_memory_notes_memberId` ON `memory_notes` (`memberId`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `conversation_summaries` (`memberId` INTEGER NOT NULL, `summary` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`memberId`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `pending_faces` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `thumbnailJpeg` BLOB NOT NULL, `vector` BLOB NOT NULL, `dim` INTEGER NOT NULL, `lightingBucket` TEXT NOT NULL, `meanLuma` REAL NOT NULL, `quality` REAL NOT NULL, `closestMemberName` TEXT, `closestScore` REAL NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                AsisLog.i("Room MIGRATION_2_3 applied")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `usage_sessions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `memberId` INTEGER NOT NULL, `packageName` TEXT NOT NULL, `appLabel` TEXT NOT NULL, `dateEpochDay` INTEGER NOT NULL, `durationSeconds` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_sessions_dateEpochDay` ON `usage_sessions` (`dateEpochDay`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_usage_sessions_memberId` ON `usage_sessions` (`memberId`)")
                AsisLog.i("Room MIGRATION_3_4 applied cleanly")
            }
        }

        fun create(context: Context): AsisDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AsisDatabase::class.java,
                "asis.db"
            )
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()
        }
    }
}
