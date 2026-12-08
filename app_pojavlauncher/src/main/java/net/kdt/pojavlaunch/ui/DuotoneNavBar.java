package net.kdt.pojavlaunch.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import net.kdt.pojavlaunch.R;

/**
 * Duotone bottom navigation. A white pill slides (with a small overshoot) behind the selected item,
 * like the HTML concept. Items are declared in view_duotone_nav.xml.
 */
public class DuotoneNavBar extends FrameLayout {
    public interface OnItemSelectedListener {
        /** @return true to accept the selection */
        boolean onItemSelected(int itemId);
    }

    private static final int ICON_ON = 0xFF0A0A0A;
    private static final int LABEL_ON = 0xFFF5F5F5;
    private static final int OFF = 0xFFA3A3A3;

    private View mIndicator;
    private LinearLayout mRow;
    private int mSelectedId = View.NO_ID;
    private OnItemSelectedListener mListener;
    private boolean mPlaced;

    public DuotoneNavBar(Context context) {
        super(context);
        init(context);
    }

    public DuotoneNavBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    public DuotoneNavBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init(context);
    }

    private void init(Context context) {
        LayoutInflater.from(context).inflate(R.layout.view_duotone_nav, this, true);
        mIndicator = findViewById(R.id.nav_indicator);
        mRow = findViewById(R.id.nav_row);
        for (int i = 0; i < mRow.getChildCount(); i++) {
            final View item = mRow.getChildAt(i);
            item.setOnClickListener(v -> {
                if (item.getId() == mSelectedId) return;
                if (mListener == null || mListener.onItemSelected(item.getId())) {
                    select(item.getId(), true);
                }
            });
        }
        if (mRow.getChildCount() > 0) mSelectedId = mRow.getChildAt(0).getId();
        applyColors();
    }

    public void setOnItemSelectedListener(OnItemSelectedListener listener) {
        mListener = listener;
    }

    public int getSelectedItemId() {
        return mSelectedId;
    }

    /** Moves the pill to the given item without calling the listener. */
    public void setSelectedItemId(int id) {
        select(id, true);
    }

    private void select(int id, boolean animate) {
        if (mRow.findViewById(id) == null) return;
        mSelectedId = id;
        applyColors();
        placeIndicator(animate && mPlaced);
    }

    private void applyColors() {
        for (int i = 0; i < mRow.getChildCount(); i++) {
            View item = mRow.getChildAt(i);
            boolean on = item.getId() == mSelectedId;
            ((ImageView) item.findViewById(R.id.nav_icon)).setColorFilter(on ? ICON_ON : OFF);
            ((TextView) item.findViewById(R.id.nav_label)).setTextColor(on ? LABEL_ON : OFF);
            item.setSelected(on);
        }
    }

    private void placeIndicator(boolean animate) {
        View item = mRow.findViewById(mSelectedId);
        if (item == null || item.getWidth() == 0) return;
        View pill = item.findViewById(R.id.nav_pill);
        float x = mRow.getLeft() + item.getLeft() + pill.getLeft();
        float y = mRow.getTop() + item.getTop() + pill.getTop();
        ViewGroup.LayoutParams lp = mIndicator.getLayoutParams();
        if (lp.width != pill.getWidth() || lp.height != pill.getHeight()) {
            lp.width = pill.getWidth();
            lp.height = pill.getHeight();
            mIndicator.setLayoutParams(lp);
        }
        mIndicator.animate().cancel();
        if (animate) {
            mIndicator.animate().translationX(x).translationY(y).setDuration(420)
                    .setInterpolator(new OvershootInterpolator(1.15f)).start();
        } else {
            mIndicator.setTranslationX(x);
            mIndicator.setTranslationY(y);
        }
        mPlaced = true;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (changed || !mPlaced) placeIndicator(false);
    }
}
