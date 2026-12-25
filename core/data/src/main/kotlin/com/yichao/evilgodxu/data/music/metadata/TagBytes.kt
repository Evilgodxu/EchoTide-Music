package com.yichao.evilgodxu.data.music.metadata

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

// 容器标签读写共用的小端/大端原语
fun int32(b: ByteArray, p: Int): Int = ByteBuffer.wrap(b, p, 4).order(ByteOrder.BIG_ENDIAN).int

fun long64(b: ByteArray, p: Int): Long = ByteBuffer.wrap(b, p, 8).order(ByteOrder.BIG_ENDIAN).long

fun writeInt32(b: ByteArray, p: Int, value: Int) {
    ByteBuffer.wrap(b, p, 4).order(ByteOrder.BIG_ENDIAN).putInt(value)
}

fun writeLong64(b: ByteArray, p: Int, value: Long) {
    ByteBuffer.wrap(b, p, 8).order(ByteOrder.BIG_ENDIAN).putLong(value)
}

fun intLE(b: ByteArray, p: Int): Int = ByteBuffer.wrap(b, p, 4).order(ByteOrder.LITTLE_ENDIAN).int

fun longLE(b: ByteArray, p: Int): Long = ByteBuffer.wrap(b, p, 8).order(ByteOrder.LITTLE_ENDIAN).long

fun intBytes(v: Int): ByteArray =
    byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

fun intBytesLE(v: Int): ByteArray =
    byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

fun longBytesLE(v: Long): ByteArray =
    ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()

fun ByteArray.startsWith(value: String): Boolean =
    size >= value.length && String(this, 0, value.length, StandardCharsets.US_ASCII) == value
