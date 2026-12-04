package com.dev.iptv;

import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.SurfaceHolder;

/** 一层很薄的 MediaPlayer 包装:换台就重建实例,回调带代数防串台。 */
public class PlayerCtl {

    public interface Cb {
        void onStarted(int width, int height);
        void onFirstFrame();
        void onError(String message);
        void onEnded();
        /** 701/702:起播后如果立刻进入缓冲,说明 start 太早。 */
        void onBuffering(boolean start);
        void onBitrate(int kbps);
    }

    private static final String TAG = "IPTV";
    private final Handler main = new Handler(Looper.getMainLooper());
    /** 调试:MediaPlayer 调用顺序 0=当前(先 setDisplay 再 setDataSource) 1=先 dataSource 后 display 2=prepared 后再 display */
    public static int ORDER = 0;

    /** 调试:视频缩放模式。-1=不设, 1=SCALE_TO_FIT(拉伸), 2=WITH_CROPPING(保持比例裁切)。 */
    public static int SCALE_MODE = -1;

    /** 调试:1 = 逐个尝试 setParameter(5990..6030),观察海思对哪些 key 有反应。 */
    public static int SP_PROBE = 0;

    /** 调试:1 = 播放中每 3 秒依次 setParameter(6000..6012, 1),观察画面比例是否变化。 */
    public static int ASPECT_PROBE = 0;

    /** 非 16:9 的台是否自动铺满(海思 6009 显示模式,实测为放大裁切、不变形)。 */
    public static boolean FULLSCREEN_SD = true;

    /** 调试:自动扫 key,配合 logcat 分析(不依赖肉眼)。 */
    public static boolean SCAN = false;

    /** 调试:prepare 之前设置单个 key,用来观察 BufferConfig 是否变化。 */
    public static int PREKEY = -1;
    public static int PREVAL = 1;

    /** 701 后的自救方式:0=不救(走重开流), 1=pause+start, 2=seekTo 当前位置。 */
    public static int REVIVE = 1;

    /** 701 后延迟多久再做自救(让缓冲先攒一点)。 */
    public static int REVIVE_DELAY = 0;

    /** 1=prepare 后不 start,只观察 onInfo 事件序列。 */
    public static int NO_START = 0;

    /** 实验:非 null 时改用 FileDescriptor 作为数据源,而不是 URL。 */
    public static android.os.ParcelFileDescriptor FD_SOURCE = null;
    /** FD 数据源的可读长度(0 表示到结尾)。 */
    public static long FD_LENGTH = 0;

    private MediaPlayer mp;
    private int gen;

    /** 预热模式:prepare 完成后不 start,等 promote() 接管。 */
    private volatile boolean preloadMode;
    private volatile boolean preloadReady;
    private Cb preCb;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private long openedAt;

    public void open(final SurfaceHolder holder, final String url, final Cb cb) {
        open(holder, url, 0, cb);
    }

    /** TextureView 路线:直接把 Surface 交给 MediaPlayer,画面不再走硬件视频层。 */
    public void open(final android.view.Surface surface, final String url, final int delayMs, final Cb cb) {
        openInternal(null, surface, url, delayMs, cb);
    }

    /** delayMs > 0:prepare 完先等一会儿再 start,给 open-GOP 频道攒缓冲。 */
    public void open(final SurfaceHolder holder, final String url, final int delayMs, final Cb cb) {
        openInternal(holder, null, url, delayMs, cb);
    }

    private void openInternal(final SurfaceHolder holder, final android.view.Surface surface, final String url, final int delayMs, final Cb cb) {
        stop();
        if (mp != null) { try { mp.reset(); } catch (Throwable ignored) { } }
        final int g = ++gen;
        openedAt = android.os.SystemClock.elapsedRealtime();
        Log.i(TAG, "open " + url);
        if (mp == null) mp = new MediaPlayer();
        mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            public void onCompletion(MediaPlayer p) {
                Log.i(TAG, "mp completion");
                if (g == gen) cb.onEnded();
            }
        });
        mp.setOnBufferingUpdateListener(new MediaPlayer.OnBufferingUpdateListener() {
            public void onBufferingUpdate(MediaPlayer p, int percent) { }
        });
        try {
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            if (ORDER != 1) {
                if (surface != null) mp.setSurface(surface);
                else if (holder != null) mp.setDisplay(holder);
            }
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                public void onPrepared(final MediaPlayer p) {
                    if (ORDER == 2) {
                        if (surface != null) p.setSurface(surface);
                        else if (holder != null) p.setDisplay(holder);
                    }
                    Log.i(TAG, "onPrepared g=" + g + " gen=" + gen);
                    if (g != gen) return;
                    Log.i(TAG, "prepared +" + (android.os.SystemClock.elapsedRealtime() - openedAt) + "ms");
                    if (preloadMode) {
                        applyFullscreen(p);   // 预热实例也要设,否则接管后是 4:3
                        preloadReady = true;
                        Log.i(TAG, "preload ready " + p.getVideoWidth() + "x" + p.getVideoHeight());
                        if (preCb != null) preCb.onStarted(p.getVideoWidth(), p.getVideoHeight());
                        return;
                    }
                    if (NO_START == 1) {
                        Log.i(TAG, "NO_START: prepared but not starting, watching events");
                        cb.onStarted(p.getVideoWidth(), p.getVideoHeight());
                        return;
                    }
                    applyFullscreen(p);
                    if (ASPECT_PROBE == 1) startAspectProbe();
                    if (SCAN) startScan(p);

                    if (delayMs > 0) {
                        ui.postDelayed(new Runnable() {
                            public void run() {
                                if (g != gen) return;
                                try {
                                    p.start();
                                    Log.i(TAG, "start after delay +"
                                            + (android.os.SystemClock.elapsedRealtime() - openedAt) + "ms");
                                } catch (Exception e) {
                                    Log.w(TAG, "start " + e);
                                }
                            }
                        }, delayMs);
                    } else {
                        try { p.start(); } catch (Exception e) { Log.w(TAG, "start " + e); }
                    }
                    cb.onStarted(p.getVideoWidth(), p.getVideoHeight());
                }
            });
            mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                public boolean onInfo(MediaPlayer p, int what, int extra) {
                    Log.i(TAG, "info what=" + what + " extra=" + extra + " (0x" + Integer.toHexString(what) + ")");
                    if (what == 703 && g == gen && extra > 0) cb.onBitrate(extra);
                    if (what == 701 && g == gen) { Log.i(TAG, "info 701 BUFFERING_START"); cb.onBuffering(true); }
                    if (what == 702 && g == gen) { Log.i(TAG, "info 702 BUFFERING_END"); cb.onBuffering(false); }
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && g == gen) {
                        Log.i(TAG, "firstFrame +" + (android.os.SystemClock.elapsedRealtime() - openedAt) + "ms");
                        cb.onFirstFrame();
                    }
                    return false;
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer p, int what, int extra) {
                    Log.w(TAG, "mp error what=" + what + " extra=" + extra);
                    if (g == gen) cb.onError("what=" + what + " extra=" + extra);
                    return false;
                }
            });
            if (FD_SOURCE != null) {
                Log.i(TAG, "setDataSource(fd)");
                mp.setDataSource(FD_SOURCE.getFileDescriptor(), 0,
                        FD_LENGTH > 0 ? FD_LENGTH : Long.MAX_VALUE);
            } else {
                mp.setDataSource(url);
            }
            if (SP_PROBE == 1) {
                // setParameter(int,int) 在 android.jar 里是 @hide,运行时存在,只能反射
                try {
                    java.lang.reflect.Method sp = MediaPlayer.class.getMethod("setParameter", int.class, int.class);
                    for (int k = 5990; k <= 6030; k++) {
                        try {
                            Object r = sp.invoke(mp, k, 1000);
                            Log.i(TAG, "sp " + k + " -> " + r);
                        } catch (Throwable t) {
                            Log.w(TAG, "sp " + k + " ex " + t);
                        }
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "sp reflect fail " + t);
                }
            }
            if (PREKEY >= 0) {
                try {
                    java.lang.reflect.Method sp = MediaPlayer.class.getMethod("setParameter", int.class, int.class);
                    sp.invoke(mp, PREKEY, PREVAL);
                    Log.i(TAG, "PREKEY " + PREKEY + "=" + PREVAL);
                } catch (Throwable t) {
                    Log.w(TAG, "PREKEY fail " + t);
                }
            }
            if (SCALE_MODE >= 0) {
                try {
                    mp.setVideoScalingMode(SCALE_MODE == 2
                            ? MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                            : MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                    Log.i(TAG, "setVideoScalingMode " + SCALE_MODE + " (after setDataSource)");
                } catch (Throwable t) {
                    Log.w(TAG, "setVideoScalingMode fail " + t);
                }
            }
            if (ORDER == 1) {
                if (surface != null) mp.setSurface(surface);
                else if (holder != null) mp.setDisplay(holder);
            }
            Log.i(TAG, "dataSource ok, prepareAsync");
            mp.prepareAsync();
            main.postDelayed(new Runnable() {
                public void run() {
                    if (g == gen && mp != null) Log.w(TAG, "still buffering 12s");
                }
            }, 12000);
        } catch (Exception e) {
            cb.onError(String.valueOf(e));
        }
    }

    private void startScan(final MediaPlayer target) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final java.lang.reflect.Method sp =
                            MediaPlayer.class.getMethod("setParameter", int.class, int.class);
                    int[] values = {1, 3000};
                    for (int key = 5990; key <= 6030; key++) {
                        for (int v : values) {
                            Log.i(TAG, "SCAN key=" + key + " val=" + v);
                            try {
                                sp.invoke(target, key, v);
                            } catch (Throwable t) {
                                Log.w(TAG, "SCAN err key=" + key + " " + t);
                            }
                            Thread.sleep(1500);
                        }
                    }
                    Log.i(TAG, "SCAN done");
                } catch (Throwable t) {
                    Log.w(TAG, "SCAN fail " + t);
                }
            }
        }, "scan").start();
    }

    private void startAspectProbe() {
        final java.lang.reflect.Method sp;
        try {
            sp = MediaPlayer.class.getMethod("setParameter", int.class, int.class);
        } catch (Throwable t) {
            Log.w(TAG, "aspect probe: no setParameter");
            return;
        }
        for (int i = 0; i < 13; i++) {
            final int key = 6000 + i;
            ui.postDelayed(new Runnable() {
                public void run() {
                    try {
                        Object r = sp.invoke(mp, key, 1);
                        Log.i(TAG, "aspectprobe key=" + key + " -> " + r);
                    } catch (Throwable t) {
                        Log.w(TAG, "aspectprobe key=" + key + " ex " + t);
                    }
                }
            }, 3000L * (i + 1));
        }
    }

    /** 海思私有键:6009 = 显示模式;1 = 4:3 台放大裁切铺满,0 = 保持原比例。 */
    private static void applyFullscreen(MediaPlayer p) {
        applyMode(p, FULLSCREEN_SD);
    }

    private static void applyMode(MediaPlayer p, boolean on) {
        try {
            java.lang.reflect.Method sp = MediaPlayer.class.getMethod("setParameter", int.class, int.class);
            sp.invoke(p, 6009, on ? 1 : 0);
            Log.i(TAG, "display mode 6009=" + (on ? 1 : 0) + " applied");
        } catch (Throwable t) {
            Log.w(TAG, "display mode fail " + t);
        }
    }

    /** 设置页改了开关后,立刻作用到当前实例,不用重启。 */
    public void applyDisplayModeNow() {
        if (mp != null) applyMode(mp, FULLSCREEN_SD);
    }

    MediaPlayer mp() { return mp; }

    /** 预热:拉流到 prepared 就停住,不绑 Surface、不 start。 */
    public void preload(String url, Cb cb) {
        preloadMode = true;
        preloadReady = false;
        preCb = cb;
        open((SurfaceHolder) null, url, 0, cb);
    }

    public boolean isReady() { return preloadReady; }

    /**
     * 立刻停掉这个实例的声音:先静音(瞬时),再 pause。
     * 换台接管时调用,避免旧频道的声音和新频道重叠。
     * 返回耗时,便于确认 pause 是否卡住主线程。
     */
    public long silence() {
        long t0 = android.os.SystemClock.elapsedRealtime();
        if (mp == null) return 0;
        try { mp.setVolume(0f, 0f); } catch (Throwable ignored) { }
        try { mp.pause(); } catch (Throwable t) { Log.w(TAG, "silence pause " + t); }
        return android.os.SystemClock.elapsedRealtime() - t0;
    }

    /** 让出 Surface(不停止解码),给另一个实例接管留出窗口。 */
    public void detach() {
        if (mp != null) {
            try { mp.setDisplay(null); Log.i(TAG, "detach display"); } catch (Throwable t) { Log.w(TAG, "detach " + t); }
        }
    }

    /** 接管:绑定 Surface 并开始播放。 */
    public void promote(SurfaceHolder holder) {
        if (mp == null || !preloadReady) {
            Log.w(TAG, "promote: not ready");
            return;
        }
        preloadMode = false;
        try {
            mp.setDisplay(holder);
            mp.start();
            // 显示模式必须在绑上 Surface、开始出图之后设;视频窗口是异步建的,
            // 所以再补一次延后设置,避免第一次被丢掉
            applyFullscreen(mp);
            ui.postDelayed(new Runnable() {
                public void run() { if (mp != null) applyFullscreen(mp); }
            }, 400);
            Log.i(TAG, "promote: display+start");
        } catch (Throwable t) {
            Log.w(TAG, "promote fail " + t);
        }
    }

    /**
     * 701 自救:不重开流,试着让 HiPlayer 的状态机从 underrun 里走出来。
     * 返回 true 表示已发起自救,调用方应等 702 再判定成功。
     */
    public boolean revive() {
        final MediaPlayer p = mp;
        if (p == null || REVIVE == 0) return false;
        if (REVIVE == 2) {
            try {
                int pos = p.getCurrentPosition();
                p.seekTo(pos);
                Log.i(TAG, "revive: seekTo " + pos);
                return true;
            } catch (Throwable t) { Log.w(TAG, "revive seek " + t); return false; }
        }
        try {
            p.pause();
            Log.i(TAG, "revive: pause ok");
        } catch (Throwable t) { Log.w(TAG, "revive pause " + t); return false; }
        ui.postDelayed(new Runnable() {
            public void run() {
                try { p.start(); Log.i(TAG, "revive: start again"); }
                catch (Throwable t) { Log.w(TAG, "revive start " + t); }
            }
        }, 150);
        return true;
    }

    /** 换台:只 reset 不 release,复用同一个 MediaPlayer 实例。 */
    public void stop() {
        gen++;
        ui.removeCallbacksAndMessages(null);
        if (mp != null) {
            try { mp.reset(); } catch (Exception ignored) { }
        }
    }

    /** 销毁但跳过 reset:换台接管时用,reset 的清理工作在 release 里会再做一遍,省一半时间。 */
    public void destroy() {
        gen++;
        ui.removeCallbacksAndMessages(null);
        if (mp != null) {
            try { mp.release(); } catch (Throwable t) { Log.w(TAG, "destroy " + t); }
            mp = null;
        }
    }

    /** 退出:真正销毁。 */
    public void release() {
        gen++;
        ui.removeCallbacksAndMessages(null);
        if (mp != null) {
            try { mp.reset(); } catch (Exception ignored) { }
            try { mp.release(); } catch (Exception ignored) { }
            mp = null;
        }
    }
}