package typodev.keyboard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

public class KeyPreviewPopup
{
  private static final long DISMISS_DELAY_MS = 45L;
  private static final int STROKE_LIGHT_BG = 0x33000000;
  private static final int STROKE_DARK_BG = 0x44FFFFFF;

  private final PopupWindow _popup;
  private final FrameLayout _container;
  private final TextView _textView;
  private final float _density;
  private final GradientDrawable _bgDrawable;
  private final int[] _location = new int[2];
  private final Handler _handler;
  private final Runnable _dismissRunnable = new Runnable()
  {
    @Override
    public void run()
    {
      dismiss();
    }
  };
  private int _lastBgColor = 0;
  private boolean _hasBgColor = false;
  private int _lastTextColor = 0;
  private boolean _hasTextColor = false;
  private int _lastTextSizeSp = 26;

  public KeyPreviewPopup(Context context)
  {
    _density = context.getResources().getDisplayMetrics().density;
    _container = new FrameLayout(context);
    _textView = new TextView(context);
    _textView.setGravity(Gravity.CENTER);
    _textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
    _textView.setTypeface(null, Typeface.BOLD);
    if (android.os.Build.VERSION.SDK_INT >= 21)
    {
      _container.setElevation(8 * _density);
    }

    _bgDrawable = new GradientDrawable();
    _bgDrawable.setShape(GradientDrawable.RECTANGLE);
    _bgDrawable.setCornerRadius(8 * _density);
    _container.setBackground(_bgDrawable);

    _container.addView(_textView, new FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

    _popup = new PopupWindow(_container, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    _popup.setClippingEnabled(false);
    _popup.setTouchable(false);
    _popup.setFocusable(false);
    _popup.setBackgroundDrawable(null);

    Handler h = null;
    try
    {
      Looper looper = Looper.getMainLooper();
      if (looper != null) h = new Handler(looper);
    }
    catch (Throwable ignored) {}
    _handler = h;
  }

  public void show(View anchor, String text, float keyX, float keyY, float keyW, float keyH, int bgColor, int textColor)
  {
    try
    {
      if (text == null || text.trim().isEmpty() || anchor == null || !anchor.isAttachedToWindow())
        return;

      if (_handler != null)
      {
        _handler.removeCallbacks(_dismissRunnable);
      }

      _textView.setText(text);
      if (!_hasTextColor || _lastTextColor != textColor)
      {
        _lastTextColor = textColor;
        _hasTextColor = true;
        _textView.setTextColor(textColor);
      }

      int targetSp = (text.length() > 2) ? 18 : ((text.length() > 1) ? 22 : 26);
      if (_lastTextSizeSp != targetSp)
      {
        _lastTextSizeSp = targetSp;
        _textView.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetSp);
      }

      int width = Math.max(Math.round(keyW * 1.30f), Math.round(50 * _density));
      if (text.length() > 2)
      {
        width = Math.max(width, Math.round(65 * _density));
      }
      int height = Math.round(keyH * 1.35f);

      if (!_hasBgColor || _lastBgColor != bgColor)
      {
        _lastBgColor = bgColor;
        _hasBgColor = true;
        int r = Color.red(bgColor);
        int g = Color.green(bgColor);
        int b = Color.blue(bgColor);
        double brightness = (r * 299 + g * 587 + b * 114) / 1000.0;
        int strokeColor = (brightness > 128) ? STROKE_LIGHT_BG : STROKE_DARK_BG;
        _bgDrawable.setColor(bgColor);
        _bgDrawable.setStroke(Math.round(1.5f * _density), strokeColor);
      }

      anchor.getLocationInWindow(_location);

      int popupX = _location[0] + Math.round(keyX + (keyW - width) / 2f);
      int popupY = _location[1] + Math.round(keyY - height - (6 * _density));

      if (_popup.isShowing())
      {
        _popup.update(popupX, popupY, width, height);
      }
      else
      {
        _popup.setWidth(width);
        _popup.setHeight(height);
        _popup.showAtLocation(anchor, Gravity.NO_GRAVITY, popupX, popupY);
      }
    }
    catch (Throwable ignored) {}
  }

  /** Debounced dismiss on key-up so fast bursts update the existing PopupWindow
      instead of tearing down and re-creating a WindowManager window every tap. */
  public void dismissDelayed()
  {
    if (_handler != null && _popup != null && _popup.isShowing())
    {
      _handler.removeCallbacks(_dismissRunnable);
      _handler.postDelayed(_dismissRunnable, DISMISS_DELAY_MS);
    }
    else
    {
      dismiss();
    }
  }

  public void dismiss()
  {
    try
    {
      if (_handler != null)
      {
        _handler.removeCallbacks(_dismissRunnable);
      }
      if (_popup != null && _popup.isShowing())
      {
        _popup.dismiss();
      }
    }
    catch (Throwable ignored) {}
  }
}
