package com.xiaomitv.dtmb;

import android.media.tv.TvContract.Channels;
import com.xiaomitv.dtmb.TvListings.Channel;

import java.util.List;

/**
 * 多电视平台兼容性核心工具逻辑单元测试。
 */
public final class CompatibilityTest {

    public static void main(String[] args) {
        testDigitalBroadcastTypes();
        testChannelInputIdCompatibility();
        testDigitChannelLookup();
        testInterfacePriority();
        System.out.println("所有 CompatibilityTest 测试用例全部通过！");
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void assertEquals(Object expected, Object actual, String message) {
        if (expected == null && actual == null) return;
        if (expected != null && expected.equals(actual)) return;
        throw new AssertionError(message + " - 期望: " + expected + ", 实际: " + actual);
    }

    private static void testDigitalBroadcastTypes() {
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_DTMB), "DTMB 应识别为数字广播");
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_DVB_T), "DVB-T 应识别为数字广播");
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_DVB_T2), "DVB-T2 应识别为数字广播");
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_DVB_C), "DVB-C 应识别为数字广播");
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_ATSC_T), "ATSC-T 应识别为数字广播");
        assertTrue(TvListings.isDigitalBroadcastType(Channels.TYPE_ISDB_T), "ISDB-T 应识别为数字广播");
        assertTrue(!TvListings.isDigitalBroadcastType(Channels.TYPE_PAL), "PAL 模拟信号不应识别为数字广播");
        assertTrue(!TvListings.isDigitalBroadcastType(Channels.TYPE_NTSC), "NTSC 模拟信号不应识别为数字广播");
        assertTrue(!TvListings.isDigitalBroadcastType(null), "null 不应识别为数字广播");
        assertTrue(!TvListings.isDigitalBroadcastType(""), "空串不应识别为数字广播");
    }

    private static void testChannelInputIdCompatibility() {
        Channel c1 = new Channel(10, "81", "翡翠台", "com.sony.dtv/.TunerService");
        assertEquals("com.sony.dtv/.TunerService", c1.inputId(), "应保留广播频道所属的调谐器 inputId");
        assertTrue(!c1.iptv(), "广播频道不应判定为 IPTV");

        Channel c2 = new Channel(11, "82", "明珠台");
        assertEquals("", c2.inputId(), "省略 inputId 时应默认为空字符串而非 null");

        Channel c3 = new Channel(12, "83", "新闻台", null);
        assertEquals("", c3.inputId(), "传入 null inputId 时应归一化为空字符串");
    }

    private static void testDigitChannelLookup() {
        Channel c1 = new Channel(1, "01", "CCTV-1");
        Channel c2 = new Channel(2, "81", "翡翠台");
        Channel c3 = new Channel(3, "81-1", "翡翠台高清");
        Channel c4 = new Channel(4, "", "IPTV 电影频道");
        List<Channel> list = List.of(c1, c2, c3, c4);

        assertEquals(c1, MainActivity.findChannelByDigits(list, "01"), "应支持精确匹配带前导零台号");
        assertEquals(c1, MainActivity.findChannelByDigits(list, "1"), "输入 1 应忽略前导零匹配 01");
        assertEquals(c2, MainActivity.findChannelByDigits(list, "81"), "输入 81 应优先精确匹配 81 而非 81-1");
        assertEquals(c4, MainActivity.findChannelByDigits(list, "4"), "无匹配台号时应按 1-based 序号兜底匹配第 4 个频道");
        assertEquals(null, MainActivity.findChannelByDigits(list, "99"), "超出范围的数字应返回 null");
        assertEquals(null, MainActivity.findChannelByDigits(list, "0"), "输入 0 且无 0 号台应返回 null");
        assertEquals(null, MainActivity.findChannelByDigits(list, "abc"), "非法数字串应返回 null");

        List<Channel> subOnly = List.of(c3);
        assertEquals(c3, MainActivity.findChannelByDigits(subOnly, "81"), "仅有 81-1 时输入 81 应通过 sortNumber 匹配");
    }

    private static void testInterfacePriority() {
        assertTrue(PhonePairing.interfacePriority("eth0") < PhonePairing.interfacePriority("wlan0"),
                "有线网卡 eth0 应优先于无线网卡 wlan0");
        assertTrue(PhonePairing.interfacePriority("wlan0") < PhonePairing.interfacePriority("usb0"),
                "无线网卡 wlan0 应优先于未知普通网卡");
        assertTrue(PhonePairing.interfacePriority("wlan0") < PhonePairing.interfacePriority("p2p0"),
                "无线网卡 wlan0 应优先于 Wi-Fi Direct 接口 p2p0");
        assertTrue(PhonePairing.interfacePriority("eth0") < PhonePairing.interfacePriority("tun0"),
                "有线网卡 eth0 应优先于 VPN 隧道 tun0");
        assertTrue(PhonePairing.interfacePriority("wlan0") < PhonePairing.interfacePriority("docker0"),
                "无线网卡 wlan0 应优先于虚拟网桥 docker0");
        assertTrue(PhonePairing.interfacePriority("wlan0") < PhonePairing.interfacePriority("rmnet_data0"),
                "无线网卡 wlan0 应优先于蜂窝网卡 rmnet_data0");
    }
}
