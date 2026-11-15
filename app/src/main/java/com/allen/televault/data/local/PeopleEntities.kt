package com.allen.televault.data.local

import androidx.room.*

/** Lightweight change observation: background scheduling never needs encrypted feature blobs. */
data class PeopleMembership(val id: String, val personId: String)

@Entity(tableName = "people", indices = [Index(value = ["accountId", "chatId"])])
data class PersonEntity(@PrimaryKey val id: String, val accountId: Long, val chatId: Long, val name: String = "")

@Entity(tableName = "face_samples", indices = [Index(value = ["accountId", "chatId"]), Index("personId"), Index(value = ["accountId", "chatId", "mediaKey"])])
data class FaceSampleEntity(@PrimaryKey val id: String, val accountId: Long, val chatId: Long, val personId: String,
    val mediaKey: String, val features: ByteArray, val x: Float, val y: Float, val width: Float, val height: Float)

@Entity(tableName = "face_scans", primaryKeys = ["accountId", "chatId", "mediaKey"])
data class FaceScanEntity(val accountId: Long, val chatId: Long, val mediaKey: String, val signature: String)
