package com.xiaomitv.dtmb;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 关于 OTV 弹窗：展示应用版本号、构建信息、GitHub 项目地址、开源协议与核心功能说明。
 */
final class AboutDialog extends Dialog {
    private static final String GITHUB_URL = "https://github.com/ooking/otv";

    private final TvStyle style;
    private final Button closeBtn;

    AboutDialog(Context context, TvStyle style) {
        super(context, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        this.style = style;

        Window window = getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.requestFeature(Window.FEATURE_NO_TITLE);
            window.setDimAmount(0.76f);
        }

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(dialogSurface());
        int padH = style.dp(26);
        int padV = style.dp(22);
        root.setPadding(padH, padV, padH, padV);

        // 1. 顶部品牌标识区
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);

        ImageView appIcon = new ImageView(context);
        appIcon.setImageResource(R.drawable.tv_icon);
        appIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(style.dp(52), style.dp(52));
        iconLp.rightMargin = style.dp(16);
        hero.addView(appIcon, iconLp);

        LinearLayout brandCol = new LinearLayout(context);
        brandCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout titleRow = new LinearLayout(context);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView appName = style.text(22, TvStyle.TEXT, true);
        appName.setText(R.string.app_name);
        titleRow.addView(appName);

        boolean debugBuild = AppVersion.isDebug(context);
        TextView versionPill = style.text(11, debugBuild ? 0xfffbbf24 : TvStyle.LIVE_TEXT, true);
        versionPill.setFontFeatureSettings("tnum");
        versionPill.setText(AppVersion.versionTag(context) + " · " + AppVersion.buildType(context));
        versionPill.setPadding(style.dp(9), style.dp(2), style.dp(9), style.dp(2));
        versionPill.setBackground(style.surface(
                debugBuild ? 0x28f59e0b : TvStyle.LIVE_BG,
                99,
                debugBuild ? 0x66f59e0b : TvStyle.LIVE_BORDER));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = style.dp(10);
        titleRow.addView(versionPill, pillLp);
        brandCol.addView(titleRow);

        TextView tagline = style.text(13, TvStyle.MUTED, false);
        tagline.setText(R.string.about_tagline);
        tagline.setPadding(0, style.dp(4), 0, 0);
        brandCol.addView(tagline);

        hero.addView(brandCol, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(hero, new LinearLayout.LayoutParams(-1, -2));

        // 分割线
        View divider = new View(context);
        divider.setBackgroundColor(0x22ffffff);
        LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(-1, style.dp(1));
        divParams.setMargins(0, style.dp(16), 0, style.dp(14));
        root.addView(divider, divParams);

        // 2. 详细信息卡片
        LinearLayout infoCard = new LinearLayout(context);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackground(style.surface(0xde1a1d26, 14, 0x26ffffff));
        infoCard.setPadding(style.dp(18), style.dp(8), style.dp(18), style.dp(8));

        addInfoRow(infoCard, context.getString(R.string.about_label_version),
                AppVersion.versionTag(context) + " (" + AppVersion.buildType(context) + ")",
                TvStyle.TEXT, true, false);
        addInfoRow(infoCard, context.getString(R.string.about_label_build_date),
                AppVersion.buildDate(context), TvStyle.TEXT, true, true);
        addInfoRow(infoCard, context.getString(R.string.about_label_github),
                GITHUB_URL, 0xff60a5fa, false, true);
        addInfoRow(infoCard, context.getString(R.string.about_label_license),
                context.getString(R.string.about_value_license), TvStyle.TEXT, false, true);
        addInfoRow(infoCard, context.getString(R.string.about_label_platform),
                context.getString(R.string.about_value_platform), 0xffcbd5e1, false, true);
        addInfoRow(infoCard, context.getString(R.string.about_label_features),
                context.getString(R.string.about_value_features), 0xffcbd5e1, false, true);

        root.addView(infoCard, new LinearLayout.LayoutParams(-1, -2));

        // 3. 底部版权与关闭按钮
        LinearLayout footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(-1, -2);
        footerParams.topMargin = style.dp(16);

        TextView copyright = style.text(12, TvStyle.MUTED, false);
        copyright.setText(R.string.about_copyright);
        footer.addView(copyright, new LinearLayout.LayoutParams(0, -2, 1f));

        closeBtn = style.capsuleButton(context.getString(R.string.action_close), this::dismiss);
        closeBtn.setPadding(style.dp(20), style.dp(7), style.dp(20), style.dp(7));
        footer.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(footer, footerParams);

        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        Window window = getWindow();
        if (window != null) {
            int displayWidth = getContext().getResources().getDisplayMetrics().widthPixels;
            int dialogWidth = Math.min(style.dp(620), (int) (displayWidth * 0.86f));
            window.setLayout(dialogWidth, -2);
            window.setGravity(Gravity.CENTER);
        }
        closeBtn.requestFocus();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()
                && (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE)) {
            dismiss();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void addInfoRow(LinearLayout parent, String label, String value,
                            int valueColor, boolean tabularNums, boolean dividerBefore) {
        if (dividerBefore) {
            View sep = new View(getContext());
            sep.setBackgroundColor(0x18ffffff);
            parent.addView(sep, new LinearLayout.LayoutParams(-1, style.dp(1)));
        }

        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, style.dp(9), 0, style.dp(9));

        TextView labelView = style.text(13, TvStyle.MUTED, false);
        labelView.setText(label);
        labelView.setMinWidth(style.dp(116));
        row.addView(labelView, new LinearLayout.LayoutParams(-2, -2));

        TextView valueView = style.text(13, valueColor, true);
        if (tabularNums) valueView.setFontFeatureSettings("tnum");
        valueView.setText(value);
        valueView.setGravity(Gravity.END);
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(0, -2, 1f);
        valLp.leftMargin = style.dp(16);
        row.addView(valueView, valLp);

        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    private GradientDrawable dialogSurface() {
        GradientDrawable drawable = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xf71b1e28, 0xfb111319});
        drawable.setCornerRadius(style.dp(20));
        drawable.setStroke(style.dp(1), 0x3affffff);
        return drawable;
    }
}
