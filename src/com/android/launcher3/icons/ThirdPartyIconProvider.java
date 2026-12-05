package com.android.launcher3.icons;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageItemInfo;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.UserHandle;

import com.android.launcher3.customization.IconDatabase;
import com.android.launcher3.icons.mono.ColorList;
import com.android.launcher3.icons.mono.ThemedIconDelegate;
import com.android.launcher3.icons.pack.IconPackDrawable;
import com.android.launcher3.icons.pack.IconPackManager;
import com.android.launcher3.icons.pack.IconResolver;
import com.android.launcher3.util.ComponentKey;

public class ThirdPartyIconProvider extends IconProvider {

    public ThirdPartyIconProvider(Context context) {
        super(context);
    }

    @Override
    public Drawable getIcon(PackageItemInfo info, ApplicationInfo appInfo, int iconDpi) {
        if (info instanceof ComponentInfo ci && ci.name != null) {
            ComponentKey key = new ComponentKey(
                    ci.getComponentName(),
                    UserHandle.getUserHandleForUid(appInfo.uid));
            IconResolver.DefaultDrawableProvider fallback =
                    () -> super.getIcon(info, appInfo, iconDpi);
            Drawable icon = ThirdPartyIconUtils.getByKey(mContext, key, iconDpi, fallback);
            if (icon != null) {
                if (IconPackManager.get(mContext).isThemedPack(
                        IconDatabase.getByComponent(mContext, key))) {
                    // The pack's own resources keep the accent from when they were first loaded.
                    // Paint with the launcher palette, which updates as soon as the accent changes.
                    // The icon stays a normal pack raster. The themed-icon delegate would paint a
                    // white square behind it.
                    applyThemedPackColors(icon);
                }
                Drawable wrapped = ExtendedBitmapDrawable.wrap(
                        mContext.getResources(), icon, true);
                return new IconPackDrawable(wrapped != null ? wrapped : icon);
            }
        }
        return super.getIcon(info, appInfo, iconDpi);
    }

    private void applyThemedPackColors(Drawable icon) {
        if (!(icon instanceof AdaptiveIconDrawable adaptive)) {
            return;
        }
        ColorList colors = ThemedIconDelegate.getColors(mContext);
        tint(adaptive.getBackground(), colors.getIconBackgroundColor());
        tint(adaptive.getForeground(), colors.getIconForegroundColor());
        tint(adaptive.getMonochrome(), colors.getIconForegroundColor());
    }

    private static void tint(Drawable drawable, int color) {
        if (drawable == null) {
            return;
        }
        drawable.mutate();
        if (drawable instanceof ColorDrawable colorDrawable) {
            colorDrawable.setColor(color);
        } else {
            drawable.setTint(color);
        }
    }
}
