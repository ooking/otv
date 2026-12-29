package com.xiaomitv.dtmb;

import android.app.Activity;
import androidx.media3.common.C;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.media.tv.TvTrackInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.MalformedURLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements TvScreen.Actions, Playback.Listener {
    private static final String TAG = "DtmbListings";
    private static final int LISTINGS_REQUEST = 1;
    private static final int XMLTV_REQUEST = 2;
    private static final String PREF_PERMISSION_ASKED = "listings_permission_asked";
    private static final String STATE_MUTE_WARNED = "mute_warned";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService queries = Executors.newSingleThreadExecutor();
    private final Runnable refreshChannels = this::loadChannels;
    private final ContentObserver channelObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            scheduleChannelRefresh();
        }
    };
    private final ContentObserver guideObserver = new ContentObserver(handler) {
        @Override
        public void onChange(boolean selfChange) {
            if (active) guide.onProgramsChanged();
        }
    };
    private final TvInputManager.TvInputCallback inputCallback = new TvInputManager.TvInputCallback() {
        @Override
        public void onInputAdded(String inputId) {
            scheduleChannelRefresh();
        }

        @Override
        public void onInputRemoved(String inputId) {
            scheduleChannelRefresh();
        }
    };

    private AudioManager audioManager;
    private TvInputManager inputs;
    private TvListings listings;
    private ProgramGuide guide;
    private ProgramReminders reminders;
    private TvScreen screen;
    private Playback playback;
    private XiaomiAvSettings avSettings;
    private ChannelPreviews previews;
    private MediaSession mediaSession;
    private SharedPreferences preferences;
    private RemoteHelpDialog helpDialog;
    private AboutDialog aboutDialog;
    private UsageTracker usage;
    private UsageDialog usageDialog;
    private Set<String> favorites = Collections.emptySet();
    private Set<String> hiddenChannels = Collections.emptySet();
    private List<Long> channelOrder = Collections.emptyList();
    private List<TvListings.Channel> rawChannels = Collections.emptyList();
    private List<TvListings.Channel> allChannels = Collections.emptyList();
    private List<TvListings.Channel> channels = Collections.emptyList();
    private TvListings.Channel current;
    private CancellationSignal channelQuery;
    private boolean active;
    private boolean resumePlayback;
    private boolean observing;
    private IptvCatalog catalog;
    private IptvPlayer internet;
    private SubscriptionDialogs subscriptions;
    private PhonePairing phone;
    private AlertDialog exitDialog;
    private boolean moreOptions;
    private ChannelManageDialog channelManager;
    private long channelRevision;
    private boolean startupApplied;
    private ChannelBrowser browser;
    private List<TvListings.Channel> broadcast;
    private TvScreen.EmptyState broadcastState;
    private final Runnable idleProxy = new Runnable() {
        @Override public void run() {
            if (!internet.usingBridge()) catalog.network.releaseIdle();
            if (active) handler.postDelayed(this, 60000);
        }
    };
    private boolean muteWarned;
    private TvScreen.EmptyState emptyState = TvScreen.EmptyState.messageOnly("");
    private final StringBuilder digitBuffer = new StringBuilder();
    private final Runnable commitDigits = this::commitDigitSelection;
    private boolean okLongPressTriggered;
    private final Runnable okLongPress = () -> {
        if (!active || screen.panelOpen()) return;
        okLongPressTriggered = true;
        cancelDigitInput();
        options();
    };

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppLanguage.wrap(newBase));
    }

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        usage = new UsageTracker(this, handler);
        if (savedState != null) {
            startupApplied = savedState.getBoolean("startup_applied",false);
            muteWarned = savedState.getBoolean(STATE_MUTE_WARNED, false);
        }
        emptyState = TvScreen.EmptyState.messageOnly(getString(R.string.empty_loading_channels));
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        mediaSession = new MediaSession(this, TAG);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (current != null) tune(current);
            }

            @Override
            public void onPause() {
                stopPlayers();
            }

            @Override
            public void onStop() {
                stopPlayers();
            }
        });
        audioManager = getSystemService(AudioManager.class);
        inputs = getSystemService(TvInputManager.class);
        listings = new TvListings(this);
        preferences = getSharedPreferences("live_tv", MODE_PRIVATE);
        favorites = new HashSet<>(preferences.getStringSet("favorites", Collections.emptySet()));
        hiddenChannels = ChannelManager.loadHidden(preferences);
        channelOrder = ChannelManager.loadOrder(preferences);
        previews = new ChannelPreviews(handler);
        reminders = new ProgramReminders(this, handler, preferences, this::findChannel, this::select, () -> {
            refreshOpenGuide();
            refreshOptions();
        });
        screen = new TvScreen(this, handler, this, previews, preferences, reminders);
        avSettings = new XiaomiAvSettings(this, screen::hidePanels);
        guide = new ProgramGuide(this, listings, handler, this::renderGuide);
        playback = new Playback(this, screen.video, audioManager, preferences, handler,
                this);
        catalog = new IptvCatalog(this, preferences, handler, guide, this::mergeChannels,
                id -> { if (active) Toast.makeText(this,id,Toast.LENGTH_LONG).show(); });
        internet = new IptvPlayer(this, screen.stream, catalog, preferences, this);
        subscriptions = new SubscriptionDialogs(this, preferences, catalog, this::networkChanged, this::openPhone);
        browser = new ChannelBrowser(this, preferences, catalog, this::renderGuide, () -> openPhone("groups"));
        previews.network(catalog.network);
        // 新安装默认开启小米音频兼容，避免小米/红米电视首次打开有画无声
        playback.setXiaomiAudioEnabled(preferences.getBoolean("xiaomi_audio", true));
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("startup_applied",startupApplied);
        outState.putBoolean(STATE_MUTE_WARNED, muteWarned);
    }

    @Override
    protected void onResume() {
        super.onResume();
        usage.resume();
        active = true;
        resumePlayback = true;
        if (inputs != null) inputs.registerCallback(inputCallback, handler);
        if (canReadListings()) observeListings();
        guide.start();
        catalog.start();
        startPhone();
        handler.removeCallbacks(idleProxy);
        handler.postDelayed(idleProxy, 60000);
        loadChannels();
    }

    @Override
    protected void onPause() {
        active = false;
        usage.pause();
        if (phone != null) { phone.close(); phone = null; }
        if (exitDialog != null) exitDialog.dismiss();
        subscriptions.pause();
        catalog.pause();
        handler.removeCallbacks(idleProxy);
        handler.postDelayed(idleProxy, 65000);
        updateScreenKeepOn(false);
        updateMediaSession(false);
        handler.removeCallbacks(refreshChannels);
        cancelDigitInput();
        cancelOkLongPress();
        guide.stop();
        reminders.stop();
        screen.clearBanner();
        screen.clearTransition();
        cancelChannelQuery();
        if (observing) {
            getContentResolver().unregisterContentObserver(channelObserver);
            getContentResolver().unregisterContentObserver(guideObserver);
            observing = false;
        }
        if (inputs != null) inputs.unregisterCallback(inputCallback);
        stopPlayers();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        dismissHelpDialog();
        dismissAboutDialog();
        if (usageDialog != null) usageDialog.dismiss();
        if (channelManager != null) channelManager.dismiss();
        usage.close();
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
        handler.removeCallbacks(idleProxy);
        previews.close();
        internet.close();
        catalog.close();
        screen.finish();
        guide.close();
        queries.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == LISTINGS_REQUEST && active) {
            if (canReadListings()) {
                observeListings();
                guide.start();
            }
            loadChannels();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != XMLTV_REQUEST || result != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null || !"content".equals(uri.getScheme())) return;
        Toast.makeText(this, R.string.xmltv_toast_importing, Toast.LENGTH_SHORT).show();
        guide.importXmlTv(uri, this::showImportResult);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        boolean firstPress = event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0;
        switch (key) {
            case KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
                    KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN -> {
                if (firstPress) {
                    cancelDigitInput();
                    boolean up = key == KeyEvent.KEYCODE_CHANNEL_UP || key == KeyEvent.KEYCODE_PAGE_UP;
                    step(up ? 1 : -1);
                }
                return true;
            }
            case KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                if (firstPress) {
                    cancelDigitInput();
                    options();
                }
                return true;
            }
            case KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_TV_DATA_SERVICE -> {
                if (firstPress) {
                    cancelDigitInput();
                    openGuide();
                }
                return true;
            }
            case KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> {
                if (firstPress) showAudioTracks();
                return true;
            }
            case KeyEvent.KEYCODE_CAPTIONS -> {
                if (firstPress) showSubtitleTracks();
                return true;
            }
            case KeyEvent.KEYCODE_INFO -> {
                if (firstPress && !screen.panelOpen()) showProgramInfo();
                return true;
            }
            case KeyEvent.KEYCODE_ESCAPE -> {
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    onBackPressed();
                }
                return true;
            }
            default -> { }
        }
        if (screen.handleGuideKey(event)) return true;
        if (!screen.panelOpen()) {
            int digit = keyToDigit(key);
            if (digit >= 0) {
                if (firstPress) appendChannelDigit(digit);
                return true;
            }
            boolean released = event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled();
            switch (key) {
                case KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (firstPress) {
                        cancelDigitInput();
                        step(key == KeyEvent.KEYCODE_DPAD_UP ? 1 : -1);
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (event.getRepeatCount() == 0) {
                            okLongPressTriggered = false;
                            if (digitBuffer.length() == 0) {
                                handler.removeCallbacks(okLongPress);
                                handler.postDelayed(okLongPress, ViewConfiguration.getLongPressTimeout());
                            }
                        }
                        return true;
                    }
                    cancelOkLongPress();
                    if (released) {
                        if (okLongPressTriggered) {
                            okLongPressTriggered = false;
                        } else if (digitBuffer.length() > 0) {
                            commitDigitSelection();
                        } else {
                            openChannels();
                        }
                    } else {
                        okLongPressTriggered = false;
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (released) {
                        cancelDigitInput();
                        openGuide();
                    }
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (released) {
                        cancelDigitInput();
                        showProgramInfo();
                    }
                    return true;
                }
                default -> { }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (digitBuffer.length() > 0) {
            cancelDigitInput();
            return;
        }
        if (screen.optionsOpen() && moreOptions) {
            moreOptions = false;
            screen.replaceOptions(optionItems(),false);
        } else if (!screen.back() && exitDialog == null) {
            exitDialog = new AlertDialog.Builder(this)
                    .setTitle(R.string.exit_question)
                    .setNegativeButton(R.string.action_cancel,null)
                    .setPositiveButton(R.string.exit_app,(d,i) -> finish())
                    .setOnDismissListener(d -> exitDialog = null)
                    .show();
            exitDialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }
    }

    private void cancelOkLongPress() {
        handler.removeCallbacks(okLongPress);
    }

    private void cancelDigitInput() {
        handler.removeCallbacks(commitDigits);
        if (digitBuffer.length() > 0) {
            digitBuffer.setLength(0);
            screen.clearChannelDigits();
        }
    }

    private void appendChannelDigit(int digit) {
        if (visibleChannels().isEmpty()) return;
        if (digitBuffer.length() >= 4) digitBuffer.setLength(0);
        digitBuffer.append(digit);
        screen.showChannelDigits(digitBuffer.toString());
        handler.removeCallbacks(commitDigits);
        handler.postDelayed(commitDigits, 1_600L);
    }

    private void commitDigitSelection() {
        handler.removeCallbacks(commitDigits);
        String digits = digitBuffer.toString();
        digitBuffer.setLength(0);
        screen.clearChannelDigits();
        if (digits.isEmpty() || !active) return;
        TvListings.Channel matched = findChannelByDigits(visibleChannels(), digits);
        if (matched != null) {
            select(matched);
        } else {
            Toast.makeText(this, getString(R.string.digit_channel_not_found, digits),
                    Toast.LENGTH_SHORT).show();
        }
    }

    static int keyToDigit(int keyCode) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            return keyCode - KeyEvent.KEYCODE_0;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            return keyCode - KeyEvent.KEYCODE_NUMPAD_0;
        }
        return -1;
    }

    /**
     * 按遥控器输入的数字串查找目标频道：优先精确匹配台号（忽略前导 0），其次匹配起始数字，最后按 1-based 列表序号兜底。
     */
    static TvListings.Channel findChannelByDigits(List<TvListings.Channel> list, String digits) {
        if (list == null || list.isEmpty() || digits == null || digits.isEmpty()) return null;
        long targetNum;
        try {
            targetNum = Long.parseLong(digits);
        } catch (NumberFormatException ignored) {
            return null;
        }
        for (TvListings.Channel c : list) {
            if (digits.equals(c.number())) return c;
        }
        for (TvListings.Channel c : list) {
            String num = c.number();
            if (num.isEmpty()) continue;
            try {
                if (Long.parseLong(num) == targetNum) return c;
            } catch (NumberFormatException ignored) {
                // 非纯数字台号留给下一步 sortNumber 匹配
            }
        }
        for (TvListings.Channel c : list) {
            if (c.sortNumber() == targetNum) return c;
        }
        if (targetNum >= 1 && targetNum <= list.size()) {
            return list.get((int) targetNum - 1);
        }
        return null;
    }

    @Override
    public void select(TvListings.Channel channel) {
        if (!active) return;
        current = channel;
        screen.hidePanels();
        renderChannels();
        if (channel.iptv() ? internet.id() == channel.id() && internet.ready()
                : playback.requestedChannelId() == -1 && playback.isReady(channel.id())) {
            showProgram(channel, true, false);
        } else {
            tune(channel);
        }
    }

    private void stopPlayers() {
        internet.stop();
        playback.stop();
    }

    private void tune(TvListings.Channel target) {
        if (!active) return;
        if (target.iptv()) {
            if (playback.channelId() != -1 || playback.requestedChannelId() != -1) playback.stop();
            screen.setBroadcastVisible(false);
            internet.tune(target);
        } else {
            internet.stop();
            screen.setBroadcastVisible(true);
            String inputId = target.inputId();
            if (inputId.isEmpty()) {
                List<TvInputInfo> tuners = discoverTuners();
                if (!tuners.isEmpty()) inputId = tuners.get(0).getId();
            }
            playback.tune(target.id(), inputId);
        }
    }

    private long playingId() {
        return internet.id() == -1 ? playback.channelId() : internet.id();
    }

    private String badges(TvListings.Channel c) {
        return c.iptv() ? internet.badge() : playback.programBadges(c.id());
    }

    private void startPhone() {
        PhoneCenter center = new PhoneCenter(this,preferences,screen,guide,reminders,usage,
                playback,internet,catalog,() -> channels,() -> current,this::step,this::refreshOptions);
        PhoneSettings settings = new PhoneSettings(preferences,catalog,browser,() -> allChannels,
                () -> current,this::applyPhoneChannels,this::networkChanged,center);
        phone = new PhonePairing(this,settings,() -> { if (active) refreshOptions(); });
        phone.start();
    }

    private void openPhone(String tab) {
        if (phone == null) return;
        moreOptions = false;
        screen.hidePanels();
        if (channels.isEmpty()) openChannels();
        phone.show(tab);
    }

    private void phoneSettings() {
        if (phone == null || !phone.connected()) { openPhone("home"); return; }
        new AlertDialog.Builder(this).setTitle(R.string.phone_settings)
                .setMessage(R.string.phone_connected)
                .setPositiveButton(R.string.phone_scan_again,(d,i) -> openPhone("home"))
                .setNeutralButton(R.string.phone_disconnect,(d,i) -> { if (phone != null) phone.disconnect(); })
                .setNegativeButton(R.string.action_back,null).show();
    }

    private void applyPhoneChannels() {
        favorites = new HashSet<>(preferences.getStringSet("favorites",Collections.emptySet()));
        hiddenChannels = ChannelManager.loadHidden(preferences);
        channelOrder = ChannelManager.loadOrder(preferences);
        mergeChannels();
    }

    private void networkChanged() {
        if (!active) return;
        if (current != null && current.iptv()) {
            screen.hidePanels();
            tune(current);
        }
        refreshOptions();
    }

    @Override
    public void onStatus(String status) {
        screen.status(status);
    }

    @Override
    public void onTuning(long id, boolean switching) {
        if (active) usage.live(null);
        previews.cancel();
        guide.cancelTunedRefresh();
        if (switching) screen.beginTransition();
        TvListings.Channel target = findChannel(id);
        if (target != null) {
            current = target;
            showProgram(target, true, true);
            renderChannels();
            refreshOpenGuide();
            refreshOptions();
        }
    }

    @Override
    public void onTuneReady(long id, String notice) {
        if (!active) return;
        TvListings.Channel ready = findChannel(id);
        if (ready == null) {
            if (current != null && current.id() != id) tune(current);
            return;
        }
        current = ready;
        browser.watched(id);
        usage.live((ready.iptv() ? internet.playing() : playback.isPlaying()) ? ready : null);
        reminders.watching(id);
        updateMediaMetadata(ready);
        if (!notice.isEmpty()) {
            Toast.makeText(this, notice, Toast.LENGTH_SHORT).show();
        } else {
            warnIfSystemMuted();
        }
        preferences.edit().putLong("last_channel", id).apply();
        guide.refreshAfterTune(ready);
        if (!ready.iptv() && playback.hasPreviewVideo(id)) {
            previews.schedule(ready, () -> active && playback.hasPreviewVideo(id), this::renderChannels);
        }
        screen.revealVideo();
        showProgram(ready, true, false);
        renderGuide();
        refreshOptions();
    }

    @Override
    public void onPreviewInvalidated(long id, boolean blocked) {
        previews.cancel();
        if (blocked) {
            TvListings.Channel channel = findChannel(id);
            if (channel != null) previews.forget(channel);
            renderChannels();
        }
    }

    @Override
    public void onTuneFailed() {
        updateScreenKeepOn(false);
        updateMediaSession(false);
        screen.clearBanner();
        screen.clearTransition();
        refreshOptions();
    }

    @Override
    public void onTrackStateChanged() {
        refreshOptions();
    }

    @Override
    public void onPlaybackActiveChanged(boolean playing) {
        if (active) usage.live(playing ? findChannel(playingId()) : null);
        if (active && playing) reminders.watching(playingId());
        else reminders.stop();
        updateScreenKeepOn(playing);
        updateMediaSession(playing);
    }

    private void updateScreenKeepOn(boolean keepOn) {
        if (active && keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void updateMediaSession(boolean playing) {
        if (mediaSession == null) return;
        if (playing) {
            PlaybackState state = new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_STOP)
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                    .build();
            mediaSession.setPlaybackState(state);
            updateMediaMetadata(current);
            mediaSession.setActive(true);
        } else {
            PlaybackState state = new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_STOP)
                    .setState(PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0.0f)
                    .build();
            mediaSession.setPlaybackState(state);
            mediaSession.setActive(false);
        }
    }

    private void updateMediaMetadata(TvListings.Channel channel) {
        if (mediaSession == null || channel == null) return;
        MediaMetadata metadata = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, channel.label())
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, channel.label())
                .build();
        mediaSession.setMetadata(metadata);
    }

    private void showProgramInfo() {
        if (screen.hasProgramOverlay()) {
            screen.openProgramDescription();
        } else if (current != null) {
            showProgram(current, false, false);
        } else {
            openChannels();
        }
    }

    @Override
    public void filter() {
        browser.groups(channels);
    }

    @Override public void browse() {
        if (channels.isEmpty()) subscriptions.list(false);
        else browser.browse(channels, c -> {
            TvListings.Channel live = findChannel(c.id());
            if (live != null) select(live);
        });
    }

    @Override public String groupLabel() {
        return browser == null ? getString(R.string.sidebar_filter_all) : browser.label();
    }

    long channelRevision() { return channelRevision; }

    private void favorite() {
        if (current == null) return;
        String id = Long.toString(current.id());
        if (!favorites.add(id)) favorites.remove(id);
        channelRevision++;
        preferences.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
        renderChannels();
        refreshOpenGuide();
        refreshOptions();
    }

    @Override
    public void openGuide() {
        if (channels.isEmpty()) {
            openChannels();
        } else {
            screen.showGuide(visibleChannels(), currentId(), browser.favorites(), guide::schedule);
        }
    }

    private void warnIfSystemMuted() {
        if (muteWarned || audioManager == null) return;
        if (audioManager.isStreamMute(AudioManager.STREAM_MUSIC)
                || audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) <= 0) {
            muteWarned = true;
            Toast.makeText(this, R.string.playback_tv_muted_hint, Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void openHelp() {
        dismissHelpDialog();
        dismissAboutDialog();
        helpDialog = new RemoteHelpDialog(this, screen.style);
        helpDialog.show();
    }

    private void dismissHelpDialog() {
        if (helpDialog != null) {
            if (helpDialog.isShowing()) helpDialog.dismiss();
            helpDialog = null;
        }
    }

    private void openAbout() {
        dismissAboutDialog();
        aboutDialog = new AboutDialog(this, screen.style);
        aboutDialog.show();
    }

    private void dismissAboutDialog() {
        if (aboutDialog != null) {
            if (aboutDialog.isShowing()) aboutDialog.dismiss();
            aboutDialog = null;
        }
    }

    @Override
    public void importXmlTv() {
        chooseXmlTvSource();
    }

    @Override
    public void programDetails(TvListings.Channel channel, TvListings.Program program) {
        screen.programDetails(channel, program);
    }

    @Override
    public void options() {
        moreOptions = false;
        screen.showOptions(optionItems());
    }

    private void refreshOptions() {
        if (screen.optionsOpen()) screen.updateOptions(optionItems());
    }

    private List<TvScreen.Option> optionItems() {
        List<TvScreen.Option> items = new ArrayList<>();
        if (moreOptions) return advancedOptions();
        if (screen.guideOpen()) {
            items.add(new TvScreen.Option(getString(R.string.guide_choose_day), R.drawable.ic_guide,
                    screen::chooseGuideDay));
        }
        items.add(new TvScreen.Option(getString(R.string.phone_settings), R.drawable.ic_phone,
                getString(phone != null && phone.connected() ? R.string.phone_active : R.string.phone_scan),
                this::phoneSettings));
        boolean ip = current != null && current.iptv();
        if (ip) {
            TvListings.Channel target = current;
            items.add(new TvScreen.Option(getString(R.string.ip_route), R.drawable.ic_settings,
                    internet.ready() ? internet.badge()
                            : subscriptions.label(catalog.network.policy(target.feed(), target.id())),
                    () -> subscriptions.route("route_channel_" + target.id())));
            if (target.streams().size() > 1) items.add(new TvScreen.Option(getString(R.string.ip_stream),
                    R.drawable.ic_channels, (internet.source()+1) + " / " + target.streams().size(),
                    () -> subscriptions.sources(target,internet.source())));
            items.add(new TvScreen.Option(getString(R.string.ip_quality), R.drawable.ic_settings,
                    () -> internet.tracks(C.TRACK_TYPE_VIDEO,R.string.ip_quality)));
            if (!internet.ready()) items.add(new TvScreen.Option(getString(R.string.ip_retry),
                    R.drawable.ic_refresh, this::networkChanged));
            TvListings.Channel previous = findChannel(preferences.getLong("last_channel",-1));
            if (previous != null && previous.id() != target.id())
                items.add(new TvScreen.Option(getString(R.string.ip_previous), R.drawable.ic_channels,
                        previous.label(), () -> select(previous)));
        }
        if (current != null) {
            items.add(new TvScreen.Option(getString(R.string.option_audio_tracks), R.drawable.ic_audio,
                    ip ? "" : audioTrackSummary(), this::showAudioTracks));
            items.add(new TvScreen.Option(getString(R.string.option_subtitles), R.drawable.ic_subtitles,
                    ip ? "" : subtitleTrackSummary(), this::showSubtitleTracks));
            String favorite = getString(favorites.contains(Long.toString(current.id()))
                    ? R.string.option_favorite_remove : R.string.option_favorite_add);
            items.add(new TvScreen.Option(favorite, R.drawable.ic_favorite, this::favorite));
        }
        if (!rawChannels.isEmpty()) {
            items.add(new TvScreen.Option(getString(R.string.option_channel_manager), R.drawable.ic_channels,
                    "", current != null, this::openChannelManager));
        }
        items.add(new TvScreen.Option(getString(R.string.option_reminders), R.drawable.ic_reminder,
                reminders.summary(), reminders::manage));
        if (current != null) {
            if (avSettings.hasPictureSettings()) {
                items.add(new TvScreen.Option(getString(R.string.option_picture_settings),
                        R.drawable.ic_picture, avSettings::openPicture));
            }
            if (avSettings.hasSoundSettings()) {
                items.add(new TvScreen.Option(getString(R.string.option_sound_settings),
                        R.drawable.ic_audio, avSettings::openSound));
            }
        }
        items.add(new TvScreen.Option(getString(R.string.option_more), R.drawable.ic_settings,
                "",true,() -> {
                    moreOptions = true;
                    screen.replaceOptions(optionItems(),true);
                }));
        return items;
    }

    private List<TvScreen.Option> advancedOptions() {
        List<TvScreen.Option> items = new ArrayList<>();
        boolean ip = current != null && current.iptv();
        items.add(new TvScreen.Option(getString(R.string.action_back),R.drawable.ic_settings,this::onBackPressed));
        items.add(new TvScreen.Option(getString(R.string.ip_feeds), R.drawable.ic_channels,
                () -> subscriptions.list(false)));
        items.add(new TvScreen.Option(getString(R.string.ip_proxy), R.drawable.ic_settings,
                catalog.network.enabled() ? catalog.network.activeProfile().name() : getString(R.string.ip_disabled),
                () -> subscriptions.list(true)));
        if (current != null) {
            String hideLabel = getString(hiddenChannels.contains(Long.toString(current.id()))
                    ? R.string.option_unhide_channel : R.string.option_hide_channel);
            items.add(new TvScreen.Option(hideLabel, R.drawable.ic_visibility, this::toggleCurrentChannelHidden));
        }
        items.add(new TvScreen.Option(getString(R.string.option_clock), R.drawable.ic_clock,
                screen.clock.summary(), () -> screen.clock.choose(this::refreshOptions)));
        items.add(new TvScreen.Option(getString(R.string.usage_title), R.drawable.ic_usage, () -> {
            if (usageDialog == null) usageDialog = new UsageDialog(this, screen.style, usage);
            usageDialog.show();
        }));
        items.add(new TvScreen.Option(getString(R.string.option_language), R.drawable.ic_language,
                AppLanguage.summary(this), this::showLanguageSettings));
        items.add(new TvScreen.Option(getString(R.string.sidebar_help), R.drawable.ic_help,
                this::openHelp));
        if (findSetupIntent() != null) {
            items.add(new TvScreen.Option(getString(R.string.option_xiaomi_scan), R.drawable.ic_settings,
                    getString(R.string.option_xiaomi_scan_summary), false, this::openSetup));
        }
        if (!channels.isEmpty()) {
            items.add(new TvScreen.Option(getString(R.string.option_import_xmltv),
                    R.drawable.ic_import, this::chooseXmlTvSource));
        }
        if (current != null && !ip) {
            items.add(new TvScreen.Option(getString(R.string.option_audio_diagnostics),
                    R.drawable.ic_audio, this::showAudioDiagnostics));
        }
        if (!ip && playback.supportsXiaomiAudio()) {
            String label = getString(playback.xiaomiAudioEnabled()
                    ? R.string.option_xiaomi_audio_on : R.string.option_xiaomi_audio_off);
            items.add(new TvScreen.Option(label, R.drawable.ic_audio, this::showXiaomiAudioSetting));
        }
        items.add(new TvScreen.Option(getString(R.string.option_about), R.drawable.ic_info,
                "", true, this::openAbout));
        if (!canReadListings() && !discoverTuners().isEmpty()) {
            items.add(new TvScreen.Option(permissionActionLabel(), R.drawable.ic_guide,
                    this::handleListingsPermissionAction));
        }
        return items;
    }

    private void showLanguageSettings() {
        String currentTag = AppLanguage.savedTag(this);
        String[] labels = new String[AppLanguage.OPTIONS.length];
        int selected = 0;
        for (int i = 0; i < AppLanguage.OPTIONS.length; i++) {
            String tag = AppLanguage.OPTIONS[i];
            labels[i] = AppLanguage.optionLabel(this, tag);
            if (tag.equals(currentTag)) selected = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.language_dialog_title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    dialog.dismiss();
                    AppLanguage.apply(this, AppLanguage.OPTIONS[which]);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private String audioTrackSummary() {
        List<TvTrackInfo> tracks = playback.audioTracks();
        if (tracks.isEmpty()) return getString(R.string.audio_summary_none);
        int selected = TrackLabels.selectedIndex(tracks, playback.selectedAudioTrack());
        return selected >= 0
                ? TrackLabels.label(this, tracks.get(selected), selected)
                : getString(R.string.audio_summary_unreported);
    }

    private String subtitleTrackSummary() {
        List<TvTrackInfo> tracks = playback.subtitleTracks();
        if (tracks.isEmpty()) return getString(R.string.subtitle_summary_none);
        int selected = TrackLabels.selectedIndex(tracks, playback.selectedSubtitleTrack());
        return selected >= 0
                ? TrackLabels.subtitleLabel(this, tracks.get(selected), selected)
                : getString(R.string.subtitle_off);
    }

    private void toggleCurrentChannelHidden() {
        if (current == null) return;
        String idStr = Long.toString(current.id());
        if (hiddenChannels.contains(idStr)) {
            hiddenChannels.remove(idStr);
            Toast.makeText(this, getString(R.string.channel_mgr_toast_restored, current.name()),
                    Toast.LENGTH_SHORT).show();
        } else {
            hiddenChannels.add(idStr);
            Toast.makeText(this, getString(R.string.channel_mgr_toast_hidden_hint, current.name()),
                    Toast.LENGTH_SHORT).show();
        }
        ChannelManager.saveHidden(preferences, hiddenChannels);
        reapplyChannels();
    }

    private void openChannelManager() {
        if (allChannels.isEmpty() && rawChannels.isEmpty()) {
            Toast.makeText(this, R.string.channel_mgr_toast_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        screen.hidePanels();
        ChannelManageDialog dialog = new ChannelManageDialog(this, screen.style, allChannels,
                hiddenChannels, favorites, currentId(), new ChannelManageDialog.Listener() {
            @Override
            public void onChannelsUpdated(List<TvListings.Channel> newOrder, Set<String> hidden, Set<String> favs) {
                channelOrder = ChannelManager.extractIds(newOrder);
                ChannelManager.saveOrder(preferences, channelOrder);
                hiddenChannels = new HashSet<>(hidden);
                ChannelManager.saveHidden(preferences, hiddenChannels);
                favorites = new HashSet<>(favs);
                preferences.edit().putStringSet("favorites", new HashSet<>(favorites)).apply();
                reapplyChannels();
            }

            @Override
            public void onResetDefaultOrder() {
                channelOrder = Collections.emptyList();
                ChannelManager.saveOrder(preferences, channelOrder);
                reapplyChannels();
                Toast.makeText(MainActivity.this, R.string.channel_mgr_toast_order_reset, Toast.LENGTH_SHORT).show();
            }
        });
        channelManager = dialog;
        dialog.setOnDismissListener(d -> {
            if (channelManager == dialog) channelManager = null;
        });
        dialog.show();
    }

    private void showSubtitleTracks() {
        if (current != null && current.iptv()) { internet.tracks(C.TRACK_TYPE_TEXT, R.string.subtitle_dialog_title); return; }
        List<TvTrackInfo> tracks = playback.subtitleTracks();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(R.string.subtitle_dialog_title)
                .setNegativeButton(R.string.action_back, null)
                .setNeutralButton(R.string.subtitle_system_style, (view, which) -> showCaptionStyleSettings());
        if (tracks.isEmpty()) {
            dialog.setMessage(R.string.subtitle_dialog_empty);
        } else {
            String[] labels = new String[tracks.size() + 1];
            labels[0] = getString(R.string.subtitle_off);
            int selected = TrackLabels.selectedIndex(tracks, playback.selectedSubtitleTrack()) + 1;
            long channel = playback.channelId();
            for (int index = 0; index < tracks.size(); index++) {
                labels[index + 1] = TrackLabels.subtitleLabel(this, tracks.get(index), index);
            }
            dialog.setSingleChoiceItems(labels, selected, (view, index) -> {
                TvTrackInfo track = index == 0 ? null : tracks.get(index - 1);
                if (!playback.selectSubtitleTrack(channel, track)) {
                    Toast.makeText(this, R.string.subtitle_toast_changed, Toast.LENGTH_SHORT).show();
                }
                view.dismiss();
            });
        }
        dialog.show();
    }

    private void showCaptionStyleSettings() {
        new AlertDialog.Builder(this).setTitle(R.string.subtitle_system_style)
                .setMessage(R.string.caption_style_msg)
                .setPositiveButton(R.string.caption_style_open_settings, (dialog, which) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
                    } catch (ActivityNotFoundException | SecurityException exception) {
                        new AlertDialog.Builder(this).setTitle(R.string.subtitle_system_style)
                                .setMessage(R.string.caption_style_unavailable)
                                .setPositiveButton(R.string.action_close, null).show();
                    }
                }).setNegativeButton(R.string.action_cancel, null).show();
    }

    private void chooseXmlTvSource() {
        new AlertDialog.Builder(this).setTitle(R.string.option_import_xmltv)
                .setItems(new String[]{
                                getString(R.string.xmltv_source_hk),
                                getString(R.string.xmltv_source_hoy),
                                getString(R.string.xmltv_source_url),
                                getString(R.string.xmltv_source_local)
                        },
                        (dialog, which) -> {
                            switch (which) {
                                case 0 -> downloadXmlTv(XmlTvImporter.HONG_KONG_FEED);
                                case 1 -> downloadXmlTv(
                                        "https://raw.githubusercontent.com/litiande03/epg/master/pl.xml.gz");
                                case 2 -> askXmlTvUrl();
                                case 3 -> openXmlTv();
                                default -> { }
                            }
                        })
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private void askXmlTvUrl() {
        EditText field = new EditText(this);
        field.setSingleLine();
        field.setHint("https://…");
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle(R.string.xmltv_url_title).setView(field)
                .setPositiveButton(R.string.action_import, (dialog, which) ->
                        downloadXmlTv(field.getText().toString().trim()))
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private void downloadXmlTv(String address) {
        try {
            URI uri = new URI(address);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null) {
                showImportResult(getString(R.string.xmltv_err_direct_https));
                return;
            }
            guide.downloadXmlTv(uri.toURL(), this::showImportResult);
            Toast.makeText(this, R.string.xmltv_toast_downloading, Toast.LENGTH_SHORT).show();
        } catch (URISyntaxException | MalformedURLException exception) {
            showImportResult(getString(R.string.xmltv_err_valid_https));
        }
    }

    private void showImportResult(String message) {
        new AlertDialog.Builder(this).setTitle(R.string.xmltv_result_title)
                .setMessage(message).setPositiveButton(R.string.action_close, null).show();
    }

    private void openXmlTv() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, XMLTV_REQUEST);
        } catch (ActivityNotFoundException exception) {
            new AlertDialog.Builder(this).setTitle(R.string.xmltv_result_title)
                    .setMessage(R.string.xmltv_err_no_picker)
                    .setPositiveButton(R.string.action_close, null).show();
        }
    }

    private void showAudioTracks() {
        if (current != null && current.iptv()) { internet.tracks(C.TRACK_TYPE_AUDIO, R.string.option_audio_tracks); return; }
        List<TvTrackInfo> tracks = playback.audioTracks();
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(R.string.option_audio_tracks)
                .setNegativeButton(R.string.action_close, null);
        boolean hasUnlabeledTrack = false;
        if (tracks.isEmpty()) {
            builder.setMessage(R.string.audio_dialog_empty);
        } else {
            String[] labels = new String[tracks.size()];
            int selected = TrackLabels.selectedIndex(tracks, playback.selectedAudioTrack());
            long channel = playback.channelId();
            for (int index = 0; index < tracks.size(); index++) {
                TvTrackInfo track = tracks.get(index);
                labels[index] = TrackLabels.label(this, track, index);
                if (TrackLabels.trackName(this, track).isEmpty()) hasUnlabeledTrack = true;
            }
            builder.setSingleChoiceItems(labels, selected, (view, index) -> {
                if (!playback.selectAudioTrack(channel, tracks.get(index).getId())) {
                    Toast.makeText(this, R.string.audio_toast_changed, Toast.LENGTH_SHORT).show();
                }
                view.dismiss();
            });
        }
        AlertDialog dialog = builder.show();
        if (tracks.size() > 1 && hasUnlabeledTrack && dialog.getListView() != null) {
            TvStyle style = new TvStyle(this);
            TextView hint = new TextView(this);
            hint.setText(R.string.audio_dialog_hint);
            hint.setTextColor(TvStyle.MUTED);
            hint.setTextSize(14f);
            int padH = style.dp(24);
            int padV = style.dp(12);
            hint.setPadding(padH, padV, padH, padV);
            hint.setFocusable(false);
            dialog.getListView().addFooterView(hint, null, false);
        }
    }

    private boolean isListingsPermissionPermanentlyDenied() {
        return !canReadListings()
                && preferences.getBoolean(PREF_PERMISSION_ASKED, false)
                && !shouldShowRequestPermissionRationale(TvListings.PERMISSION);
    }

    private String permissionActionLabel() {
        return getString(isListingsPermissionPermanentlyDenied()
                ? R.string.option_open_app_settings
                : R.string.option_grant_listings_permission);
    }

    private void handleListingsPermissionAction() {
        if (isListingsPermissionPermanentlyDenied()) {
            openAppPermissionSettings();
        } else {
            requestListingsPermission();
        }
    }

    private void requestListingsPermission() {
        preferences.edit().putBoolean(PREF_PERMISSION_ASKED, true).apply();
        requestPermissions(new String[]{TvListings.PERMISSION}, LISTINGS_REQUEST);
    }

    private void openAppPermissionSettings() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(intent);
            screen.hidePanels();
        } catch (ActivityNotFoundException | SecurityException exception) {
            Log.i(TAG, "App details settings unavailable", exception);
            new AlertDialog.Builder(this)
                    .setTitle(R.string.option_open_app_settings)
                    .setMessage(R.string.app_settings_unavailable)
                    .setPositiveButton(R.string.action_close, null)
                    .show();
        }
    }

    private void showAudioDiagnostics() {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(R.string.option_audio_diagnostics)
                .setMessage(playback.diagnostics()).setNegativeButton(R.string.action_close, null);
        if (playback.channelId() != -1) {
            dialog.setPositiveButton(R.string.diag_retry_audio, (view, which) -> {
                playback.retryVolume();
                showAudioDiagnostics();
            });
        }
        dialog.show();
    }

    private void showXiaomiAudioSetting() {
        boolean enable = !playback.xiaomiAudioEnabled();
        new AlertDialog.Builder(this).setTitle(R.string.xiaomi_audio_title)
                .setMessage(R.string.xiaomi_audio_msg)
                .setPositiveButton(enable ? R.string.action_enable : R.string.action_disable, (dialog, which) -> {
                    playback.setXiaomiAudioEnabled(enable);
                    preferences.edit().putBoolean("xiaomi_audio", enable).apply();
                    refreshOptions();
                })
                .setNegativeButton(R.string.action_cancel, null).show();
    }

    private Intent findSetupIntent() {
        PackageManager pm = getPackageManager();
        for (TvInputInfo tuner : discoverTuners()) {
            try {
                Intent setup = tuner.createSetupIntent();
                if (setup != null && setup.resolveActivity(pm) != null) return setup;
            } catch (RuntimeException ignored) {
                // 跳过无法构造或解析的厂商设置入口
            }
        }
        Intent xiaomiDtmb = new Intent("com.xiaomi.mitv.tvplayer.DTMB_PLAY")
                .setClassName("com.xiaomi.mitv.tvplayer", "com.xiaomi.mitv.tvplayer.dtmb.DTMBActivity");
        try {
            if (xiaomiDtmb.resolveActivity(pm) != null) return xiaomiDtmb;
        } catch (RuntimeException ignored) {
            // 非小米固件不可解析时忽略
        }
        return null;
    }

    private void openSetup() {
        Intent setup = findSetupIntent();
        if (setup != null) {
            try {
                startActivity(setup);
                screen.hidePanels();
                return;
            } catch (ActivityNotFoundException | SecurityException exception) {
                Log.i(TAG, "TV tuner setup activity unavailable", exception);
            }
        }
        new AlertDialog.Builder(this).setTitle(R.string.option_xiaomi_scan)
                .setMessage(R.string.xiaomi_scan_unavailable)
                .setPositiveButton(R.string.action_close, null).show();
    }

    private List<TvInputInfo> discoverTuners() {
        if (screen.video == null || inputs == null) return Collections.emptyList();
        return TvListings.discoverTuners(this, inputs);
    }

    private boolean canReadListings() {
        return checkSelfPermission(TvListings.PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    private void observeListings() {
        if (observing) return;
        try {
            getContentResolver().registerContentObserver(TvContract.Channels.CONTENT_URI,
                    true, channelObserver);
            getContentResolver().registerContentObserver(TvContract.Programs.CONTENT_URI,
                    true, guideObserver);
            observing = true;
        } catch (SecurityException | IllegalArgumentException exception) {
            getContentResolver().unregisterContentObserver(channelObserver);
            Log.i(TAG, "TV listings observer unavailable", exception);
        }
    }

    private void scheduleChannelRefresh() {
        if (!active) return;
        handler.removeCallbacks(refreshChannels);
        handler.postDelayed(refreshChannels, 350);
    }

    private void loadChannels() {
        if (!active) return;
        cancelChannelQuery();
        List<TvInputInfo> tuners = discoverTuners();
        if (tuners.isEmpty()) {
            applyChannels(Collections.emptyList(),
                    TvScreen.EmptyState.messageOnly(getString(R.string.empty_no_tuner)));
            return;
        }
        if (!canReadListings()) {
            applyChannels(Collections.emptyList(), new TvScreen.EmptyState(
                    getString(R.string.empty_no_permission),
                    permissionActionLabel(),
                    R.drawable.ic_guide,
                    this::handleListingsPermissionAction));
            return;
        }

        CancellationSignal signal = new CancellationSignal();
        channelQuery = signal;
        queries.execute(() -> {
            try {
                List<TvListings.Channel> result = listings.channels(tuners, signal);
                handler.post(() -> {
                    if (channelQuery != signal || !active) return;
                    channelQuery = null;
                    Log.i(TAG, "visible_channels=" + result.size());
                    TvScreen.EmptyState noChannelState = findSetupIntent() != null
                            ? new TvScreen.EmptyState(
                                    getString(R.string.empty_no_dtmb_channels),
                                    getString(R.string.option_xiaomi_scan),
                                    R.drawable.ic_settings,
                                    this::openSetup)
                            : new TvScreen.EmptyState(
                                    getString(R.string.empty_no_dtmb_channels),
                                    getString(R.string.empty_action_retry),
                                    R.drawable.ic_refresh,
                                    this::loadChannels);
                    applyChannels(result, noChannelState);
                });
            } catch (OperationCanceledException ignored) {
                // A newer request or a lifecycle change replaced this query.
            } catch (RuntimeException failure) {
                Log.w(TAG, "channel query failed", failure);
                handler.post(() -> {
                    if (channelQuery != signal || !active) return;
                    channelQuery = null;
                    if (channels.isEmpty() || failure instanceof SecurityException) {
                        TvScreen.EmptyState errorState = !canReadListings()
                                ? new TvScreen.EmptyState(
                                        getString(R.string.empty_listings_unreadable),
                                        permissionActionLabel(),
                                        R.drawable.ic_guide,
                                        this::handleListingsPermissionAction)
                                : new TvScreen.EmptyState(
                                        getString(R.string.empty_listings_unreadable),
                                        getString(R.string.empty_action_retry),
                                        R.drawable.ic_refresh,
                                        this::loadChannels);
                        applyChannels(Collections.emptyList(), errorState);
                    } else {
                        screen.status(getString(R.string.status_channel_load_failed));
                    }
                });
            }
        });
    }

    private TvScreen.EmptyState allHiddenEmptyState() {
        return new TvScreen.EmptyState(
                getString(R.string.empty_all_hidden),
                getString(R.string.option_channel_manager),
                R.drawable.ic_channels,
                this::openChannelManager);
    }

    private void applyChannels(List<TvListings.Channel> result, TvScreen.EmptyState state) {
        broadcast = result;
        broadcastState = state;
        mergeChannels();
    }

    private void chooseSource() {
        List<String> entries = new ArrayList<>();
        entries.add(getString(R.string.phone_settings));
        entries.add(getString(R.string.ip_remote));
        if (!discoverTuners().isEmpty() && broadcastState != null && broadcastState.hasAction())
            entries.add("TV · " + broadcastState.actionLabel());
        new AlertDialog.Builder(this).setTitle(R.string.ip_feeds)
                .setItems(entries.toArray(new String[0]), (d,i) -> {
                    if (i == 0) openPhone("add");
                    else if (i == 1) subscriptions.manual(false);
                    else broadcastState.action().run();
                }).show();
    }

    private void mergeChannels() {
        if (!active || !catalog.ready || broadcast == null) return;
        List<TvListings.Channel> result = new ArrayList<>(broadcast);
        for (var feed : catalog.feeds()) if (!feed.proxy() && feed.enabled()) result.addAll(feed.channels());
        catalog.sources.setChannels(result);
        rawChannels = ChannelEdits.decorate(result,preferences);
        ChannelManager.Result channelResult = ChannelManager.apply(rawChannels, channelOrder, hiddenChannels);
        allChannels = channelResult.allSorted();
        channelRevision++;
        channels = channelResult.visible();
        if (channelManager != null && channelManager.isShowing()) {
            channelManager.sync(allChannels,hiddenChannels,favorites,currentId());
        }
        browser.lineup(channels);
        guide.setChannels(channels);
        emptyState = new TvScreen.EmptyState(getString(R.string.ip_welcome),
                getString(R.string.ip_choose),R.drawable.ic_channels,this::chooseSource);
        refreshOptions();
        if (result.isEmpty()) {
            current = null;
            stopPlayers();
            screen.status("");
            screen.clearBanner();
            screen.clearTransition();
            screen.closeGuide();
            refreshOptions();
            renderChannels();
            if (!screen.panelOpen()) screen.showChannels();
            return;
        }

        if (channels.isEmpty()) {
            current = null;
            stopPlayers();
            screen.status("");
            screen.clearBanner();
            screen.clearTransition();
            screen.closeGuide();
            refreshOptions();
            emptyState = allHiddenEmptyState();
            renderChannels();
            if (!screen.panelOpen()) screen.showChannels();
            return;
        }

        boolean initialSelection = current == null;
        long previous = initialSelection ? preferences.getLong("last_channel", -1) : current.id();
        if (initialSelection && !startupApplied) {
            startupApplied = true;
            long preferred = preferences.getLong("startup_channel",-1);
            if (findChannel(preferred) != null) previous = preferred;
        }
        TvListings.Channel previousChannel = findChannel(previous);
        current = previousChannel == null ? channels.get(0) : previousChannel;
        boolean shouldTune = resumePlayback || initialSelection || current.id() != previous;
        if (current.iptv() && internet.needsRefresh(current)) shouldTune = true;
        resumePlayback = false;
        if (initialSelection) screen.hidePanels();
        if (shouldTune && playback.requestedChannelId() != current.id()) tune(current);
        renderGuide();
        refreshOptions();
    }

    private void reapplyChannels() {
        if (rawChannels.isEmpty()) return;
        ChannelManager.Result channelResult = ChannelManager.apply(rawChannels, channelOrder, hiddenChannels);
        allChannels = channelResult.allSorted();
        channelRevision++;
        channels = channelResult.visible();
        browser.lineup(channels);
        guide.setChannels(channels);

        if (channels.isEmpty()) {
            current = null;
            stopPlayers();
            screen.status("");
            screen.clearBanner();
            screen.clearTransition();
            screen.closeGuide();
            refreshOptions();
            emptyState = allHiddenEmptyState();
            renderChannels();
            return;
        }

        boolean currentValid = current != null && findChannel(current.id()) != null;
        if (currentValid) current = findChannel(current.id());
        if (!currentValid) {
            long last = preferences.getLong("last_channel", -1);
            TvListings.Channel lastChan = findChannel(last);
            current = lastChan != null ? lastChan : channels.get(0);

            tune(current);
        }

        renderChannels();
        renderGuide();
        refreshOptions();
    }

    private void renderGuide() {
        if (!active) return;
        renderChannels();
        refreshOpenGuide();
        if (screen.hasProgramOverlay()) {
            TvListings.Channel channel = findChannel(playingId());
            if (channel != null) {
                long now = System.currentTimeMillis();
                screen.updateBanner(channel, nowPlaying(channel, now), nextProgram(channel, now),
                        badges(channel));
            }
        }
    }

    private void refreshOpenGuide() {
        if (screen.guideOpen()) {
            screen.updateGuide(visibleChannels(), currentId(), browser.favorites(), guide::schedule);
        }
    }

    private void showProgram(TvListings.Channel channel, boolean temporary, boolean switching) {
        long now = System.currentTimeMillis();
        screen.showProgram(channel, nowPlaying(channel, now), nextProgram(channel, now),
                badges(channel), temporary, switching);
    }

    private TvListings.Channel findChannel(long id) {
        for (TvListings.Channel channel : channels) {
            if (channel.id() == id) return channel;
        }
        return null;
    }

    private TvListings.Channel findAnyChannel(long id) {
        for (TvListings.Channel channel : allChannels) {
            if (channel.id() == id) return channel;
        }
        return findChannel(id);
    }

    private TvListings.Program nowPlaying(TvListings.Channel channel, long now) {
        return GuideTimeline.slotAt(guide.schedule(channel), now, now, now + GuideCache.WINDOW)
                .program();
    }

    private TvListings.Program nextProgram(TvListings.Channel channel, long now) {
        return GuideTimeline.nextProgram(guide.schedule(channel), now, now + GuideCache.WINDOW);
    }

    private long currentId() {
        return current == null ? -1 : current.id();
    }

    private void cancelChannelQuery() {
        if (channelQuery != null) {
            channelQuery.cancel();
            channelQuery = null;
        }
    }

    private List<TvListings.Channel> visibleChannels() {
        return browser.visible(channels, favorites);
    }

    private void openChannels() {
        renderChannels();
        screen.showChannels();
    }

    private void renderChannels() {
        List<TvListings.Channel> visible = visibleChannels();
        TvScreen.EmptyState state = channels.isEmpty()
                ? emptyState
                : new TvScreen.EmptyState(
                        getString(browser.favorites() ? R.string.empty_no_favorites : R.string.ip_empty),
                        getString(R.string.empty_action_show_all_channels),
                        R.drawable.ic_channels,
                        browser::reset);
        long now = System.currentTimeMillis();
        screen.channels(visible, favorites, currentId(), browser.favorites(), state,
                channel -> nowPlaying(channel, now));
    }

    private void step(int direction) {
        List<TvListings.Channel> visible = visibleChannels();
        if (visible.isEmpty()) {
            openChannels();
            return;
        }
        long pending = playback.requestedChannelId();
        TvListings.Channel base = pending == -1 ? current : findChannel(pending);
        int index = base == null ? -1 : visible.indexOf(base);
        int next = index < 0 ? (direction > 0 ? 0 : visible.size() - 1)
                : (index + direction + visible.size()) % visible.size();
        select(visible.get(next));
    }
}
