/*
 * Copyright (C) 2017 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.launcher3.allapps.search;

import static android.view.View.MeasureSpec.EXACTLY;
import static android.view.View.MeasureSpec.getSize;
import static android.view.View.MeasureSpec.makeMeasureSpec;

import static com.android.launcher3.Utilities.prefixTextWithIcon;
import static com.android.launcher3.icons.IconNormalizer.ICON_VISIBLE_AREA_FACTOR;

import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.PaintDrawable;
import android.graphics.Rect;
import android.net.Uri;
import android.text.Selection;
import android.text.SpannableStringBuilder;
import android.text.method.TextKeyListener;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.View.OnTouchListener;
import android.view.ViewGroup.MarginLayoutParams;

import androidx.core.graphics.ColorUtils;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.ExtendedEditText;
import com.android.launcher3.Insettable;
import com.android.launcher3.R;
import com.android.launcher3.qsb.QsbLayout;
import com.android.launcher3.Utilities;
import com.android.launcher3.allapps.ActivityAllAppsContainerView;
import com.android.launcher3.allapps.AppDrawerStyle;
import com.android.launcher3.allapps.AllAppsStore;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.allapps.PrivateProfileManager;
import com.android.launcher3.allapps.SearchUiManager;
import com.android.launcher3.search.SearchCallback;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.util.ApiWrapper;
import com.android.launcher3.views.ActivityContext;

import java.util.ArrayList;

/**
 * Layout to contain the All-apps search UI.
 */
public class AppsSearchContainerLayout extends ExtendedEditText
        implements SearchUiManager, SearchCallback<AdapterItem>,
        AllAppsStore.OnUpdateListener, Insettable {

    private final ActivityContext mLauncher;
    private final AllAppsSearchBarController mSearchBarController;
    private final SpannableStringBuilder mSearchQueryBuilder;

    private ActivityAllAppsContainerView<?> mAppsView;

    // The amount of pixels to shift down and overlap with the rest of the content.
    private final int mContentOverlap;

    public AppsSearchContainerLayout(Context context) {
        this(context, null);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public AppsSearchContainerLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);

        mLauncher = ActivityContext.lookupContext(context);
        mSearchBarController = new AllAppsSearchBarController();

        mSearchQueryBuilder = new SpannableStringBuilder();
        Selection.setSelection(mSearchQueryBuilder, 0);

        mContentOverlap =
                getResources().getDimensionPixelSize(R.dimen.all_apps_search_bar_content_overlap);
        if (AppDrawerStyle.isCustomColorEnabled(context)) {
            float radius = getResources().getDimension(R.dimen.rounded_button_radius);
            PaintDrawable background = new PaintDrawable(
                    AppDrawerStyle.getSearchBackgroundColor(context));
            background.setCornerRadius(radius);
            setClipToOutline(radius > 0);
            setBackground(background);
            int contentColor = AppDrawerStyle.getSearchContentColor(context, getCurrentTextColor());
            setTextColor(contentColor);
            setHintTextColor(ColorUtils.setAlphaComponent(contentColor, AppDrawerStyle.HINT_ALPHA));
        }
    }

    private Drawable tintMonochromeIcon(Drawable drawable) {
        if (drawable == null || !AppDrawerStyle.isCustomColorEnabled(getContext())) {
            return drawable;
        }
        Drawable copy = drawable.mutate();
        copy.setTint(AppDrawerStyle.getSearchContentColor(getContext(), getCurrentTextColor()));
        return copy;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (mAppsView != null) {
            mAppsView.getAppsStore().addUpdateListener(this);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        mAppsView.getAppsStore().removeUpdateListener(this);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        // Update the width to match the grid padding
        if (mAppsView == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        // The active recycler view can be null while the paged drawer is rebuilding its pages.
        View widthSource = mAppsView.getActiveRecyclerView();
        if (widthSource == null) {
            widthSource = mAppsView.getAppsRecyclerViewContainer();
        }
        if (widthSource == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            return;
        }
        DeviceProfile dp = mLauncher.getDeviceProfile();
        int myRequestedWidth = getSize(widthMeasureSpec);
        int rowWidth = myRequestedWidth - widthSource.getPaddingLeft()
                - widthSource.getPaddingRight();

        if (mAppsView != null) {

            int cellWidth = DeviceProfile.calculateCellWidth(rowWidth,
                    dp.getWorkspaceProfile().getCellLayoutBorderSpacePx().x,
                    dp.getHotseatProfile().getNumShownIcons());
            int iconVisibleSize =
                    Math.round(ICON_VISIBLE_AREA_FACTOR * dp.getWorkspaceProfile().getIconSizePx());
            int iconPadding = cellWidth - iconVisibleSize;

            int myWidth = rowWidth - iconPadding + getPaddingLeft() + getPaddingRight();
            super.onMeasure(makeMeasureSpec(myWidth, EXACTLY), heightMeasureSpec);
        } else {
            // Fallback to default measurement if mAppsView is not initialized yet
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);

        Drawable gIcon = getContext().getDrawable(R.drawable.ic_allapps_g_color);
        Drawable gIconThemed = getContext().getDrawable(R.drawable.ic_allapps_g_themed);
        Drawable sIcon = getContext().getDrawable(R.drawable.ic_allapps_search);
        Drawable actions = getContext().getDrawable(R.drawable.ic_allapps_actions_color);
        Drawable actionsThemed = getContext().getDrawable(R.drawable.ic_allapps_actions_themed);

        // Shift the widget horizontally so that its centered in the parent (b/63428078)
        View parent = (View) getParent();
        if (parent != null) {
            int availableWidth = parent.getWidth() - parent.getPaddingLeft()
                    - parent.getPaddingRight();
            int myWidth = right - left;
            int expectedLeft = parent.getPaddingLeft() + (availableWidth - myWidth) / 2;
            int shift = expectedLeft - left;
            setTranslationX(shift);
        }

        boolean showQSB = Utilities.showQSB(getContext());
        boolean isDockThemed = ThemeManager.INSTANCE.get(getContext()).isIconThemeEnabled();
        boolean hasGoogleApp = Utilities.isGSAEnabled(getContext());

        if (showQSB) {
            if (!isDockThemed) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(gIcon, null, actions, null);
            } else {
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                        tintMonochromeIcon(gIconThemed), null, tintMonochromeIcon(actionsThemed),
                        null);
            }
        } else {
            setCompoundDrawablesRelativeWithIntrinsicBounds(
                    tintMonochromeIcon(sIcon), null, actions, null);
        }

        int leftSlotWidth = getResources().getDimensionPixelSize(R.dimen.qsb_icon_tap_size);
        int actionSlotWidth = getResources().getDimensionPixelSize(R.dimen.qsb_icon_tap_size);
        int rightGroupWidth = actionSlotWidth * 2;
        int rightGroupStart = getWidth() - getPaddingEnd() - rightGroupWidth;

        setOnTouchListener(new OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP) {
                    float touchX = event.getX();
                    Drawable rightDrawable = getCompoundDrawablesRelative()[2];
                    Drawable leftDrawable = getCompoundDrawablesRelative()[0];

                    // Left slot (G icon when showQSB)
                    if (leftDrawable != null && touchX <= (getPaddingStart() + leftSlotWidth)) {
                        if (hasGoogleApp && showQSB) {
                            Intent gIntent = getContext().getPackageManager()
                                    .getLaunchIntentForPackage(Utilities.GSA_PACKAGE);
                            if (gIntent != null) {
                                gIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                                getContext().startActivity(gIntent);
                                return true;
                            }
                        }
                        return false;
                    }

                    // Right two slots: mic then lens
                    if (rightDrawable != null && touchX >= rightGroupStart) {
                        if (touchX < (rightGroupStart + actionSlotWidth)) {
                            // Mic slot – voice search
                            String searchPackage = QsbLayout.getSearchPackage(getContext());
                            if (searchPackage != null) {
                                Intent voiceIntent = new Intent(
                                        Utilities.GSA_PACKAGE.equals(searchPackage)
                                                ? "com.google.android.googlequicksearchbox.action.CLASSIC_GSA_VOICE_SEARCH"
                                                : Intent.ACTION_VOICE_COMMAND)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                                | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                        .setPackage(searchPackage);
                                try {
                                    getContext().startActivity(voiceIntent);
                                } catch (android.content.ActivityNotFoundException
                                        | SecurityException e) {
                                    android.util.Log.w("DerpLauncher",
                                            "Unable to launch voice search", e);
                                }
                            }
                        } else {
                            // Lens slot
                            if (hasGoogleApp) {
                                Intent lensIntent = new Intent(Intent.ACTION_VIEW)
                                        .setPackage(Utilities.GSA_PACKAGE)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        .setData(Uri.parse(Utilities.LENS_URI))
                                        .putExtra("LensHomescreenShortcut", true);
                                try {
                                    getContext().startActivity(lensIntent);
                                } catch (android.content.ActivityNotFoundException
                                        | SecurityException e) {
                                    android.util.Log.w("DerpLauncher",
                                            "Unable to launch Google Lens", e);
                                }
                            }
                        }
                        return true;
                    }

                    // Middle area – Pixel Search if installed
                    if (touchX > (getPaddingStart() + leftSlotWidth) && touchX < rightGroupStart) {
                        Intent pixelSearchIntent = getContext().getPackageManager()
                                .getLaunchIntentForPackage("rk.android.app.pixelsearch");
                        if (pixelSearchIntent != null) {
                            pixelSearchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                    | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            getContext().startActivity(pixelSearchIntent);
                            return true;
                        }
                        return false;
                    }
                }
                return false;
            }
        });

        offsetTopAndBottom(mContentOverlap);
    }

    @Override
    public void initializeSearch(ActivityAllAppsContainerView<?> appsView) {
        mAppsView = appsView;
        mSearchBarController.initialize(
                new DefaultAppSearchAlgorithm(getContext(), mLauncher.getUiExecutor(), true),
                this, mLauncher, this);
    }

    @Override
    public void onAppsUpdated() {
        mSearchBarController.refreshSearchResult();
    }

    @Override
    public void resetSearch() {
        mSearchBarController.reset();
    }

    @Override
    public boolean focusSearchField() {
        return mSearchBarController.focusSearchField();
    }

    @Override
    public boolean isSearchQueryEmpty() {
        String query = Utilities.trim(getEditableText().toString());
        return query.isEmpty();
    }

    @Override
    public void preDispatchKeyEvent(KeyEvent event) {
        // Determine if the key event was actual text, if so, focus the search bar and then dispatch
        // the key normally so that it can process this key event
        if (!mSearchBarController.isSearchFieldFocused() &&
                event.getAction() == KeyEvent.ACTION_DOWN) {
            final int unicodeChar = event.getUnicodeChar();
            final boolean isKeyNotWhitespace = unicodeChar > 0 &&
                    !Character.isWhitespace(unicodeChar) && !Character.isSpaceChar(unicodeChar);
            if (isKeyNotWhitespace) {
                boolean gotKey = TextKeyListener.getInstance().onKeyDown(this, mSearchQueryBuilder,
                        event.getKeyCode(), event);
                if (gotKey && mSearchQueryBuilder.length() > 0) {
                    mSearchBarController.focusSearchField();
                }
            }
        }
    }

    @Override
    public void onSearchResult(String query, ArrayList<AdapterItem> items) {
        if (query.equalsIgnoreCase(getContext().getString(R.string.private_space_label))) {
            privateSpaceQuery();
            return;
        }
        if (items != null) {
            mAppsView.setSearchResults(items);
        }
    }

    @Override
    public void clearSearchResult() {
        // Clear the search query
        mSearchQueryBuilder.clear();
        mSearchQueryBuilder.clearSpans();
        Selection.setSelection(mSearchQueryBuilder, 0);
        mAppsView.onClearSearchResult();
    }

    @Override
    public void setInsets(Rect insets) {
        if (mAppsView == null) {
            return;
        }
        MarginLayoutParams mlp = (MarginLayoutParams) getLayoutParams();
        if (mAppsView.getSearchUiDelegate().isSearchBarFloating()) {
            mlp.topMargin = insets.top;
        } else {
            mlp.topMargin = getResources().getDimensionPixelSize(
                    R.dimen.all_apps_search_bar_margin_top);
        }
        requestLayout();
    }

    @Override
    public ExtendedEditText getEditText() {
        return this;
    }

    private void privateSpaceQuery() {
        PrivateProfileManager privateProfileManager = mAppsView.getPrivateProfileManager();
        if (privateProfileManager.isPrivateSpaceHidden()) {
            privateProfileManager.setQuietMode(false);
        } else if (!mAppsView.hasPrivateProfile()) {
            final Intent privateSpaceSettingsIntent =
                    ApiWrapper.INSTANCE.get(getContext()).getPrivateSpaceSettingsIntent();
            if (privateSpaceSettingsIntent != null) {
                mLauncher.startActivitySafely(mAppsView, privateSpaceSettingsIntent, null);
            }
        }
    }
}
