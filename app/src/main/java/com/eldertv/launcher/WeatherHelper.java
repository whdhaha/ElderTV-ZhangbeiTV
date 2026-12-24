package com.eldertv.launcher;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 首页城市与天气：后台静默获取，不占前台、不弹权限、不阻塞遥控器操作。
 * 数据源为免密钥的 Open-Meteo 天气与地理编码接口；失败时显示城市名或上次成功结果。
 */
public class WeatherHelper {
    private static final String PREF = "eldertv_prefs";
    private static final String KEY_CITY = "weather_city";
    private static final String KEY_LAT = "weather_lat_v2";
    private static final String KEY_LON = "weather_lon_v2";
    private static final String KEY_TEXT = "weather_text";
    private static final String KEY_LAST_OK = "weather_last_ok";
    public static final String DEFAULT_CITY = "沈阳";

    /** 常用城市精确坐标：避免同名小村/乡镇被地理编码误命中（如「大连」搜到福建龙岩的小村） */
    private static final Map<String, double[]> CITY_COORDS = new HashMap<>();
    static {
        CITY_COORDS.put("大连", new double[]{38.91427, 121.61468});
        CITY_COORDS.put("沈阳", new double[]{41.79222, 123.43278});
        CITY_COORDS.put("北京", new double[]{39.9042, 116.4074});
        CITY_COORDS.put("上海", new double[]{31.2304, 121.4737});
        CITY_COORDS.put("天津", new double[]{39.3434, 117.3616});
        CITY_COORDS.put("重庆", new double[]{29.5630, 106.5516});
        CITY_COORDS.put("广州", new double[]{23.1291, 113.2644});
        CITY_COORDS.put("深圳", new double[]{22.5431, 114.0579});
        CITY_COORDS.put("成都", new double[]{30.5728, 104.0668});
        CITY_COORDS.put("杭州", new double[]{30.2741, 120.1551});
        CITY_COORDS.put("南京", new double[]{32.0603, 118.7969});
        CITY_COORDS.put("武汉", new double[]{30.5928, 114.3055});
        CITY_COORDS.put("西安", new double[]{34.3416, 108.9398});
        CITY_COORDS.put("哈尔滨", new double[]{45.8038, 126.5349});
        CITY_COORDS.put("长春", new double[]{43.8171, 125.3235});
        CITY_COORDS.put("鞍山", new double[]{41.1089, 122.9908});
        CITY_COORDS.put("抚顺", new double[]{41.8385, 123.9629});
        CITY_COORDS.put("锦州", new double[]{41.0953, 121.1186});
        CITY_COORDS.put("营口", new double[]{40.6666, 122.2370});
        CITY_COORDS.put("盘锦", new double[]{41.1246, 122.0710});
        CITY_COORDS.put("丹东", new double[]{40.1190, 124.3838});
        CITY_COORDS.put("本溪", new double[]{41.3090, 123.7651});
        CITY_COORDS.put("阜新", new double[]{42.0227, 121.6701});
        CITY_COORDS.put("辽阳", new double[]{41.2586, 123.1780});
        CITY_COORDS.put("铁岭", new double[]{42.2215, 123.8410});
        CITY_COORDS.put("青岛", new double[]{36.0671, 120.3826});
        CITY_COORDS.put("济南", new double[]{36.6512, 117.1201});
        CITY_COORDS.put("郑州", new double[]{34.7466, 113.6254});
        CITY_COORDS.put("长沙", new double[]{28.2282, 112.9388});
        CITY_COORDS.put("合肥", new double[]{31.8206, 117.2272});
        CITY_COORDS.put("福州", new double[]{26.0745, 119.2965});
        CITY_COORDS.put("厦门", new double[]{24.4798, 118.0894});
        CITY_COORDS.put("昆明", new double[]{25.0389, 102.7183});
        CITY_COORDS.put("贵阳", new double[]{26.6470, 106.6302});
        CITY_COORDS.put("南宁", new double[]{22.8170, 108.3665});
        CITY_COORDS.put("太原", new double[]{37.8706, 112.5489});
        CITY_COORDS.put("石家庄", new double[]{38.0428, 114.5149});
        CITY_COORDS.put("兰州", new double[]{36.0611, 103.8343});
        CITY_COORDS.put("乌鲁木齐", new double[]{43.8256, 87.6168});
        CITY_COORDS.put("呼和浩特", new double[]{40.8426, 111.7492});
        CITY_COORDS.put("银川", new double[]{38.4872, 106.2309});
        CITY_COORDS.put("西宁", new double[]{36.6171, 101.7782});
        CITY_COORDS.put("海口", new double[]{20.0440, 110.1999});
        CITY_COORDS.put("三亚", new double[]{18.2528, 109.5119});
        CITY_COORDS.put("拉萨", new double[]{29.6525, 91.1721});
        CITY_COORDS.put("南昌", new double[]{28.6829, 115.8582});
        CITY_COORDS.put("苏州", new double[]{31.2989, 120.5853});
        CITY_COORDS.put("宁波", new double[]{29.8683, 121.5440});
        CITY_COORDS.put("无锡", new double[]{31.4912, 120.3119});
        CITY_COORDS.put("烟台", new double[]{37.4638, 121.4479});
        CITY_COORDS.put("潍坊", new double[]{36.7078, 119.1613});
        CITY_COORDS.put("唐山", new double[]{39.6304, 118.1802});
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean running = false;
    private long lastRequest = 0;
    private String lastCity;

    public WeatherHelper(Context context) {
        this.context = context.getApplicationContext();
        this.lastCity = getCity(context);
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static String getCity(Context c) {
        String city = sp(c).getString(KEY_CITY, "");
        return TextUtils.isEmpty(city) ? DEFAULT_CITY : city.trim();
    }

    public static void setCity(Context c, String city) {
        String clean = TextUtils.isEmpty(city) ? DEFAULT_CITY : city.trim();
        SharedPreferences.Editor ed = sp(c).edit();
        if (!clean.equals(getCity(c))) {
            ed.remove(KEY_LAT).remove(KEY_LON).remove(KEY_TEXT).remove(KEY_LAST_OK);
        }
        ed.putString(KEY_CITY, clean).apply();
    }

    public static String getCachedText(Context c) {
        String text = sp(c).getString(KEY_TEXT, "");
        return TextUtils.isEmpty(text) ? getCity(c) : text;
    }

    /** 显示缓存，并按需后台刷新（最小间隔 10 分钟） */
    public void showAndRefresh(TextView target, boolean force) {
        String city = getCity(context);
        boolean cityChanged = !city.equals(lastCity);
        lastCity = city;
        target.setText(getCachedText(context));
        long now = System.currentTimeMillis();
        if (!force && !cityChanged && now - lastRequest < 10 * 60 * 1000L) return;
        lastRequest = now;
        refresh(target);
    }

    public void refresh(TextView target) {
        if (running) return;
        running = true;
        final String city = getCity(context);
        final String cached = getCachedText(context);
        new Thread(() -> {
            String text = null;
            try {
                double[] ll = resolveCoords(city);
                if (ll != null) {
                    String json = fetch("https://api.open-meteo.com/v1/forecast?latitude="
                            + ll[0] + "&longitude=" + ll[1]
                            + "&current=temperature_2m,weather_code&timezone=Asia%2FShanghai");
                    if (!TextUtils.isEmpty(json)) {
                        JSONObject cur = new JSONObject(json).getJSONObject("current");
                        double temp = cur.getDouble("temperature_2m");
                        int code = cur.getInt("weather_code");
                        text = city + "  ·  " + describe(code) + "  "
                                + String.format(Locale.CHINA, "%.0f℃", temp);
                    }
                }
            } catch (Exception ignored) {
            }
            final String result = text;
            main.post(() -> {
                running = false;
                if (!TextUtils.isEmpty(result)) {
                    sp(context).edit().putString(KEY_TEXT, result)
                            .putLong(KEY_LAST_OK, System.currentTimeMillis()).apply();
                    target.setText(result);
                } else {
                    target.setText(cached);
                }
            });
        }).start();
    }

    /** 城市名 → 经纬度，缓存到 SharedPreferences */
    private double[] resolveCoords(String city) {
        SharedPreferences prefs = sp(context);
        double lat = prefs.getFloat(KEY_LAT, Float.NaN);
        double lon = prefs.getFloat(KEY_LON, Float.NaN);
        if (!Double.isNaN(lat) && !Double.isNaN(lon)) return new double[]{lat, lon};
        double[] known = CITY_COORDS.get(city);
        if (known != null) {
            prefs.edit().putFloat(KEY_LAT, (float) known[0]).putFloat(KEY_LON, (float) known[1]).apply();
            return known;
        }
        try {
            String url = "https://geocoding-api.open-meteo.com/v1/search?name="
                    + URLEncoder.encode(city, "UTF-8") + "&count=20&language=zh&format=json";
            String json = fetch(url);
            if (TextUtils.isEmpty(json)) return null;
            JSONArray results = new JSONObject(json).getJSONArray("results");
            if (results.length() == 0) return null;
            // 同名地点按人口挑最大的（城市级），避免命中同名小村
            JSONObject best = null;
            long bestPop = -1;
            for (int i = 0; i < results.length(); i++) {
                JSONObject r = results.getJSONObject(i);
                long pop = r.optLong("population", -1);
                if (pop > bestPop) {
                    bestPop = pop;
                    best = r;
                }
            }
            if (best == null) return null;
            lat = best.getDouble("latitude");
            lon = best.getDouble("longitude");
            prefs.edit().putFloat(KEY_LAT, (float) lat).putFloat(KEY_LON, (float) lon).apply();
            return new double[]{lat, lon};
        } catch (Exception e) {
            return null;
        }
    }

    private static String fetch(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(7000);
            conn.setReadTimeout(7000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ElderTV/1.0");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 400) return null;
            BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
                if (sb.length() > 20000) break;
            }
            reader.close();
            return sb.toString();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** WMO 天气代码 → 中文简述 */
    private static String describe(int code) {
        if (code == 0) return "晴";
        if (code == 1) return "少云";
        if (code == 2) return "多云";
        if (code == 3) return "阴";
        if (code == 45 || code == 48) return "雾";
        if (code >= 51 && code <= 57) return "毛毛雨";
        if (code >= 61 && code <= 67) return code >= 65 ? "大雨" : "小雨";
        if (code >= 71 && code <= 77) return code >= 75 ? "大雪" : "小雪";
        if (code >= 80 && code <= 82) return "阵雨";
        if (code == 85 || code == 86) return "阵雪";
        if (code >= 95) return "雷阵雨";
        return "多云";
    }
}
