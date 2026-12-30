package com.xiaomitv.dtmb;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.xiaomitv.dtmb.TvListings.Channel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

final class ChannelBrowser {
    private final Activity context;
    private final SharedPreferences prefs;
    private final IptvCatalog catalog;
    private final Runnable refresh, manageGroups;
    private final TvStyle style;
    private String group;
    private final List<String> recent;
    private boolean hasIptv;
    private List<String> recentOrder;
    private List<Channel> lastChannels = java.util.Collections.emptyList();

    ChannelBrowser(Activity context, SharedPreferences prefs, IptvCatalog catalog, Runnable refresh, Runnable manageGroups) {
        this.manageGroups = manageGroups;
        this.context = context;
        this.prefs = prefs;
        this.catalog = catalog;
        this.refresh = refresh;
        style = new TvStyle(context);
        group = prefs.getString("channel_group","all");
        recent = new ArrayList<>(Arrays.asList(prefs.getString("recent_channels","").split(",")));
        recent.remove("");
        recentOrder = new ArrayList<>(recent);
    }

    void watched(long id) {
        String key = Long.toString(id);
        recent.remove(key);
        recent.add(0,key);
        if (recent.size() > 32) recent.remove(recent.size()-1);
        prefs.edit().putString("recent_channels",String.join(",",recent)).apply();
    }

    private void select(String value) {
        group = value;
        if ("recent".equals(group)) recentOrder = new ArrayList<>(recent);
        prefs.edit().putString("channel_group", group).apply();
        refresh.run();
    }

    void reset() { select("all"); }
    boolean favorites() { return group.equals("favorites"); }
    String activeKey() {
        if ("all".equals(group) || "favorites".equals(group) || "recent".equals(group) || "dtmb".equals(group)) {
            return group;
        }
        return "more:groups";
    }

    /**
     * 底部选台栏仅保留精简高频胶囊（最多 5 枚），杜绝几十个分组溢出且确保 2~3 步即可到达右侧菜单。
     * 所有细分组收拢在末尾的「更多分组 ▾」中，点击弹出 tvOS 悬浮分组面板。
     */
    List<TvComponents.PillBar.Item> groupItems(List<Channel> channels) {
        lastChannels = channels;
        List<TvComponents.PillBar.Item> result = new ArrayList<>();
        result.add(new TvComponents.PillBar.Item("all", context.getString(R.string.sidebar_filter_all)));
        result.add(new TvComponents.PillBar.Item("favorites", context.getString(R.string.guide_group_favorites)));
        if (!hasIptv) return result;
        if (!recent.isEmpty()) result.add(new TvComponents.PillBar.Item("recent", context.getString(R.string.ip_recent)));
        if (channels.stream().anyMatch(c -> !c.iptv())) result.add(new TvComponents.PillBar.Item("dtmb", "DTMB"));
        boolean inCustomGroup = !("all".equals(group) || "favorites".equals(group) || "recent".equals(group) || "dtmb".equals(group));
        String moreLabel = (inCustomGroup ? label() : context.getString(R.string.ip_groups)) + " ▾";
        result.add(new TvComponents.PillBar.Item("more:groups", moreLabel));
        return result;
    }

    void selectGroup(String key) {
        if ("edit".equals(key)) manageGroups.run();
        else if ("more:groups".equals(key)) groups(lastChannels);
        else if (key != null && !key.equals(group)) select(key);
    }

    String label() {
        return switch (group) {
            case "favorites" -> context.getString(R.string.guide_group_favorites);
            case "recent" -> context.getString(R.string.ip_recent);
            case "iptv" -> "IPTV";
            case "dtmb" -> "DTMB";
            default -> {
                if (group.startsWith("group:")) yield groupName(group.substring(6));
                for (var feed : catalog.feeds()) if (group.equals("feed:" + feed.id())) yield feed.name();
                yield context.getString(R.string.sidebar_filter_all);
            }
        };
    }

    void lineup(List<Channel> channels) {
        hasIptv = channels.stream().anyMatch(Channel::iptv);
        if (!group.equals("all") && !favorites() && !group.equals("recent")
                && channels.stream().noneMatch(c -> matches(c,group))) group = "all";
    }

    private boolean matches(Channel c, String key) {
        if (key.equals("dtmb")) return !c.iptv();
        if (key.equals("iptv")) return c.iptv() && !c.youtube();
        if (key.startsWith("feed:")) return key.equals("feed:" + c.feed());
        return key.equals("group:" + c.group());
    }

    List<Channel> visible(List<Channel> channels, Set<String> favorites) {
        if ("all".equals(group)) return channels;
        List<Channel> result = new ArrayList<>();
        for (Channel c : channels) {
            boolean include = switch (group) {
                case "favorites" -> favorites.contains(Long.toString(c.id()));
                case "recent" -> recentOrder.contains(Long.toString(c.id()));
                default -> matches(c,group);
            };
            if (include) result.add(c);
        }
        if ("recent".equals(group)) result.sort(java.util.Comparator.comparingInt(
                c -> recentOrder.indexOf(Long.toString(c.id()))));
        return result;
    }

    void groups(List<Channel> channels) {
        lastChannels = channels;
        style.reloadTheme();
        if (!hasIptv) { select(favorites() ? "all" : "favorites"); return; }
        List<TvComponents.ChoiceSheet.Option> options = new ArrayList<>();
        options.add(groupOption("all", context.getString(R.string.sidebar_filter_all)));
        options.add(groupOption("favorites", context.getString(R.string.guide_group_favorites)));
        options.add(groupOption("recent", context.getString(R.string.ip_recent)));
        if (channels.stream().anyMatch(c -> !c.iptv())) options.add(groupOption("dtmb", "DTMB"));
        if (channels.stream().anyMatch(c -> c.iptv() && !c.youtube()))
            options.add(groupOption("iptv", "IPTV"));
        for (String name : names(channels)) {
            if (!prefs.getBoolean("hide_group_" + name, false)) {
                options.add(groupOption("group:" + name, groupName(name)));
            }
        }
        for (var f : catalog.feeds()) {
            if (f.enabled() && !f.proxy()) options.add(groupOption("feed:" + f.id(), "IPTV · " + f.name()));
        }
        options.add(new TvComponents.ChoiceSheet.Option(
                context.getString(R.string.ip_manage_groups),
                context.getString(R.string.phone_manage_only),
                false,
                manageGroups));
        TvComponents.ChoiceSheet.show(context, style, context.getString(R.string.ip_groups), "", options);
    }

    private TvComponents.ChoiceSheet.Option groupOption(String key, String title) {
        return new TvComponents.ChoiceSheet.Option(title, key.equals(group), () -> select(key));
    }

    private String groupName(String original) {
        return prefs.getString("group_name_" + original,original);
    }

    List<String> names(List<Channel> channels) {
        Set<String> set = new java.util.LinkedHashSet<>();
        for (Channel c : channels) if (!c.group().isEmpty()) set.add(c.group());
        List<String> names = new ArrayList<>(set);
        names.sort(java.util.Comparator.comparingInt(name -> prefs.getInt("group_order_" + name,Integer.MAX_VALUE)));
        return names;
    }

    void editGroup(List<String> names, String name, String alias, boolean hidden, int target) {
        var editor = prefs.edit().putString("group_name_" + name,alias.isEmpty() ? null : alias)
                .putBoolean("hide_group_" + name,hidden);
        if (names.indexOf(name) != target) {
            names.remove(name);
            names.add(target,name);
            for (int i=0; i<names.size(); i++) editor.putInt("group_order_" + names.get(i),i);
        }
        editor.apply();
        if (hidden && group.equals("group:" + name)) reset();
        else refresh.run();
    }

    void browse(List<Channel> all, long playingId, ChannelPreviews previews, Consumer<Channel> select) {
        style.reloadTheme();
        Dialog dialog = new Dialog(context, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        LinearLayout root = new LinearLayout(context);
        root.setBackground(style.epgBackdrop());
        root.setPadding(style.insetX(), style.dp(18), style.insetX(), style.dp(16));
        root.setOrientation(LinearLayout.VERTICAL);

        // 顶部栏：圆角搜索框 + 频道计数胶囊
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(-1, -2);
        topLp.bottomMargin = style.dp(14);

        EditText search = new EditText(context);
        search.setSingleLine();
        search.setHint(R.string.ip_search);
        search.setTextSize(15);
        search.setTextColor(TvStyle.TEXT);
        search.setHintTextColor(TvStyle.MUTED);
        search.setPadding(style.dp(16), style.dp(10), style.dp(16), style.dp(10));
        search.setBackground(style.surface(0x1effffff, style.itemRadius(), 0x33ffffff));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0, -2, 1f);
        searchLp.rightMargin = style.dp(14);
        topBar.addView(search, searchLp);

        TextView countChip = TvComponents.glassChip(context, style,
                context.getString(R.string.browse_count, all.size()));
        topBar.addView(countChip);
        root.addView(topBar, topLp);

        // 下方 tvOS 全屏频道墙（带左上台徽 + 右上台号/直播点 + 清晰双行名称 + 过滤脏分组）
        GridView grid = new GridView(context);
        int widthDp = context.getResources().getConfiguration().screenWidthDp;
        grid.setNumColumns(Math.max(3, Math.min(5, widthDp / 210)));
        grid.setVerticalSpacing(style.dp(10));
        grid.setHorizontalSpacing(style.dp(10));
        grid.setPadding(style.dp(4), style.dp(4), style.dp(4), style.dp(8));
        grid.setClipToPadding(false);
        grid.setSelector(android.R.color.transparent);
        grid.setDrawSelectorOnTop(false);

        List<Channel> shown = new ArrayList<>(all);
        ArrayAdapter<Channel> adapter = new ArrayAdapter<>(context, 0, shown) {
            @Override public View getView(int pos, View recycled, ViewGroup parent) {
                BrowseCell cell = recycled instanceof BrowseCell existing ? existing : new BrowseCell(context, style);
                cell.bind(getItem(pos), playingId, previews);
                return cell;
            }
        };
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, v, i, id) -> {
            dialog.dismiss();
            if (!group.equals("all")) reset();
            select.accept(shown.get(i));
        });
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable text) {
                String q = text.toString().trim().toLowerCase(Locale.ROOT);
                shown.clear();
                for (Channel c : all) {
                    if ((c.label() + " " + c.group() + " " + c.alias()).toLowerCase(Locale.ROOT).contains(q)) {
                        shown.add(c);
                    }
                }
                countChip.setText(context.getString(R.string.browse_count, shown.size()));
                adapter.notifyDataSetChanged();
            }
        });
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1f));
        dialog.setContentView(root);
        dialog.show();

        // 打开时自动聚焦到当前正在播放的频道
        int playingIdx = 0;
        for (int i = 0; i < shown.size(); i++) {
            if (shown.get(i).id() == playingId) { playingIdx = i; break; }
        }
        int targetIdx = playingIdx;
        grid.post(() -> {
            grid.requestFocus();
            grid.setSelection(targetIdx);
        });
    }

    /** 浏览墙频道卡片（左上台徽 + 右上序号与直播点 + 清晰名称 + 来源/分组） */
    private static final class BrowseCell extends LinearLayout {
        private final TvStyle style;
        private final android.widget.ImageView logoView;
        private final TextView sourceBadge;
        private final TextView liveDot;
        private final TextView numView;
        private final TextView nameView;
        private final TextView metaView;

        BrowseCell(Context context, TvStyle style) {
            super(context);
            this.style = style;
            setOrientation(VERTICAL);
            setMinimumHeight(style.dp(100));
            setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10));
            style.listRowSurface(this);

            LinearLayout topRow = new LinearLayout(context);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            topRow.setDuplicateParentStateEnabled(true);

            logoView = new android.widget.ImageView(context);
            logoView.setScaleType(android.widget.ImageView.ScaleType.FIT_START);
            logoView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            topRow.addView(logoView, new LayoutParams(style.dp(50), style.dp(24)));

            sourceBadge = style.text(10, TvStyle.MUTED, true);
            sourceBadge.setTextColor(style.focusText(TvStyle.MUTED));
            sourceBadge.setDuplicateParentStateEnabled(true);
            topRow.addView(sourceBadge);

            topRow.addView(new View(context), new LayoutParams(0, 1, 1f));

            liveDot = style.text(10, TvStyle.LIVE_TEXT, true);
            liveDot.setText("● LIVE");
            liveDot.setTextColor(style.highlightText(TvStyle.LIVE_TEXT, TvStyle.LIVE_TEXT_ON_LIGHT));
            liveDot.setDuplicateParentStateEnabled(true);
            LayoutParams liveLp = new LayoutParams(-2, -2);
            liveLp.rightMargin = style.dp(6);
            topRow.addView(liveDot, liveLp);

            numView = style.text(12, TvStyle.MUTED, true);
            numView.setFontFeatureSettings("tnum");
            numView.setTextColor(style.focusText(TvStyle.MUTED));
            numView.setDuplicateParentStateEnabled(true);
            topRow.addView(numView);
            addView(topRow);

            nameView = style.text(15, TvStyle.TEXT, true);
            nameView.setTextColor(style.focusText(TvStyle.TEXT));
            nameView.setDuplicateParentStateEnabled(true);
            style.trim(nameView, 1);
            LayoutParams nameLp = new LayoutParams(-1, -2);
            nameLp.topMargin = style.dp(10);
            addView(nameView, nameLp);

            metaView = style.text(11, TvStyle.MUTED, false);
            metaView.setTextColor(style.focusText(TvStyle.MUTED));
            metaView.setDuplicateParentStateEnabled(true);
            style.trim(metaView, 1);
            LayoutParams metaLp = new LayoutParams(-1, -2);
            metaLp.topMargin = style.dp(3);
            addView(metaView, metaLp);
        }

        void bind(Channel c, long playingId, ChannelPreviews previews) {
            boolean hasLogo = !c.logo().isEmpty() && !c.logo().startsWith("local:");
            if (hasLogo) {
                logoView.setVisibility(VISIBLE);
                sourceBadge.setVisibility(GONE);
                android.graphics.Bitmap bmp = previews.get(c);
                if (bmp != null) logoView.setImageBitmap(bmp);
                else {
                    logoView.setImageDrawable(null);
                    previews.loadLogo(c, logoView);
                }
            } else {
                logoView.setVisibility(GONE);
                sourceBadge.setVisibility(VISIBLE);
                sourceBadge.setText(c.sourceLabel());
            }
            liveDot.setVisibility(c.id() == playingId ? VISIBLE : GONE);
            numView.setText(c.number().isEmpty() ? String.valueOf(c.id()) : c.number());
            nameView.setText(c.name());
            String cleanGroup = TvTheme.cleanGroup(c.group());
            metaView.setText(cleanGroup.isEmpty() ? (c.sourceLabel()) : cleanGroup);
        }
    }
}
