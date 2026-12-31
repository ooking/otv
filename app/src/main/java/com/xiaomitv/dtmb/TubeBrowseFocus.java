package com.xiaomitv.dtmb;

import android.view.View;
import android.widget.ScrollView;

import com.xiaomitv.dtmb.TubeLibrary.Video;

import java.util.List;

/** 每次重建只保留位置数据，历史记录不持有旧页面的 View、封面或回调。 */
final class TubeBrowseFocus {
    enum Area { HEADER, VIDEO, ACTION }

    record Position(Area area, String group, String id, int index, int row, int offset, int scrollY) {
        static Position firstVideo() {
            return new Position(Area.VIDEO, "", "", 0, 0, 0, 0);
        }
    }

    private Position position;
    private View target;
    private View action;
    private boolean pending;

    void reset(Position restore, boolean enter) {
        position = restore;
        target = action = null;
        pending = enter;
    }

    Position save(ScrollView scroll) {
        if (position == null || scroll == null || target == null || !target.hasFocus()) return position;
        return new Position(position.area, position.group, position.id, position.index,
                position.row, position.offset, scroll.getScrollY());
    }

    boolean pending() { return pending; }
    void cancel() { pending = false; }
    void enter() { pending = true; }

    void header(View view, String key) {
        target = view;
        position = new Position(Area.HEADER, "", key, 0, 0, 0, 0);
        pending = false;
    }

    void registerHeader(View view, String key) {
        if (position != null && position.area == Area.HEADER && position.id.equals(key)) target = view;
    }

    void registerAction(View view) {
        if (action == null) action = view;
        if (position != null && position.area == Area.ACTION) target = action;
        view.setOnFocusChangeListener((v, focused) -> {
            if (!focused) return;
            target = v;
            position = new Position(Area.ACTION, "", "", 0, 0, 0, 0);
            pending = false;
        });
    }

    View action() { return action; }

    void video(View view, String group, Video video, int index, int row, int offset) {
        if (!view.hasFocus()) return;
        target = view;
        position = new Position(Area.VIDEO, group, video.id(), index, row, offset, 0);
        pending = false;
    }

    // 横向列表和四列网格都使用组内的绝对下标。删除后退到相邻项。
    int indexFor(String group, List<Video> items) {
        if (position == null || position.area != Area.VIDEO || target != null
                || (!position.group.isEmpty() && !position.group.equals(group))) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).id().equals(position.id)) return i;
        }
        return Math.min(position.index, items.size() - 1);
    }

    int offsetFor(int index, int size) {
        if (index < 0 || position == null) return 0;
        int column = position.index - position.offset;
        return Math.max(0, Math.min(index - column, size - 4));
    }

    void registerRow(View view) { target = view; }

    /** 目标分组可能比首页其他分组晚到，只在全部加载完成后才回退到其他行。 */
    View resolve(List<View> rows, View header, boolean loading) {
        if (target != null) return target;
        if (position != null && position.area == Area.VIDEO) {
            if (loading) return null;
            if (!rows.isEmpty()) return rows.get(Math.min(position.row, rows.size() - 1));
        }
        if (header != null) return header;
        if (!rows.isEmpty()) return rows.get(0);
        return loading ? null : action;
    }

    int scrollY() { return position == null ? 0 : position.scrollY; }

    void rememberScroll(ScrollView scroll) {
        position = save(scroll);
    }
}
