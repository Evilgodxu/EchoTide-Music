package com.yichao.evilgodxu.core.data.persistence

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import com.yichao.evilgodxu.core.common.CrashLogManager
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// 忽略未知字段并写入默认值，兼容增删字段
val persistenceJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** 类型化 DataStore 的 JSON 序列化器 */
class JsonSerializer<T>(
    private val serializer: KSerializer<T>,
    defaultValue: T,
) : Serializer<T> {

    override val defaultValue: T = defaultValue

    override suspend fun readFrom(input: InputStream): T {
        val text = input.readBytes().decodeToString()
        return try {
            persistenceJson.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            throw CorruptionException("无法解析持久化数据", e)
        }
    }

    override suspend fun writeTo(t: T, output: OutputStream) {
        output.write(persistenceJson.encodeToString(serializer, t).encodeToByteArray())
    }
}

/** IO 失败时回落到默认值并留痕，避免状态流中断 */
fun <T> Flow<T>.catchPersistenceIo(tag: String, fallback: () -> T): Flow<T> =
    catch { throwable ->
        if (throwable is IOException) {
            CrashLogManager.logException(tag, "读取持久化数据失败", throwable)
            emit(fallback())
        } else {
            throw throwable
        }
    }

/** 串行消费写入队列：单次 IO 失败记日志后继续消费后续写入，协程取消照常退出 */
suspend fun <T> consumePersistenceWrites(
    queue: Channel<T>,
    tag: String,
    write: suspend (T) -> Unit,
) {
    for (value in queue) {
        try {
            write(value)
        } catch (e: IOException) {
            CrashLogManager.logException(tag, "写入持久化数据失败", e)
        }
    }
}
