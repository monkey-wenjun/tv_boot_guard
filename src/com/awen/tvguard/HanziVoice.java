package com.awen.tvguard;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * 读音：音频由服务端合成（豆包），这里只负责下载到应用缓存 + 播放。
 *
 * 下载一次就留在缓存里，之后断网也能放；服务端那边同样按字缓存，同一个字只花钱一次。
 * 服务器没配 / 连不上时返回 false，认字页就当没有读音，不影响认字流程。
 */
final class HanziVoice {

    private static final int TIMEOUT_MS = 8000;
    /** 整句第一次合成比单字慢（服务端要等豆包），给 20 秒，别让"句子没下到"成常态 */
    private static final int SENTENCE_AUDIO_TIMEOUT_MS = 20000;
    /** 造句要等大模型，给它宽松点（首次冷启动可能 3~8 秒） */
    private static final int SENTENCE_TIMEOUT_MS = 25000;
    private static MediaPlayer player;
    /** intro（字 + 例句）正在播：这期间不许笔名来抢播放器 */
    private static volatile boolean introPlaying;
    /**
     * 每次 {@link #stop()} 递增。
     *
     * 下载要几秒（超时 8 秒），这几秒里页面可能已经收掉了；回来后发现编号变了就不再起播,
     * 否则上一段没念完的声音会盖到下一个页面上（认字页 → 答题页就是这么串音的）。
     */
    private static volatile long generation;
    /**
     * 当前这段声音是哪个页面起的。
     *
     * 播放器是全应用共用的静态 MediaPlayer，而切页顺序是"下一页 onResume → 上一页 onDestroy"，
     * 上一页要是无条件 stop() 就会把下一页刚起播的语音掐死，所以只许页面收自己的声音。
     */
    private static volatile Context owner;

    /**
     * 最近一次读音的状态，给状态页 / 云端上报看：正常 / 没配云端 / HTTP 403 / 下载出错 /
     * 播放失败。以前这条链路失败是"静音降级"的，电视上一个字都不念，家长和肉眼都看不出
     * 到底是没网、没口令还是 COS/TTS 挂了 —— 现在把原因留在明面上。
     */
    private static volatile String lastStatus = "还没用过";

    static String lastStatus() {
        return lastStatus;
    }

    /**
     * 状态页/上报用的说法：这次进程还没播过、但本地有缓存，就算正常 ——
     * 否则家长一开电视看到"还没用过"会以为读音又坏了。
     */
    static String statusText(Context context) {
        if ("还没用过".equals(lastStatus) && cachedCount(context) > 0) {
            return "正常";
        }
        return lastStatus;
    }

    /** 本地已经缓存的读音文件数（状态页用来判断"是没配好还是根本没缓存"） */
    static int cachedCount(Context context) {
        File dir = new File(context.getCacheDir(), "voice");
        File[] files = dir.listFiles();
        if (files == null) {
            return 0;
        }
        int count = 0;
        for (File file : files) {
            if (file.getName().endsWith(".wav") && file.length() > 0) {
                count++;
            }
        }
        return count;
    }

    static boolean introPlaying() {
        return introPlaying;
    }

    /**
     * 取这个字的例句（服务端 /api/sentence，format=text 那套约定）。
     * 没配服务器/取不到就返回空串，认字页照常显示字与笔顺。
     */
    static String sentence(Context context, String word) {
        String base = Prefs.cloudUrl(context);
        String token = Prefs.cloudToken(context);
        if (base == null || base.isEmpty() || token == null || token.isEmpty()
                || word == null || word.isEmpty()) {
            return "";
        }
        HttpURLConnection connection = null;
        try {
            String url = base.replaceAll("/+$", "") + "/api/sentence?format=text&w="
                    + URLEncoder.encode(word, "UTF-8");
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(SENTENCE_TIMEOUT_MS);
            connection.setRequestProperty("X-TvGuard-Token", token);
            if (connection.getResponseCode() != 200) {
                return "";
            }
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(connection.getInputStream(), "UTF-8"))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("sentence=")) {
                        return line.substring("sentence=".length()).trim();
                    }
                }
            }
        } catch (Throwable t) {
            Log.i(Config.TAG, "取造句失败: " + t);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
        return "";
    }

    /** 先读这个字，再读整句（句子为空就只读字） */
    static boolean play(Context context, String word, String sentence) {
        return play(context, word, sentence, null);
    }

    /** 同上，全部读完（或读不了）后回调 onDone —— 认字页用它来"念完再开始写" */
    static boolean play(Context context, String word, String sentence, Runnable onDone) {
        if (onDone != null) {
            introPlaying = true;
        }
        final long gen = generation;
        owner = context;
        File wordFile = download(context, "w", word);
        if (wordFile == null) {
            introPlaying = false;
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
            return false;
        }
        File sentenceFile = sentence == null || sentence.isEmpty()
                ? null : download(context, "text", sentence, SENTENCE_AUDIO_TIMEOUT_MS);
        if (gen != generation) {
            // 下载这几秒里页面把声音收掉了：这一段就别起播了（也不回调，链条到此为止）
            Log.i(Config.TAG, "读音已被收掉，放弃播放: " + word);
            introPlaying = false;
            return false;
        }
        owner = context;
        Log.i(Config.TAG, "读音文件: " + wordFile.length() + "B"
                + (sentence == null || sentence.isEmpty()
                        ? "" : (sentenceFile == null ? "，句子没下到" : "，句 " + sentenceFile.length() + "B")));
        final Runnable done = new Runnable() {
            @Override
            public void run() {
                introPlaying = false;
                if (onDone != null) {
                    onDone.run();
                }
            }
        };
        playFiles(wordFile, sentenceFile, onDone == null ? null : done);
        return true;
    }

    static void stop() {
        releasePlayer();
        // 播报被收掉了就得把"还在念"抹掉：留着它，后面的笔名会一直不敢出声
        introPlaying = false;
        owner = null;
    }

    /** 页面收场时用：只收自己起的声音，别把已经接班的下一页一起掐了 */
    static void stopFor(Context page) {
        if (owner == page) {
            stop();
        }
    }

    private static void releasePlayer() {
        generation++;
        if (player != null) {
            try {
                player.stop();
            } catch (Throwable ignored) {
            }
            player.release();
            player = null;
        }
    }

    private static File download(Context context, String key, String value) {
        return download(context, key, value, TIMEOUT_MS);
    }

    private static File download(Context context, String key, String value, int readTimeoutMs) {
        String base = Prefs.cloudUrl(context);
        String token = Prefs.cloudToken(context);
        if (base == null || base.isEmpty() || token == null || token.isEmpty()) {
            lastStatus = "没配云端";
            return null;
        }
        if (value == null || value.isEmpty()) {
            return null;
        }
        File dir = new File(context.getCacheDir(), "voice");
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        // 名字带 v2：服务端现在给的是 WAV，别复用本地旧的 MP3 缓存
        String name = "v2-" + Integer.toHexString((key + "|" + value).hashCode()) + ".wav";
        File file = new File(dir, name);
        if (file.length() > 0) {
            lastStatus = "正常";   // 本地已有：不下载也算读音正常
            return file;
        }
        File temp = new File(dir, name + ".part");
        try {
            String url = base.replaceAll("/+$", "") + "/api/voice?"
                    + key + "=" + URLEncoder.encode(value, "UTF-8");
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(readTimeoutMs);
            connection.setRequestProperty("X-TvGuard-Token", token);
            int code = connection.getResponseCode();
            if (code != 200) {
                lastStatus = "HTTP " + code;
                Log.i(Config.TAG, "读音下载失败 HTTP " + code + "（" + value + "）");
                return null;
            }
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(temp)) {
                byte[] buf = new byte[8192];
                int read;
                while ((read = in.read(buf)) > 0) {
                    out.write(buf, 0, read);
                }
            }
            if (!temp.renameTo(file)) {
                lastStatus = "缓存写入失败";
                return null;
            }
            lastStatus = "正常";
            return file;
        } catch (Throwable t) {
            lastStatus = "下载出错";
            Log.i(Config.TAG, "读音下载出错: " + t);
            return null;
        } finally {
            if (temp.exists()) {
                temp.delete();
            }
        }
    }

    private static void playFiles(File first, final File second, final Runnable onDone) {
        releasePlayer();
        try {
            player = new MediaPlayer();
            player.setDataSource(first.getAbsolutePath());
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    if (second != null) {
                        // 换一个全新的 MediaPlayer 播第二段：某些电视 ROM 上
                        // 同一个实例 reset() 之后再 setDataSource 会直接不响
                        try {
                            MediaPlayer next = new MediaPlayer();
                            next.setDataSource(second.getAbsolutePath());
                            next.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                                @Override
                                public void onCompletion(MediaPlayer done) {
                                    if (onDone != null) {
                                        new Handler(Looper.getMainLooper()).post(onDone);
                                    }
                                }
                            });
                            next.prepare();
                            next.start();
                            player = next;   // 交给 stop() 管
                            Log.i(Config.TAG, "接着读例句");
                            return;
                        } catch (Throwable t) {
                            Log.i(Config.TAG, "读句子失败: " + t);
                        }
                    }
                    if (onDone != null) {
                        new Handler(Looper.getMainLooper()).post(onDone);
                    }
                }
            });
            player.prepare();
            player.start();
        } catch (Throwable t) {
            lastStatus = "播放失败";
            Log.i(Config.TAG, "播放失败: " + t);
            stop();
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
        }
    }
}
