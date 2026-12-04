package com.dev.iptv;

/**
 * 轻量 TS 探测:从码流里找出视频 PID,并判断有没有 IDR(NAL type 5)。
 * 只做预缓冲期间的一次性判断,不解析 PES 时间戳。
 */
public class TsProbe {

    private static final int TS = 188;

    private int pmtPid = -1;
    private int videoPid = -1;
    private boolean idr;

    private byte[] carry = new byte[TS * 4];
    private int carryLen;

    public boolean hasIdr() { return idr; }
    public int videoPid() { return videoPid; }

    public void feed(byte[] d, int n) {
        if (idr || n <= 0) return;
        int total = carryLen + n;
        byte[] all = new byte[total];
        System.arraycopy(carry, 0, all, 0, carryLen);
        System.arraycopy(d, 0, all, carryLen, n);

        int i = 0;
        while (i + TS <= total) {
            if ((all[i] & 0xff) != 0x47) { i++; continue; }
            parse(all, i);
            i += TS;
            if (idr) break;
        }
        int keep = total - i;
        if (keep > TS * 2) keep = 0;
        if (carry.length < TS * 4) carry = new byte[TS * 4];
        System.arraycopy(all, i, carry, 0, Math.max(0, keep));
        carryLen = Math.max(0, keep);
    }

    private void parse(byte[] p, int o) {
        int b1 = p[o + 1] & 0xff;
        int b2 = p[o + 2] & 0xff;
        int b3 = p[o + 3] & 0xff;
        int pid = ((b1 & 0x1f) << 8) | b2;
        boolean pusi = (b1 & 0x40) != 0;
        int afc = (b3 >> 4) & 0x3;

        int off = o + 4;
        int end = o + TS;
        if ((afc & 0x2) != 0) {
            int alen = p[off] & 0xff;
            off += 1 + alen;
        }
        if ((afc & 0x1) == 0 || off >= end) return;

        if (pid == 0 && pusi) {
            parsePat(p, off, end);
        } else if (pid == pmtPid && pusi) {
            parsePmt(p, off, end);
        } else if (pid == videoPid) {
            scanNal(p, off, end, pusi);
        }
    }

    private void parsePat(byte[] p, int off, int end) {
        int ptr = p[off] & 0xff;
        int s = off + 1 + ptr;
        if (s + 8 > end || (p[s] & 0xff) != 0x00) return;
        int secLen = ((p[s + 1] & 0x0f) << 8) | (p[s + 2] & 0xff);
        int e = Math.min(end, s + 3 + secLen - 4);
        int q = s + 8;
        while (q + 4 <= e) {
            int pmt = ((p[q + 2] & 0x1f) << 8) | (p[q + 3] & 0xff);
            if (pmt != 0 && pmt != 0x1fff) { pmtPid = pmt; return; }
            q += 4;
        }
    }

    private void parsePmt(byte[] p, int off, int end) {
        int ptr = p[off] & 0xff;
        int s = off + 1 + ptr;
        if (s + 12 > end || (p[s] & 0xff) != 0x02) return;
        int secLen = ((p[s + 1] & 0x0f) << 8) | (p[s + 2] & 0xff);
        int e = Math.min(end, s + 3 + secLen - 4);
        int pinfo = ((p[s + 10] & 0x0f) << 8) | (p[s + 11] & 0xff);
        int q = s + 12 + pinfo;
        while (q + 5 <= e) {
            int st = p[q] & 0xff;
            int epid = ((p[q + 1] & 0x1f) << 8) | (p[q + 2] & 0xff);
            int esinfo = ((p[q + 3] & 0x0f) << 8) | (p[q + 4] & 0xff);
            if (st == 0x1b) { videoPid = epid; return; }
            q += 5 + esinfo;
        }
    }

    private void scanNal(byte[] p, int off, int end, boolean pusi) {
        int i = off;
        if (pusi && i + 9 <= end) {
            int pesLen = ((p[i + 4] & 0xff) << 8) | (p[i + 5] & 0xff);
            i += 6 + pesLen;
        }
        while (i + 4 < end) {
            if (p[i] == 1 && p[i - 1] == 0 && p[i - 2] == 0) {
                int t = p[i + 1] & 0x1f;
                if (t == 5) { idr = true; return; }
                i += 3;
            } else {
                i++;
            }
        }
    }
}
