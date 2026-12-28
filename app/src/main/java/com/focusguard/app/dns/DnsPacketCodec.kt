package com.focusguard.app.dns

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.security.SecureRandom

/**
 * Pure Kotlin IPv4 / IPv6 + UDP/53 + DNS query parser and response builder.
 * Handles dual-stack devices (including IPv6-first carriers) with strict bounds checks.
 */
object DnsPacketCodec {

    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_HTTPS = 65
    private const val CLASS_IN = 1
    private const val PROTO_UDP = 17

    data class ParsedDnsPacket(
        val isIpv6: Boolean,
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val dnsPayload: ByteArray,
        val domain: String,
        val qType: Int,
        val qClass: Int,
        val questionEndOffset: Int
    )

    fun parseUdpDnsQuery(packet: ByteArray, length: Int): ParsedDnsPacket? {
        if (length < 28 || length > packet.size) return null
        val version = (packet[0].toInt() ushr 4) and 0x0F

        val isIpv6: Boolean
        val ipHeaderLen: Int
        val totalLen: Int
        val srcIp: ByteArray
        val dstIp: ByteArray

        when (version) {
            4 -> {
                isIpv6 = false
                ipHeaderLen = (packet[0].toInt() and 0x0F) * 4
                if (ipHeaderLen < 20 || ipHeaderLen + 8 > length) return null
                totalLen = u16(packet, 2)
                if (totalLen < ipHeaderLen + 8 || totalLen > length) return null
                // Skip fragmented IPv4 packets (non-zero offset)
                val fragOffset = u16(packet, 6) and 0x1FFF
                if (fragOffset != 0) return null
                val proto = packet[9].toInt() and 0xFF
                if (proto != PROTO_UDP) return null
                srcIp = packet.copyOfRange(12, 16)
                dstIp = packet.copyOfRange(16, 20)
            }
            6 -> {
                isIpv6 = true
                ipHeaderLen = 40
                if (length < 48) return null
                val payloadLen = u16(packet, 4)
                val nextHeader = packet[6].toInt() and 0xFF
                if (nextHeader != PROTO_UDP) return null
                totalLen = 40 + payloadLen
                if (payloadLen < 8 || totalLen > length) return null
                srcIp = packet.copyOfRange(8, 24)
                dstIp = packet.copyOfRange(24, 40)
            }
            else -> return null
        }

        val srcPort = u16(packet, ipHeaderLen)
        val dstPort = u16(packet, ipHeaderLen + 2)
        val udpLen = u16(packet, ipHeaderLen + 4)
        if (dstPort != 53 || udpLen < 20 || ipHeaderLen + udpLen > totalLen) return null

        val dnsStart = ipHeaderLen + 8
        val dnsLen = udpLen - 8
        val dns = packet.copyOfRange(dnsStart, dnsStart + dnsLen)

        // Ensure it's a DNS query (QR == 0) with at least 1 question
        val flags = u16(dns, 2)
        if ((flags and 0x8000) != 0) return null
        val qdCount = u16(dns, 4)
        if (qdCount < 1) return null

        val qnameResult = parseDomainName(dns, 12) ?: return null
        val endAfterName = qnameResult.second
        if (endAfterName + 4 > dns.size) return null

        val qType = u16(dns, endAfterName)
        val qClass = u16(dns, endAfterName + 2)
        val domain = qnameResult.first.trimEnd('.').lowercase()
        if (domain.isEmpty()) return null

        return ParsedDnsPacket(
            isIpv6 = isIpv6,
            srcIp = srcIp,
            dstIp = dstIp,
            srcPort = srcPort,
            dstPort = dstPort,
            dnsPayload = dns,
            domain = domain,
            qType = qType,
            qClass = qClass,
            questionEndOffset = endAfterName + 4
        )
    }

    /**
     * Parses a DNS QNAME with RFC 1035 bounds checks and pointer loop protection.
     * Returns (domainName, offsetImmediatelyAfterRootLabelInOriginalStream).
     */
    private fun parseDomainName(dns: ByteArray, startOffset: Int): Pair<String, Int>? {
        val sb = StringBuilder(64)
        var offset = startOffset
        var returnOffset = -1
        var jumps = 0
        val maxJumps = 16

        while (true) {
            if (offset < 0 || offset >= dns.size) return null
            val len = dns[offset].toInt() and 0xFF
            if (len == 0) {
                if (returnOffset == -1) returnOffset = offset + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= dns.size) return null
                if (++jumps > maxJumps) return null
                val ptr = ((len and 0x3F) shl 8) or (dns[offset + 1].toInt() and 0xFF)
                if (ptr >= dns.size) return null
                if (returnOffset == -1) returnOffset = offset + 2
                offset = ptr
                continue
            }
            if (len > 63 || offset + 1 + len > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until len) {
                val c = dns[offset + 1 + i].toInt() and 0xFF
                sb.append(c.toChar())
            }
            if (sb.length > 255) return null
            offset += 1 + len
        }
        return sb.toString() to returnOffset
    }

    /**
     * Crafts a sinkhole DNS payload:
     * - A -> 0.0.0.0 (TTL 60)
     * - AAAA -> :: (TTL 60)
     * - Other types (HTTPS/SVCB/TXT/etc.) -> NXDOMAIN
     */
    fun buildSinkholeDnsPayload(query: ParsedDnsPacket): ByteArray {
        val dns = query.dnsPayload
        val qEnd = query.questionEndOffset.coerceAtMost(dns.size)
        val out = ByteArrayOutputStream(qEnd + 32)

        val rdBit = dns[2].toInt() and 0x01
        val answerZero = query.qClass == CLASS_IN && (query.qType == TYPE_A || query.qType == TYPE_AAAA)

        // TX ID
        out.write(dns[0].toInt() and 0xFF)
        out.write(dns[1].toInt() and 0xFF)
        // Flags: QR=1, RD mirrored, RA=1, RCODE=0 (for A/AAAA) or 3 (NXDOMAIN)
        out.write(0x80 or rdBit)
        out.write(if (answerZero) 0x80 else 0x83)
        // QDCOUNT = 1
        writeU16(out, 1)
        // ANCOUNT = 1 or 0
        writeU16(out, if (answerZero) 1 else 0)
        // NSCOUNT = 0, ARCOUNT = 0
        writeU16(out, 0)
        writeU16(out, 0)
        // Echo Question
        out.write(dns, 12, qEnd - 12)

        if (answerZero) {
            // Pointer to QNAME at offset 12 (0xC00C)
            writeU16(out, 0xC00C)
            writeU16(out, query.qType)
            writeU16(out, CLASS_IN)
            writeU32(out, 60) // TTL 60s
            if (query.qType == TYPE_A) {
                writeU16(out, 4)
                out.write(byteArrayOf(0, 0, 0, 0))
            } else {
                writeU16(out, 16)
                out.write(ByteArray(16))
            }
        }
        return out.toByteArray()
    }

    /**
     * Rewrites a search engine domain query to the SafeSearch VIP IPv4 address.
     * Returns empty NOERROR for AAAA and HTTPS/SVCB so browsers don't bypass SafeSearch via IPv6/ECH.
     */
    fun buildSafeSearchDnsPayload(query: ParsedDnsPacket, ipv4: ByteArray): ByteArray {
        require(ipv4.size == 4)
        val dns = query.dnsPayload
        val qEnd = query.questionEndOffset.coerceAtMost(dns.size)
        val out = ByteArrayOutputStream(qEnd + 24)

        val rdBit = dns[2].toInt() and 0x01
        val emitA = query.qClass == CLASS_IN && query.qType == TYPE_A

        out.write(dns[0].toInt() and 0xFF)
        out.write(dns[1].toInt() and 0xFF)
        out.write(0x80 or rdBit)
        out.write(0x80) // NOERROR
        writeU16(out, 1)
        writeU16(out, if (emitA) 1 else 0)
        writeU16(out, 0)
        writeU16(out, 0)
        out.write(dns, 12, qEnd - 12)

        if (emitA) {
            writeU16(out, 0xC00C)
            writeU16(out, TYPE_A)
            writeU16(out, CLASS_IN)
            writeU32(out, 300) // TTL 5 min
            writeU16(out, 4)
            out.write(ipv4)
        }
        return out.toByteArray()
    }

    /**
     * Wraps a DNS response payload back into an IPv4 or IPv6 UDP packet addressed to the requester.
     */
    fun wrapUdpResponse(query: ParsedDnsPacket, responseDns: ByteArray): ByteArray {
        val udpLen = 8 + responseDns.size
        // Swap src/dst IP and src/dst port for the response packet
        val respSrcIp = query.dstIp
        val respDstIp = query.srcIp
        val respSrcPort = query.dstPort
        val respDstPort = query.srcPort

        return if (!query.isIpv6) {
            val totalLen = 20 + udpLen
            val pkt = ByteArray(totalLen)
            pkt[0] = 0x45.toByte() // IPv4, IHL=5
            pkt[1] = 0x00
            putU16(pkt, 2, totalLen)
            putU16(pkt, 4, (responseDns[0].toInt() and 0xFF shl 8) or (responseDns[1].toInt() and 0xFF))
            putU16(pkt, 6, 0x4000) // Don't Fragment
            pkt[8] = 64 // TTL
            pkt[9] = PROTO_UDP.toByte()
            pkt[10] = 0
            pkt[11] = 0
            System.arraycopy(respSrcIp, 0, pkt, 12, 4)
            System.arraycopy(respDstIp, 0, pkt, 16, 4)
            val ipChecksum = onesComplementChecksum(pkt, 0, 20)
            putU16(pkt, 10, ipChecksum)

            putU16(pkt, 20, respSrcPort)
            putU16(pkt, 22, respDstPort)
            putU16(pkt, 24, udpLen)
            putU16(pkt, 26, 0)
            System.arraycopy(responseDns, 0, pkt, 28, responseDns.size)

            val udpChecksum = computeUdpChecksumIpv4(respSrcIp, respDstIp, pkt, 20, udpLen)
            putU16(pkt, 26, if (udpChecksum == 0) 0xFFFF else udpChecksum)
            pkt
        } else {
            val totalLen = 40 + udpLen
            val pkt = ByteArray(totalLen)
            pkt[0] = 0x60.toByte() // IPv6 version 6
            pkt[1] = 0x00
            pkt[2] = 0x00
            pkt[3] = 0x00
            putU16(pkt, 4, udpLen)
            pkt[6] = PROTO_UDP.toByte()
            pkt[7] = 64 // Hop limit
            System.arraycopy(respSrcIp, 0, pkt, 8, 16)
            System.arraycopy(respDstIp, 0, pkt, 24, 16)

            putU16(pkt, 40, respSrcPort)
            putU16(pkt, 42, respDstPort)
            putU16(pkt, 44, udpLen)
            putU16(pkt, 46, 0)
            System.arraycopy(responseDns, 0, pkt, 48, responseDns.size)

            val udpChecksum = computeUdpChecksumIpv6(respSrcIp, respDstIp, pkt, 40, udpLen)
            putU16(pkt, 46, if (udpChecksum == 0) 0xFFFF else udpChecksum)
            pkt
        }
    }

    /**
     * Parses the first IPv4 A record from a raw DNS response packet (used for SafeSearch VIP lookup).
     */
    fun extractFirstIpv4Answer(dnsResponse: ByteArray): ByteArray? {
        if (dnsResponse.size < 12) return null
        val qdCount = u16(dnsResponse, 4)
        val anCount = u16(dnsResponse, 6)
        if (anCount == 0) return null

        var offset = 12
        for (i in 0 until qdCount) {
            val q = parseDomainName(dnsResponse, offset) ?: return null
            offset = q.second + 4
            if (offset > dnsResponse.size) return null
        }

        for (i in 0 until anCount) {
            val name = parseDomainName(dnsResponse, offset) ?: return null
            offset = name.second
            if (offset + 10 > dnsResponse.size) return null
            val type = u16(dnsResponse, offset)
            val clazz = u16(dnsResponse, offset + 2)
            val rdLen = u16(dnsResponse, offset + 8)
            offset += 10
            if (offset + rdLen > dnsResponse.size) return null
            if (type == TYPE_A && clazz == CLASS_IN && rdLen == 4) {
                return dnsResponse.copyOfRange(offset, offset + 4)
            }
            offset += rdLen
        }
        return null
    }

    private val random = SecureRandom()

    /**
     * Builds a minimal standard A query for resolving SafeSearch CNAME/VIP hosts dynamically.
     * Uses a random 16-bit TX ID by default to avoid predictable IDs.
     */
    fun buildSimpleAQuery(domain: String, txId: Int = random.nextInt(0xFFFF) + 1): ByteArray {
        val out = ByteArrayOutputStream(64)
        writeU16(out, txId)
        writeU16(out, 0x0100) // Standard query, RD=1
        writeU16(out, 1) // QDCOUNT=1
        writeU16(out, 0)
        writeU16(out, 0)
        writeU16(out, 0)
        for (label in domain.trimEnd('.').split('.')) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        writeU16(out, TYPE_A)
        writeU16(out, CLASS_IN)
        return out.toByteArray()
    }

    fun formatIp(bytes: ByteArray): String =
        runCatching { InetAddress.getByAddress(bytes).hostAddress ?: "" }.getOrDefault("")

    fun onesComplementChecksum(buf: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) {
            sum += (buf[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv().toInt() and 0xFFFF
    }

    private fun computeUdpChecksumIpv4(
        srcIp: ByteArray,
        dstIp: ByteArray,
        pkt: ByteArray,
        udpOffset: Int,
        udpLen: Int
    ): Int {
        val pseudo = ByteArray(12 + udpLen)
        System.arraycopy(srcIp, 0, pseudo, 0, 4)
        System.arraycopy(dstIp, 0, pseudo, 4, 4)
        pseudo[8] = 0
        pseudo[9] = PROTO_UDP.toByte()
        putU16(pseudo, 10, udpLen)
        System.arraycopy(pkt, udpOffset, pseudo, 12, udpLen)
        return onesComplementChecksum(pseudo, 0, pseudo.size)
    }

    private fun computeUdpChecksumIpv6(
        srcIp: ByteArray,
        dstIp: ByteArray,
        pkt: ByteArray,
        udpOffset: Int,
        udpLen: Int
    ): Int {
        val pseudo = ByteArray(40 + udpLen)
        System.arraycopy(srcIp, 0, pseudo, 0, 16)
        System.arraycopy(dstIp, 0, pseudo, 16, 16)
        pseudo[32] = ((udpLen ushr 24) and 0xFF).toByte()
        pseudo[33] = ((udpLen ushr 16) and 0xFF).toByte()
        pseudo[34] = ((udpLen ushr 8) and 0xFF).toByte()
        pseudo[35] = (udpLen and 0xFF).toByte()
        pseudo[36] = 0
        pseudo[37] = 0
        pseudo[38] = 0
        pseudo[39] = PROTO_UDP.toByte()
        System.arraycopy(pkt, udpOffset, pseudo, 40, udpLen)
        return onesComplementChecksum(pseudo, 0, pseudo.size)
    }

    /**
     * Returns the minimum TTL (in seconds) across all answers in a cacheable NOERROR DNS response,
     * clamped to [minTtlSeconds, maxTtlSeconds]. Returns 0 if the response is truncated, an error,
     * has no answers, or cannot be safely parsed.
     */
    fun extractCacheableTtlSeconds(
        dnsResponse: ByteArray,
        minTtlSeconds: Int = 10,
        maxTtlSeconds: Int = 300
    ): Int {
        if (dnsResponse.size < 12) return 0
        val flags = u16(dnsResponse, 2)
        val isResponse = (flags and 0x8000) != 0
        val isTruncated = (flags and 0x0200) != 0
        val rcode = flags and 0x000F
        if (!isResponse || isTruncated || rcode != 0) return 0

        val qdCount = u16(dnsResponse, 4)
        val anCount = u16(dnsResponse, 6)
        if (anCount == 0) return 0

        var offset = 12
        for (i in 0 until qdCount) {
            val q = parseDomainName(dnsResponse, offset) ?: return 0
            offset = q.second + 4
            if (offset > dnsResponse.size) return 0
        }

        var minTtl = Long.MAX_VALUE
        for (i in 0 until anCount) {
            val name = parseDomainName(dnsResponse, offset) ?: return 0
            offset = name.second
            if (offset + 10 > dnsResponse.size) return 0
            val ttl = u32(dnsResponse, offset + 4)
            val rdLen = u16(dnsResponse, offset + 8)
            offset += 10
            if (offset + rdLen > dnsResponse.size) return 0
            if (ttl < minTtl) minTtl = ttl
            offset += rdLen
        }
        if (minTtl == Long.MAX_VALUE || minTtl <= 0L) return 0
        return minTtl.coerceIn(minTtlSeconds.toLong(), maxTtlSeconds.toLong()).toInt()
    }

    /**
     * Copies a cached DNS response payload and stamps the requester's 2-byte transaction ID.
     */
    fun rewriteTxId(cachedDnsPayload: ByteArray, queryDnsPayload: ByteArray): ByteArray {
        val copy = cachedDnsPayload.copyOf()
        if (copy.size >= 2 && queryDnsPayload.size >= 2) {
            copy[0] = queryDnsPayload[0]
            copy[1] = queryDnsPayload[1]
        }
        return copy
    }

    private fun u32(buf: ByteArray, offset: Int): Long =
        ((buf[offset].toLong() and 0xFF) shl 24) or
            ((buf[offset + 1].toLong() and 0xFF) shl 16) or
            ((buf[offset + 2].toLong() and 0xFF) shl 8) or
            (buf[offset + 3].toLong() and 0xFF)

    fun u16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    private fun putU16(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (value and 0xFF).toByte()
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }
}
