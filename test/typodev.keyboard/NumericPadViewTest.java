package typodev.keyboard;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.TextView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 34)
public class NumericPadViewTest {
  public static class Owner extends Keyboard2 {
    InputConnection connection;
    @Override public InputConnection getCurrentInputConnection() { return connection; }
    @Override public int getColorKeyboard() { return 0xff151a23; }
    @Override public int getColorKey() { return 0xff212836; }
    @Override public int getColorLabel() { return 0xffffffff; }
    @Override public int getColorKeyActivated() { return 0xff2aabee; }
  }

  private final List<String> commits = new ArrayList<>();

  private Owner owner() {
    Owner owner = Robolectric.buildService(Owner.class).get();
    owner.connection = (InputConnection) Proxy.newProxyInstance(InputConnection.class.getClassLoader(),
        new Class<?>[]{InputConnection.class}, (proxy, method, args) -> {
          if (method.getName().equals("commitText")) commits.add(args[0].toString());
          if (method.getReturnType() == boolean.class) return true;
          if (method.getReturnType() == int.class) return 0;
          return null;
        });
    return owner;
  }

  private EditorInfo editor(int flags) {
    EditorInfo e = new EditorInfo();
    e.inputType = InputType.TYPE_CLASS_NUMBER | flags;
    return e;
  }

  private EditorInfo phoneEditor() {
    EditorInfo e = new EditorInfo();
    e.inputType = InputType.TYPE_CLASS_PHONE;
    return e;
  }

  private View find(View view, String text) {
    if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return view;
    if (view instanceof ViewGroup) {
      for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) {
        View match = find(((ViewGroup) view).getChildAt(i), text);
        if (match != null) return match;
      }
    }
    return null;
  }

  private void tap(View view, String text) {
    View key = find(view, text);
    assertNotNull(text, key);
    assertTrue(key.performClick());
  }

  @Test
  public void englishOnlyWithNoTopBarAndRightAlignedSideActions() {
    Owner owner = owner();
    NumericPadView pad = new NumericPadView(owner, editor(0));

    // No top control bar: single horizontal body containing left digit grid + right action rail
    assertEquals("Numbers pad should have no top control bar", 1, pad.getChildCount());
    assertNull("Bengali toggle must be removed", find(pad, "বাংলা"));
    assertNull("English toggle must be removed", find(pad, "English"));
    assertNull("Hide key must not exist", find(pad, "⌄"));

    // Always English digits
    tap(pad, "1");
    tap(pad, "2");
    tap(pad, "3");
    assertEquals(Arrays.asList("1", "2", "3"), commits);

    // Right side column has Delete, Copy, Paste, Calc, Enter stacked vertically in order
    ViewGroup body = (ViewGroup) pad.getChildAt(0);
    assertEquals(2, body.getChildCount());
    ViewGroup leftGrid = (ViewGroup) body.getChildAt(0);
    ViewGroup rightSide = (ViewGroup) body.getChildAt(1);
    assertEquals(4, leftGrid.getChildCount());
    assertEquals(5, rightSide.getChildCount());
    assertEquals("⌫", ((TextView) rightSide.getChildAt(0)).getText().toString());
    assertEquals("Copy", ((TextView) rightSide.getChildAt(1)).getText().toString());
    assertEquals("Paste", ((TextView) rightSide.getChildAt(2)).getText().toString());
    assertEquals("Calc", ((TextView) rightSide.getChildAt(3)).getText().toString());
    assertEquals("↵", ((TextView) rightSide.getChildAt(4)).getText().toString());

    pad.measure(
        View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.AT_MOST));
    pad.layout(0, 0, pad.getMeasuredWidth(), pad.getMeasuredHeight());
    assertEquals(600, pad.getMeasuredWidth());
    assertTrue("Right action column should sit to the right of digit grid",
        rightSide.getLeft() >= leftGrid.getRight());
    assertEquals("Right action column height should match digit grid height",
        leftGrid.getMeasuredHeight(), rightSide.getMeasuredHeight());
  }

  @Test
  public void copyAndPasteWorkAcrossNumberPhonePasswordAndCalculatorModes() {
    Owner owner = owner();
    android.text.Editable text = new android.text.SpannableStringBuilder("01712345678");
    android.text.Selection.setSelection(text, text.length());
    owner.connection = new android.view.inputmethod.BaseInputConnection(new View(owner), true) {
      @Override public android.text.Editable getEditable() { return text; }
    };

    ClipboardManager cm = (ClipboardManager) owner.getSystemService(Context.CLIPBOARD_SERVICE);
    assertNotNull(cm);

    // 1. Copy full text when nothing selected
    NumericPadView pad = new NumericPadView(owner, editor(0));
    tap(pad, "Copy");
    assertEquals("01712345678", cm.getPrimaryClip().getItemAt(0).getText().toString());

    // 2. Copy selection only when a range is selected
    android.text.Selection.setSelection(text, 3, 7);
    tap(pad, "Copy");
    assertEquals("1234", cm.getPrimaryClip().getItemAt(0).getText().toString());

    // 3. Paste Bengali/formatted phone number normalizes cleanly to English digits in numeric field
    text.clear();
    cm.setPrimaryClip(ClipData.newPlainText("test", "০১৭১২-৩৪৫৬৭৮"));
    tap(pad, "Paste");
    assertEquals("01712345678", text.toString());

    // 4. Paste formatted amount strips commas without corrupting decimals
    text.clear();
    cm.setPrimaryClip(ClipData.newPlainText("test", "1,500"));
    tap(pad, "Paste");
    assertEquals("1500", text.toString());
    assertEquals("123.45", NumericPadView.sanitizeForEditor("123.45", true, false, false));
    assertEquals("1234.56", NumericPadView.sanitizeForEditor("1,234.56", true, true, false));
    assertEquals("-1500", NumericPadView.sanitizeForEditor("-1,500", true, false, true));

    // 5. Password field hides Copy and Calc, keeps Paste (for OTP/PIN)
    NumericPadView pwdPad = new NumericPadView(owner, editor(InputType.TYPE_NUMBER_VARIATION_PASSWORD));
    assertNull(find(pwdPad, "Calc"));
    assertNull(find(pwdPad, "Copy"));
    assertNotNull(find(pwdPad, "Paste"));
    text.clear();
    cm.setPrimaryClip(ClipData.newPlainText("otp", "482910"));
    tap(pwdPad, "Paste");
    assertEquals("482910", text.toString());

    // 6. Phone pad has +, *, #, Copy, Paste, and no Calc or Bengali
    NumericPadView phonePad = new NumericPadView(owner, phoneEditor());
    assertNull(find(phonePad, "Calc"));
    assertNull(find(phonePad, "বাংলা"));
    assertNotNull(find(phonePad, "+"));
    assertNotNull(find(phonePad, "*"));
    assertNotNull(find(phonePad, "#"));
    assertNotNull(find(phonePad, "Copy"));
    assertNotNull(find(phonePad, "Paste"));

    // 7. Calculator mode: Paste expression, Copy evaluated result, and switch back with 123
    tap(pad, "Calc");
    assertNotNull(find(pad, "123"));
    cm.setPrimaryClip(ClipData.newPlainText("expr", "২৫+১৫"));
    tap(pad, "Paste");
    tap(pad, "Copy");
    assertEquals("40", cm.getPrimaryClip().getItemAt(0).getText().toString());
    tap(pad, "123");
    assertNotNull(find(pad, "Calc"));
  }

  @Test
  public void calculatorClearAndBackspaceAlsoWorkOnExistingEditorText() {
    Owner owner = owner();
    android.text.Editable text = new android.text.SpannableStringBuilder("100");
    android.text.Selection.setSelection(text, text.length());
    owner.connection = new android.view.inputmethod.BaseInputConnection(new View(owner), true) {
      @Override public android.text.Editable getEditable() { return text; }
    };
    NumericPadView pad = new NumericPadView(owner, editor(0));
    assertNull(find(pad, "⌄"));
    tap(pad, "Calc");
    tap(pad, "⌫");
    assertEquals("10", text.toString());
    tap(pad, "7");
    tap(pad, "⌫");
    assertEquals("10", text.toString());
    tap(pad, "C");
    assertEquals("", text.toString());
    text.append("1234");
    android.text.Selection.setSelection(text, 1, 3);
    tap(pad, "⌫");
    assertEquals("14", text.toString());
    tap(pad, "C");
    assertEquals("", text.toString());
  }

  @Test
  public void calculatorCommitsOnlyTheResultAndRespectsFieldRestrictions() {
    NumericPadView pad = new NumericPadView(owner(), editor(InputType.TYPE_NUMBER_FLAG_DECIMAL));
    tap(pad, "Calc");
    tap(pad, "1");
    tap(pad, "+");
    tap(pad, "2");
    assertTrue(commits.isEmpty());
    tap(pad, "=");
    assertEquals(Arrays.asList("3"), commits);

    tap(pad, "Calc");
    tap(pad, "1");
    tap(pad, "÷");
    tap(pad, "0");
    tap(pad, "=");
    assertEquals(1, commits.size());

    NumericPadView integerPad = new NumericPadView(owner(), editor(0));
    tap(integerPad, "Calc");
    tap(integerPad, "1");
    tap(integerPad, "÷");
    tap(integerPad, "2");
    tap(integerPad, "=");
    assertEquals(1, commits.size());

    assertNull(find(new NumericPadView(owner(), editor(InputType.TYPE_NUMBER_VARIATION_PASSWORD)), "Calc"));
  }

  @Test
  @org.robolectric.annotation.Config(sdk = 35)
  public void systemBarsStayBelowBothPadsWithoutAccumulatingPadding() {
    NumericPadView pad = new NumericPadView(owner(), editor(0));
    int base = pad.getPaddingBottom();
    android.view.WindowInsets insets = new android.view.WindowInsets.Builder()
        .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.of(12, 0, 8, 36)).build();
    pad.onApplyWindowInsets(insets);
    assertEquals(base + 36, pad.getPaddingBottom());
    assertEquals(base + 12, pad.getPaddingLeft());
    assertEquals(base + 8, pad.getPaddingRight());
    tap(pad, "Calc");
    pad.onApplyWindowInsets(insets);
    assertEquals(base + 36, pad.getPaddingBottom());
    pad.onApplyWindowInsets(new android.view.WindowInsets.Builder()
        .setInsets(android.view.WindowInsets.Type.navigationBars(), android.graphics.Insets.NONE).build());
    assertEquals(base, pad.getPaddingBottom());
  }
}
