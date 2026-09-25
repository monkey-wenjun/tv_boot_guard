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
    /** 造句要等大模型，给它宽松点（首次冷启动可能 3~8 秒） */
    private static final int SENTENCE_TIMEOUT_MS = 25000;
    private static MediaPlayer player;
    /** intro（字 + 例句）正在播：这期间不许笔名来抢播放器 */
    private static volatile boolean introPlaying;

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
        File wordFile = download(context, "w", word);
        if (wordFile == null) {
            introPlaying = false;
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
            return false;
        }
        File sentenceFile = sentence == null || sentence.isEmpty()
                ? null : download(context, "text", sentence);
        Log.i(Config.TAG, "读音文件: 字 " + wordFile.length() + "B"
                + (sentenceFile == null ? "，句子没下到" : "，句 " + sentenceFile.length() + "B"));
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
        String base = Prefs.cloudUrl(context);
        String token = Prefs.cloudToken(context);
        if (base == null || base.isEmpty() || token == null || token.isEmpty()
                || value == null || value.isEmpty()) {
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
            return file;   // 本地已有
        }
        File temp = new File(dir, name + ".part");
        try {
            String url = base.replaceAll("/+$", "") + "/api/voice?"
                    + key + "=" + URLEncoder.encode(value, "UTF-8");
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setRequestProperty("X-TvGuard-Token", token);
            int code = connection.getResponseCode();
            if (code != 200) {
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
                return null;
            }
            return file;
        } catch (Throwable t) {
            Log.i(Config.TAG, "读音下载出错: " + t);
            return null;
        } finally {
            if (temp.exists()) {
                temp.delete();
            }
        }
    }

    private static void playFiles(File first, final File second, final Runnable onDone) {
        stop();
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
            Log.i(Config.TAG, "播放失败: " + t);
            stop();
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
        }
    }
}
