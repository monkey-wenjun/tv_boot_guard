package com.awen.tvguard;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 一个字在认字页要用的全部信息: 拼音(带声调) + 笔画名 + 笔顺图形。
 *
 * 数据是构建时生成的 assets/hanzi/&lt;码点十六进制&gt;.json (见 tools/hanzi/)：
 *   · 笔顺图形来自 makemeahanzi (Arphic Public License)
 *   · 拼音与笔画名来自 cnchar / cnchar-order (MIT)
 *
 * 一个字的文件只有 2~3KB, 所以按需读一个, 不用在启动时解析大表。
 */
final class HanziData {

    /** 拼音，带声调符号，例如 hǎo */
    final String pinyin;
    /** 声调：1~4，0 表示轻声 */
    final int tone;
    /** 笔画名，与笔顺一一对应，例如 撇点/撇/横/横撇/竖钩/横 */
    final String[] strokeNames;
    /** 每笔的轮廓路径（SVG path 数据，1024×1024 坐标系，y 轴向上） */
    final String[] paths;
    /** 每笔的中线：[[x,y],…]，动画沿它推进 */
    final float[][][] medians;

    private HanziData(String pinyin, int tone, String[] strokeNames, String[] paths,
                      float[][][] medians) {
        this.pinyin = pinyin;
        this.tone = tone;
        this.strokeNames = strokeNames;
        this.paths = paths;
        this.medians = medians;
    }

    int strokeCount() {
        return paths.length;
    }

    /** 读不到数据就返回 null（认字页退回只显示大字） */
    static HanziData load(Context context, String word) {
        if (word == null || word.isEmpty()) {
            return null;
        }
        String asset = "hanzi/" + Integer.toHexString(word.codePointAt(0)) + ".json";
        try (InputStream in = context.getAssets().open(asset)) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) > 0) {
                buf.write(chunk, 0, read);
            }
            JSONObject json = new JSONObject(new String(buf.toByteArray(), "UTF-8"));

            JSONArray nameArray = json.optJSONArray("s");
            String[] names = new String[nameArray == null ? 0 : nameArray.length()];
            for (int i = 0; i < names.length; i++) {
                // 有些笔画名是两种写法用 | 并列（横撇|横钩），只留第一种
                names[i] = nameArray.optString(i, "").split("\\|")[0];
            }

            JSONArray pathArray = json.optJSONArray("d");
            String[] paths = new String[pathArray == null ? 0 : pathArray.length()];
            for (int i = 0; i < paths.length; i++) {
                paths[i] = pathArray.optString(i, "");
            }

            JSONArray medianArray = json.optJSONArray("m");
            float[][][] medians = new float[paths.length][][];
            for (int i = 0; i < paths.length; i++) {
                JSONArray points = medianArray == null ? null : medianArray.optJSONArray(i);
                int count = points == null ? 0 : points.length();
                medians[i] = new float[count][2];
                for (int j = 0; j < count; j++) {
                    JSONArray point = points.optJSONArray(j);
                    medians[i][j][0] = (float) (point == null ? 0 : point.optDouble(0));
                    medians[i][j][1] = (float) (point == null ? 0 : point.optDouble(1));
                }
            }
            return new HanziData(json.optString("p", ""), json.optInt("t", 0), names, paths, medians);
        } catch (Throwable t) {
            Log.i(Config.TAG, "没有 " + word + " 的笔顺数据（" + asset + "）");
            return null;
        }
    }

    static String toneName(int tone) {
        switch (tone) {
            case 1:
                return "第一声";
            case 2:
                return "第二声";
            case 3:
                return "第三声";
            case 4:
                return "第四声";
            default:
                return "轻声";
        }
    }
}
