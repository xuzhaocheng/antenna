package com.dev.iptv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 只按 m3u 规范解析:不筛频道、不改顺序、不按台名猜分组。 */
public final class PlaylistParser {

    private static final Pattern ATTR = Pattern.compile("([A-Za-z0-9_-]+)=\"([^\"]*)\"");

    public static List<Channel> parse(String text) {
        List<Channel> out = new ArrayList<Channel>();
        Map<String, String> attrs = null;
        String display = null;
        String extgrp = null;
        for (String raw : text.split("\r?\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXTINF")) {
                attrs = new HashMap<String, String>();
                Matcher m = ATTR.matcher(line);
                while (m.find()) attrs.put(m.group(1).toLowerCase(), m.group(2));
                int comma = line.lastIndexOf(',');
                display = comma >= 0 ? line.substring(comma + 1).trim() : "";
            } else if (line.startsWith("#EXTGRP")) {
                int c = line.indexOf(':');
                extgrp = c >= 0 ? line.substring(c + 1).trim() : null;
            } else if (!line.startsWith("#") && attrs != null) {
                String name = attrs.get("tvg-name");
                if (name == null || name.trim().isEmpty()) name = display;
                String group = attrs.get("group-title");
                if ((group == null || group.trim().isEmpty()) && extgrp != null) group = extgrp;
                out.add(new Channel(name, line, group, attrs.get("catchup-source")));
                attrs = null;
                display = null;
                extgrp = null;
            }
        }
        return out;
    }

    private PlaylistParser() { }
}
