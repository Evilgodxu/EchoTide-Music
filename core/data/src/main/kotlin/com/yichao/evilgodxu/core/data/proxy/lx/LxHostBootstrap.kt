package com.yichao.evilgodxu.core.data.proxy.lx

import org.json.JSONObject

// 洛雪宿主桥脚本：在 Jetpack JavaScriptEngine 沙箱内提供 lx 对象、标准宿主 API 与挂起-回填协议
// 脚本通过 lx.request 把请求挂到队列，宿主执行 HTTP 后调用 __lxResume 回填结果；定时器由宿主 __lxFireTimers 驱动
internal object LxHostBootstrap {

    private const val META_PLACEHOLDER = "__LX_META__"

    fun bootstrap(meta: LxScriptMeta, rawScript: String): String {
        val metaJson = JSONObject()
            .put("name", meta.name)
            .put("description", meta.description)
            .put("version", meta.version)
            .put("author", meta.author)
            .put("homepage", meta.homepage)
            .put("rawScript", rawScript)
        return SCRIPT.replace(META_PLACEHOLDER, metaJson.toString())
    }

    private val SCRIPT = """
(function () {
  'use strict';
  var g = globalThis;
  if (typeof g.window === 'undefined') g.window = g;
  if (typeof g.self === 'undefined') g.self = g;
  if (typeof g.document === 'undefined') g.document = { currentScript: null };
  if (typeof g.process === 'undefined') g.process = { env: {}, platform: 'android', version: 'v20.0.0' };
  if (typeof g.performance === 'undefined') g.performance = { now: function () { return Date.now(); } };
  if (typeof g.console === 'undefined') g.console = { log: function () {}, warn: function () {}, error: function () {}, info: function () {}, debug: function () {} };

  function utf8Encode(str) {
    var out = [];
    for (var i = 0; i < str.length; i++) {
      var c = str.charCodeAt(i);
      if (c < 0x80) {
        out.push(c);
      } else if (c < 0x800) {
        out.push(0xc0 | (c >> 6), 0x80 | (c & 0x3f));
      } else if (c >= 0xd800 && c <= 0xdbff && i + 1 < str.length) {
        var c2 = str.charCodeAt(i + 1);
        var cp = 0x10000 + ((c - 0xd800) << 10) + (c2 - 0xdc00);
        i++;
        out.push(0xf0 | (cp >> 18), 0x80 | ((cp >> 12) & 0x3f), 0x80 | ((cp >> 6) & 0x3f), 0x80 | (cp & 0x3f));
      } else {
        out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 0x3f), 0x80 | (c & 0x3f));
      }
    }
    return new Uint8Array(out);
  }

  function utf8Decode(bytes) {
    var out = '';
    var i = 0;
    while (i < bytes.length) {
      var b = bytes[i++];
      if (b < 0x80) {
        out += String.fromCharCode(b);
      } else if (b >= 0xc0 && b < 0xe0) {
        out += String.fromCharCode(((b & 0x1f) << 6) | (bytes[i++] & 0x3f));
      } else if (b >= 0xe0 && b < 0xf0) {
        out += String.fromCharCode(((b & 0x0f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f));
      } else {
        var cp = ((b & 0x07) << 18) | ((bytes[i++] & 0x3f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f);
        cp -= 0x10000;
        out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
      }
    }
    return out;
  }

  function hexEncode(bytes) {
    var s = '';
    for (var i = 0; i < bytes.length; i++) {
      var h = bytes[i].toString(16);
      s += h.length === 1 ? '0' + h : h;
    }
    return s;
  }

  function hexToBytes(str) {
    var clean = String(str).replace(/[^0-9a-fA-F]/g, '');
    var out = new Uint8Array(Math.floor(clean.length / 2));
    for (var i = 0; i < out.length; i++) {
      out[i] = parseInt(clean.substr(i * 2, 2), 16);
    }
    return out;
  }

  var B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

  function b64Encode(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i += 3) {
      var b0 = bytes[i];
      var b1 = i + 1 < bytes.length ? bytes[i + 1] : 0;
      var b2 = i + 2 < bytes.length ? bytes[i + 2] : 0;
      out += B64.charAt(b0 >> 2);
      out += B64.charAt(((b0 & 3) << 4) | (b1 >> 4));
      out += i + 1 < bytes.length ? B64.charAt(((b1 & 15) << 2) | (b2 >> 6)) : '=';
      out += i + 2 < bytes.length ? B64.charAt(b2 & 63) : '=';
    }
    return out;
  }

  function b64Decode(str) {
    var clean = String(str).replace(/[^A-Za-z0-9+/]/g, '');
    var out = [];
    for (var i = 0; i < clean.length; i += 4) {
      var c0 = B64.indexOf(clean.charAt(i));
      var c1 = B64.indexOf(clean.charAt(i + 1));
      var c2 = i + 2 < clean.length ? B64.indexOf(clean.charAt(i + 2)) : -1;
      var c3 = i + 3 < clean.length ? B64.indexOf(clean.charAt(i + 3)) : -1;
      if (c0 < 0 || c1 < 0) continue;
      out.push((c0 << 2) | (c1 >> 4));
      if (c2 >= 0) out.push(((c1 & 15) << 4) | (c2 >> 2));
      if (c3 >= 0) out.push(((c2 & 3) << 6) | c3);
    }
    return new Uint8Array(out);
  }

  function latin1FromBytes(bytes) {
    var s = '';
    for (var i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
    return s;
  }

  function bytesFromLatin1(str) {
    var out = new Uint8Array(str.length);
    for (var i = 0; i < str.length; i++) out[i] = str.charCodeAt(i) & 0xff;
    return out;
  }

  function toBytes(value) {
    if (value instanceof Uint8Array) return value;
    if (value instanceof ArrayBuffer) return new Uint8Array(value);
    if (ArrayBuffer.isView(value)) return new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
    if (Array.isArray(value)) return Uint8Array.from(value);
    if (value === null || typeof value === 'undefined') return new Uint8Array(0);
    return utf8Encode(String(value));
  }

  function bufToString(buf, format) {
    var bytes = toBytes(buf);
    var fmt = String(format || 'utf8').toLowerCase();
    if (fmt === 'hex') return hexEncode(bytes);
    if (fmt === 'base64') return b64Encode(bytes);
    if (fmt === 'binary' || fmt === 'latin1') return latin1FromBytes(bytes);
    return utf8Decode(bytes);
  }

  function makeBuffer(bytes) {
    var buf = bytes instanceof Uint8Array ? bytes : toBytes(bytes);
    buf.toString = function (format) { return bufToString(buf, format); };
    buf.slice = Uint8Array.prototype.slice.bind(buf);
    return buf;
  }

  function bufferFrom(value, encoding) {
    var enc = String(encoding || 'utf8').toLowerCase();
    if (typeof value === 'string' && enc === 'hex') return makeBuffer(hexToBytes(value));
    if (typeof value === 'string' && enc === 'base64') return makeBuffer(b64Decode(value));
    if (typeof value === 'string' && (enc === 'binary' || enc === 'latin1')) return makeBuffer(bytesFromLatin1(value));
    if (typeof value === 'string' || value === null || typeof value === 'undefined') return makeBuffer(utf8Encode(String(value)));
    return makeBuffer(new Uint8Array(toBytes(value)));
  }

  function md5Bytes(bytes) {
    var shifts = [7, 12, 17, 22, 5, 9, 14, 20, 4, 11, 16, 23, 6, 10, 15, 21];
    var K = new Int32Array(64);
    for (var i = 0; i < 64; i++) K[i] = Math.floor(Math.abs(Math.sin(i + 1)) * 4294967296) | 0;
    var len = bytes.length;
    var padded = ((len + 1 + 8 + 63) >> 6) << 6;
    var msg = new Uint8Array(padded);
    msg.set(bytes);
    msg[len] = 0x80;
    var bitLow = (len << 3) >>> 0;
    var bitHigh = Math.floor(len / 536870912);
    msg[padded - 8] = bitLow & 0xff;
    msg[padded - 7] = (bitLow >>> 8) & 0xff;
    msg[padded - 6] = (bitLow >>> 16) & 0xff;
    msg[padded - 5] = (bitLow >>> 24) & 0xff;
    msg[padded - 4] = bitHigh & 0xff;
    var a0 = 0x67452301, b0 = -0x10325477, c0 = -0x67452302, d0 = 0x10325476;
    var M = new Int32Array(16);
    for (var off = 0; off < padded; off += 64) {
      for (var j = 0; j < 16; j++) {
        M[j] = (msg[off + j * 4] | (msg[off + j * 4 + 1] << 8) | (msg[off + j * 4 + 2] << 16) | (msg[off + j * 4 + 3] << 24)) | 0;
      }
      var A = a0, B = b0, C = c0, D = d0;
      for (var r = 0; r < 64; r++) {
        var F, gidx;
        if (r < 16) { F = (B & C) | (~B & D); gidx = r; }
        else if (r < 32) { F = (D & B) | (~D & C); gidx = (5 * r + 1) % 16; }
        else if (r < 48) { F = B ^ C ^ D; gidx = (3 * r + 5) % 16; }
        else { F = C ^ (B | ~D); gidx = (7 * r) % 16; }
        var tmp = D;
        D = C;
        C = B;
        var x = (A + F + K[r] + M[gidx]) | 0;
        var sh = shifts[(r >> 4) * 4 + (r & 3)];
        B = (B + ((x << sh) | (x >>> (32 - sh)))) | 0;
        A = tmp;
      }
      a0 = (a0 + A) | 0;
      b0 = (b0 + B) | 0;
      c0 = (c0 + C) | 0;
      d0 = (d0 + D) | 0;
    }
    var out = new Uint8Array(16);
    var words = [a0, b0, c0, d0];
    for (var w = 0; w < 4; w++) {
      var v = words[w];
      out[w * 4] = v & 0xff;
      out[w * 4 + 1] = (v >>> 8) & 0xff;
      out[w * 4 + 2] = (v >>> 16) & 0xff;
      out[w * 4 + 3] = (v >>> 24) & 0xff;
    }
    return out;
  }

  function md5(value) {
    return hexEncode(md5Bytes(toBytes(value)));
  }

  function randomBytes(size) {
    var n = Number(size) || 0;
    var out = new Uint8Array(n);
    if (g.crypto && typeof g.crypto.getRandomValues === 'function') {
      g.crypto.getRandomValues(out);
    } else {
      for (var i = 0; i < n; i++) out[i] = Math.floor(Math.random() * 256);
    }
    return makeBuffer(out);
  }

  // ---- AES：只实现洛雪源用到的 CBC/ECB 加密 ----
  var SBOX = null;
  function aesTables() {
    if (SBOX) return;
    SBOX = new Uint8Array(256);
    var p = 1, q = 1;
    do {
      p = p ^ ((p << 1) & 0xff) ^ (p & 0x80 ? 0x1b : 0);
      q ^= q << 1;
      q ^= q << 2;
      q ^= q << 4;
      q &= 0xff;
      if (q & 0x80) q ^= 0x09;
      var x = q ^ ((q << 1) | (q >> 7)) ^ ((q << 2) | (q >> 6)) ^ ((q << 3) | (q >> 5)) ^ ((q << 4) | (q >> 4));
      SBOX[p] = (x ^ 0x63) & 0xff;
    } while (p !== 1);
    SBOX[0] = 0x63;
  }

  function xtime(a) { return ((a << 1) ^ (a & 0x80 ? 0x1b : 0)) & 0xff; }

  function aesKeySchedule(key) {
    aesTables();
    var nk = key.length >> 2;
    var nr = nk + 6;
    var w = new Uint8Array((nr + 1) * 16);
    w.set(key);
    var rcon = 1;
    for (var i = nk; i < (nr + 1) * 4; i++) {
      var t0 = w[(i - 1) * 4], t1 = w[(i - 1) * 4 + 1], t2 = w[(i - 1) * 4 + 2], t3 = w[(i - 1) * 4 + 3];
      if (i % nk === 0) {
        var tmp = t0;
        t0 = SBOX[t1] ^ rcon;
        t1 = SBOX[t2];
        t2 = SBOX[t3];
        t3 = SBOX[tmp];
        rcon = xtime(rcon);
      } else if (nk > 6 && i % nk === 4) {
        t0 = SBOX[t0]; t1 = SBOX[t1]; t2 = SBOX[t2]; t3 = SBOX[t3];
      }
      w[i * 4] = w[(i - nk) * 4] ^ t0;
      w[i * 4 + 1] = w[(i - nk) * 4 + 1] ^ t1;
      w[i * 4 + 2] = w[(i - nk) * 4 + 2] ^ t2;
      w[i * 4 + 3] = w[(i - nk) * 4 + 3] ^ t3;
    }
    return { rk: w, rounds: nr };
  }

  function aesEncryptBlock(block, ks) {
    var rk = ks.rk, nr = ks.rounds;
    var s = new Uint8Array(16);
    var i;
    for (i = 0; i < 16; i++) s[i] = block[i] ^ rk[i];
    for (var r = 1; r <= nr; r++) {
      for (i = 0; i < 16; i++) s[i] = SBOX[s[i]];
      // ShiftRows（列主序：下标 = 列*4 + 行）
      var q1 = s[1], q5 = s[5], q9 = s[9], q13 = s[13];
      s[1] = q5; s[5] = q9; s[9] = q13; s[13] = q1;
      var q2 = s[2], q6 = s[6], q10 = s[10], q14 = s[14];
      s[2] = q10; s[6] = q14; s[10] = q2; s[14] = q6;
      var q3 = s[3], q7 = s[7], q11 = s[11], q15 = s[15];
      s[3] = q15; s[7] = q3; s[11] = q7; s[15] = q11;
      if (r < nr) {
        for (var c = 0; c < 4; c++) {
          var a0 = s[c * 4], a1 = s[c * 4 + 1], a2 = s[c * 4 + 2], a3 = s[c * 4 + 3];
          var x = a0 ^ a1 ^ a2 ^ a3;
          s[c * 4] = a0 ^ x ^ xtime(a0 ^ a1);
          s[c * 4 + 1] = a1 ^ x ^ xtime(a1 ^ a2);
          s[c * 4 + 2] = a2 ^ x ^ xtime(a2 ^ a3);
          s[c * 4 + 3] = a3 ^ x ^ xtime(a3 ^ a0);
        }
      }
      for (i = 0; i < 16; i++) s[i] ^= rk[r * 16 + i];
    }
    return s;
  }

  function aesEncrypt(data, mode, key, iv) {
    var bytes = toBytes(data);
    var keyBytes = toBytes(key);
    if ([16, 24, 32].indexOf(keyBytes.length) < 0) throw new Error('aes key length unsupported: ' + keyBytes.length);
    var ks = aesKeySchedule(keyBytes);
    var useEcb = /ecb/i.test(String(mode || ''));
    var ivBytes = useEcb ? new Uint8Array(16) : toBytes(iv);
    if (!useEcb && ivBytes.length < 16) throw new Error('aes iv length invalid');
    var pad = 16 - (bytes.length % 16);
    var padded = new Uint8Array(bytes.length + pad);
    padded.set(bytes);
    for (var i = bytes.length; i < padded.length; i++) padded[i] = pad;
    var out = new Uint8Array(padded.length);
    var prev = ivBytes.slice(0, 16);
    for (var off = 0; off < padded.length; off += 16) {
      var block = padded.slice(off, off + 16);
      if (!useEcb) for (var k = 0; k < 16; k++) block[k] ^= prev[k];
      var enc = aesEncryptBlock(block, ks);
      out.set(enc, off);
      if (!useEcb) prev = enc;
    }
    return makeBuffer(out);
  }

  // ---- RSA：无填充公钥加密，用于网易等接口的 encSecKey ----
  function dsRead(bytes, offset) {
    var tag = bytes[offset];
    var len = bytes[offset + 1];
    var header = 2;
    if (len & 0x80) {
      var count = len & 0x7f;
      len = 0;
      for (var i = 0; i < count; i++) len = len * 256 + bytes[offset + 2 + i];
      header = 2 + count;
    }
    return { tag: tag, start: offset + header, end: offset + header + len };
  }

  function bytesToBigInt(bytes) {
    var hex = '';
    for (var i = 0; i < bytes.length; i++) {
      var h = bytes[i].toString(16);
      hex += h.length === 1 ? '0' + h : h;
    }
    return BigInt('0x' + (hex || '0'));
  }

  function bigIntToBytes(value, length) {
    var hex = value.toString(16);
    if (hex.length % 2 === 1) hex = '0' + hex;
    var out = new Uint8Array(length);
    var bytes = hexToBytes(hex);
    var start = length - bytes.length;
    for (var i = 0; i < bytes.length && start + i < length; i++) {
      if (start + i >= 0) out[start + i] = bytes[i];
    }
    return out;
  }

  function modPow(base, exp, mod) {
    var result = BigInt(1);
    var b = base % mod;
    var e = exp;
    var m = mod;
    while (e > BigInt(0)) {
      if (e & BigInt(1)) result = (result * b) % m;
      b = (b * b) % m;
      e = e >> BigInt(1);
    }
    return result;
  }

  function parseRsaPublicKey(der) {
    var seq = dsRead(der, 0);
    var first = dsRead(der, seq.start);
    if (first.tag === 0x30) {
      var bit = dsRead(der, first.end);
      if (bit.tag !== 0x03) throw new Error('rsa key: bit string not found');
      var inner = dsRead(der, bit.start + 1);
      return readTwoInts(der, inner);
    }
    return readTwoInts(der, seq);
  }

  function readTwoInts(der, seq) {
    var n = dsRead(der, seq.start);
    var e = dsRead(der, n.end);
    return { n: der.slice(n.start, n.end), e: der.slice(e.start, e.end) };
  }

  function rsaEncrypt(buffer, key) {
    var bytes = toBytes(buffer);
    var pem = typeof key === 'string' ? key : utf8Decode(toBytes(key));
    var match = /-----BEGIN [^-]+-----([\s\S]*?)-----END [^-]+-----/.exec(pem);
    var der = match ? b64Decode(match[1].replace(/\s+/g, '')) : toBytes(key);
    var parsed = parseRsaPublicKey(der);
    var modulus = bytesToBigInt(parsed.n);
    var exponent = bytesToBigInt(parsed.e);
    // DER 整数可能带前导 0 字节，按模长实际位宽取块大小
    var size = Math.ceil(modulus.toString(2).length / 8);
    var padded = new Uint8Array(size);
    if (bytes.length > size) throw new Error('rsa input too long');
    padded.set(bytes, size - bytes.length);
    var result = modPow(bytesToBigInt(padded), exponent, modulus);
    return makeBuffer(bigIntToBytes(result, size));
  }

  // ---- 标准宿主 API 补齐 ----
  if (typeof g.TextEncoder === 'undefined') {
    g.TextEncoder = function () {};
    g.TextEncoder.prototype.encode = function (text) { return utf8Encode(String(text == null ? '' : text)); };
    g.TextEncoder.prototype.encodeInto = function (text, dest) {
      var bytes = utf8Encode(String(text == null ? '' : text));
      var n = Math.min(bytes.length, dest.length);
      dest.set(bytes.subarray(0, n));
      return { read: n, written: n };
    };
  }
  if (typeof g.TextDecoder === 'undefined') {
    g.TextDecoder = function () {};
    g.TextDecoder.prototype.decode = function (input) {
      if (input === null || typeof input === 'undefined') return '';
      return utf8Decode(toBytes(input));
    };
  }
  if (typeof g.atob === 'undefined') {
    g.atob = function (text) { return latin1FromBytes(b64Decode(String(text))); };
  }
  if (typeof g.btoa === 'undefined') {
    g.btoa = function (text) { return b64Encode(bytesFromLatin1(String(text))); };
  }
  if (typeof g.structuredClone === 'undefined') {
    g.structuredClone = function (value) {
      if (value === null || typeof value !== 'object') return value;
      if (value instanceof Uint8Array) return makeBuffer(new Uint8Array(value));
      if (value instanceof ArrayBuffer) return value.slice(0);
      try { return JSON.parse(JSON.stringify(value)); } catch (e) { return value; }
    };
  }
  if (typeof g.queueMicrotask === 'undefined') {
    g.queueMicrotask = function (fn) { Promise.resolve().then(fn); };
  }
  if (!g.crypto) g.crypto = {};
  if (typeof g.crypto.getRandomValues !== 'function') {
    g.crypto.getRandomValues = function (array) {
      var bytes = new Uint8Array(array.buffer, array.byteOffset, array.byteLength);
      for (var i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256);
      return array;
    };
  }
  if (typeof g.Buffer === 'undefined') {
    g.Buffer = {
      from: function (value, encoding) { return bufferFrom(value, encoding); },
      alloc: function (size, fill) {
        var out = makeBuffer(new Uint8Array(Number(size) || 0));
        if (typeof fill === 'number') out.fill(fill & 0xff);
        return out;
      },
      concat: function (list) {
        var total = 0, i;
        for (i = 0; i < list.length; i++) total += list[i].length;
        var out = makeBuffer(new Uint8Array(total));
        var offset = 0;
        for (i = 0; i < list.length; i++) { out.set(list[i], offset); offset += list[i].length; }
        return out;
      },
      isBuffer: function (value) { return value instanceof Uint8Array; },
      byteLength: function (value, encoding) { return bufferFrom(value, encoding).length; },
    };
  }

  function decodeComponent(text) {
    try { return decodeURIComponent(text); } catch (e) { return text; }
  }

  function URLSearchParamsShim(query, owner) {
    this._list = [];
    this._owner = owner || null;
    if (typeof query === 'string') {
      var body = query.replace(/^\?/, '');
      if (body) {
        body.split('&').forEach(function (pair) {
          if (!pair) return;
          var idx = pair.indexOf('=');
          var key = idx >= 0 ? pair.slice(0, idx) : pair;
          var value = idx >= 0 ? pair.slice(idx + 1) : '';
          this._list.push([decodeComponent(key.replace(/\+/g, ' ')), decodeComponent(value.replace(/\+/g, ' '))]);
        }, this);
      }
    } else if (query && typeof query.forEach === 'function') {
      query.forEach(function (value, key) { this._list.push([String(key), String(value)]); }, this);
    } else if (query && typeof query === 'object') {
      Object.keys(query).forEach(function (key) { this._list.push([key, String(query[key])]); }, this);
    }
  }

  URLSearchParamsShim.prototype._changed = function () {
    if (this._owner) this._owner.search = this.toString() ? '?' + this.toString() : '';
  };
  URLSearchParamsShim.prototype.get = function (name) {
    for (var i = 0; i < this._list.length; i++) if (this._list[i][0] === name) return this._list[i][1];
    return null;
  };
  URLSearchParamsShim.prototype.getAll = function (name) {
    var out = [];
    for (var i = 0; i < this._list.length; i++) if (this._list[i][0] === name) out.push(this._list[i][1]);
    return out;
  };
  URLSearchParamsShim.prototype.has = function (name) { return this.get(name) !== null; };
  URLSearchParamsShim.prototype.append = function (name, value) { this._list.push([String(name), String(value)]); this._changed(); };
  URLSearchParamsShim.prototype.set = function (name, value) {
    var replaced = false;
    var next = [];
    for (var i = 0; i < this._list.length; i++) {
      if (this._list[i][0] === name) {
        if (!replaced) { next.push([String(name), String(value)]); replaced = true; }
      } else {
        next.push(this._list[i]);
      }
    }
    if (!replaced) next.push([String(name), String(value)]);
    this._list = next;
    this._changed();
  };
  URLSearchParamsShim.prototype.delete = function (name) {
    this._list = this._list.filter(function (pair) { return pair[0] !== name; });
    this._changed();
  };
  URLSearchParamsShim.prototype.forEach = function (fn, thisArg) {
    for (var i = 0; i < this._list.length; i++) fn.call(thisArg, this._list[i][1], this._list[i][0], this);
  };
  URLSearchParamsShim.prototype.keys = function () { return this._list.map(function (pair) { return pair[0]; }); };
  URLSearchParamsShim.prototype.values = function () { return this._list.map(function (pair) { return pair[1]; }); };
  URLSearchParamsShim.prototype.entries = function () { return this._list.map(function (pair) { return pair.slice(); }); };
  URLSearchParamsShim.prototype[Symbol.iterator] = function () { return this._list[Symbol.iterator](); };
  URLSearchParamsShim.prototype.toString = function () {
    return this._list.map(function (pair) {
      return encodeURIComponent(pair[0]) + '=' + encodeURIComponent(pair[1]);
    }).join('&');
  };

  if (typeof g.URLSearchParams === 'undefined') g.URLSearchParams = URLSearchParamsShim;

  function splitUrlString(input, base) {
    var text = String(input == null ? '' : input).trim();
    if (base !== undefined && base !== null && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(text)) {
      var b = splitUrlString(String(base));
      if (text.indexOf('//') === 0) {
        text = b.protocol + text;
      } else if (text.charAt(0) === '/') {
        text = b.protocol + '//' + b.authority + text;
      } else if (text.charAt(0) === '?') {
        text = b.protocol + '//' + b.authority + b.path + text;
      } else if (text.charAt(0) === '#') {
        text = b.protocol + '//' + b.authority + b.path + b.search + text;
      } else {
        var dir = b.path.slice(0, b.path.lastIndexOf('/') + 1);
        text = b.protocol + '//' + b.authority + dir + text;
      }
    }
    var match = /^([a-zA-Z][a-zA-Z0-9+.-]*:)?\/\/([^\/?#]*)([^?#]*)(\?[^#]*)?(#.*)?$/.exec(text);
    if (!match) throw new TypeError('Invalid URL: ' + text);
    var protocol = (match[1] || 'https:').toLowerCase();
    if (protocol === 'http:' || protocol === 'https:') protocol = protocol;
    var authority = match[2] || '';
    var at = authority.lastIndexOf('@');
    var userinfo = at >= 0 ? authority.slice(0, at) : '';
    var hostport = at >= 0 ? authority.slice(at + 1) : authority;
    var hostname = hostport, port = '';
    if (hostname.charAt(0) !== '[') {
      var colon = hostport.lastIndexOf(':');
      if (colon > 0) {
        hostname = hostport.slice(0, colon);
        port = hostport.slice(colon + 1);
      }
    }
    hostname = hostname.toLowerCase();
    var defaultPort = (protocol === 'http:' && port === '80') || (protocol === 'https:' && port === '443');
    if (defaultPort) port = '';
    return {
      protocol: protocol,
      authority: authority,
      hostname: hostname,
      port: port,
      userinfo: userinfo,
      path: match[3] || '/',
      search: match[4] || '',
      hash: match[5] || '',
    };
  }

  function URLShim(input, base) {
    if (!(this instanceof URLShim)) throw new TypeError('URL requires new');
    var parts = splitUrlString(input, base);
    this.protocol = parts.protocol;
    this.username = parts.userinfo ? decodeComponent(parts.userinfo.split(':')[0] || '') : '';
    this.password = parts.userinfo && parts.userinfo.indexOf(':') >= 0 ? decodeComponent(parts.userinfo.split(':').slice(1).join(':')) : '';
    this.hostname = parts.hostname;
    this.port = parts.port;
    this.pathname = parts.path;
    this.search = parts.search;
    this.hash = parts.hash;
    this.searchParams = new URLSearchParamsShim(this.search, this);
  }
  Object.defineProperty(URLShim.prototype, 'host', {
    get: function () { return this.port ? this.hostname + ':' + this.port : this.hostname; },
    set: function (value) {
      var parts = splitUrlString(this.protocol + '//' + value);
      this.hostname = parts.hostname;
      this.port = parts.port;
    },
  });
  Object.defineProperty(URLShim.prototype, 'origin', {
    get: function () { return this.protocol + '//' + this.host; },
  });
  Object.defineProperty(URLShim.prototype, 'href', {
    get: function () { return this.toString(); },
    set: function (value) { var parts = splitUrlString(value); this._assign(parts); },
  });
  URLShim.prototype._assign = function (parts) {
    this.protocol = parts.protocol;
    this.hostname = parts.hostname;
    this.port = parts.port;
    this.pathname = parts.path;
    this.search = parts.search;
    this.hash = parts.hash;
    this.searchParams = new URLSearchParamsShim(this.search, this);
  };
  URLShim.prototype.toString = function () {
    var auth = '';
    if (this.username || this.password) {
      auth = encodeURIComponent(this.username) + (this.password ? ':' + encodeURIComponent(this.password) : '') + '@';
    }
    return this.protocol + '//' + auth + this.host + (this.pathname || '/') + this.search + this.hash;
  };
  URLShim.prototype.toJSON = URLShim.prototype.toString;
  if (typeof g.URL === 'undefined') g.URL = URLShim;

  function AbortSignalShim() {
    this.aborted = false;
    this.reason = undefined;
    this.onabort = null;
    this._listeners = [];
  }
  AbortSignalShim.prototype.addEventListener = function (type, listener) {
    if (type === 'abort' && typeof listener === 'function') this._listeners.push(listener);
  };
  AbortSignalShim.prototype.removeEventListener = function (type, listener) {
    if (type !== 'abort') return;
    this._listeners = this._listeners.filter(function (item) { return item !== listener; });
  };
  AbortSignalShim.prototype.throwIfAborted = function () { if (this.aborted) throw this.reason || new Error('Aborted'); };
  AbortSignalShim.timeout = function (ms) {
    var signal = new AbortSignalShim();
    setTimeout(function () {
      if (signal.aborted) return;
      signal.aborted = true;
      signal.reason = new Error('TimeoutError');
      var event = { type: 'abort', target: signal };
      try { if (typeof signal.onabort === 'function') signal.onabort(event); } catch (e) {}
      signal._listeners.slice().forEach(function (fn) { try { fn(event); } catch (e) {} });
    }, ms);
    return signal;
  };
  if (typeof g.AbortController === 'undefined') {
    g.AbortController = function () {
      this.signal = new AbortSignalShim();
    };
    g.AbortController.prototype.abort = function (reason) {
      var signal = this.signal;
      if (signal.aborted) return;
      signal.aborted = true;
      signal.reason = reason;
      var event = { type: 'abort', target: signal };
      try { if (typeof signal.onabort === 'function') signal.onabort(event); } catch (e) {}
      signal._listeners.slice().forEach(function (fn) { try { fn(event); } catch (e) {} });
    };
  }
  if (typeof g.AbortSignal === 'undefined') g.AbortSignal = AbortSignalShim;

  // ---- 定时器：JS 侧仅登记，宿主通过 __lxStep 拿到 wait 后延时并调用 __lxFireTimers ----
  var timers = {};
  var timerSeq = 0;
  function makeTimerHandle(id) {
    var handle = {
      id: id,
      ref: function () { return handle; },
      unref: function () { return handle; },
      hasRef: function () { return true; },
      refresh: function () { return handle; },
      [Symbol.toPrimitive]: function () { return id; },
      toString: function () { return String(id); },
    };
    return handle;
  }
  function timerIdOf(handle) {
    if (handle && typeof handle === 'object') return handle.id;
    return handle;
  }
  function setTimeoutShim(fn, ms) {
    var args = Array.prototype.slice.call(arguments, 2);
    var id = ++timerSeq;
    timers[id] = { fn: fn, args: args, due: Date.now() + (Number(ms) || 0), every: 0 };
    flush();
    return makeTimerHandle(id);
  }
  function clearTimeoutShim(handle) { delete timers[timerIdOf(handle)]; }
  function setIntervalShim(fn, ms) {
    var args = Array.prototype.slice.call(arguments, 2);
    var id = ++timerSeq;
    var every = Math.max(1, Number(ms) || 1);
    timers[id] = { fn: fn, args: args, due: Date.now() + every, every: every };
    flush();
    return makeTimerHandle(id);
  }
  function clearIntervalShim(handle) { delete timers[timerIdOf(handle)]; }
  function nextTimerDelay() {
    var now = Date.now();
    var min = null;
    var keys = Object.keys(timers);
    for (var i = 0; i < keys.length; i++) {
      var t = timers[keys[i]];
      if (!t) continue;
      var delta = t.due - now;
      if (delta < 0) delta = 0;
      if (min === null || delta < min) min = delta;
    }
    return min;
  }
  g.setTimeout = setTimeoutShim;
  g.clearTimeout = clearTimeoutShim;
  g.setInterval = setIntervalShim;
  g.clearInterval = clearIntervalShim;
  g.__lxFireTimers = function () {
    var now = Date.now();
    var fired = 0;
    var keys = Object.keys(timers);
    for (var i = 0; i < keys.length; i++) {
      var t = timers[keys[i]];
      if (!t || t.due > now) continue;
      if (t.every > 0) {
        t.due = now + t.every;
      } else {
        delete timers[keys[i]];
      }
      fired++;
      try { t.fn.apply(null, t.args); } catch (e) {}
    }
    return String(fired);
  };

  var utils = {
    buffer: {
      from: function (value, encoding) { return bufferFrom(value, encoding); },
      bufToString: function (buf, format) { return bufToString(buf, format); },
    },
    crypto: {
      md5: md5,
      randomBytes: randomBytes,
      aesEncrypt: aesEncrypt,
      rsaEncrypt: rsaEncrypt,
    },
    zlib: {
      inflate: function () { return Promise.reject(new Error('zlib.inflate 未实现')); },
      deflate: function () { return Promise.reject(new Error('zlib.deflate 未实现')); },
    },
  };

  var state = {
    handler: null,
    inited: null,
    alert: null,
    phase: 'idle',
    seq: 0,
    pending: {},
    queue: [],
    stepResolve: null,
    result: null,
  };

  function reply(payload) {
    var resolve = state.stepResolve;
    state.stepResolve = null;
    if (resolve) resolve(JSON.stringify(payload));
  }

  function flush() {
    if (!state.stepResolve) return;
    if (state.queue.length > 0) {
      var item = state.queue.shift();
      reply({ type: 'request', id: item.id, url: item.url, options: item.options });
      return;
    }
    if (state.phase === 'init' && state.inited !== null) {
      reply({ type: 'inited', sources: (state.inited && state.inited.sources) || {} });
      return;
    }
    if (state.result !== null) {
      var out = state.result;
      state.result = null;
      reply(out);
      return;
    }
    var delay = nextTimerDelay();
    if (delay !== null) reply({ type: 'wait', ms: delay });
  }

  function step() {
    return new Promise(function (resolve) {
      state.stepResolve = resolve;
      flush();
    });
  }

  function request(url, options, callback) {
    var id = ++state.seq;
    var opts = {};
    if (options) {
      try { opts = JSON.parse(JSON.stringify(options)); } catch (e) { opts = {}; }
    }
    state.pending[id] = callback;
    state.queue.push({ id: id, url: String(url), options: opts });
    flush();
    return function cancel() {
      var cb = state.pending[id];
      delete state.pending[id];
      if (typeof cb === 'function') cb(new Error('请求已取消'), null, null);
    };
  }

  var EVENT_NAMES = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' };

  function send(eventName, data) {
    if (eventName === EVENT_NAMES.inited) {
      state.inited = data || {};
      flush();
      return Promise.resolve();
    }
    if (eventName === EVENT_NAMES.updateAlert) {
      state.alert = data || {};
      return Promise.resolve();
    }
    return Promise.reject(new Error('The event is not supported: ' + eventName));
  }

  function on(eventName, handler) {
    if (eventName === EVENT_NAMES.request) {
      state.handler = handler;
      return Promise.resolve();
    }
    return Promise.reject(new Error('The event is not supported: ' + eventName));
  }

  g.lx = {
    EVENT_NAMES: EVENT_NAMES,
    version: '2.0.0',
    env: 'mobile',
    currentScriptInfo: __LX_META__,
    request: request,
    send: send,
    on: on,
    utils: utils,
  };

  g.__lxLoadError = '';
  g.__lxRunScript = function (source) {
    try {
      (0, eval)(source);
    } catch (e) {
      g.__lxLoadError = String((e && e.stack) || e);
    }
    return 'lx-loaded';
  };

  g.__lxTakeLoadError = function () {
    var error = g.__lxLoadError || '';
    g.__lxLoadError = '';
    return String(error);
  };

  g.__lxBegin = function () {
    state.phase = 'init';
    state.result = null;
    state.stepResolve = null;
    return step();
  };

  g.__lxStep = function () {
    return step();
  };

  g.__lxResume = function (id, errorMessage, responseJson) {
    var cb = state.pending[id];
    delete state.pending[id];
    if (typeof cb !== 'function') return '0';
    try {
      if (errorMessage) {
        cb(new Error(String(errorMessage)), null, null);
      } else {
        var resp = JSON.parse(responseJson || '{}');
        cb(null, resp, resp.body);
      }
    } catch (e) {
      if (state.phase === 'resolve' && state.result === null) {
        state.result = { type: 'error', error: String((e && e.message) || e) };
      }
      flush();
    }
    return '1';
  };

  g.__lxResolve = function (source, quality, musicInfoJson) {
    state.phase = 'resolve';
    state.result = null;
    state.queue = [];
    state.pending = {};
    state.stepResolve = null;
    if (typeof state.handler !== 'function') {
      state.result = { type: 'error', error: 'no-request-handler' };
      return Promise.resolve(JSON.stringify(state.result));
    }
    var musicInfo = {};
    try { musicInfo = JSON.parse(musicInfoJson || '{}'); } catch (e) {}
    Promise.resolve()
      .then(function () {
        return state.handler({ source: source, action: 'musicUrl', info: { type: quality, musicInfo: musicInfo } });
      })
      .then(function (url) {
        state.result = { type: 'url', url: String(url == null ? '' : url) };
        flush();
      }, function (err) {
        state.result = { type: 'error', error: String((err && err.message) || err) };
        flush();
      });
    return step();
  };

  g.__lxTakeAlert = function () {
    return JSON.stringify(state.alert || {});
  };
})();
"""
}
