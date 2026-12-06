package com.kdt.mcgui;

import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.util.*;

import androidx.core.content.res.ResourcesCompat;

import net.kdt.pojavlaunch.R;

public class MineButton extends androidx.appcompat.widget.AppCompatButton {
	
	public MineButton(Context ctx) {
		this(ctx, null);
	}
	
	public MineButton(Context ctx, AttributeSet attrs) {
		super(ctx, attrs);
		init();
	}

	public void init() {
		setTypeface(ResourcesCompat.getFont(getContext(), R.font.noto_sans_bold));
		setBackground(ResourcesCompat.getDrawable(getResources(), R.drawable.mine_button_background, null));
		setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimensionPixelSize(R.dimen._13ssp));
		// Duotone: dark text on the light pill, grey when disabled
		int[][] states = {{-android.R.attr.state_enabled}, {}};
		setTextColor(new ColorStateList(states, new int[]{0xFF6A6A6A, 0xFF0A0A0A}));
		setStateListAnimator(null);
	}

}
