package io.game4.pocket;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.Window;

enum Skin {
    JADE("jade", "经典翡翠", false,
            0xff111917, 0xff19251f, 0xff25362c, 0xff394e41, 0xfff1f7ee, 0xffa8baad, 0xffc1ef99, 0xff182213, 0xff8edfc2),
    MUSHROOM("mushroom", "蘑菇王国", false,
            0xff201516, 0xff2d1b1e, 0xff40292d, 0xff624046, 0xfffff5e9, 0xffe0b6aa, 0xffffd16e, 0xff322014, 0xffff958b),
    ARCADE("arcade", "霓虹街机", false,
            0xff101823, 0xff172334, 0xff22344b, 0xff3b516d, 0xffeef7ff, 0xffaec2da, 0xff83eadd, 0xff132927, 0xffffa7de),
    POCKET("pocket", "掌机灰", true,
            0xffe7e8e5, 0xfff5f5f1, 0xffd7dbd8, 0xffb7beba, 0xff22282e, 0xff4e5a5f, 0xff553982, 0xfffaf5ff, 0xff296353);

    private static final String KEY = "skin";
    final String id, title;
    final boolean light;
    final int background, surface, raised, border, text, muted, accent, onAccent, secondary;

    Skin(String id, String title, boolean light, int background, int surface, int raised,
         int border, int text, int muted, int accent, int onAccent, int secondary) {
        this.id = id;
        this.title = title;
        this.light = light;
        this.background = background;
        this.surface = surface;
        this.raised = raised;
        this.border = border;
        this.text = text;
        this.muted = muted;
        this.accent = accent;
        this.onAccent = onAccent;
        this.secondary = secondary;
    }

    private static Skin fromId(String id) {
        for (Skin skin : values()) if (skin.id.equals(id)) return skin;
        return JADE;
    }

    static Skin saved(Context context) {
        return fromId(context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString(KEY, null));
    }

    void save(Context context) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString(KEY, id).apply();
    }

    // Pass the selection explicitly to activities running in the emulator process.
    static Skin fromIntent(Intent intent) {
        return fromId(intent.getStringExtra(KEY));
    }

    Intent applyTo(Intent intent) {
        return intent.putExtra(KEY, id);
    }

    void applyTheme(Activity activity) {
        int style = activity.getResources().getIdentifier("skin_" + id, "style", activity.getPackageName());
        activity.setTheme(style);
    }

    void applySystemBars(Window window) {
        window.setStatusBarColor(surface);
        window.setNavigationBarColor(surface);
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        View decor = window.getDecorView();
        int current = decor.getSystemUiVisibility();
        decor.setSystemUiVisibility(light ? current | flags : current & ~flags);
    }

    static GradientDrawable shape(int fill, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(radius);
        return drawable;
    }

    RippleDrawable ripple(GradientDrawable fill, int radius) {
        int highlight = light ? 0x24000000 : 0x33ffffff;
        return new RippleDrawable(ColorStateList.valueOf(highlight), fill, shape(Color.WHITE, radius));
    }
}
