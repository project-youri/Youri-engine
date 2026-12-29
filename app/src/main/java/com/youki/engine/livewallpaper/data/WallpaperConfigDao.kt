package com.youki.engine.livewallpaper.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * WallpaperConfigDao — a pure SQLite version with no Room
 *
 * Keeps the exact same interface (suspend functions + Flow) so no code
 * changes are needed in the Repository or the Fragments.
 */
class WallpaperConfigDao(context: Context) {

    private val db = YoukiWallpaperDatabase.get(context)

    // ── Read a single row ────────────────────────────────────────────────────────

    suspend fun get(videoUri: String): WallpaperConfig? = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            YoukiWallpaperDatabase.TABLE, null,
            "${YoukiWallpaperDatabase.COL_VIDEO_URI} = ?", arrayOf(videoUri),
            null, null, null
        )?.use { it.toConfigOrNull() }
    }

    suspend fun getActive(): WallpaperConfig? = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            YoukiWallpaperDatabase.TABLE, null,
            "${YoukiWallpaperDatabase.COL_IS_ACTIVE} = 1", null,
            // If a damaged DB ever has 2+ active rows, the most recently WRITTEN one wins
            // (CONFLICT_REPLACE re-inserts the row, so it gets the highest rowid) — instead of
            // an arbitrary one, which made "choose another wallpaper" look like it did nothing.
            null, null, "rowid DESC", "1"
        )?.use { it.toConfigOrNull() }
    }

    suspend fun getMostRecent(): WallpaperConfig? = withContext(Dispatchers.IO) {
        db.readableDatabase.query(
            YoukiWallpaperDatabase.TABLE, null,
            null, null, null, null,
            "${YoukiWallpaperDatabase.COL_CREATED_AT} DESC", "1"
        )?.use { it.toConfigOrNull() }
    }

    // ── Flow (emits once, then is re-invoked manually on change) ─────────
    // Note: plain SQLite has no built-in observer like Room,
    // so we emit the current value immediately and keep the Flow open.
    // The Repository uses a StateFlow to distribute updates to the UI.

    fun observe(videoUri: String): Flow<WallpaperConfig?> = callbackFlow {
        trySend(get(videoUri))
        awaitClose {}
    }.flowOn(Dispatchers.IO)

    fun observeActive(): Flow<WallpaperConfig?> = callbackFlow {
        trySend(getActive())
        awaitClose {}
    }.flowOn(Dispatchers.IO)

    fun observeAll(): Flow<List<WallpaperConfig>> = callbackFlow {
        trySend(getAllSync())
        awaitClose {}
    }.flowOn(Dispatchers.IO)

    // ── Write / delete ──────────────────────────────────────────────────────────

    suspend fun upsert(config: WallpaperConfig) = withContext(Dispatchers.IO) {
        db.writableDatabase.insertWithOnConflict(
            YoukiWallpaperDatabase.TABLE,
            null,
            config.toContentValues(),
            android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    suspend fun delete(videoUri: String) = withContext(Dispatchers.IO) {
        val database = db.writableDatabase
        database.beginTransaction()
        try {
            database.delete(
                YoukiWallpaperDatabase.TABLE,
                "${YoukiWallpaperDatabase.COL_VIDEO_URI} = ?",
                arrayOf(videoUri)
            )
            // a deleted video must not keep holding a slot (the service would try to play a dead file)
            database.delete(
                YoukiWallpaperDatabase.TABLE_SLOTS,
                "${YoukiWallpaperDatabase.COL_SLOT_URI} = ?",
                arrayOf(videoUri)
            )
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    // ── The 4 wallpaper slots ────────────────────────────────────────────────────

    suspend fun getSlotMap(): Map<WallpaperSlot, String> = withContext(Dispatchers.IO) {
        val out = HashMap<WallpaperSlot, String>()
        db.readableDatabase.query(
            YoukiWallpaperDatabase.TABLE_SLOTS, null, null, null, null, null, null
        )?.use { c ->
            val slotCol = c.getColumnIndexOrThrow(YoukiWallpaperDatabase.COL_SLOT)
            val uriCol = c.getColumnIndexOrThrow(YoukiWallpaperDatabase.COL_SLOT_URI)
            while (c.moveToNext()) {
                val slot = try { WallpaperSlot.valueOf(c.getString(slotCol)) } catch (_: Exception) { null }
                if (slot != null) out[slot] = c.getString(uriCol)
            }
        }
        out
    }

    /** Puts [videoUri] into every slot in [slots] (one transaction — never a half-updated state). */
    suspend fun assignSlots(videoUri: String, slots: Set<WallpaperSlot>) = withContext(Dispatchers.IO) {
        val database = db.writableDatabase
        database.beginTransaction()
        try {
            for (slot in slots) {
                database.insertWithOnConflict(
                    YoukiWallpaperDatabase.TABLE_SLOTS, null,
                    ContentValues().apply {
                        put(YoukiWallpaperDatabase.COL_SLOT, slot.name)
                        put(YoukiWallpaperDatabase.COL_SLOT_URI, videoUri)
                    },
                    android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
    }

    suspend fun clearActiveFlag() = withContext(Dispatchers.IO) {
        val values = ContentValues().apply { put(YoukiWallpaperDatabase.COL_IS_ACTIVE, 0) }
        db.writableDatabase.update(
            YoukiWallpaperDatabase.TABLE, values,
            "${YoukiWallpaperDatabase.COL_IS_ACTIVE} = 1", null
        )
    }

    /**
     * Makes [videoUri] the ONE active wallpaper. Clear-old + write-new happen in a single
     * transaction, so another process (the ":wallpaper" service) can never read the half-way
     * state "nothing is active" or "two are active".
     */
    suspend fun setActive(videoUri: String) {
        val existing = get(videoUri) ?: WallpaperConfig.default(videoUri)
        withContext(Dispatchers.IO) {
            val database = db.writableDatabase
            database.beginTransaction()
            try {
                database.update(
                    YoukiWallpaperDatabase.TABLE,
                    ContentValues().apply { put(YoukiWallpaperDatabase.COL_IS_ACTIVE, 0) },
                    "${YoukiWallpaperDatabase.COL_IS_ACTIVE} = 1", null
                )
                database.insertWithOnConflict(
                    YoukiWallpaperDatabase.TABLE, null,
                    existing.copy(isActive = true).toContentValues(),
                    android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE
                )
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
    }

    suspend fun getAll(): List<WallpaperConfig> = withContext(Dispatchers.IO) { getAllSync() }

    // ── Private helpers ─────────────────────────────────────────────────────────

    private fun getAllSync(): List<WallpaperConfig> {
        val list = mutableListOf<WallpaperConfig>()
        db.readableDatabase.query(
            YoukiWallpaperDatabase.TABLE, null,
            null, null, null, null,
            "${YoukiWallpaperDatabase.COL_CREATED_AT} DESC"
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.toConfig()?.let { list.add(it) }
            }
        }
        return list
    }

    // ── Cursor → WallpaperConfig conversion ───────────────────────────────────────

    private fun Cursor.toConfigOrNull(): WallpaperConfig? =
        if (moveToFirst()) toConfig() else null

    private fun Cursor.toConfig(): WallpaperConfig? = try {
        fun str(col: String)  = getString(getColumnIndexOrThrow(col))
        fun flt(col: String)  = getFloat(getColumnIndexOrThrow(col))
        fun bool(col: String) = getInt(getColumnIndexOrThrow(col)) != 0
        fun int(col: String)  = getInt(getColumnIndexOrThrow(col))
        fun lng(col: String)  = getLong(getColumnIndexOrThrow(col))

        with(YoukiWallpaperDatabase) {
            WallpaperConfig(
                videoUri              = str(COL_VIDEO_URI),
                scaleMode             = str(COL_SCALE_MODE),
                freeScaleX            = flt(COL_FREE_SCALE_X),
                freeScaleY            = flt(COL_FREE_SCALE_Y),
                translateX            = flt(COL_TRANSLATE_X),
                translateY            = flt(COL_TRANSLATE_Y),
                rotationDeg           = flt(COL_ROTATION_DEG),
                flipHorizontal        = bool(COL_FLIP_H),
                flipVertical          = bool(COL_FLIP_V),
                freeScaleXLandscape   = flt(COL_FREE_SCALE_X_L),
                freeScaleYLandscape   = flt(COL_FREE_SCALE_Y_L),
                translateXLandscape   = flt(COL_TRANSLATE_X_L),
                translateYLandscape   = flt(COL_TRANSLATE_Y_L),
                rotationDegLandscape  = flt(COL_ROTATION_DEG_L),
                flipHorizontalLandscape = bool(COL_FLIP_H_L),
                flipVerticalLandscape = bool(COL_FLIP_V_L),
                backgroundColor       = str(COL_BG_COLOR),
                colorCorrectionEnabled= bool(COL_COLOR_CORRECTION),
                brightness            = flt(COL_BRIGHTNESS),
                contrast              = flt(COL_CONTRAST),
                saturation            = flt(COL_SATURATION),
                playbackSpeed         = flt(COL_PLAYBACK_SPEED),
                maxFps                = int(COL_MAX_FPS),
                visualizer            = VisualizerSettings.pairFromJson(str(COL_VISUALIZER)).first,
                visualizerLandscape   = VisualizerSettings.pairFromJson(str(COL_VISUALIZER)).second,
                extras                = Extras.fromJson(str(COL_EXTRAS)),
                muted                 = bool(COL_MUTED),
                audioPitch            = flt(COL_AUDIO_PITCH),
                playbackSpeedLandscape= flt(COL_PLAYBACK_SPEED_L),
                mutedLandscape        = bool(COL_MUTED_L),
                audioPitchLandscape   = flt(COL_AUDIO_PITCH_L),
                isActive              = bool(COL_IS_ACTIVE),
                createdAt             = lng(COL_CREATED_AT)
            )
        }
    } catch (_: Exception) { null }

    // ── WallpaperConfig → ContentValues conversion ────────────────────────────────

    private fun WallpaperConfig.toContentValues() = ContentValues().apply {
        with(YoukiWallpaperDatabase) {
            put(COL_VIDEO_URI,             videoUri)
            put(COL_SCALE_MODE,            scaleMode)
            put(COL_FREE_SCALE_X,          freeScaleX)
            put(COL_FREE_SCALE_Y,          freeScaleY)
            put(COL_TRANSLATE_X,           translateX)
            put(COL_TRANSLATE_Y,           translateY)
            put(COL_ROTATION_DEG,          rotationDeg)
            put(COL_FLIP_H,                if (flipHorizontal) 1 else 0)
            put(COL_FLIP_V,                if (flipVertical) 1 else 0)
            put(COL_FREE_SCALE_X_L,        freeScaleXLandscape)
            put(COL_FREE_SCALE_Y_L,        freeScaleYLandscape)
            put(COL_TRANSLATE_X_L,         translateXLandscape)
            put(COL_TRANSLATE_Y_L,         translateYLandscape)
            put(COL_ROTATION_DEG_L,        rotationDegLandscape)
            put(COL_FLIP_H_L,              if (flipHorizontalLandscape) 1 else 0)
            put(COL_FLIP_V_L,              if (flipVerticalLandscape) 1 else 0)
            put(COL_BG_COLOR,              backgroundColor)
            put(COL_COLOR_CORRECTION,      if (colorCorrectionEnabled) 1 else 0)
            put(COL_BRIGHTNESS,            brightness)
            put(COL_CONTRAST,              contrast)
            put(COL_SATURATION,            saturation)
            // COL_FPS_LIMIT intentionally not written anymore — see
            // WallpaperConfig.kt's comment on why the field itself was
            // removed. The database column stays (SQLite DROP COLUMN needs
            // a full table rebuild — not worth the migration risk for a
            // column nothing reads), it just never receives a new value
            // from this point on; existing rows keep whatever was last
            // written before this change.
            put(COL_PLAYBACK_SPEED,        playbackSpeed)
            put(COL_MAX_FPS,                maxFps)
            put(COL_VISUALIZER,             VisualizerSettings.pairToJson(visualizer, visualizerLandscape))
            put(COL_EXTRAS,                 extras.toJson())
            put(COL_MUTED,                 if (muted) 1 else 0)
            put(COL_AUDIO_PITCH,           audioPitch)
            put(COL_PLAYBACK_SPEED_L,      playbackSpeedLandscape)
            put(COL_MUTED_L,               if (mutedLandscape) 1 else 0)
            put(COL_AUDIO_PITCH_L,         audioPitchLandscape)
            put(COL_IS_ACTIVE,             if (isActive) 1 else 0)
            put(COL_CREATED_AT,            createdAt)
        }
    }
}
