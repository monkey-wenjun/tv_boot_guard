package com.awen.tvguard;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 把电视切到指定的信号源（HDMI 3 = 接那台电脑的口）。
 *
 * 为什么是广播：这台海信（VIDAA / Jamdeo 中间件）自己的切源入口就是一条广播，
 * 从系统 APK 的 {@code com.hisense.hotel.HotelSourceManager} 里挖出来的：
 *
 * <pre>
 *   Intent i = new Intent("com.jamdeo.tv.policy.SILO_SWITCH_EVENT");
 *   i.putExtra("silo_input_src_id", &lt;源 id&gt;);
 *   sendBroadcast(i);
 * </pre>
 *
 * 实测（2026-10-03，真电视）：当前源 1281 → 发这条广播带 1283 → 电视立刻切到 HDMI 3。
 * 不需要任何权限。
 *
 * 目标源怎么定：先读海信自己的输入源清单
 * （{@code content://com.hisense.tv.inputs/inputs_data}，要求
 * {@code com.hisense.tv.aivirtualassistant.provider.ACCESS_DATA}，这是 normal 级权限），
 * 挑第一个"已连接的物理源"；读不到就用 {@link Config#TV_INPUT_FALLBACK_SOURCE_ID}。
 */
final class SourceSwitch {

    /** 电视内部的切源广播 */
    private static final String ACTION_SILO_SWITCH = "com.jamdeo.tv.policy.SILO_SWITCH_EVENT";
    private static final String EXTRA_SILO_SRC_ID = "silo_input_src_id";
    /** 输入源清单：一行，列 input_list 是一串 JSON */
    private static final Uri INPUTS_URI =
            Uri.parse("content://com.hisense.tv.inputs/inputs_data");

    private SourceSwitch() {
    }

    /** 切到"接着那台电脑"的信号源。认完字之后调这一句。 */
    static void toTargetSource(Context context) {
        int sourceId = resolveTargetSourceId(context);
        switchTo(context.getApplicationContext(), sourceId);
    }

    /** 直接切到某个源 id（大人手动切的时候用得上）。 */
    static void switchTo(Context context, int sourceId) {
        Intent intent = new Intent(ACTION_SILO_SWITCH);
        intent.putExtra(EXTRA_SILO_SRC_ID, sourceId);
        try {
            context.sendBroadcast(intent);
            Log.i(Config.TAG, "已切换到信号源 " + sourceId);
            Prefs.setStatus(context, "已切到信号源 " + sourceId);
        } catch (Exception e) {
            Log.w(Config.TAG, "切换信号源失败(" + sourceId + ")", e);
            Prefs.setStatus(context, "切换信号源失败: " + e);
        }
    }

    /** 已连接的物理源优先，查不到用配置里的兜底值。 */
    private static int resolveTargetSourceId(Context context) {
        Integer connected = firstConnectedPhysicalSource(context);
        if (connected != null) {
            return connected;
        }
        Log.i(Config.TAG, "读不到已连接的信号源, 用兜底值 " + Config.TV_INPUT_FALLBACK_SOURCE_ID);
        return Config.TV_INPUT_FALLBACK_SOURCE_ID;
    }

    /**
     * 清单里第一个 {@code is_connected=true} 且是物理源的 source_id。
     * 任何一步出问题都返回 null（调用方回落兜底值），不让切源这事儿失败。
     */
    private static Integer firstConnectedPhysicalSource(Context context) {
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(INPUTS_URI, null, null, null, null);
            if (cursor == null || !cursor.moveToFirst()) {
                return null;
            }
            int column = cursor.getColumnIndex("input_list");
            if (column < 0) {
                return null;
            }
            String raw = cursor.getString(column);
            if (raw == null || raw.isEmpty()) {
                return null;
            }
            JSONArray list = new JSONArray(raw);
            for (int i = 0; i < list.length(); i++) {
                // 注意：input_list 是「JSON 数组 + 元素又是一段转义过的 JSON 字符串」
                // （实测长得像 ["{\"input_name\":\"HDMI 3\",...}"]），所以不能
                // 直接 optJSONObject，要按字符串再 parse 一次。原来写成 optJSONObject
                // 的后果是一条都读不出来、静默落到兜底值。
                JSONObject item = toObject(list.opt(i));
                if (item == null) {
                    continue;
                }
                if (item.optBoolean("is_connected", false)
                        && item.optBoolean("is_physical_source", false)) {
                    int id = item.optInt("input_source_id", 0);
                    if (id != 0) {
                        Log.i(Config.TAG, "已连接的物理源: " + item.optString("input_name")
                                + " (" + id + ")");
                        return id;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(Config.TAG, "读输入源清单失败, 用兜底值", e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return null;
    }

    /** 元素可能是 JSONObject（有的固件给的就是对象），也可能是转义过的字符串。 */
    private static JSONObject toObject(Object element) {
        try {
            if (element instanceof JSONObject) {
                return (JSONObject) element;
            }
            if (element instanceof String) {
                return new JSONObject((String) element);
            }
        } catch (Exception e) {
            Log.w(Config.TAG, "输入源条目解析失败: " + element, e);
        }
        return null;
    }
}
