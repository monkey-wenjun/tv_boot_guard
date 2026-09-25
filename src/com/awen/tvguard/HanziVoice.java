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
    private static MediaPlayer player;

    /** 先读这个字，再读整句（句子为空就只读字） */
    static boolean play(Context context, String word, String sentence) {
        return play(context, word, sentence, null);
    }

    /** 同上，全部读完（或读不了）后回调 onDone —— 认字页用它来"念完再开始写" */
    static boolean play(Context context, String word, String sentence, Runnable onDone) {
        File wordFile = download(context, "w", word);
        if (wordFile == null) {
            if (onDone != null) {
                new Handler(Looper.getMainLooper()).post(onDone);
            }
            return false;
        }
        File sentenceFile = sentence == null || sentence.isEmpty()
                ? null : download(context, "text", sentence);
        playFiles(wordFile, sentenceFile, onDone);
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
        String name = Integer.toHexString((key + "|" + value).hashCode()) + ".mp3";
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
                        try {
                            mp.reset();
                            mp.setDataSource(second.getAbsolutePath());
                            mp.start();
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
