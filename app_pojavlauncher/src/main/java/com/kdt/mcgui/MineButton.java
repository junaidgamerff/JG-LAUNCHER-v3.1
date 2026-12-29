package com.kdt.mcgui;

import android.content.*;
import android.graphics.*;
import android.util.*;
import android.graphics.drawable.Drawable;

import androidx.core.content.res.ResourcesCompat;

import net.kdt.pojavlaunch.R;

import java.util.Objects;

public class MineButton extends androidx.appcompat.widget.AppCompatButton {
	private static final ColorMatrixColorFilter RED_BUTTON_FILTER = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
			0.2126f, 0.7152f, 0.0722f, 0, 0,
			0, 0, 0, 0, 0,
			0, 0, 0, 0, 0,
			0, 0, 0, 1, 0
	}));
	
	public MineButton(Context ctx) {
		this(ctx, null);
	}
	
	public MineButton(Context ctx, AttributeSet attrs) {
		super(ctx, attrs);
		init();
	}

	public void init() {
		setTypeface(ResourcesCompat.getFont(getContext(), R.font.noto_sans_bold));
		Drawable buttonBackground = Objects.requireNonNull(ResourcesCompat.getDrawable(getResources(), R.drawable.mine_button_background, null));
		buttonBackground.setColorFilter(RED_BUTTON_FILTER);
		setBackground(buttonBackground);
		setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimensionPixelSize(R.dimen._13ssp));
	}

}
