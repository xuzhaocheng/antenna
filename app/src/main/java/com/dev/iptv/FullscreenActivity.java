package com.dev.iptv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class FullscreenActivity extends Activity implements SurfaceHolder.Callback {

    private static final String TAG = "IPTV";
    private static final long OSD_HIDE_MS = 6000;
    private static final long DIGIT_TIMEOUT_MS = 2200;

    private final ChannelRepo repo = ChannelRepo.get();
    private final EpgRepo epg = EpgRepo.get();
    private PlayerCtl player = new PlayerCtl();
    // 预热已移除:任何实例的销毁都会关掉进程内共用的视频通道,留下必黑。
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SurfaceView surface;
    private LinearLayout osd;
    private TextView tvName, tvNum, tvProg, tvBadge, tvCatch, tvJump, tvHint;
    /** 当前节目的时间行(辅助层级)。 */
    private TextView tvMeta;
    /** "接下来"整行:标签 + 时间 + 标题,整行可隐藏。 */
    private LinearLayout nextRow;
    private TextView tvNextTime, tvNextTitle;
    private View nextMark;
    private TextView nextChip;
    private LinearLayout epgPanel;
    private ListView epgList;
    private ListView dayList;
    private TextView epgChannel;
    private final List<Long> dayStarts = new ArrayList<Long>();
    private final List<String> dayLabels = new ArrayList<String>();
    private int dayIndex;
    private LinearLayout chPanel;
    private ListView chList;
    private final List<Object> chRows = new ArrayList<Object>();
    private int chSelected;
    private FrameLayout root;

    private int index;
    private boolean repoReady;
    private int retryCount;
    private boolean adapting;
    /** 正在尝试 pause/start 自救,期间不重开流。 */
    private boolean reviving;
    /** 换台遮罩:首帧到达前盖住黑屏。 */
    private View loading;
    private TextView loadingName, loadingTip;
    /** 换台耗时打点:按键时刻。 */
    private long tKeyAt;
    /** 上次应用过的自定义顺序,用于判断是否需要在回到前台时重排。 */
    private String lastOrder;
    /** 回到前台的时刻:用于忽略"刚回来时旧实例的残留报错"。 */
    private long resumedAt;
    private long firstFrameAt;
    private int lastBitrateKbps;
    private int videoH;
    private int appliedDelay;
    private int pendingDelay = -1;
    /** 调试:--ei fill 1 时把 SurfaceView 撑高(超出屏幕),用裁切换取满宽。 */
    /** 调试:--ei noadapt 1 时关闭自适应重试,用于测量自然冻结时长。 */
    private boolean noAdapt;
    /** 局域网配置页:启动即开,手机随时能改源,不依赖任何界面入口。 */
    private ConfigServer cfgServer;
    /** 换台承接:新台先在后台准备好,旧台继续出画,就绪后再瞬间交换。 */
    /** 承接还没结束又按了换台:先记下来,等这次结束再跑,避免同时存在多个准备实例。 */
    private boolean switchQueued;
    private PlayerCtl preparing;      // 后台正在准备的新频道实例
    private int preparingIndex = -1;  // 它对应的频道下标
    private StreamProxy nextProxy;    // 新频道的上游代理
    private int handoverGen;
    /** 当前真正在出画的频道下标,承接失败时用它回退。 */
    private int playingIndex = -1;
    /** 本地预缓冲代理(实验特性):--ei proxy 1 打开。 */
    private StreamProxy proxy;
    private boolean useProxy;
    private long prebufBytes = 300000L;
    private String wantName;
    /** 调试用:--ei delay 0/300/600/1000/1500 覆盖起播延迟,-1 表示按频道配置。 */
    private int delayOverride = -1;
    /** 调试用:--es file /data/local/tmp/six.ts 直接播本地文件,验证是不是解码侧问题。 */
    private String fileOverride;
    private String mode = "live";
    private Programme catchProg;
    private long catchOffset;
    private long catchOpenedAt;
    private String digits = "";
    private Runnable switchPending;
    private boolean started;
    private final List<Programme> epgRows = new ArrayList<Programme>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        index = getIntent().getIntExtra("index", -1);
        wantName = getIntent().getStringExtra("ch");
        if (getIntent().getIntExtra("resetprefs", 0) == 1) {
            getPreferences(MODE_PRIVATE).edit().clear().apply();
        }
        if (index < 0) {
            String lastUrl = getPreferences(MODE_PRIVATE).getString("lastUrl", null);
            if (lastUrl != null) {
                java.util.List<Channel> l = repo.ordered();
                for (int i = 0; i < l.size(); i++) {
                    if (l.get(i).url.equals(lastUrl)) { index = i; break; }
                }
            }
            if (index < 0) index = 0;
        }
        delayOverride = getIntent().getIntExtra("delay", -1);
        fileOverride = getIntent().getStringExtra("file");
        noAdapt = getIntent().getIntExtra("noadapt", 0) == 1;
        lastOrder = Config.order(this);
        PlayerCtl.FULLSCREEN_SD = Config.fullscreenSd(this);
        PlayerCtl.REVIVE = getIntent().getIntExtra("revive", 1);
        PlayerCtl.REVIVE_DELAY = getIntent().getIntExtra("revivedelay", 0);
        useProxy = getIntent().getIntExtra("proxy", 1) == 1;   // 默认开启,传 proxy 0 关闭
        setContentView(buildUi());
        cfgServer = ConfigServer.shared(this);
        cfgServer.start();
        repo.load(this, new Runnable() {
            public void run() { onChannelsLoaded(); }
        });
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        epg.load(this, new Runnable() {
            public void run() { refreshTexts(); }
        });
    }

    private View buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        root.setFocusable(true);

        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        root.addView(surface, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        osd = new LinearLayout(this);
        osd.setOrientation(LinearLayout.VERTICAL);
        osd.setBackgroundColor(0xC0000000);
        osd.setPadding(dp(34), dp(22), dp(48), dp(24));
        FrameLayout.LayoutParams olp = new FrameLayout.LayoutParams(dp(720),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        olp.bottomMargin = dp(40);
        setOsdVisible(false);   // 数据填好前不显示,避免空面板上只剩一个"接下来"
        root.addView(osd, olp);

        tvBadge = new TextView(this);
        tvBadge.setTextColor(0xFF8A96A3);
        tvBadge.setTextSize(14);
        osd.addView(tvBadge);

        tvName = new TextView(this);
        tvName.setTextColor(Color.WHITE);
        tvName.setTextSize(30);
        tvName.setTypeface(null, android.graphics.Typeface.BOLD);
        osd.addView(tvName);

        // 台号单独浮在整屏右上角,和信息卡一样随 OSD 显隐
        tvNum = new TextView(this);
        tvNum.setTextColor(0xFF02CAB0);
        tvNum.setTextSize(44);
        tvNum.setTypeface(null, android.graphics.Typeface.BOLD);
        tvNum.setPadding(dp(22), dp(10), dp(22), dp(10));
        android.graphics.drawable.GradientDrawable numBg = new android.graphics.drawable.GradientDrawable();
        numBg.setColor(0xB3000000);
        numBg.setCornerRadius(dp(12));
        tvNum.setBackground(numBg);
        tvNum.setVisibility(View.GONE);
        FrameLayout.LayoutParams numLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        numLp.topMargin = dp(34);
        numLp.rightMargin = dp(46);
        root.addView(tvNum, numLp);

        // 三块内容都占固定高度:没有节目单时留空而不是塌掉,避免切台时面板高度跳变
        tvProg = new TextView(this);
        tvProg.setTextColor(0xFFFFFFFF);
        tvProg.setTextSize(20);
        tvProg.setMinHeight(dp(28));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(12);
        osd.addView(tvProg, plp);

        // 当前节目的时间行,压到辅助层级
        tvMeta = new TextView(this);
        tvMeta.setTextColor(0xFF7E8A96);
        tvMeta.setTextSize(13);
        tvMeta.setMinHeight(dp(18));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(4);
        osd.addView(tvMeta, mlp);

        // 接下来:靠左侧竖线分区,与"当前"分开
        nextRow = new LinearLayout(this);
        nextRow.setOrientation(LinearLayout.HORIZONTAL);
        nextRow.setGravity(Gravity.CENTER_VERTICAL);
        nextRow.setMinimumHeight(dp(24));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(20);
        osd.addView(nextRow, nlp);

        // 左侧竖线做分区标记:比深色底标签可靠,白画面上也看得见
        nextMark = new View(this);
        nextMark.setBackgroundColor(0xFF4A5563);
        nextMark.setVisibility(View.INVISIBLE);
        nextRow.addView(nextMark, new LinearLayout.LayoutParams(dp(3), dp(16)));

        nextChip = new TextView(this);
        nextChip.setText("接下来");
        nextChip.setTextColor(0xFF8A96A3);
        nextChip.setTextSize(13);
        nextChip.setPadding(dp(9), 0, 0, 0);
        nextChip.setVisibility(View.INVISIBLE);
        nextRow.addView(nextChip);

        tvNextTime = new TextView(this);
        tvNextTime.setTextColor(0xFF7E8A96);
        tvNextTime.setTextSize(13);
        tvNextTime.setPadding(dp(12), 0, 0, 0);
        nextRow.addView(tvNextTime);

        tvNextTitle = new TextView(this);
        tvNextTitle.setTextColor(0xFFC7D0D9);
        tvNextTitle.setTextSize(16);
        tvNextTitle.setPadding(dp(8), 0, 0, 0);
        tvNextTitle.setSingleLine(true);
        tvNextTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        nextRow.addView(tvNextTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        tvJump = new TextView(this);
        tvJump.setTextColor(0xFF02CAB0);
        tvJump.setTextSize(22);
        tvJump.setPadding(0, dp(8), 0, 0);
        osd.addView(tvJump);

        tvCatch = new TextView(this);
        tvCatch.setTextColor(0xFFA8B3BF);
        tvCatch.setTextSize(15);
        tvCatch.setPadding(0, dp(8), 0, 0);
        osd.addView(tvCatch);

        tvHint = new TextView(this);
        tvHint.setTextColor(0xFF6E7783);
        tvHint.setTextSize(12);
        tvHint.setPadding(0, dp(12), 0, 0);
        osd.addView(tvHint);

        // 频道列表浮层(全屏里随时能调出来)
        chPanel = new LinearLayout(this);
        chPanel.setOrientation(LinearLayout.VERTICAL);
        chPanel.setBackgroundColor(0xF00A0D10);
        chPanel.setPadding(dp(20), dp(20), dp(20), dp(16));
        chPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(340),
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT);
        root.addView(chPanel, clp);

        TextView chTitle = new TextView(this);
        chTitle.setText("频道列表");
        chTitle.setTextColor(Color.WHITE);
        chTitle.setTextSize(20);
        chTitle.setPadding(dp(10), 0, 0, dp(10));
        chPanel.addView(chTitle);

        chList = new ListView(this);
        chList.setDivider(null);
        chList.setSelector(focusSelector(0x00000000));
        chList.setCacheColorHint(0);
        chList.setVerticalScrollBarEnabled(false);
        chPanel.addView(chList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 节目单:全屏,左侧按天,右侧节目
        epgPanel = new LinearLayout(this);
        epgPanel.setOrientation(LinearLayout.VERTICAL);
        epgPanel.setBackgroundColor(0xFF090C10);   // 整屏面板用不透明色,避免下面的画面透出来
        epgPanel.setPadding(dp(44), dp(28), dp(44), dp(24));
        epgPanel.setVisibility(View.GONE);
        root.addView(epgPanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout epgHead = new LinearLayout(this);
        epgHead.setOrientation(LinearLayout.HORIZONTAL);
        epgHead.setGravity(Gravity.BOTTOM);
        TextView epgTitle = new TextView(this);
        epgTitle.setText("节目单");
        epgTitle.setTextColor(Color.WHITE);
        epgTitle.setTextSize(28);
        epgTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        epgHead.addView(epgTitle);
        epgChannel = new TextView(this);
        epgChannel.setTextSize(18);
        epgChannel.setTextColor(0xFF8FA0B0);
        epgChannel.setPadding(dp(18), 0, 0, dp(3));
        epgHead.addView(epgChannel);
        epgPanel.addView(epgHead);

        LinearLayout epgBody = new LinearLayout(this);
        epgBody.setOrientation(LinearLayout.HORIZONTAL);
        epgBody.setPadding(0, dp(18), 0, 0);
        epgPanel.addView(epgBody, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dayList = new ListView(this);
        dayList.setDivider(null);
        dayList.setSelector(focusSelector(0x2202CAB0));
        dayList.setCacheColorHint(0);
        dayList.setVerticalScrollBarEnabled(false);
        epgBody.addView(dayList, new LinearLayout.LayoutParams(dp(230),
                ViewGroup.LayoutParams.MATCH_PARENT));

        epgList = new ListView(this);
        epgList.setDivider(null);
        epgList.setSelector(focusSelector(0x00000000));
        epgList.setCacheColorHint(0);
        epgList.setVerticalScrollBarEnabled(false);
        epgList.setPadding(dp(28), 0, dp(10), 0);
        epgList.setClipToPadding(false);
        epgBody.addView(epgList, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        // 两个列表各自只在"拥有焦点"时高亮当前行,否则分不清焦点在哪一栏
        View.OnFocusChangeListener epgFocus = new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean has) {
                notifyListChanged(dayList);
                notifyListChanged(epgList);
            }
        };
        dayList.setOnFocusChangeListener(epgFocus);
        epgList.setOnFocusChangeListener(epgFocus);

        // 换台遮罩:首帧到达前盖住黑屏,显示频道名,避免"看着像卡死"。
        loading = new LinearLayout(this);
        ((LinearLayout) loading).setOrientation(LinearLayout.VERTICAL);
        ((LinearLayout) loading).setGravity(Gravity.CENTER);
        loading.setBackgroundColor(0xFF000000);
        loading.setVisibility(View.GONE);
        loadingName = new TextView(this);
        loadingName.setTextColor(0xFFFFFFFF);
        loadingName.setTextSize(34);
        loadingName.setGravity(Gravity.CENTER);
        loadingTip = new TextView(this);
        loadingTip.setText("正在加载…");
        loadingTip.setTextColor(0xFF9E9E9E);
        loadingTip.setTextSize(17);
        loadingTip.setGravity(Gravity.CENTER);
        loadingTip.setPadding(0, dp(14), 0, 0);
        ((LinearLayout) loading).addView(loadingName);
        ((LinearLayout) loading).addView(loadingTip);
        root.addView(loading, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        return root;
    }

    private void onChannelsLoaded() {
        if (repo.ordered().isEmpty()) {
            Toast.makeText(this, "频道加载失败", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (wantName != null) {
            java.util.List<Channel> l = repo.ordered();
            for (int i = 0; i < l.size(); i++) {
                if (l.get(i).name.equals(wantName)) { index = i; break; }
            }
        }
        if (index < 0 || index >= repo.ordered().size()) index = 0;
        repoReady = true;
        playLive();   // 启动直接播上一个频道,不自动弹频道列表
    }

    // ---------- 播放 ----------

    private Channel at(int i) {
        List<Channel> l = repo.ordered();
        return (i >= 0 && i < l.size()) ? l.get(i) : null;
    }

    /** 调试:列出 MediaPlayer / BufferingSettings 上的缓冲相关方法,供反射调用前确认签名。 */
    private int delayFor(Channel c) {
        if (delayOverride >= 0) return delayOverride;
        int saved = getPreferences(MODE_PRIVATE).getInt("d_" + c.key(), -1);
        if (saved >= 0) return saved;
        return 0;
    }

    private void saveDelay(Channel c, int ms) {
        getPreferences(MODE_PRIVATE).edit().putInt("d_" + c.key(), ms).apply();
    }

    private void playLive() {
        if (tKeyAt > 0) Log.i(TAG, "key->playLive " + (android.os.SystemClock.elapsedRealtime() - tKeyAt) + "ms");
        Channel c = at(index);
        if (c == null) return;
        // 有画面在播时走承接:不 reset 旧实例,省掉 560ms 并避免黑屏
        // 只要手上有一个实例(哪怕还没出首帧)就承接,避免刚切完又切时退回重开
        boolean canHandover = player.mp() != null && "live".equals(mode)
                && fileOverride == null;
        getPreferences(MODE_PRIVATE).edit().putString("lastUrl", c.url).apply();
        mode = "live";
        catchProg = null;
        started = false;
        adapting = false;
        appliedDelay = pendingDelay > 0 ? pendingDelay : delayFor(c);
        pendingDelay = -1;
        String target = fileOverride != null ? fileOverride : c.url;
        if (canHandover) {
            if (preparing != null) {
                // 上一次承接还在准备中:只记下"还要再切",不要再建实例
                switchQueued = true;
                Log.i(TAG, "handover busy, switch queued");
                return;
            }
            switchQueued = false;
            openIntoIncoming(c);
            refreshTexts();
            showOsd();
            return;
        }
        if (useProxy && fileOverride == null) {
            if (proxy != null) proxy.stop();
            prebufBytes = getIntent().getLongExtra("prebuf",
                    getPreferences(MODE_PRIVATE).getLong("p_" + c.key(), 300000L));
            proxy = new StreamProxy(c.url, prebufBytes, 4000L);
            proxy.start();
            String u = proxy.url();
            if (u != null) target = u;
        }
        Log.i(TAG, "delay=" + appliedDelay + "ms (" + c.name + ") target=" + target);
        player.open(surface.getHolder(), target, appliedDelay, cb);
        refreshTexts();
        showOsd();
    }

    /**
     * 换台承接:新频道在独立实例上拉到 prepared(不绑 Surface,不出声),
     * 期间旧频道继续正常播放。就绪后由 swapToIncoming() 瞬间接管。
     */
    private void openIntoIncoming(Channel c) {
        final int myGen = ++handoverGen;
        // 复用上次停下来的实例,而不是新建:海思的视频通道进程内共用,
        // 新建/销毁一次就会把正在播的那一路的 vdec 通道一起带走(黑屏有声)。
        final PlayerCtl p = new PlayerCtl();
        if (nextProxy != null) { nextProxy.stop(); nextProxy = null; }

        String url = c.url;
        if (useProxy) {
            prebufBytes = getPreferences(MODE_PRIVATE).getLong("p_" + c.key(), 300000L);
            nextProxy = new StreamProxy(c.url, prebufBytes, 4000L);
            nextProxy.start();
            String u = nextProxy.url();
            if (u != null) url = u;
        }
        preparing = p;
        preparingIndex = index;
        Log.i(TAG, "handover: prepare " + c.name);
        p.preload(url, new PlayerCtl.Cb() {
            public void onStarted(int w, int h) {
                if (myGen != handoverGen) return;
                if (preparing != p) return;
                if (preparingIndex != index) {
                    // 准备期间用户又换了台:不播这个中间台,丢掉它重新准备
                    Log.i(TAG, "handover stale (prepared " + preparingIndex
                            + ", want " + index + "), redo");
                    preparing = null;
                    preparingIndex = -1;
                    if (nextProxy != null) { nextProxy.stop(); nextProxy = null; }
                    final PlayerCtl dead = p;
                    new Thread(new Runnable() {
                        public void run() { try { dead.destroy(); } catch (Throwable ignored) { } }
                    }, "stale-prepare").start();
                    switchQueued = false;
                    ui.postDelayed(new Runnable() {
                        public void run() { playLive(); }
                    }, 30);
                    return;
                }
                swapToIncoming();
            }
            public void onBitrate(int kbps) { if (myGen == handoverGen && preparing == null) cb.onBitrate(kbps); }
            public void onFirstFrame() { if (myGen == handoverGen && preparing == null) cb.onFirstFrame(); }
            public void onBuffering(boolean on) { if (myGen == handoverGen && preparing == null) cb.onBuffering(on); }
            public void onEnded() { if (myGen == handoverGen && preparing == null) cb.onEnded(); }
            public void onError(String msg) {
                if (myGen != handoverGen) return;
                if (preparing == null) { cb.onError(msg); return; }
                // 新台打不开:旧画面不动,回到原来的频道
                Log.w(TAG, "handover failed: " + msg);
                preparing = null;
                final PlayerCtl dead = p;
                new Thread(new Runnable() {
                    public void run() { try { dead.release(); } catch (Throwable ignored) { } }
                }).start();
                if (nextProxy != null) { nextProxy.stop(); nextProxy = null; }
                if (playingIndex >= 0) index = playingIndex;
                Toast.makeText(FullscreenActivity.this, "这个频道播不了: " + msg,
                        Toast.LENGTH_LONG).show();
                refreshTexts();
                showOsd();
                if (switchQueued) {
                    switchQueued = false;
                    ui.postDelayed(new Runnable() {
                        public void run() { playLive(); }
                    }, 50);
                }
            }
        });
    }

    /**
     * 新台已就绪:先静音并解绑旧实例,销毁它(后台线程),再让新实例接管。
     * 海思的视频通道进程内唯一,新实例抢不过来,必须等旧实例真正释放。
     */
    private void swapToIncoming() {
        if (preparing == null) { Log.w(TAG, "swap without preparing, ignore"); return; }
        final long t0 = android.os.SystemClock.elapsedRealtime();
        final int myGen = handoverGen;
        final PlayerCtl old = player;
        final StreamProxy oldProxy = proxy;
        long muteMs = old.silence();
        old.detach();
        player = preparing;
        preparing = null;
        proxy = nextProxy;
        nextProxy = null;
        final PlayerCtl next = player;
        new Thread(new Runnable() {
            public void run() {
                long r0 = android.os.SystemClock.elapsedRealtime();
                old.destroy();
                final long releaseMs = android.os.SystemClock.elapsedRealtime() - r0;
                if (oldProxy != null) { try { oldProxy.stop(); } catch (Throwable ignored) { } }
                ui.post(new Runnable() {
                    public void run() {
                        if (myGen != handoverGen) return;
                        next.promote(surface.getHolder());
                        Log.i(TAG, "handover swap " + (android.os.SystemClock.elapsedRealtime() - t0)
                                + "ms (mute " + muteMs + "ms, release " + releaseMs + "ms)");
                        refreshTexts();
                        showOsd();
                        if (switchQueued) {
                            switchQueued = false;
                            ui.postDelayed(new Runnable() {
                                public void run() { playLive(); }
                            }, 50);
                        }
                    }
                });
            }
        }, "handover").start();
    }

    private void releaseLater(final PlayerCtl p) {
        if (p == null) return;
        new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(300); } catch (InterruptedException ignored) { }
                try { p.release(); } catch (Throwable ignored) { }
            }
        }).start();
    }

    private void playCatchup(Programme p) {
        Channel c = at(index);
        if (c == null) return;
        mode = "catchup";
        catchProg = p;
        catchOffset = 0;
        openCatchup();
    }

    private void openCatchup() {
        Channel c = at(index);
        if (c == null || catchProg == null) return;
        long start = catchProg.start + catchOffset;
        long stop = catchProg.stop;
        if (stop <= start + 5) stop = start + 5;
        started = false;
        // 回看也要预缓冲:否则 start 时缓冲不足,一样会掉进 12 秒 underrun
        String url = c.catchup(start, stop);
        if (useProxy) {
            if (proxy != null) proxy.stop();
            proxy = new StreamProxy(url, Math.max(prebufBytes, 700000L), 6000L);
            proxy.start();
            String u = proxy.url();
            if (u != null) url = u;
            Log.i(TAG, "catchup via proxy " + url);
        }
        player.open(surface.getHolder(), url, delayFor(c), cb);
        catchOpenedAt = System.currentTimeMillis() / 1000L;
        refreshTexts();
        showOsd();
        tick();
    }

    /** 自救失败或未启用自救时的兜底:关流重开,并抬高延迟/预缓冲。 */
    private void doReopen() {
        if (adapting || retryCount >= 4) return;
        Channel c = at(index);
        if (c == null) return;
        adapting = true;
        retryCount++;
        int next;
        if (useProxy && fileOverride == null && proxy != null) {
            // 代理模式:加大预缓冲(字节)而不是延迟
            long bigger = Math.min(1600000L, Math.max(prebufBytes * 2, 600000L));
            getPreferences(MODE_PRIVATE).edit().putLong("p_" + c.key(), bigger).apply();
            prebufBytes = bigger;
            next = appliedDelay;
            Log.i(TAG, "proxy prebuffer too small -> " + bigger + "B (" + c.name + ")");
        } else {
            // 目标:起播前攒到约 1MB。优先用实测码率(703),没有就按分辨率估
            int kbps = lastBitrateKbps;
            if (kbps <= 0) kbps = videoH <= 600 ? 3000 : (videoH <= 1080 ? 9000 : 40000);
            int est = (int) (1000000L * 8 / (kbps * 1000L) * 1000L);
            next = Math.max(Math.max(est, appliedDelay + 1000), 1000);
        }
        saveDelay(c, next);
        pendingDelay = next;
        Log.i(TAG, "buffering after start -> retry with delay " + next + "ms (" + c.name + ")");
        player.stop();
        ui.postDelayed(new Runnable() {
            public void run() { playLive(); }
        }, 300);
    }

    private final Runnable reviveWatch = new Runnable() {
        public void run() {
            if (!reviving) return;
            reviving = false;
            Log.i(TAG, "revive failed within 3s, fallback to reopen");
            doReopen();
        }
    };

    private final PlayerCtl.Cb cb = new PlayerCtl.Cb() {
        public void onStarted(int w, int h) {
            videoH = h;
            Log.i(TAG, "video " + w + "x" + h);

        }
        public void onBitrate(int kbps) { lastBitrateKbps = kbps; }

        public void onFirstFrame() {
            if (tKeyAt > 0) Log.i(TAG, "key->frame " + (android.os.SystemClock.elapsedRealtime() - tKeyAt) + "ms");
            started = true;
            playingIndex = index;
            firstFrameAt = System.currentTimeMillis();
            refreshTexts();
        }

        public void onBuffering(boolean on) {
            if (!on) {
                if (reviving) {
                    reviving = false;
                    ui.removeCallbacks(reviveWatch);
                    Log.i(TAG, "revive ok: 702 arrived, stream kept");
                }
                return;
            }
            if (noAdapt || fileOverride != null) return; // 实验模式下不做自适应
            if (!"live".equals(mode) || adapting || reviving || retryCount >= 4) return;
            // 起播 6 秒内进入缓冲,判定这次 start 太早
            if (firstFrameAt > 0 && System.currentTimeMillis() - firstFrameAt > 6000) return;
            // 第一招:不重开流,延迟一会儿再 pause+start,让状态机重新按 EventStart 判定
            if (PlayerCtl.REVIVE > 0) {
                reviving = true;
                final int rd = Math.max(0, PlayerCtl.REVIVE_DELAY);
                Log.i(TAG, "701 -> revive in " + rd + "ms mode=" + PlayerCtl.REVIVE);
                ui.postDelayed(new Runnable() {
                    public void run() {
                        if (!reviving) return;
                        if (!player.revive()) {
                            reviving = false;
                            Log.i(TAG, "revive call failed, reopen");
                            doReopen();
                            return;
                        }
                        ui.postDelayed(reviveWatch, 3000);
                    }
                }, rd);
                return;
            }
            doReopen();
        }
        public void onEnded() {
            if ("catchup".equals(mode)) {
                Toast.makeText(FullscreenActivity.this, "回看播放结束", Toast.LENGTH_SHORT).show();
                playLive();
            }
        }

        public void onError(String msg) {
            // 换台承接期间出错的多半是"正在被替换的旧实例"(例如从后台回来时),
            // 真正的新台错误由 handoverCb 负责,这里不要弹提示
            if (preparing != null) {
                Log.w(TAG, "ignore stale player error: " + msg);
                return;
            }
            // 从桌面回到应用的头 1.5 秒内、还没出首帧时的报错,基本都是旧实例的残留
            long since = android.os.SystemClock.elapsedRealtime() - resumedAt;
            if (!started && since < 1500) {
                Log.w(TAG, "ignore error " + since + "ms after resume: " + msg);
                return;
            }
            if ("catchup".equals(mode)) {
                Toast.makeText(FullscreenActivity.this, "该频道这段时间不支持回看", Toast.LENGTH_LONG).show();
                playLive();
            } else {
                Toast.makeText(FullscreenActivity.this, "这个频道播不了: " + msg + "(可能是 HEVC)", Toast.LENGTH_LONG).show();
                tvProg.setText("播放失败 " + msg);
                showOsd();
            }
        }
    };

    // ---------- 文字 ----------

    private void setCurrent(String title, String meta) {
        boolean has = meta != null;
        // 字号变化不影响高度:tvProg 有 minHeight 兜着
        tvProg.setTextSize(has ? 20 : 15);
        tvProg.setTextColor(has ? 0xFFFFFFFF : 0xFF7E8A96);
        tvProg.setText(title);
        tvMeta.setText(has ? meta : "");
    }

    private void refreshTexts() {
        Channel c = at(index);
        if (c == null) return;
        long now = System.currentTimeMillis() / 1000L;
        // 台号:和台名同字号同字重,只靠颜色区分,远看也读得清
        int num = repo.ordered().indexOf(c) + 1;
        if (num <= 0) num = index + 1;
        tvNum.setText(String.valueOf(num));
        tvName.setText(c.name);
        if ("catchup".equals(mode) && catchProg != null) {
            long total = catchProg.stop - catchProg.start;
            long pos = Math.min(total, Math.max(0, now - catchOpenedAt + catchOffset));
            tvBadge.setTextColor(started ? 0xFF02CAB0 : 0xFF8A96A3);
            tvBadge.setText(started ? "回看" : "连接中…");
            setCurrent(catchProg.title, Time.date(catchProg.start) + " "
                    + Time.hhmm(catchProg.start) + "-" + Time.hhmm(catchProg.stop)
                    + "    已看 " + Time.duration(pos) + " / " + Time.duration(total));
            nextMark.setVisibility(View.INVISIBLE);
            nextChip.setVisibility(View.INVISIBLE);
            tvNextTime.setText("");
            tvNextTitle.setText("");
            tvCatch.setText("←→ 快退/快进 1 分钟");
            tvCatch.setVisibility(View.VISIBLE);
            tvHint.setText("←→ 快退/快进 1 分钟   OK 频道列表   BACK 回直播   MENU 节目单");
        } else {
            Programme cur = epg.current(c.name, now);
            Programme nxt = epg.next(c.name, now);
            tvBadge.setTextColor(started ? 0xFF3DDC84 : 0xFF8A96A3);
            tvBadge.setText(started ? "正在直播" : "连接中…");
            tvCatch.setVisibility(View.GONE);
            tvHint.setText("↑↓ 换台   ←→ 音量   OK 频道列表   MENU 节目单/回看");
            if (cur == null) {
                setCurrent(nxt == null ? "节目单暂无数据" : "暂无节目信息", null);
            } else {
                setCurrent(cur.title, cur.stop > cur.start
                        ? Time.hhmm(cur.start) + " - " + Time.hhmm(cur.stop)
                        : Time.hhmm(cur.start));
            }
            // 没有下一个节目时整行留空(仍占位,面板高度不变)
            boolean hasNext = nxt != null;
            nextMark.setVisibility(hasNext ? View.VISIBLE : View.INVISIBLE);
            nextChip.setVisibility(hasNext ? View.VISIBLE : View.INVISIBLE);
            tvNextTime.setText(hasNext ? Time.hhmm(nxt.start) : "");
            tvNextTitle.setText(hasNext ? nxt.title : "");
        }
        // 注意:这里不能重建节目单列表。refreshTexts 在回看时每秒都会跑,
        // 一旦重建就会 setSelection 把用户刚移到的位置拉回"当前节目",表现为选着选着又跳回去。
    }

    private void tick() {
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!"catchup".equals(mode)) return;
                refreshTexts();
                tick();
            }
        }, 1000);
    }

    // ---------- 节目单 ----------

    private void openChannelPanel() {
        buildChRows();
        chPanel.setVisibility(View.VISIBLE);
        chList.requestFocus();
        setOsdVisible(false);
    }

    private void closeChannelPanel() {
        chPanel.setVisibility(View.GONE);
        root.requestFocus();
        showOsd();
    }

    private void buildChRows() {
        chRows.clear();
        List<Channel> ordered = repo.ordered();
        String group = null;
        for (int i = 0; i < ordered.size(); i++) {
            Channel c = ordered.get(i);
            if (c.group.length() > 0 && !c.group.equals(group)) {
                group = c.group;
                chRows.add(c.group);
            }
            chRows.add(c);
        }
        chList.setAdapter(new ChAdapter());
        chSelected = index;
        int pos = 0;
        for (int i = 0; i < chRows.size(); i++) {
            if (chRows.get(i) == ordered.get(Math.min(index, ordered.size() - 1))) { pos = i; break; }
        }
        chList.setSelection(pos);
    }

    private void pickChannel(int position) {
        if (position < 0 || position >= chRows.size()) return;
        Object o = chRows.get(position);
        if (!(o instanceof Channel)) return;
        int idx = repo.ordered().indexOf((Channel) o);
        if (idx < 0) return;
        if (idx == index && "live".equals(mode) && started) {
            closeChannelPanel();
            return;
        }
        closeChannelPanel();
        index = idx;
        chSelected = idx;
        retryCount = 0;
        adapting = false;
        reviving = false;
        ui.removeCallbacks(reviveWatch);
        mode = "live";
        catchProg = null;
        refreshTexts();
        showOsd();
        playLive();   // 不再先 stop:交给 playLive 决定是承接还是在旧实例上重开
    }

    private class ChAdapter extends BaseAdapter {
        public int getCount() { return chRows.size(); }
        public Object getItem(int i) { return chRows.get(i); }
        public long getItemId(int i) { return i; }
        public boolean isEnabled(int i) { return chRows.get(i) instanceof Channel; }

        /** 两种行:分组标题(0) / 频道(1)。分开回收,免得把标题行当频道行复用。 */
        public int getViewTypeCount() { return 2; }

        public int getItemViewType(int i) { return chRows.get(i) instanceof Channel ? 1 : 0; }

        public View getView(int i, View convert, ViewGroup parent) {
            Object o = chRows.get(i);
            if (!(o instanceof Channel)) {
                TextView tv = (convert instanceof TextView) ? (TextView) convert
                        : new TextView(FullscreenActivity.this);
                tv.setLayoutParams(new ListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                tv.setText((String) o);
                tv.setTextSize(16);
                tv.setTextColor(0xFF7C8590);
                tv.setPadding(dp(10), dp(16), dp(10), dp(6));
                tv.setBackgroundColor(0x00000000);
                tv.setFocusable(false);
                tv.setEnabled(false);
                return tv;
            }

            android.widget.LinearLayout row;
            TextView num, tv;
            if (convert instanceof android.widget.LinearLayout) {
                row = (android.widget.LinearLayout) convert;
                num = (TextView) row.getChildAt(0);
                tv = (TextView) row.getChildAt(1);
            } else {
                row = new android.widget.LinearLayout(FullscreenActivity.this);
                row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                row.setLayoutParams(new ListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                num = new TextView(FullscreenActivity.this);
                tv = new TextView(FullscreenActivity.this);
                // 两个子视图同高、垂直居中,基线才不会一高一低
                row.addView(num, new android.widget.LinearLayout.LayoutParams(dp(74), dp(52)));
                row.addView(tv, new android.widget.LinearLayout.LayoutParams(0, dp(52), 1f));
            }

            Channel c = (Channel) o;
            int pos = repo.ordered().indexOf(c);
            boolean cur = pos == chSelected;

            num.setText(String.valueOf(pos + 1));
            num.setTextSize(25);
            num.setTypeface(null, android.graphics.Typeface.BOLD);
            num.setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.END);
            num.setPadding(0, 0, dp(18), 0);
            num.setTextColor(cur ? 0xFF02CAB0 : 0xFF9AA6B2);

            tv.setText(c.name);
            tv.setTextSize(22);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tv.setGravity(android.view.Gravity.CENTER_VERTICAL);
            tv.setTextColor(cur ? 0xFF02CAB0 : 0xFFDCE3EA);
            tv.setPadding(0, 0, dp(16), 0);

            row.setBackgroundColor(0x00000000);
            row.setFocusable(false);
            row.setEnabled(true);
            return row;
        }
    }

    private void toggleEpgPanel() {
        if (epgPanel.getVisibility() == View.VISIBLE) closeEpg();
        else openEpg();
    }

    private static long midnight(long sec) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(sec * 1000L);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() / 1000L;
    }

    private static String dayLabel(long day, long today) {
        long d = (day - today) / 86400L;
        if (d == 0) return "今天";
        if (d == 1) return "明天";
        if (d == -1) return "昨天";
        if (d == -2) return "前天";
        return Time.date(day);
    }

    /**
     * 焦点在时用亮色,失去焦点用暗色(faded=0 表示失焦不显示)。
     * 日期栏需要失焦后仍能看到当前选的是哪天,节目栏则不需要。
     */
    private android.graphics.drawable.Drawable focusSelector(int faded) {
        android.graphics.drawable.StateListDrawable d = new android.graphics.drawable.StateListDrawable();
        d.addState(new int[]{android.R.attr.state_focused},
                new android.graphics.drawable.ColorDrawable(0x5502CAB0));
        d.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(faded));
        return d;
    }

    private void notifyListChanged(ListView l) {
        if (l == null || l.getAdapter() == null) return;
        try { ((android.widget.BaseAdapter) l.getAdapter()).notifyDataSetChanged(); } catch (Throwable ignored) { }
    }

    private void openEpg() {
        Channel c = at(index);
        if (c == null) return;
        epgChannel.setText(c.name);
        long today = midnight(System.currentTimeMillis() / 1000L);
        java.util.TreeSet<Long> days = new java.util.TreeSet<Long>();
        for (Programme p : epg.of(c.name)) days.add(midnight(p.start));
        dayStarts.clear();
        dayLabels.clear();
        for (Long d : days) { dayStarts.add(d); dayLabels.add(dayLabel(d, today)); }
        if (dayStarts.isEmpty()) { dayStarts.add(today); dayLabels.add("今天"); }
        dayIndex = 0;
        for (int i = 0; i < dayStarts.size(); i++) if (dayStarts.get(i) == today) dayIndex = i;
        dayList.setAdapter(new DayAdapter());
        dayList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                dayIndex = position;
                buildEpgRows(dayStarts.get(position));
                epgList.requestFocus();
            }
        });
        dayList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == dayIndex) return;
                dayIndex = position;
                buildEpgRows(dayStarts.get(position));
            }
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        dayList.setSelection(dayIndex);
        buildEpgRows(dayStarts.get(dayIndex));
        epgPanel.setVisibility(View.VISIBLE);
        setOsdVisible(false);   // 面板是半透明的,不藏起来会透出信息卡
        dayList.requestFocus();
    }

    private void closeEpg() {
        epgPanel.setVisibility(View.GONE);
        root.requestFocus();
        showOsd();
    }

    private void buildEpgRows(long dayStart) {
        Channel c = at(index);
        if (c == null) return;
        long now = System.currentTimeMillis() / 1000L;
        epgRows.clear();
        for (Programme p : epg.of(c.name)) {
            if (midnight(p.start) == dayStart) epgRows.add(p);
        }
        epgList.setAdapter(new EpgAdapter());
        epgList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                playFromEpg(position);
            }
        });
        int sel = 0;
        for (int i = 0; i < epgRows.size(); i++) {
            Programme p = epgRows.get(i);
            if (p.start <= now && p.stop > now) { sel = i; break; }
        }
        epgList.setSelection(sel);
    }

    private void playFromEpg(int position) {
        if (position < 0 || position >= epgRows.size()) return;
        Programme p = epgRows.get(position);
        long now2 = System.currentTimeMillis() / 1000L;
        if (p.stop <= now2) {
            closeEpg();
            playCatchup(p);
        } else if (p.start <= now2) {
            closeEpg();
            player.stop();
            playLive();
        } else {
            Toast.makeText(this, "还没播到", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int kk = event.getKeyCode();
            if (kk == KeyEvent.KEYCODE_CHANNEL_UP || kk == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                if (chPanel.getVisibility() == View.VISIBLE) closeChannelPanel();
                if (epgPanel.getVisibility() == View.VISIBLE) closeEpg();
                // 与方向键 ▲ 保持一致:频道+ 往上走(上一个台),频道- 往下走
                switchChannel(kk == KeyEvent.KEYCODE_CHANNEL_UP ? -1 : 1);
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && chPanel.getVisibility() == View.VISIBLE) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                pickChannel(chList.getSelectedItemPosition());
                return true;
            }
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) {
                closeChannelPanel();
                return true;
            }
            // 上下键:只在到顶/到底时吃掉事件(避免漏到换台),其它情况交给 ListView 自己滚,
            // 这样高亮是跟着选择走的,不会每次都把选中项贴到最上面
            if (k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN) {
                int delta = (k == KeyEvent.KEYCODE_DPAD_UP) ? -1 : 1;
                int pos = chList.getSelectedItemPosition();
                if (pos < 0) pos = 0;
                int np = pos + delta;
                while (np >= 0 && np < chRows.size() && !(chRows.get(np) instanceof Channel)) np += delta;
                if (np < 0 || np >= chRows.size()) return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && epgPanel.getVisibility() == View.VISIBLE) {
            int k = event.getKeyCode();
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU) {
                closeEpg();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT && dayList.hasFocus()) {
                epgList.requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT && epgList.hasFocus()) {
                dayList.requestFocus();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER) {
                if (dayList.hasFocus()) epgList.requestFocus();
                else playFromEpg(epgList.getSelectedItemPosition());
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private class EpgAdapter extends BaseAdapter {
        public int getCount() { return epgRows.size(); }
        public Object getItem(int i) { return epgRows.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View convert, ViewGroup parent) {
            LinearLayout row;
            TextView time, title, tag;
            if (convert instanceof LinearLayout) {
                row = (LinearLayout) convert;
                time = (TextView) row.getChildAt(0);
                title = (TextView) row.getChildAt(1);
                tag = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(FullscreenActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setLayoutParams(new ListView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                row.setPadding(dp(26), dp(15), dp(26), dp(15));
                time = new TextView(FullscreenActivity.this);
                time.setTextSize(17);
                time.setTextColor(0xFF8FA0B0);
                time.setWidth(dp(110));
                title = new TextView(FullscreenActivity.this);
                title.setTextSize(21);
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                title.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                tag = new TextView(FullscreenActivity.this);
                tag.setTextSize(14);
                tag.setPadding(dp(14), 0, 0, 0);
                row.addView(time);
                row.addView(title);
                row.addView(tag);
            }
            Programme p = epgRows.get(i);
            long now = System.currentTimeMillis() / 1000L;
            time.setText(Time.hhmm(p.start));
            title.setText(p.title);
            if (p.stop <= now) {
                tag.setText("回看");
                tag.setTextColor(0xFF02CAB0);
                title.setTextColor(0xFFDCE3EA);
            } else if (p.start <= now) {
                tag.setText("直播中");
                tag.setTextColor(0xFF3DDC84);
                title.setTextColor(Color.WHITE);
            } else {
                tag.setText("未播");
                tag.setTextColor(0xFF7C8590);
                title.setTextColor(0xFFC3CCD6);
            }
            row.setBackgroundColor(0x00000000);
            return row;
        }
    }

    private class DayAdapter extends BaseAdapter {
        public int getCount() { return dayLabels.size(); }
        public Object getItem(int i) { return dayLabels.get(i); }
        public long getItemId(int i) { return i; }

        public View getView(int i, View convert, ViewGroup parent) {
            TextView tv = (convert instanceof TextView) ? (TextView) convert : new TextView(FullscreenActivity.this);
            tv.setLayoutParams(new ListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            tv.setText(dayLabels.get(i));
            tv.setTextSize(21);
            tv.setTextColor(0xFFDCE3EA);
            tv.setPadding(dp(24), dp(19), dp(24), dp(19));
            tv.setBackgroundColor(0x00000000);
            tv.setFocusable(false);
            return tv;
        }
    }

    // ---------- 按键 ----------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (epgPanel.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MENU) {
                closeEpg();
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            appendDigit(keyCode - KeyEvent.KEYCODE_0);
            return true;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                switchChannel(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                switchChannel(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if ("catchup".equals(mode)) { seekCatch(-60); } else { volume(-1); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if ("catchup".equals(mode)) { seekCatch(60); } else { volume(1); }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                openChannelPanel();
                return true;
            case KeyEvent.KEYCODE_MENU:
                toggleEpgPanel();
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (chPanel.getVisibility() == View.VISIBLE) {
                    closeChannelPanel();
                    return true;
                }
                if ("catchup".equals(mode)) {
                    playLive();
                    return true;
                }
                finish();
                return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void switchChannel(int delta) {
        tKeyAt = android.os.SystemClock.elapsedRealtime();
        int n = repo.ordered().size();
        if (n == 0) return;
        index = ((index + delta) % n + n) % n;
        retryCount = 0;
        adapting = false;
        reviving = false;
        ui.removeCallbacks(reviveWatch);
        mode = "live";
        catchProg = null;
        // 先把台名亮出来,再延迟开流;中途继续按键就取消,避免连开一串会话
        refreshTexts();
        showOsd();
        ui.removeCallbacks(switchPending);
        switchPending = new Runnable() {
            public void run() {
                playLive();
            }
        };
        ui.postDelayed(switchPending, 100);
    }

    private void seekCatch(int deltaSec) {
        if (catchProg == null) return;
        long total = catchProg.stop - catchProg.start;
        long pos = Math.min(total - 20, Math.max(0, nowProgress() + deltaSec));
        catchOffset = pos;
        player.stop();
        openCatchup();
    }

    private long nowProgress() {
        long now = System.currentTimeMillis() / 1000L;
        return Math.max(0, now - catchOpenedAt + catchOffset);
    }

    private void volume(int dir) {
        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI);
    }

    private void appendDigit(int d) {
        digits += d;
        tvJump.setText("跳到 " + digits + "_");
        showOsd();
        ui.removeCallbacks(digitCommit);
        ui.postDelayed(digitCommit, DIGIT_TIMEOUT_MS);
    }

    private final Runnable digitCommit = new Runnable() {
        public void run() {
            String d = digits;
            digits = "";
            tvJump.setText("");
            if (d.isEmpty()) return;
            int num;
            try { num = Integer.parseInt(d); } catch (Exception e) { return; }
            if (num >= 1 && num <= repo.ordered().size()) {
                index = num - 1;
                mode = "live";
                catchProg = null;
                refreshTexts();
                showOsd();
                ui.removeCallbacks(switchPending);
                switchPending = new Runnable() {
                    public void run() {
                        player.stop();
                        playLive();
                    }
                };
                ui.postDelayed(switchPending, 100);
            } else {
                Toast.makeText(FullscreenActivity.this, "没有 " + num + " 频道", Toast.LENGTH_SHORT).show();
                showOsd();
            }
        }
    };

    /** 信息卡和右上角台号一起显隐。 */
    private void setOsdVisible(boolean show) {
        osd.setVisibility(show ? View.VISIBLE : View.GONE);
        if (tvNum != null) tvNum.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void showOsd() {
        setOsdVisible(true);
        ui.removeCallbacks(hideOsd);
        ui.postDelayed(hideOsd, OSD_HIDE_MS);
    }

    private final Runnable hideOsd = new Runnable() {
        public void run() {
            if (epgPanel.getVisibility() != View.VISIBLE) setOsdVisible(false);
        }
    };

    // ---------- surface / lifecycle ----------

    public void surfaceCreated(SurfaceHolder holder) {
        if (repoReady) playLive();
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    public void surfaceDestroyed(SurfaceHolder holder) { player.stop(); }

    @Override
    protected void onResume() {
        super.onResume();
        resumedAt = android.os.SystemClock.elapsedRealtime();
        // 从局域网页面改了顺序回来:重排列表,并把当前台的下标跟着挪过去
        String ord = Config.order(this);
        if (lastOrder == null) lastOrder = ord;
        if (!ord.equals(lastOrder)) {
            lastOrder = ord;
            Channel cur = at(index);
            String curUrl = cur == null ? null : cur.url;
            repo.applyOrder(this);
            java.util.List<Channel> list = repo.ordered();
            for (int i = 0; i < list.size(); i++) {
                if (curUrl != null && list.get(i).url.equals(curUrl)) { index = i; break; }
            }
            Log.i(TAG, "order reloaded, index=" + index);
            if (chPanel.getVisibility() == View.VISIBLE) buildChRows();
        }
        // 从设置页回来:同步"标清拉伸"开关,playLive() 会带着新值重建
        boolean fs = Config.fullscreenSd(this);
        if (fs != PlayerCtl.FULLSCREEN_SD) {
            PlayerCtl.FULLSCREEN_SD = fs;
            Log.i(TAG, "fullscreen setting -> " + fs);
        }
        if (repoReady && surface.getHolder().getSurface() != null
                && surface.getHolder().getSurface().isValid()) {
            playLive();
        }
    }

    @Override
    protected void onPause() {
        player.stop();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handoverGen++;
        if (preparing != null) { try { preparing.release(); } catch (Throwable ignored) { } preparing = null; }
        if (nextProxy != null) { nextProxy.stop(); nextProxy = null; }
        if (proxy != null) proxy.stop();
        ui.removeCallbacksAndMessages(null);
        player.release();
        super.onDestroy();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}