package com.dev.iptv;

/** 一个频道。字段全部来自 m3u 的 EXTINF,不做任何猜测性归类。 */
public class Channel {
    public final String name;
    public final String url;
    /** group-title 属性,可能为空;仅用于列表里的分组标题,不影响顺序。 */
    public final String group;
    /** catchup-source 模板,可能为 null。 */
    public final String catchupSource;

    public Channel(String name, String url, String group, String catchupSource) {
        this.name = name;
        this.url = url;
        this.group = group == null ? "" : group;
        this.catchupSource = catchupSource;
    }

    /** 用作本地配置的 key(按 URL,不按台名,名单变了也不失效)。 */
    public String key() {
        return Integer.toHexString(url.hashCode());
    }

    public String catchup(long startSec, long stopSec) {
        String a = Time.stamp(startSec);
        String b = Time.stamp(stopSec);
        if (catchupSource != null && catchupSource.length() > 0) {
            return catchupSource.replace("{utc:YmdHMS}", a).replace("{utcend:YmdHMS}", b);
        }
        // 列表没给模板时退回网关的默认回看路径
        return url + "/catchup?playseek=" + a + "-" + b;
    }
}
