package com.awen.tvguard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.widget.ImageView;
import android.widget.LinearLayout;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * assets/mascot 里的吉祥物。
 *
 * 走 assets 而不是 res/drawable：构建脚本是裸 aapt2 compile + link，没有生成 R 类，
 * 全项目也没有一处 R.* 引用；认字数据（{@link HanziData}）就是同一套读法。
 *
 * 图片是纯色底的方块，卡片里贴着放就行；{@link #cutoutView} 会把底色抠掉，
 * 给半透明底板（角标）用 —— 不抠的话那块纯色底会比底板更不透明，反而更抢眼。
 */
public final class Mascot {

    /** 探头待机：角标、状态页 */
    public static final String PEAK = "mascot/peak.png";
    /** 答对欢呼：两个答题页 */
    public static final String CHEER = "mascot/cheer.png";
    /** 到点睡觉：提示页 */
    public static final String SLEEP = "mascot/sleep.png";
    /** 认字指读：认字页 */
    public static final String READ = "mascot/read.png";

    private static final Map<String, Bitmap> CACHE = new HashMap<>();
    /** 抠底时每个通道允许的误差：原图是纯色底，但降采样后轮廓会带一圈混色 */
    private static final int BACKGROUND_FUZZ = 24;
    /** 解码失败的图不再反复重试（角标每秒刷一次，别每次都去开一遍流） */
    private static final Set<String> MISSING = new HashSet<>();

    private Mascot() {
    }

    /** 按目标高度降采样解码；没有这张图就返回 null，调用方要能没有它也排版。 */
    public static Bitmap load(Context context, String name, int targetHeightPx) {
        return load(context, name, targetHeightPx, false);
    }

    private static Bitmap load(Context context, String name, int targetHeightPx, boolean cutout) {
        if (targetHeightPx <= 0 || MISSING.contains(name)) {
            return null;
        }
        String key = name + "@" + targetHeightPx + (cutout ? "#cutout" : "");
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Bitmap bitmap = decode(context, name, targetHeightPx);
        if (bitmap == null) {
            MISSING.add(name);
            return null;
        }
        if (cutout) {
            bitmap = cutoutBackground(bitmap);
        }
        CACHE.put(key, bitmap);
        return bitmap;
    }

    /**
     * 一个刚好 {@code heightPx} 高的吉祥物控件（宽按比例）。
     *
     * 图不在的时候返回一个 height=0 的 GONE 控件，调用方直接 addView 就行，
     * 不用自己判空 —— 少了三四处 if，也就少三四处漏判。
     */
    public static ImageView peakView(Context context, int heightPx) {
        return newView(context, PEAK, heightPx);
    }

    public static ImageView newView(Context context, String name, int heightPx) {
        return newView(context, name, heightPx, false);
    }

    /** 底色抠成透明的版本，给半透明底板（角标）用。 */
    public static ImageView cutoutView(Context context, String name, int heightPx) {
        return newView(context, name, heightPx, true);
    }

    private static ImageView newView(Context context, String name, int heightPx, boolean cutout) {
        ImageView view = new ImageView(context);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, heightPx);
        view.setLayoutParams(params);
        view.setAdjustViewBounds(true);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap bitmap = load(context, name, heightPx, cutout);
        if (bitmap == null) {
            view.setVisibility(android.view.View.GONE);
            params.height = 0;
            return view;
        }
        view.setImageBitmap(bitmap);
        // 圆角卡片里贴着放，稍微留点气口
        view.setPadding(0, 0, Math.round(heightPx * 0.12f), 0);
        return view;
    }

    /**
     * 把纯色底抠掉：从四边往里漫，和边缘同色的像素置为透明。
     *
     * 只从边缘起漫，所以图形内部同色的块（例如图腾似的眼珠底色）不会被误伤。
     */
    private static Bitmap cutoutBackground(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        Bitmap bitmap = source.copy(Bitmap.Config.ARGB_8888, true);
        if (bitmap == null) {
            return source;
        }
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        int background = pixels[0];
        boolean[] queued = new boolean[pixels.length];
        int[] stack = new int[pixels.length];
        int top = 0;
        for (int x = 0; x < width; x++) {
            top = push(pixels, queued, stack, top, background, x);
            top = push(pixels, queued, stack, top, background, (height - 1) * width + x);
        }
        for (int y = 0; y < height; y++) {
            top = push(pixels, queued, stack, top, background, y * width);
            top = push(pixels, queued, stack, top, background, y * width + width - 1);
        }
        while (top > 0) {
            int index = stack[--top];
            pixels[index] = 0;
            int x = index % width;
            int y = index / width;
            if (x > 0) {
                top = push(pixels, queued, stack, top, background, index - 1);
            }
            if (x + 1 < width) {
                top = push(pixels, queued, stack, top, background, index + 1);
            }
            if (y > 0) {
                top = push(pixels, queued, stack, top, background, index - width);
            }
            if (y + 1 < height) {
                top = push(pixels, queued, stack, top, background, index + width);
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }

    /** 还没入队、且和底板同色（容差内，边缘抗锯齿会有一圈偏亮的过渡像素）才入队。 */
    private static int push(int[] pixels, boolean[] queued, int[] stack, int top,
            int background, int index) {
        if (queued[index] || !sameColor(pixels[index], background)) {
            return top;
        }
        queued[index] = true;
        stack[top++] = index;
        return top;
    }

    private static boolean sameColor(int color, int other) {
        return Math.abs(((color >> 16) & 0xFF) - ((other >> 16) & 0xFF)) <= BACKGROUND_FUZZ
                && Math.abs(((color >> 8) & 0xFF) - ((other >> 8) & 0xFF)) <= BACKGROUND_FUZZ
                && Math.abs((color & 0xFF) - (other & 0xFF)) <= BACKGROUND_FUZZ;
    }

    private static Bitmap decode(Context context, String name, int targetHeightPx) {
        int sampleSize = sampleSizeFor(context, name, targetHeightPx);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize;
        InputStream stream = null;
        try {
            stream = context.getAssets().open(name);
            return BitmapFactory.decodeStream(stream, null, options);
        } catch (Exception e) {
            return null;
        } finally {
            close(stream);
        }
    }

    private static int sampleSizeFor(Context context, String name, int targetHeightPx) {
        InputStream stream = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            stream = context.getAssets().open(name);
            BitmapFactory.decodeStream(stream, null, bounds);
            int sample = 1;
            while (bounds.outHeight / (sample * 2) >= targetHeightPx) {
                sample *= 2;
            }
            return sample;
        } catch (Exception e) {
            return 1;
        } finally {
            close(stream);
        }
    }

    private static void close(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // 只读 asset，关不掉也没什么后果
        }
    }
}
