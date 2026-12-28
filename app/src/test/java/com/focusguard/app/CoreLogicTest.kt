package com.focusguard.app

import com.focusguard.app.alarm.AlarmItem
import com.focusguard.app.alarm.ExternalAlarmDetector
import com.focusguard.app.alarm.ParagraphBank
import com.focusguard.app.alarm.ParagraphDifficulty
import com.focusguard.app.alarm.SpeechMatcher
import com.focusguard.app.dns.BlocklistStore
import com.focusguard.app.dns.DnsPacketCodec
import com.focusguard.app.dns.DnsResponseCache
import com.focusguard.app.guard.AppLockEntry
import com.focusguard.app.guard.ContentDetector
import com.focusguard.app.guard.DeviceOwnerHelper
import com.focusguard.app.guard.SocialStrikeTracker
import com.focusguard.app.guard.TamperGuardDetector
import java.io.ByteArrayOutputStream
import java.util.Calendar

/**
 * Pure JVM test runner for FocusGuard's core logic (no external test dependencies needed).
 * Run after assembling debug classes.
 */
object CoreLogicTest {

    private var passed = 0
    private var failed = 0

    private fun check(name: String, condition: Boolean, detail: String = "") {
        if (condition) {
            passed++
            println("[PASS] $name")
        } else {
            failed++
            println("[FAIL] $name ${if (detail.isNotEmpty()) "— $detail" else ""}")
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        testDnsIpv4RoundTrip()
        testDnsIpv6RoundTrip()
        testDnsPointerLoopSafety()
        testDnsSafeSearchRewrite()
        testDnsExtractIpv4Answer()
        testBlocklistParsingAndMatching()
        testContentDetectorPositivesAndBenign()
        testAppLockTamperGuard()
        testSpeechMatcherAndParagraphBank()
        testAlarmNextTrigger()
        testSocialGuardAndStrikeTracker()
        testExternalAlarmDetector()
        testTamperGuardDetector()
        testDnsCacheAndTtl()

        println("\nSummary: $passed passed, $failed failed")
        if (failed > 0) {
            kotlin.system.exitProcess(1)
        }
    }

    private fun wrapIpv4UdpQuery(dns: ByteArray, srcIp: ByteArray, dstIp: ByteArray, srcPort: Int): ByteArray {
        val udpLen = 8 + dns.size
        val totalLen = 20 + udpLen
        val pkt = ByteArray(totalLen)
        pkt[0] = 0x45
        pkt[2] = (totalLen ushr 8).toByte()
        pkt[3] = totalLen.toByte()
        pkt[9] = 17 // UDP
        System.arraycopy(srcIp, 0, pkt, 12, 4)
        System.arraycopy(dstIp, 0, pkt, 16, 4)
        val csum = DnsPacketCodec.onesComplementChecksum(pkt, 0, 20)
        pkt[10] = (csum ushr 8).toByte()
        pkt[11] = csum.toByte()
        pkt[20] = (srcPort ushr 8).toByte()
        pkt[21] = srcPort.toByte()
        pkt[22] = 0
        pkt[23] = 53
        pkt[24] = (udpLen ushr 8).toByte()
        pkt[25] = udpLen.toByte()
        System.arraycopy(dns, 0, pkt, 28, dns.size)
        return pkt
    }

    private fun wrapIpv6UdpQuery(dns: ByteArray, srcIp: ByteArray, dstIp: ByteArray, srcPort: Int): ByteArray {
        val udpLen = 8 + dns.size
        val pkt = ByteArray(40 + udpLen)
        pkt[0] = 0x60
        pkt[4] = (udpLen ushr 8).toByte()
        pkt[5] = udpLen.toByte()
        pkt[6] = 17 // UDP
        pkt[7] = 64
        System.arraycopy(srcIp, 0, pkt, 8, 16)
        System.arraycopy(dstIp, 0, pkt, 24, 16)
        pkt[40] = (srcPort ushr 8).toByte()
        pkt[41] = srcPort.toByte()
        pkt[42] = 0
        pkt[43] = 53
        pkt[44] = (udpLen ushr 8).toByte()
        pkt[45] = udpLen.toByte()
        System.arraycopy(dns, 0, pkt, 48, dns.size)
        return pkt
    }

    private fun testDnsIpv4RoundTrip() {
        val dns = DnsPacketCodec.buildSimpleAQuery("ads.doubleclick.net", 0x1234)
        val src = byteArrayOf(10, 111.toByte(), 222.toByte(), 2)
        val dst = byteArrayOf(10, 111.toByte(), 222.toByte(), 1)
        val pkt = wrapIpv4UdpQuery(dns, src, dst, 54321)

        val parsed = DnsPacketCodec.parseUdpDnsQuery(pkt, pkt.size)
        check("IPv4 parse succeeds", parsed != null)
        check("IPv4 domain parsed", parsed?.domain == "ads.doubleclick.net", parsed?.domain.orEmpty())
        check("IPv4 qType == A", parsed?.qType == DnsPacketCodec.TYPE_A)
        check("IPv4 srcPort parsed", parsed?.srcPort == 54321)

        val sinkDns = DnsPacketCodec.buildSinkholeDnsPayload(parsed!!)
        check("IPv4 sinkhole QR=1", (sinkDns[2].toInt() and 0x80) != 0)
        check("IPv4 sinkhole ANCOUNT=1", DnsPacketCodec.u16(sinkDns, 6) == 1)
        check(
            "IPv4 sinkhole returns 0.0.0.0",
            sinkDns.takeLast(4) == listOf<Byte>(0, 0, 0, 0)
        )

        val respPkt = DnsPacketCodec.wrapUdpResponse(parsed, sinkDns)
        val verifyIpCsum = DnsPacketCodec.onesComplementChecksum(respPkt, 0, 20)
        check("IPv4 response header checksum valid (0)", verifyIpCsum == 0, "got $verifyIpCsum")
        check("IPv4 response swaps dstPort", DnsPacketCodec.u16(respPkt, 22) == 54321)
        check("IPv4 response swaps srcIp", respPkt.copyOfRange(12, 16).contentEquals(dst))

        // Verify HTTPS/SVCB query yields NXDOMAIN
        val httpsQuery = dns.copyOf().also { it[it.size - 3] = 65 }
        val httpsParsed = DnsPacketCodec.parseUdpDnsQuery(wrapIpv4UdpQuery(httpsQuery, src, dst, 54322), 28 + httpsQuery.size)
        val httpsSink = DnsPacketCodec.buildSinkholeDnsPayload(httpsParsed!!)
        check("Non-A/AAAA sinkhole returns NXDOMAIN (RCODE=3)", (httpsSink[3].toInt() and 0x0F) == 3)
    }

    private fun testDnsIpv6RoundTrip() {
        val dns = DnsPacketCodec.buildSimpleAQuery("tracker.example.com", 0x5678).also {
            it[it.size - 3] = DnsPacketCodec.TYPE_AAAA.toByte()
        }
        val src = ByteArray(16).also { it[0] = 0xFD.toByte(); it[15] = 2 }
        val dst = ByteArray(16).also { it[0] = 0xFD.toByte(); it[15] = 1 }
        val pkt = wrapIpv6UdpQuery(dns, src, dst, 49152)

        val parsed = DnsPacketCodec.parseUdpDnsQuery(pkt, pkt.size)
        check("IPv6 parse succeeds", parsed != null && parsed.isIpv6)
        check("IPv6 domain parsed", parsed?.domain == "tracker.example.com")
        check("IPv6 qType == AAAA", parsed?.qType == DnsPacketCodec.TYPE_AAAA)

        val sinkDns = DnsPacketCodec.buildSinkholeDnsPayload(parsed!!)
        check("IPv6 sinkhole ANCOUNT=1", DnsPacketCodec.u16(sinkDns, 6) == 1)
        check("IPv6 sinkhole returns :: (16 zero bytes)", sinkDns.takeLast(16).all { it == 0.toByte() })

        val respPkt = DnsPacketCodec.wrapUdpResponse(parsed, sinkDns)
        check("IPv6 response version 6", ((respPkt[0].toInt() ushr 4) and 0x0F) == 6)
        check("IPv6 response UDP checksum non-zero", DnsPacketCodec.u16(respPkt, 46) != 0)
        check("IPv6 response swaps dstPort", DnsPacketCodec.u16(respPkt, 42) == 49152)
    }

    private fun testDnsPointerLoopSafety() {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x00, 0x01, 0x01, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        // Self-referencing compression pointer at offset 12 -> 0xC00C
        out.write(byteArrayOf(0xC0.toByte(), 0x0C, 0, 1, 0, 1))
        val dns = out.toByteArray()
        val src = byteArrayOf(10, 0, 0, 2)
        val dst = byteArrayOf(10, 0, 0, 1)
        val pkt = wrapIpv4UdpQuery(dns, src, dst, 40000)
        check("DNS compression loop rejected safely", DnsPacketCodec.parseUdpDnsQuery(pkt, pkt.size) == null)
    }

    private fun testDnsSafeSearchRewrite() {
        val dns = DnsPacketCodec.buildSimpleAQuery("www.google.com", 0xABCD)
        val src = byteArrayOf(10, 111.toByte(), 222.toByte(), 2)
        val dst = byteArrayOf(10, 111.toByte(), 222.toByte(), 1)
        val parsed = DnsPacketCodec.parseUdpDnsQuery(wrapIpv4UdpQuery(dns, src, dst, 33333), 28 + dns.size)!!
        val safeIp = byteArrayOf(216.toByte(), 239.toByte(), 38, 120)
        val resp = DnsPacketCodec.buildSafeSearchDnsPayload(parsed, safeIp)
        check("SafeSearch A ANCOUNT=1", DnsPacketCodec.u16(resp, 6) == 1)
        check("SafeSearch A returns target IP", resp.takeLast(4).toByteArray().contentEquals(safeIp))

        val aaaaQuery = dns.copyOf().also { it[it.size - 3] = DnsPacketCodec.TYPE_AAAA.toByte() }
        val aaaaParsed = DnsPacketCodec.parseUdpDnsQuery(wrapIpv4UdpQuery(aaaaQuery, src, dst, 33334), 28 + aaaaQuery.size)!!
        val aaaaResp = DnsPacketCodec.buildSafeSearchDnsPayload(aaaaParsed, safeIp)
        check("SafeSearch AAAA returns empty NOERROR", DnsPacketCodec.u16(aaaaResp, 6) == 0 && (aaaaResp[3].toInt() and 0x0F) == 0)
    }

    private fun testDnsExtractIpv4Answer() {
        val q = DnsPacketCodec.buildSimpleAQuery("forcesafesearch.google.com", 0x2222)
        val out = ByteArrayOutputStream()
        out.write(q)
        val resp = out.toByteArray()
        resp[2] = 0x81.toByte()
        resp[3] = 0x80.toByte()
        resp[7] = 1 // ANCOUNT=1
        val answer = byteArrayOf(
            0xC0.toByte(), 0x0C,
            0x00, 0x01, 0x00, 0x01,
            0x00, 0x00, 0x01, 0x2C,
            0x00, 0x04,
            216.toByte(), 239.toByte(), 38, 120
        )
        val full = resp + answer
        val extracted = DnsPacketCodec.extractFirstIpv4Answer(full)
        check("Extract A record IPv4 works", extracted != null && DnsPacketCodec.formatIp(extracted) == "216.239.38.120")

        // Verify default TX IDs are randomized across queries
        val ids = (1..8).map { DnsPacketCodec.u16(DnsPacketCodec.buildSimpleAQuery("forcesafesearch.google.com"), 0) }.toSet()
        check("SafeSearch TX IDs randomized", ids.size > 1, "got unique=${ids.size}")
    }

    private fun testBlocklistParsingAndMatching() {
        check("Parse hosts line 0.0.0.0", BlocklistStore.parseHostsLine("0.0.0.0 Ads.DoubleClick.Net # comment") == "ads.doubleclick.net")
        check("Domain starting with 0.0.0.0 not dropped", BlocklistStore.parseHostsLine("0.0.0.0.example.com") == "0.0.0.0.example.com")
        check("Parse adblock rule", BlocklistStore.parseHostsLine("||popads.net^") == "popads.net")
        check("Normalize strips scheme/path/port", BlocklistStore.normalizeDomain("https://Sub.Example.COM:8443/a?b=1") == "sub.example.com")
        check("Reject invalid domain", BlocklistStore.normalizeDomain("not a domain") == null)

        val set = setOf("doubleclick.net", "pornhub.com")
        check("Exact match hits", BlocklistStore.matchesDomainSet("doubleclick.net", set))
        check("Subdomain match hits", BlocklistStore.matchesDomainSet("stats.g.doubleclick.net", set))
        check("Suffix spoof rejected", !BlocklistStore.matchesDomainSet("notdoubleclick.net", set))
        check("Benign domain misses", !BlocklistStore.matchesDomainSet("wikipedia.org", set))
    }

    private fun testContentDetectorPositivesAndBenign() {
        val blocked = setOf("pornhub.com", "xvideos.com")
        val isBlocked: (String) -> Boolean = { BlocklistStore.matchesDomainSet(it, blocked) }

        check("Detects blocked URL", ContentDetector.inspectAddressOrQuery("https://www.pornhub.com/video", isBlocked) != null)
        check("Detects adult Google search URL", ContentDetector.inspectAddressOrQuery("https://www.google.com/search?q=free+porn+videos", isBlocked) != null)
        check("Detects direct search phrase", ContentDetector.inspectSearchText("hd porn videos") != null)
        check("Detects leetspeak term", ContentDetector.inspectSearchText("watch p0rn online") != null)
        check("Detects dot-obfuscated term", ContentDetector.inspectAddressOrQuery("p.o.r.n", isBlocked) != null)
        check("Blocks recovery spoof with free", ContentDetector.inspectSearchText("free porn how to quit") != null)
        check("Blocks recovery spoof with adult domain", ContentDetector.inspectAddressOrQuery("https://pornhub.com/quit-porn", isBlocked) != null)

        // Recovery / blocker-setup queries allowed
        val recovery = listOf(
            "how to quit porn on android",
            "block porn sites",
            "stop watching porn",
            "porn blocker app",
            "porn addiction recovery tips"
        )
        for (sample in recovery) {
            check("Recovery safe: '$sample'", ContentDetector.inspectSearchText(sample) == null)
        }

        // Benign false-positive regression checks
        val benign = listOf(
            "University of Essex admissions",
            "Analytics dashboard metrics",
            "Quarterly assessment report",
            "Peacock feathers art",
            "Non-alcoholic cocktail recipe",
            "Document class assignment",
            "Scunthorpe town weather",
            "Breast cancer awareness month",
            "Charles Dickens novel summary",
            "Aircraft cockpit instruments",
            "https://en.wikipedia.org/wiki/Kotlin"
        )
        for (sample in benign) {
            check("Benign safe: '$sample'", ContentDetector.inspectAddressOrQuery(sample, isBlocked) == null)
        }
    }

    private fun testAppLockTamperGuard() {
        val startWall = 1_700_000_000_000L
        val duration = 24L * 3600L * 1000L
        val entry = AppLockEntry(
            packageName = "com.android.chrome",
            appLabel = "Chrome",
            reason = "Adult search detected",
            triggeredAtMs = startWall,
            lockedUntilMs = startWall + duration,
            bootCountAtLock = 5,
            elapsedAtLockMs = 100_000L
        )
        // Attacker jumps phone clock forward by 25 hours in the same boot session (only 1 min elapsed)
        val cheatedRem = entry.remainingMs(
            nowWallMs = startWall + duration + 3600_000L,
            nowElapsedMs = 160_000L,
            currentBootCount = 5
        )
        check("Clock-forward tamper blocked", cheatedRem == duration - 60_000L, "got $cheatedRem")

        // Legitimate 24h passed
        val expiredRem = entry.remainingMs(
            nowWallMs = startWall + duration + 1000L,
            nowElapsedMs = 100_000L + duration + 1000L,
            currentBootCount = 5
        )
        check("Legitimate expiry unlocks", expiredRem == 0L)

        // After reboot (bootCount changed), wall clock governs
        val afterRebootRem = entry.remainingMs(
            nowWallMs = startWall + duration + 5000L,
            nowElapsedMs = 5_000L,
            currentBootCount = 6
        )
        check("After reboot wall-clock expires cleanly", afterRebootRem == 0L)
    }

    private fun testSpeechMatcherAndParagraphBank() {
        val shortP = ParagraphBank.pickRandom(ParagraphDifficulty.SHORT)
        val medP = ParagraphBank.pickRandom(ParagraphDifficulty.MEDIUM)
        val longP = ParagraphBank.pickRandom(ParagraphDifficulty.LONG)
        check("Paragraph lengths ordered", shortP.length < medP.length && medP.length < longP.length)

        val target = SpeechMatcher.tokenize("I don't see the colour of morning light clearly today")
        val p1 = SpeechMatcher.updateProgress(target, emptySet(), "I dont see the color", 85)
        check("Cumulative part 1 hits 5 words", p1.matchedTargetIndices.size == 5 && !p1.passed)

        val p2 = SpeechMatcher.updateProgress(target, p1.matchedTargetIndices, "of morning light clearli today", 85)
        check("Cumulative part 2 passes with minor STT typo", p2.passed && p2.accuracyPct == 100, "pct=${p2.accuracyPct}")

        val bad = SpeechMatcher.updateProgress(target, emptySet(), "banana elephant pizza rocket", 85)
        check("Unrelated speech fails", !bad.passed && bad.accuracyPct == 0)

        check("Typed fallback accepts exact", SpeechMatcher.matchesTypedFallback("Wake up right now.", "wake up right now"))
        check("Typed fallback rejects partial", !SpeechMatcher.matchesTypedFallback("Wake up right now.", "wake up"))
    }

    private fun testAlarmNextTrigger() {
        val base = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 28, 10, 0, 0) // Monday 10:00
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val laterToday = AlarmItem(1, 14, 30, "Afternoon", true, 0, ParagraphDifficulty.SHORT, 85)
        val t1 = Calendar.getInstance().apply { timeInMillis = laterToday.nextTriggerTimeMs(base) }
        check("One-shot future stays same day", t1.get(Calendar.DAY_OF_MONTH) == 28 && t1.get(Calendar.HOUR_OF_DAY) == 14)

        val earlierToday = AlarmItem(2, 7, 0, "Morning", true, 0, ParagraphDifficulty.MEDIUM, 85)
        val t2 = Calendar.getInstance().apply { timeInMillis = earlierToday.nextTriggerTimeMs(base) }
        check("One-shot past rolls to tomorrow", t2.get(Calendar.DAY_OF_MONTH) == 29 && t2.get(Calendar.HOUR_OF_DAY) == 7)

        val friBase = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 25, 10, 0, 0) // Friday 10:00
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val weekdayMorning = AlarmItem(3, 7, 0, "Work", true, AlarmItem.WEEKDAYS, ParagraphDifficulty.MEDIUM, 85)
        val t3 = Calendar.getInstance().apply { timeInMillis = weekdayMorning.nextTriggerTimeMs(friBase) }
        check("Weekday repeat skips Sat/Sun to Monday", t3.get(Calendar.DAY_OF_WEEK) == Calendar.MONDAY && t3.get(Calendar.DAY_OF_MONTH) == 28)
    }

    private fun testSocialGuardAndStrikeTracker() {
        val blocked = setOf("onlyfans.com", "fansly.com", "pornhub.com")
        val isBlocked: (String) -> Boolean = { BlocklistStore.matchesDomainSet(it, blocked) }

        val nsfwSubs = listOf("r/nsfw", "r/gonewild", "r/hentai", "r/rule34", "r/porn", "r/onlyfans")
        for (sub in nsfwSubs) {
            check("Social blocks subreddit $sub", ContentDetector.inspectSocialContent(sub, isBlocked) != null)
        }
        check("Social search hard-locks r/gonewild", ContentDetector.inspectSocialSearch("r/gonewild", isBlocked)?.reason?.isSoftSocialBounce == false)

        val sfwSubs = listOf("r/EarthPorn", "r/FoodPorn", "r/MapPorn", "r/SpacePorn", "r/CityPorn", "r/DesignPorn", "r/HistoryPorn", "r/essex")
        for (sub in sfwSubs) {
            check("Social allows SFW subreddit $sub", ContentDetector.inspectSocialContent(sub, isBlocked) == null)
        }

        val gates = listOf(
            "NSFW",
            "18+",
            "NSFW • 18+",
            "Caution: This profile may include potentially sensitive content",
            "The following media includes potentially sensitive content.",
            "This community contains mature content",
            "You must be 18+ to view this community",
            "This channel is age-restricted",
            "This group can't be displayed because it was used to spread pornographic content.",
            "Are you over 18?",
            "View NSFW content",
            "Post tagged NSFW",
            "[NSFW] Evening photo",
            "(18+) Warning",
            "NSFW • 2h",
            "NSFW post",
            "Watch this free pornhub clip",
            "Check out my link https://onlyfans.com/creator"
        )
        for (g in gates) {
            check("Social blocks gate: '${g.take(40)}'", ContentDetector.inspectSocialContent(g, isBlocked) != null)
        }

        val benignSocial = listOf(
            "Safe for work productivity tips",
            "18+ years of Kotlin experience",
            "Breaking news update from downtown",
            "My dog learned a new trick today"
        )
        for (b in benignSocial) {
            check("Social allows benign: '$b'", ContentDetector.inspectSocialContent(b, isBlocked) == null)
        }

        // Strike escalation: 1 & 2 bounce, 3 within 10 min triggers 24h lock
        val tracker = SocialStrikeTracker(windowMs = 10 * 60_000L, lockThreshold = 3)
        val t0 = 1_000_000L
        val (s1, l1) = tracker.recordAndShouldLock("com.reddit.frontpage", t0)
        val (s2, l2) = tracker.recordAndShouldLock("com.reddit.frontpage", t0 + 60_000L)
        check("Strike 1 & 2 bounce only", s1 == 1 && !l1 && s2 == 2 && !l2)
        // Expire old strikes after 11 minutes
        val (sAfterExpiry, lAfterExpiry) = tracker.recordAndShouldLock("com.reddit.frontpage", t0 + 11 * 60_000L)
        check("Old strikes expire outside 10m window", sAfterExpiry == 1 && !lAfterExpiry)
        val (_, l2b) = tracker.recordAndShouldLock("com.reddit.frontpage", t0 + 12 * 60_000L)
        val (s3, l3) = tracker.recordAndShouldLock("com.reddit.frontpage", t0 + 13 * 60_000L)
        check("3rd strike inside 10m escalates to 24h lock", !l2b && s3 == 3 && l3)
        tracker.reset("com.reddit.frontpage")
        val (sReset, _) = tracker.recordAndShouldLock("com.reddit.frontpage", t0 + 14 * 60_000L)
        check("Reset clears strikes cleanly", sReset == 1)
    }

    private fun testExternalAlarmDetector() {
        val own = "com.focusguard.app"
        check(
            "Detects Google Clock firing alarm",
            ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.google.android.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = true, isOngoing = true, channelId = "firing_alarms_v2",
                title = "Morning Gym", text = "Alarm", hasDismissAction = true
            )
        )
        check(
            "Detects Samsung Clock firing alarm",
            ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.sec.android.app.clockpackage", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = true, isOngoing = true, channelId = "alarm_alert",
                title = "6:30 AM", text = "Wake up", hasDismissAction = false
            )
        )
        check(
            "Ignores own FocusGuard alarm",
            !ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = own, ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = true, isOngoing = true, channelId = "fg_voice_alarm",
                title = "Wake up", text = "Read paragraph", hasDismissAction = true
            )
        )
        check(
            "Ignores upcoming alarm pre-alert",
            !ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.google.android.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = false, isOngoing = false, channelId = "upcoming_alarms",
                title = "Upcoming alarm", text = "6:30 AM - Dismiss now", hasDismissAction = true
            )
        )
        check(
            "Ignores snoozed notification",
            !ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.google.android.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = false, isOngoing = false, channelId = "alarms",
                title = "Snoozed until 6:40 AM", text = "Wake up", hasDismissAction = true
            )
        )
        check(
            "Ignores countdown timer",
            !ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.google.android.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = false, isOngoing = true, channelId = "timers",
                title = "Timer", text = "00:05:00 remaining", hasDismissAction = true
            )
        )
        check(
            "Picks Dismiss action, never Snooze",
            ExternalAlarmDetector.findDismissActionIndex(listOf("Snooze +10m", "Dismiss")) == 1
        )
        check(
            "Returns null when only Snooze present",
            ExternalAlarmDetector.findDismissActionIndex(listOf("Snooze", "Later")) == null
        )
        check(
            "Uses meaningful alarm title label",
            ExternalAlarmDetector.pickAlarmLabel("Morning Gym", "Alarm") == "Morning Gym"
        )
    }

    private fun testTamperGuardDetector() {
        val own = "com.focusguard.app"
        check(
            "Blocks uninstalling FocusGuard in Settings",
            TamperGuardDetector.isTamperingWithSelf(
                "com.android.settings", own, "FocusGuard",
                listOf("App info", "FocusGuard", "Force stop", "Uninstall")
            )
        )
        check(
            "Blocks uninstall confirmation dialog for FocusGuard",
            TamperGuardDetector.isTamperingWithSelf(
                "com.google.android.packageinstaller", own, "FocusGuard",
                listOf("FocusGuard", "Do you want to uninstall this app?", "Cancel", "OK")
            )
        )
        check(
            "Blocks disabling FocusGuard Accessibility",
            TamperGuardDetector.isTamperingWithSelf(
                "com.android.settings", own, "FocusGuard",
                listOf("FocusGuard", "Use FocusGuard")
            )
        )
        check(
            "Allows uninstalling other apps",
            !TamperGuardDetector.isTamperingWithSelf(
                "com.android.settings", own, "FocusGuard",
                listOf("App info", "Some Game", "Force stop", "Uninstall")
            )
        )
        check(
            "Allows normal Settings screens",
            !TamperGuardDetector.isTamperingWithSelf(
                "com.android.settings", own, "FocusGuard",
                listOf("Network & internet", "Private DNS", "Off")
            )
        )
        check(
            "Allows FocusGuard notifications/battery Disabled subpage",
            !TamperGuardDetector.isTamperingWithSelf(
                "com.android.settings", own, "FocusGuard",
                listOf("FocusGuard", "Notifications", "Disabled")
            )
        )
        val chromeLock = AppLockEntry("com.android.chrome", "Chrome", "Adult search", 1000L, 90000L, 1, 1000L)
        check(
            "Matches tapped locked launcher icon",
            TamperGuardDetector.findMatchingLockedApp(listOf("Chrome"), listOf(chromeLock))?.packageName == "com.android.chrome"
        )
        check(
            "Ignores unrelated launcher icon",
            TamperGuardDetector.findMatchingLockedApp(listOf("Camera"), listOf(chromeLock)) == null
        )
        check(
            "Blocks installer dialog with uninstall text",
            TamperGuardDetector.isTamperingWithSelf(
                "com.miui.packageinstaller", own, "FocusGuard",
                listOf("FocusGuard", "Uninstall this app?", "Cancel", "OK"),
                isKnownInstallerDialog = true
            )
        )
        check(
            "Detects OEM Clock alarm without firing channel name",
            ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.oneplus.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = false, isOngoing = false, channelId = "alarm_channel",
                title = "Wake up", text = "6:00 AM", hasDismissAction = true
            )
        )
        check(
            "Ignores Clock stopwatch notification",
            !ExternalAlarmDetector.isRingingAlarmNotification(
                pkg = "com.google.android.deskclock", ownPkg = own, isKnownClockPkg = true,
                isAlarmCategory = false, isOngoing = true, channelId = "stopwatch",
                title = "Stopwatch", text = "00:12.3", hasDismissAction = true
            )
        )
        check(
            "Device Owner allows hiding normal browser/social app",
            DeviceOwnerHelper.canHidePackage("com.android.chrome", own, isCriticalOrPayment = false)
        )
        check(
            "Device Owner refuses hiding FocusGuard itself",
            !DeviceOwnerHelper.canHidePackage(own, own, isCriticalOrPayment = false)
        )
        check(
            "Device Owner refuses hiding critical/payment apps",
            !DeviceOwnerHelper.canHidePackage("com.google.android.apps.nbu.paisa.user", own, isCriticalOrPayment = true)
        )
    }

    private fun testDnsCacheAndTtl() {
        val rawQ = DnsPacketCodec.buildSimpleAQuery("example.com", txId = 0x1234)
        val parsedQ = DnsPacketCodec.parseUdpDnsQuery(
            wrapIpv4UdpQuery(rawQ, byteArrayOf(10, 0, 0, 2), byteArrayOf(10, 0, 0, 1), 54321),
            28 + rawQ.size
        )!!
        val resp60 = DnsPacketCodec.buildSafeSearchDnsPayload(parsedQ, byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34))
        // buildSafeSearchDnsPayload uses TTL=300
        check(
            "Extracts valid positive DNS answer TTL clamped to max",
            DnsPacketCodec.extractCacheableTtlSeconds(resp60, minTtlSeconds = 10, maxTtlSeconds = 120) == 120
        )

        val nxDomain = resp60.copyOf().also { it[3] = ((it[3].toInt() and 0xF0) or 3).toByte() }
        check(
            "Rejects NXDOMAIN from DNS cache TTL extraction",
            DnsPacketCodec.extractCacheableTtlSeconds(nxDomain) == 0
        )

        val truncated = resp60.copyOf().also { it[2] = (it[2].toInt() or 0x02).toByte() }
        check(
            "Rejects truncated DNS response from cache TTL extraction",
            DnsPacketCodec.extractCacheableTtlSeconds(truncated) == 0
        )

        val newQuery = DnsPacketCodec.buildSimpleAQuery("example.com", txId = 0xBEEF)
        val rewritten = DnsPacketCodec.rewriteTxId(resp60, newQuery)
        check(
            "Rewrites DNS TX ID without mutating cached payload",
            (rewritten[0].toInt() and 0xFF) == 0xBE &&
                (rewritten[1].toInt() and 0xFF) == 0xEF &&
                (resp60[0].toInt() and 0xFF) == 0x12
        )

        val cache = DnsResponseCache(maxEntries = 2)
        cache.put("a", resp60, ttlSeconds = 0, nowMs = 1_000L)
        check("Cache ignores non-positive TTL", cache.size() == 0)

        cache.put("a", resp60, ttlSeconds = 10, nowMs = 1_000L)
        cache.put("b", resp60, ttlSeconds = 10, nowMs = 1_000L)
        check("Cache returns hit before expiry", cache.get("a", 5_000L) != null)
        // Touching "a" made "b" LRU, so inserting "c" must evict "b"
        cache.put("c", resp60, ttlSeconds = 10, nowMs = 5_000L)
        check("Cache evicts least-recently-used entry when bounded", cache.size() == 2 && cache.get("b", 5_000L) == null)
        check("Cache expires stale entry cleanly", cache.get("a", 12_000L) == null)
        cache.clear()
        check("Cache clear empties all entries", cache.size() == 0)
    }
}
