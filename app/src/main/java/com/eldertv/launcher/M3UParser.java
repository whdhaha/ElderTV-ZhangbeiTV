package com.eldertv.launcher;

import java.util.ArrayList;
import java.util.List;

/** 解析 M3U / M3U8 播放列表，提取频道名称与地址 */
public class M3UParser {

    public static List<Channel> parse(String text) {
        List<Channel> result = new ArrayList<>();
        if (text == null) return result;
        String[] lines = text.split("\\r?\\n");
        String pendingName = null;
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXTINF")) {
                int comma = line.indexOf(',');
                if (comma >= 0 && comma < line.length() - 1) {
                    pendingName = cleanName(line.substring(comma + 1));
                }
                continue;
            }
            if (line.startsWith("#")) continue; // 其它标签跳过

            // 兼容「频道名,http://...」的 TXT 订阅格式
            if (!line.startsWith("http://") && !line.startsWith("https://")) {
                int comma = line.indexOf(',');
                if (comma > 0 && comma < line.length() - 1) {
                    String maybeUrl = line.substring(comma + 1).trim();
                    if (maybeUrl.startsWith("http://") || maybeUrl.startsWith("https://")) {
                        pendingName = null;
                        result.add(Channel.live(cleanName(line.substring(0, comma)), maybeUrl));
                    }
                }
                continue;
            }

            // 非注释行即播放地址
            String url = line;
            String name = pendingName != null ? pendingName : "频道" + (result.size() + 1);
            pendingName = null;
            if (url.startsWith("http://") || url.startsWith("https://")) {
                result.add(Channel.live(name, url));
            }
        }
        return result;
    }

    private static String cleanName(String name) {
        // 去掉 tvg-logo 等残留、去掉括号里的画质标记，压缩空白
        name = name.replaceAll("\\s+", " ").trim();
        int idx = name.lastIndexOf('(');
        if (idx > 0 && name.endsWith(")")) {
            String tail = name.substring(idx);
            if (tail.matches("\\(\\d+p\\)|\\(\\d+p\\s*[A-Za-z]*\\)")) {
                name = name.substring(0, idx).trim();
            }
        }
        return name.isEmpty() ? "未命名频道" : name;
    }
}
