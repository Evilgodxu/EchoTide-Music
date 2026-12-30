package com.yichao.evilgodxu.core.data.proxy.lx

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 洛雪音源沙箱真机验证：脚本经 lx.request 访问本地 mock 服务并返回播放地址，
 * 同时校验 utils 的 md5 与 buffer 往返，全程不依赖外网。
 */
@RunWith(AndroidJUnit4::class)
class LxJsRuntimeInstrumentedTest {

    @Test
    fun resolvesUrlThroughHostBridge() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("当前设备不支持 JavaScriptEngine 沙箱", LxJsRuntime.isSupported(context))

        val receivedBody = AtomicReference("")
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val serverThread = thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val requestLine = input.readLine().orEmpty()
                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        val index = line.indexOf(':')
                        if (index > 0) headers[line.substring(0, index).trim().lowercase()] = line.substring(index + 1).trim()
                    }
                    val length = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = CharArray(length).also { buffer ->
                        var read = 0
                        while (read < length) {
                            val count = input.read(buffer, read, length - read)
                            if (count < 0) break
                            read += count
                        }
                    }.concatToString()
                    receivedBody.set(body)
                    val response = """{"code":200,"data":{"url":"https://cdn.example.com/song.flac"}}"""
                    val payload = response.toByteArray()
                    val header = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Type: application/json\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    socket.getOutputStream().apply {
                        write(header.toByteArray())
                        write(payload)
                        flush()
                    }
                    assertTrue(requestLine.startsWith("POST /resolve"))
                }
            } catch (_: Exception) {
            }
        }

        val script = """
            /**
             * @name 沙箱自测源
             * @version 1.0.0
             * @author local
             */
            const { EVENT_NAMES, request, on, send, utils } = globalThis.lx
            const md5 = utils.crypto.md5('abc')
            const roundtrip = utils.buffer.bufToString(utils.buffer.from('hello', 'utf8'), 'base64')
            if (md5 !== '900150983cd24fb0d6963f7d28e17f72') throw new Error('md5 mismatch: ' + md5)
            if (roundtrip !== 'aGVsbG8=') throw new Error('buffer mismatch: ' + roundtrip)
            const http = (url, options) => new Promise((resolve, reject) => {
              request(url, options, (err, resp) => {
                if (err) return reject(err)
                resolve(resp.body)
              })
            })
            on(EVENT_NAMES.request, async ({ source, action, info }) => {
              if (action !== 'musicUrl' || source !== 'kw') throw new Error('unsupported')
              const base64 = utils.buffer.bufToString(utils.buffer.from(JSON.stringify(info.musicInfo), 'utf8'), 'base64')
              const data = await http('http://127.0.0.1:${server.localPort}/resolve', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ base64 }),
              })
              if (data.code !== 200) throw new Error('bad code')
              return data.data.url
            })
            send(EVENT_NAMES.inited, {
              status: true,
              sources: {
                kw: { name: '酷我音乐', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] },
              },
            })
        """.trimIndent()

        runBlocking {
            val runtime = LxJsRuntime.create(context).getOrThrow()
            try {
                val init = runtime.load(script)
                assertTrue("脚本初始化失败：$init", init is LxSourceInit.Ready)
                val decl = (init as LxSourceInit.Ready).sources["kw"]
                assertEquals("酷我音乐", decl?.name)
                assertEquals(listOf("musicUrl"), decl?.actions)
                assertEquals(listOf("128k", "320k", "flac"), decl?.qualities)

                val result = runtime.resolve("kw", "320k", JSONObject().put("songmid", "MUSIC_123").put("name", "测试"))
                assertEquals("https://cdn.example.com/song.flac", result.getOrThrow())

                val sent = JSONObject(receivedBody.get())
                assertEquals(
                    """{"songmid":"MUSIC_123","name":"测试"}""",
                    String(java.util.Base64.getDecoder().decode(sent.getString("base64")), Charsets.UTF_8),
                )
            } finally {
                runtime.close()
                try {
                    server.close()
                } catch (_: Exception) {
                }
                serverThread.interrupt()
            }
        }
    }

    @Test
    fun shimsCryptoUrlAndTimers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("当前设备不支持 JavaScriptEngine 沙箱", LxJsRuntime.isSupported(context))
        val script = """
            const { EVENT_NAMES, on, send, utils } = globalThis.lx
            const key = utils.buffer.from('00112233445566778899aabbccddeeff', 'hex')
            const iv = utils.buffer.from('0102030405060708090a0b0c0d0e0f10', 'hex')
            const plain = utils.buffer.from('hello lx music 你好', 'utf8')
            const cipherHex = utils.crypto.aesEncrypt(plain, 'aes-128-cbc', key, iv).toString('hex')
            const u = new URL('https://example.com/a/b?x=1')
            u.searchParams.set('x', '9')
            const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))
            on(EVENT_NAMES.request, async () => {
              if (cipherHex !== '2b033724164c8553f8e3ad8eb85c393096bac6112e2cbf81b43b62183bb04033') {
                throw new Error('aes mismatch: ' + cipherHex)
              }
              if (u.toString() !== 'https://example.com/a/b?x=9') throw new Error('url mismatch: ' + u.toString())
              await sleep(30)
              return 'https://cdn.example.com/ok.flac'
            })
            send(EVENT_NAMES.inited, {
              status: true,
              sources: { kw: { name: '酷我音乐', type: 'music', actions: ['musicUrl'], qualitys: ['128k'] } },
            })
        """.trimIndent()

        runBlocking {
            val runtime = LxJsRuntime.create(context).getOrThrow()
            try {
                assertTrue(runtime.load(script) is LxSourceInit.Ready)
                assertEquals("https://cdn.example.com/ok.flac", runtime.resolve("kw", "128k", JSONObject()).getOrThrow())
            } finally {
                runtime.close()
            }
        }
    }
}
