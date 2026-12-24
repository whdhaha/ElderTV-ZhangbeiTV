package com.eldertv.launcher;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class Channel implements Serializable {
    public String name;
    public String url;
    /** 自动修复时收集的备用线路，断网或主线路失效时可直接切换 */
    public List<String> backups = new ArrayList<>();

    public Channel() {}

    public Channel(String name, String url) {
        this.name = name;
        this.url = url;
    }

    public static Channel live(String name, String url) {
        return new Channel(name, url);
    }
}
