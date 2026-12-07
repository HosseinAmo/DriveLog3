package com.example.drivelog3

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class SessionDao {

    @Insert
    abstract suspend fun insertSession(session: SessionEntity): Long

    @Insert
    abstract suspend fun insertPoints(points: List<RoutePointEntity>)

    // Saves the session and all its route points together, or nothing at all
    @Transaction
    open suspend fun saveSession(session: SessionEntity, points: List<RoutePointEntity>) {
        val id = insertSession(session)
        insertPoints(points.map { it.copy(sessionId = id) })
    }

    @Query("SELECT * FROM sessions ORDER BY startedAt DESC")
    abstract fun allSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM route_points WHERE sessionId = :sessionId ORDER BY position")
    abstract suspend fun pointsFor(sessionId: Long): List<RoutePointEntity>

    @Query("SELECT * FROM sessions WHERE id = :id")
    abstract suspend fun sessionById(id: Long): SessionEntity?
}