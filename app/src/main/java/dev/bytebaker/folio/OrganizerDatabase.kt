package dev.bytebaker.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import java.io.Closeable

/** App-private index of the shared Android inbox. The provider remains authoritative. */
internal class OrganizerDatabase(context: Context) : SQLiteOpenHelper(context, NAME, null, 9), Closeable {
    companion object { const val NAME = "inbox-index.db" }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE messageTable (
            address VARCHAR NOT NULL,
            conversation INTEGER,
            deliveryStatus VARCHAR,
            deliveryTime BIGINT,
            isRead SMALLINT,
            mediaType VARCHAR,
            category VARCHAR,
            messageId VARCHAR NOT NULL PRIMARY KEY,
            messageType VARCHAR,
            mmsExpiryTime BIGINT,
            mmsFileName VARCHAR,
            mmsFileSize BIGINT,
            mmsPartIds BLOB,
            peerTag VARCHAR,
            senderId VARCHAR NOT NULL,
            simTag VARCHAR,
            subId VARCHAR,
            mmsSubject VARCHAR,
            text VARCHAR NOT NULL,
            timestamp BIGINT,
            translatedText VARCHAR,
            type VARCHAR
        )""")
        db.execSQL("""CREATE TABLE conversationTable (
            conversationCategory VARCHAR NOT NULL,
            senderId VARCHAR NOT NULL,
            conversationTag VARCHAR NOT NULL,
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            isMultipleSenderThread SMALLINT,
            latestMessage VARCHAR,
            latestTimeStamp BIGINT NOT NULL,
            photoUri VARCHAR,
            unreadCount INTEGER NOT NULL,
            UNIQUE (conversationCategory, senderId)
        )""")
        db.execSQL("""CREATE TABLE folioSnapshot (
            smsDigest BLOB NOT NULL,
            editsDigest BLOB NOT NULL,
            labels BLOB NOT NULL,
            latest TEXT,
            messageCount INTEGER NOT NULL,
            newestId INTEGER,
            rowCount INTEGER NOT NULL
        )""")
        db.execSQL("CREATE UNIQUE INDEX folioSnapshot_singleton ON folioSnapshot((1))")
        db.execSQL("CREATE TABLE folioStar (messageId VARCHAR PRIMARY KEY NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        when (oldVersion) {
            1 -> {
                // Version 1 stored only derived labels and previews. Force a provider rebuild.
                db.execSQL("DROP TABLE IF EXISTS summaries")
                db.execSQL("DROP TABLE IF EXISTS snapshot")
                onCreate(db)
            }
            8 -> {
                // Keep the mirror, summaries and local index metadata during the cache upgrade.
                for (table in listOf("smsEntitiesTable", "groupMessageTable", "transactionTable")) {
                    db.execSQL("DROP TABLE IF EXISTS $table")
                }
                for (index in listOf("messageTable_conversation_idx", "messageTable_category_idx",
                    "messageTable_messageType_idx", "messageTable_senderId_idx",
                    "conversationTable_conversationCategory_idx", "conversationTable_senderId_idx")) {
                    db.execSQL("DROP INDEX IF EXISTS $index")
                }
            }
            else -> throw SQLiteException("Unknown inbox index upgrade from $oldVersion to $newVersion")
        }
    }
}
