package typodev.keyboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Clean English-only numeric keypad with right-aligned action buttons
 * (Backspace, Copy, Paste, Calculator toggle, Enter) and no top control bar.
 */
public final class NumericPadView extends LinearLayout {
  private static final int MAX_EXPRESSION_LENGTH = 128;

  private final Keyboard2 keyboard;
  private final EditorInfo editor;
  private boolean calculator;
  private String expression = "";
  private TextView display;
  private final int background, keyColor, label, accent;

  public NumericPadView(Keyboard2 keyboard, EditorInfo editor) {
    super(keyboard);
    this.keyboard = keyboard;
    this.editor = editor != null ? editor : new EditorInfo();
    background = keyboard.getColorKeyboard();
    keyColor = keyboard.getColorKey();
    label = keyboard.getColorLabel();
    accent = keyboard.getColorKeyActivated();
    setOrientation(VERTICAL);
    setBackgroundColor(background);
    setPadding(dp(3), dp(3), dp(3), dp(3));
    build();
  }

  private int dp(float n) {
    return Math.round(n * getResources().getDisplayMetrics().density);
  }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    requestApplyInsets();
    if (Build.VERSION.SDK_INT >= 35 && getRootWindowInsets() != null)
      applySystemInsets(getRootWindowInsets());
  }

  @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
    // The IME window draws behind system bars starting on Android 15.
    if (Build.VERSION.SDK_INT < 35) return super.onApplyWindowInsets(insets);
    applySystemInsets(insets);
    return WindowInsets.CONSUMED;
  }

  private void applySystemInsets(WindowInsets windowInsets) {
    Insets insets = windowInsets.getInsets(
        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
    setPadding(dp(3) + insets.left, dp(3), dp(3) + insets.right, dp(3) + insets.bottom);
  }

  private boolean numberEditor() {
    return (editor.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER;
  }

  private boolean dateTimeEditor() {
    return (editor.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_DATETIME;
  }

  private boolean password() {
    return numberEditor()
        && (editor.inputType & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
  }

  private boolean allowDecimal() {
    return (editor.inputType & InputType.TYPE_NUMBER_FLAG_DECIMAL) != 0;
  }

  private boolean allowSigned() {
    return (editor.inputType & InputType.TYPE_NUMBER_FLAG_SIGNED) != 0;
  }

  private Drawable createKeyBackground(boolean action) {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(action ? accent : keyColor);
    shape.setCornerRadius(dp(10));
    if (Build.VERSION.SDK_INT >= 21) {
      int rippleColor = (label & 0x00FFFFFF) | 0x33000000;
      return new RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null);
    }
    return shape;
  }

  private TextView createButton(String text, String description, boolean action, boolean compactLabel, Runnable click) {
    TextView button = new TextView(getContext());
    button.setText(text);
    button.setTextColor(label);
    button.setSingleLine(true);
    button.setMaxLines(1);
    if (compactLabel) {
      button.setTextSize(13);
      button.setTypeface(Typeface.DEFAULT_BOLD);
    } else {
      button.setTextSize(text.length() > 2 ? 14 : 22);
    }
    button.setGravity(Gravity.CENTER);
    button.setContentDescription(description);
    button.setFocusable(false);
    button.setBackground(createKeyBackground(action));
    button.setOnClickListener(v -> {
      v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
      click.run();
    });
    return button;
  }

  private void addGridKey(LinearLayout row, String text, String description, boolean action, Runnable click) {
    TextView button = createButton(text, description, action, false, click);
    LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
    params.setMargins(dp(2), dp(2), dp(2), dp(2));
    row.addView(button, params);
  }

  private void addSideKey(LinearLayout column, String text, String description, Runnable click) {
    boolean compact = text.length() > 1 && !text.equals("⌫") && !text.equals("↵");
    TextView button = createButton(text, description, true, compact, click);
    LayoutParams params = new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
    params.setMargins(dp(2), dp(2), dp(2), dp(2));
    column.addView(button, params);
  }

  private void build() {
    removeAllViews();
    display = null;

    if (calculator) {
      display = new TextView(getContext());
      display.setTextSize(22);
      display.setTextColor(label);
      display.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
      display.setSingleLine(true);
      display.setPadding(dp(10), 0, dp(10), 0);
      display.setText(expression);
      GradientDrawable displayBg = new GradientDrawable();
      displayBg.setColor(keyColor);
      displayBg.setCornerRadius(dp(8));
      display.setBackground(displayBg);
      LayoutParams displayParams = new LayoutParams(LayoutParams.MATCH_PARENT, dp(40));
      displayParams.setMargins(dp(2), dp(2), dp(2), dp(4));
      addView(display, displayParams);
    }

    int gridHeight = 4 * (dp(52) + dp(4));
    LinearLayout body = new LinearLayout(getContext());
    body.setOrientation(HORIZONTAL);
    addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, gridHeight));

    LinearLayout leftGrid = new LinearLayout(getContext());
    leftGrid.setOrientation(VERTICAL);
    body.addView(leftGrid, new LayoutParams(0, LayoutParams.MATCH_PARENT, calculator ? 4f : 3f));

    LinearLayout rightSide = new LinearLayout(getContext());
    rightSide.setOrientation(VERTICAL);
    body.addView(rightSide, new LayoutParams(0, LayoutParams.MATCH_PARENT, calculator ? 1.2f : 1.15f));

    if (calculator) {
      buildCalculatorGrid(leftGrid, rightSide);
    } else {
      buildNumberGrid(leftGrid, rightSide);
    }
  }

  private void buildNumberGrid(LinearLayout leftGrid, LinearLayout rightSide) {
    String[][] rows = numberEditor()
        ? new String[][]{{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"-", "0", "."}}
        : new String[][]{{"1", "2", "3"}, {"4", "5", "6"}, {"7", "8", "9"}, {"*", "0", "#"}};

    for (String[] values : rows) {
      LinearLayout row = new LinearLayout(getContext());
      row.setOrientation(HORIZONTAL);
      leftGrid.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
      for (String value : values) {
        boolean digit = value.length() == 1 && Character.isDigit(value.charAt(0));
        addGridKey(row, value, value, !digit, () -> press(value));
        View button = row.getChildAt(row.getChildCount() - 1);
        if (numberEditor() && !digit) {
          boolean allowed = (value.equals(".") && allowDecimal())
              || (value.equals("-") && allowSigned());
          button.setEnabled(allowed);
          button.setAlpha(allowed ? 1f : 0.3f);
        } else if (!numberEditor() && value.equals("0")) {
          button.setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            press("+");
            return true;
          });
        } else if (!numberEditor() && value.equals("*")) {
          button.setOnLongClickListener(v -> {
            v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            press(",");
            return true;
          });
        }
      }
    }

    // Right-side action column (aligned alongside the 4 number rows, no top bar)
    addSideKey(rightSide, "⌫", getResources().getString(R.string.numeric_delete), () -> press("⌫"));

    if (!numberEditor()) {
      String extra = dateTimeEditor() ? ":" : "+";
      addSideKey(rightSide, extra, extra, () -> press(extra));
    }

    if (!password()) {
      addSideKey(rightSide, "Copy", "Copy", this::copyFromEditor);
    }

    addSideKey(rightSide, "Paste", "Paste", this::pasteToEditor);

    if (numberEditor() && !password()) {
      addSideKey(rightSide, "Calc", "Calculator", () -> {
        calculator = true;
        expression = "";
        build();
      });
    }

    addSideKey(rightSide, "↵", "Enter", () -> press("↵"));
  }

  private void buildCalculatorGrid(LinearLayout leftGrid, LinearLayout rightSide) {
    String[][] rows = new String[][]{
        {"7", "8", "9", "/"},
        {"4", "5", "6", "*"},
        {"1", "2", "3", "-"},
        {".", "0", "=", "+"}
    };
    for (String[] values : rows) {
      LinearLayout row = new LinearLayout(getContext());
      row.setOrientation(HORIZONTAL);
      leftGrid.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
      for (String value : values) {
        boolean digit = value.length() == 1 && Character.isDigit(value.charAt(0));
        String shown = value.replace('*', '×').replace('/', '÷');
        addGridKey(row, shown, value, !digit, () -> press(value));
      }
    }

    // Right-side calculator controls (no top bar)
    addSideKey(rightSide, "⌫", getResources().getString(R.string.numeric_delete), () -> press("⌫"));
    addSideKey(rightSide, "C", getResources().getString(R.string.numeric_clear), () -> {
      expression = "";
      if (display != null) display.setText("");
      clearEditor();
    });
    addSideKey(rightSide, "Copy", "Copy", this::copyFromEditor);
    addSideKey(rightSide, "Paste", "Paste", this::pasteToEditor);
    addSideKey(rightSide, "123", "Numbers", () -> {
      calculator = false;
      expression = "";
      build();
    });
  }

  private void copyFromEditor() {
    if (password()) return;

    String textToCopy = null;
    if (calculator && !expression.isEmpty()) {
      try {
        textToCopy = NumericCalculator.evaluate(expression);
      } catch (ArithmeticException | IllegalArgumentException ignored) {
        textToCopy = expression;
      }
    }

    if (textToCopy == null || textToCopy.isEmpty()) {
      InputConnection connection = keyboard.getCurrentInputConnection();
      if (connection != null) {
        CharSequence selected = connection.getSelectedText(0);
        if (selected != null && selected.length() > 0) {
          textToCopy = selected.toString();
        } else {
          textToCopy = readFullEditorText(connection);
        }
      }
    }

    if (textToCopy == null || textToCopy.isEmpty()) {
      Toast.makeText(getContext(), "Nothing to copy", Toast.LENGTH_SHORT).show();
      return;
    }

    try {
      ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null) {
        cm.setPrimaryClip(ClipData.newPlainText("TypoDev", textToCopy));
        Toast.makeText(getContext(), "Copied", Toast.LENGTH_SHORT).show();
      }
    } catch (Throwable ignored) {}
  }

  private void pasteToEditor() {
    String raw = readClipboardText();
    if (calculator) {
      if (raw == null || raw.isEmpty()) {
        Toast.makeText(getContext(), "Nothing to paste", Toast.LENGTH_SHORT).show();
        return;
      }
      String sanitized = sanitizeForCalculator(raw);
      if (sanitized.isEmpty()) {
        Toast.makeText(getContext(), "Nothing to paste", Toast.LENGTH_SHORT).show();
        return;
      }
      int remaining = MAX_EXPRESSION_LENGTH - expression.length();
      if (remaining > 0) {
        expression += sanitized.length() > remaining ? sanitized.substring(0, remaining) : sanitized;
        if (display != null) display.setText(expression);
      }
      return;
    }

    InputConnection connection = keyboard.getCurrentInputConnection();
    if (connection == null) return;

    if (raw == null || raw.isEmpty()) {
      if (!connection.performContextMenuAction(android.R.id.paste)) {
        Toast.makeText(getContext(), "Nothing to paste", Toast.LENGTH_SHORT).show();
      }
      return;
    }

    String toPaste = sanitizeForEditor(raw, numberEditor(), allowDecimal(), allowSigned());
    if (toPaste.isEmpty()) {
      if (!connection.performContextMenuAction(android.R.id.paste)) {
        Toast.makeText(getContext(), "Nothing to paste", Toast.LENGTH_SHORT).show();
      }
      return;
    }
    connection.commitText(toPaste, 1);
  }

  private String readClipboardText() {
    try {
      ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null && cm.hasPrimaryClip()) {
        ClipData clip = cm.getPrimaryClip();
        if (clip != null && clip.getItemCount() > 0) {
          CharSequence text = clip.getItemAt(0).coerceToText(getContext());
          if (text != null && text.length() > 0) {
            return text.toString();
          }
        }
      }
    } catch (Throwable ignored) {}
    return null;
  }

  private static String readFullEditorText(InputConnection connection) {
    try {
      ExtractedText extracted = connection.getExtractedText(new ExtractedTextRequest(), 0);
      if (extracted != null && extracted.text != null && extracted.partialStartOffset < 0
          && extracted.text.length() > 0) {
        return extracted.text.toString();
      }
    } catch (Throwable ignored) {}
    CharSequence before = connection.getTextBeforeCursor(4096, 0);
    CharSequence after = connection.getTextAfterCursor(4096, 0);
    StringBuilder sb = new StringBuilder();
    if (before != null) sb.append(before);
    if (after != null) sb.append(after);
    return sb.toString();
  }

  static String toAsciiDigits(String text) {
    if (text == null || text.isEmpty()) return "";
    StringBuilder sb = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c >= '০' && c <= '৯') {
        sb.append((char) ('0' + (c - '০')));
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  static String sanitizeForCalculator(String raw) {
    String ascii = toAsciiDigits(raw).replace('×', '*').replace('÷', '/');
    StringBuilder sb = new StringBuilder(ascii.length());
    for (int i = 0; i < ascii.length(); i++) {
      char c = ascii.charAt(i);
      if ((c >= '0' && c <= '9') || c == '.' || c == '+' || c == '-' || c == '*' || c == '/'
          || c == '(' || c == ')') {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  static String sanitizeForEditor(String raw, boolean isNumberEditor, boolean allowDecimal, boolean allowSigned) {
    String trimmed = toAsciiDigits(raw).trim();
    if (trimmed.isEmpty() || !isNumberEditor) {
      return trimmed;
    }

    // For numeric fields, strip harmless visual separators (spaces, commas, phone hyphens)
    // only when the text represents a formatted number/phone sequence, without ever
    // silently dropping a decimal point from a decimal number.
    boolean hasDigit = false;
    boolean hasDot = false;
    boolean onlyFormattedNumericChars = true;
    for (int i = 0; i < trimmed.length(); i++) {
      char c = trimmed.charAt(i);
      if (c >= '0' && c <= '9') {
        hasDigit = true;
      } else if (c == '.') {
        hasDot = true;
      } else if (c == ' ' || c == ',' || c == '-' || c == '\t' || c == '\u00A0') {
        // allowed separator
      } else {
        onlyFormattedNumericChars = false;
        break;
      }
    }

    if (!hasDigit || !onlyFormattedNumericChars) {
      return trimmed;
    }
    if (hasDot && !allowDecimal) {
      return trimmed;
    }

    StringBuilder sb = new StringBuilder(trimmed.length());
    for (int i = 0; i < trimmed.length(); i++) {
      char c = trimmed.charAt(i);
      if (c >= '0' && c <= '9') {
        sb.append(c);
      } else if (c == '.' && allowDecimal) {
        sb.append(c);
      } else if (c == '-' && i == 0 && allowSigned) {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  private void deleteEditor(InputConnection connection) {
    CharSequence selected = connection.getSelectedText(0);
    if (selected != null && selected.length() > 0) {
      connection.commitText("", 1);
      return;
    }
    CharSequence before = connection.getTextBeforeCursor(2, 0);
    int delLen = (before != null && before.length() == 2
        && Character.isHighSurrogate(before.charAt(0))
        && Character.isLowSurrogate(before.charAt(1))) ? 2 : 1;
    if (!connection.deleteSurroundingText(delLen, 0)) {
      connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
      connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
    }
  }

  private void clearEditor() {
    InputConnection connection = keyboard.getCurrentInputConnection();
    if (connection == null) return;
    connection.beginBatchEdit();
    try {
      ExtractedText text = connection.getExtractedText(new ExtractedTextRequest(), 0);
      if (text != null && text.text != null && text.partialStartOffset < 0
          && connection.setSelection(text.startOffset, text.startOffset + text.text.length())) {
        connection.commitText("", 1);
        return;
      }
      if (connection.performContextMenuAction(android.R.id.selectAll)) {
        connection.commitText("", 1);
        return;
      }
      CharSequence before = connection.getTextBeforeCursor(4096, 0);
      CharSequence after = connection.getTextAfterCursor(4096, 0);
      CharSequence selected = connection.getSelectedText(0);
      if (selected != null && selected.length() > 0) connection.commitText("", 1);
      connection.deleteSurroundingText(
          before == null ? 0 : before.length(),
          after == null ? 0 : after.length());
    } finally {
      connection.endBatchEdit();
    }
  }

  private void press(String value) {
    InputConnection connection = keyboard.getCurrentInputConnection();
    if (calculator) {
      if (value.equals("⌫")) {
        if (!expression.isEmpty()) expression = expression.substring(0, expression.length() - 1);
        else if (connection != null) deleteEditor(connection);
      } else if (value.equals("=")) {
        try {
          String result = NumericCalculator.evaluate(expression);
          if ((result.contains(".") && !allowDecimal())
              || (result.startsWith("-") && !allowSigned()))
            throw new IllegalArgumentException();
          if (connection != null && connection.commitText(result, 1)) {
            expression = "";
            calculator = false;
            build();
          }
          return;
        } catch (ArithmeticException | IllegalArgumentException error) {
          Toast.makeText(getContext(), R.string.numeric_invalid_result, Toast.LENGTH_SHORT).show();
          return;
        }
      } else if (expression.length() < MAX_EXPRESSION_LENGTH) {
        expression += value;
      }
      if (display != null) display.setText(expression);
      return;
    }

    if (connection == null) return;
    if (value.equals("⌫")) {
      deleteEditor(connection);
    } else if (value.equals("↵")) {
      int action = editor.imeOptions & EditorInfo.IME_MASK_ACTION;
      if (editor.actionLabel != null) connection.performEditorAction(editor.actionId);
      else if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED)
        connection.performEditorAction(action);
      else {
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
        connection.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
      }
    } else {
      connection.commitText(value, 1);
    }
  }
}
