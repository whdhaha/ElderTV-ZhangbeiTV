package com.eldertv.launcher;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;

/**
 * 网络连通性判断：仅按系统网卡状态判断，不做外网探测。
 * 不把 NET_CAPABILITY_VALIDATED 作为硬条件，避免个别电视网络校验不通但直播可用时误报无网络。
 */
public final class NetworkHelper {
    private NetworkHelper() {}

    /** 系统网卡统一入口：仅用于自动扫描/巡检时避免明确无网卡空转 */
    public static boolean isOnline(Context context) {
        return isSystemOnline(context);
    }

    /** 仅检查系统网络接口 */
    public static boolean isSystemOnline(Context context) {
        if (context == null) return true;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            Network active = cm.getActiveNetwork();
            if (active == null) {
                // 部分老电视 getActiveNetwork() 恒为 null，退回 NetworkInfo 判断
                NetworkInfo info = cm.getActiveNetworkInfo();
                return info != null && info.isConnected();
            }
            NetworkCapabilities cap = cm.getNetworkCapabilities(active);
            if (cap != null) {
                return cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            NetworkInfo info = cm.getActiveNetworkInfo();
            return info == null || info.isConnected();
        } catch (Exception ignored) {
            return true; // 系统服务异常时不误报断网
        }
    }
}
