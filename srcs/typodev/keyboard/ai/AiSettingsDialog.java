package typodev.keyboard.ai;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import typodev.keyboard.DialogTheme;
import typodev.keyboard.Keyboard2;
import typodev.keyboard.R;

public class AiSettingsDialog
{
  public static EditText sActiveDialogEditText = null;
  private static AlertDialog sCurrentDialog = null;
  private static boolean sIsShowing = false;
  private static long sLastShowTime = 0;

  public interface OnSettingsSavedListener
  {
    void onSaved();
  }

  public static boolean pasteFromClipboard(Context context, EditText target, String fieldName)
  {
    try
    {
      ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0)
      {
        ClipData.Item item = cm.getPrimaryClip().getItemAt(0);
        CharSequence cs = (item != null) ? item.getText() : null;
        if (cs != null && cs.length() > 0)
        {
          String text = cs.toString().trim();
          target.setText(text);
          target.setSelection(text.length());
          Toast.makeText(context, "✅ " + fieldName + " পেস্ট করা হয়েছে!", Toast.LENGTH_SHORT).show();
          return true;
        }
      }
    }
    catch (Exception ignored) {}
    Toast.makeText(context, "⚠️ ক্লিপবোর্ড খালি! প্রথমে API Key কপি করুন।", Toast.LENGTH_SHORT).show();
    return false;
  }

  public static String getClipboardText(Context context)
  {
    try
    {
      ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0)
      {
        ClipData.Item item = cm.getPrimaryClip().getItemAt(0);
        CharSequence cs = (item != null) ? item.getText() : null;
        if (cs != null)
          return cs.toString().trim();
      }
    }
    catch (Exception ignored) {}
    return "";
  }

  /** True only if the settings dialog window is really visible right now. */
  public static boolean isDialogShowing()
  {
    try
    {
      return sCurrentDialog != null && sCurrentDialog.isShowing();
    }
    catch (Throwable t)
    {
      return false;
    }
  }

  /** Dismiss the dialog (if any) and always clear the static "showing" state. */
  public static void dismissIfShowing()
  {
    AlertDialog d = sCurrentDialog;
    sCurrentDialog = null;
    sIsShowing = false;
    try
    {
      if (d != null && d.isShowing()) d.dismiss();
    }
    catch (Throwable ignored) {}
  }

  public static void show(final Context context, final Keyboard2 keyboard, final OnSettingsSavedListener listener)
  {
    try
    {
      showInternal(context, keyboard, listener);
    }
    catch (Throwable t)
    {
      // Never leave the keyboard stuck in "AI settings open" state if building the dialog failed.
      typodev.keyboard.Logs.print_exception(t);
      dismissIfShowing();
      if (keyboard != null) keyboard.onAiSettingsClosed();
    }
  }

  private static void showInternal(final Context context, final Keyboard2 keyboard, final OnSettingsSavedListener listener)
  {
    long now = System.currentTimeMillis();
    if (now - sLastShowTime < 1000)
    {
      return; // Debounce rapid taps
    }
    if (sIsShowing || sCurrentDialog != null)
    {
      try
      {
        if (sCurrentDialog != null && sCurrentDialog.isShowing())
        {
          return;
        }
      }
      catch (Throwable ignored) {}
      if (sIsShowing) return;
    }
    sLastShowTime = now;
    sIsShowing = true;

    if (keyboard != null)
    {
      keyboard.onAiSettingsOpened();
    }

    final float density = context.getResources().getDisplayMetrics().density;
    final DialogTheme.Palette palette = DialogTheme.getPalette(context);
    final int pad16 = (int)(16 * density);
    final int pad12 = (int)(12 * density);
    final int pad8 = (int)(8 * density);
    final int pad6 = (int)(6 * density);

    final String clipText = getClipboardText(context);

    ScrollView scrollView = new ScrollView(context);
    scrollView.setVerticalScrollBarEnabled(false);
    scrollView.setHorizontalScrollBarEnabled(false);
    scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);
    scrollView.setBackgroundColor(Color.TRANSPARENT);

    LinearLayout root = new LinearLayout(context);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setPadding(pad16, pad16, pad16, pad16);
    root.setBackgroundColor(Color.TRANSPARENT);
    scrollView.addView(root);

    // Header
    TextView tvTitle = new TextView(context);
    tvTitle.setText("🎙️ AI ও ভয়েস সেটিংস");
    tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
    tvTitle.setTypeface(null, Typeface.BOLD);
    tvTitle.setTextColor(palette.textPrimary);
    tvTitle.setPadding(0, 0, 0, pad6);
    root.addView(tvTitle);
    final TextView tvStatus = new TextView(context);
    tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
    tvStatus.setTextColor(palette.textPrimary);
    GradientDrawable statusBg = new GradientDrawable();
    statusBg.setCornerRadius(12 * density);
    statusBg.setColor((palette.accentColor & 0x00FFFFFF) | 0x22000000);
    tvStatus.setBackground(statusBg);
    tvStatus.setPadding(pad12, pad8, pad12, pad8);
    LinearLayout.LayoutParams lpStatus = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpStatus.setMargins(0, 0, 0, pad12);
    tvStatus.setLayoutParams(lpStatus);
    root.addView(tvStatus);
    TextView tvStep = new TextView(context);
    tvStep.setText("আপনার key কোন সার্ভিসের? (key পেস্ট করলেই নিজে থেকে চিনে নেবে)");
    tvStep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    tvStep.setTextColor(palette.textSecondary);
    tvStep.setPadding(0, 0, 0, pad6);
    root.addView(tvStep);
    Button guideButton = new Button(context);
    guideButton.setText(R.string.ai_magic_guide_open);
    DialogTheme.styleSecondaryButton(guideButton, palette, density);
    root.addView(guideButton);
    TextView guideText = new TextView(context);
    guideText.setText(R.string.ai_magic_guide_body);
    guideText.setTextColor(palette.textPrimary);
    guideText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    guideText.setPadding(0, pad12, 0, pad12);
    guideText.setVisibility(View.GONE);
    root.addView(guideText);
    guideButton.setOnClickListener(v -> {
      boolean opening = guideText.getVisibility() != View.VISIBLE;
      guideText.setVisibility(opening ? View.VISIBLE : View.GONE);
      guideButton.setText(opening ? R.string.ai_magic_guide_close : R.string.ai_magic_guide_open);
    });

    // Provider Selector
    TextView tvProvLabel = new TextView(context);
    tvProvLabel.setText("কোন সার্ভিস ব্যবহার করবেন:");
    tvProvLabel.setTypeface(null, Typeface.BOLD);
    tvProvLabel.setTextColor(palette.textSecondary);
    tvProvLabel.setPadding(0, pad8, 0, (int)(4 * density));
    root.addView(tvProvLabel);

    final RadioGroup rgProvider = new RadioGroup(context);
    rgProvider.setOrientation(RadioGroup.HORIZONTAL);

    final RadioButton rbGemini = new RadioButton(context);
    rbGemini.setText("✨ Google Gemini");
    DialogTheme.styleRadioButton(rbGemini, palette);
    rgProvider.addView(rbGemini);

    final RadioButton rbOpenAi = new RadioButton(context);
    rbOpenAi.setText("🚀 Groq (সেরা, ফ্রি) / OpenAI / অন্যান্য");
    DialogTheme.styleRadioButton(rbOpenAi, palette);
    rgProvider.addView(rbOpenAi);

    AiProvider.ProviderType currentProvider = AiProvider.Manager.getActiveProviderType(context);
    if (currentProvider == AiProvider.ProviderType.OPENAI_COMPATIBLE
        || (GeminiAiService.getGeminiApiKey(context).isEmpty() && AiProvider.Manager.isOpenAiCompatibleKey(clipText)))
    {
      currentProvider = AiProvider.ProviderType.OPENAI_COMPATIBLE;
      rbOpenAi.setChecked(true);
    }
    else
    {
      rbGemini.setChecked(true);
    }

    root.addView(rgProvider);

    // Focus & Click Listeners for routing soft input directly
    final View.OnFocusChangeListener focusListener = new View.OnFocusChangeListener()
    {
      @Override
      public void onFocusChange(View v, boolean hasFocus)
      {
        if (hasFocus && v instanceof EditText)
        {
          sActiveDialogEditText = (EditText)v;
          if (keyboard != null)
          {
            keyboard.notifyDialogEditTextFocused((EditText)v);
          }
        }
      }
    };
    final View.OnClickListener clickListener = new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        if (v instanceof EditText)
        {
          sActiveDialogEditText = (EditText)v;
          if (keyboard != null)
          {
            keyboard.notifyDialogEditTextFocused((EditText)v);
          }
        }
      }
    };

    // ==========================================
    // Gemini Container
    // ==========================================
    final LinearLayout llGemini = new LinearLayout(context);
    llGemini.setOrientation(LinearLayout.VERTICAL);
    llGemini.setPadding(0, pad8, 0, pad8);

    TextView tvGeminiKeyLabel = new TextView(context);
    tvGeminiKeyLabel.setText("Gemini API Key:");
    tvGeminiKeyLabel.setTypeface(null, Typeface.BOLD);
    tvGeminiKeyLabel.setTextColor(palette.textSecondary);
    llGemini.addView(tvGeminiKeyLabel);

    // Initial Gemini Key resolution (Check saved, or auto-detect from clipboard ONLY if AIza...)
    String savedGeminiKey = GeminiAiService.getGeminiApiKey(context);
    if (savedGeminiKey.isEmpty() && clipText.startsWith("AIza"))
    {
      savedGeminiKey = clipText;
      Toast.makeText(context, "📋 ক্লিপবোর্ড থেকে আপনার Gemini Key স্বয়ংক্রিয়ভাবে বসানো হয়েছে!", Toast.LENGTH_SHORT).show();
    }

    // Input row with EditText, small Paste button, Eye Toggle, and Clear Button
    LinearLayout rowGeminiInput = new LinearLayout(context);
    rowGeminiInput.setOrientation(LinearLayout.HORIZONTAL);
    rowGeminiInput.setGravity(Gravity.CENTER_VERTICAL);

    final EditText etGeminiKey = new EditText(context);
    etGeminiKey.setHint("Paste Gemini AI Studio key here");
    etGeminiKey.setText(savedGeminiKey);
    etGeminiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    etGeminiKey.setTransformationMethod(new PasswordTransformationMethod());
    DialogTheme.styleEditText(etGeminiKey, palette, density);
    LinearLayout.LayoutParams lpGeminiEt = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
    etGeminiKey.setLayoutParams(lpGeminiEt);
    etGeminiKey.setOnFocusChangeListener(focusListener);
    etGeminiKey.setOnClickListener(clickListener);
    etGeminiKey.setOnLongClickListener(new View.OnLongClickListener()
    {
      @Override
      public boolean onLongClick(View v)
      {
        pasteFromClipboard(context, etGeminiKey, "Gemini API Key");
        return true;
      }
    });
    rowGeminiInput.addView(etGeminiKey);

    // Small Paste icon button (📋) right next to the API key input
    final TextView btnPasteGemini = new TextView(context);
    btnPasteGemini.setText("📋");
    btnPasteGemini.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnPasteGemini.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnPasteGemini, palette, density);
    LinearLayout.LayoutParams lpPasteGemini = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpPasteGemini.setMargins((int)(4 * density), 0, 0, 0);
    btnPasteGemini.setLayoutParams(lpPasteGemini);
    btnPasteGemini.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        pasteFromClipboard(context, etGeminiKey, "Gemini API Key");
      }
    });
    rowGeminiInput.addView(btnPasteGemini);

    // Eye toggle button (👁️ / 🙈)
    final TextView btnEyeGemini = new TextView(context);
    btnEyeGemini.setText("👁️");
    btnEyeGemini.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnEyeGemini.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnEyeGemini, palette, density);
    LinearLayout.LayoutParams lpEye = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpEye.setMargins((int)(4 * density), 0, 0, 0);
    btnEyeGemini.setLayoutParams(lpEye);
    btnEyeGemini.setOnClickListener(new View.OnClickListener()
    {
      boolean isVisible = false;
      @Override
      public void onClick(View v)
      {
        isVisible = !isVisible;
        etGeminiKey.setTransformationMethod(isVisible ? null : new PasswordTransformationMethod());
        btnEyeGemini.setText(isVisible ? "🙈" : "👁️");
        etGeminiKey.setSelection(etGeminiKey.getText().length());
      }
    });
    rowGeminiInput.addView(btnEyeGemini);

    // Clear button (❌)
    final TextView btnClearGemini = new TextView(context);
    btnClearGemini.setText("❌");
    btnClearGemini.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    btnClearGemini.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnClearGemini, palette, density);
    LinearLayout.LayoutParams lpClear = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpClear.setMargins((int)(4 * density), 0, 0, 0);
    btnClearGemini.setLayoutParams(lpClear);
    btnClearGemini.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        etGeminiKey.setText("");
        Toast.makeText(context, "মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show();
      }
    });
    rowGeminiInput.addView(btnClearGemini);

    llGemini.addView(rowGeminiInput);

    // "Get Free Key" button
    Button btnGetGemini = new Button(context);
    btnGetGemini.setText("🔑 Get Free Gemini API Key (AI Studio)");
    btnGetGemini.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    DialogTheme.styleSecondaryButton(btnGetGemini, palette, density);
    LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpBtn.setMargins(0, pad8, 0, pad8);
    btnGetGemini.setLayoutParams(lpBtn);
    btnGetGemini.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        try
        {
          Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/app/apikey"));
          i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
          context.startActivity(i);
        }
        catch (Exception e)
        {
          Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show();
        }
      }
    });
    llGemini.addView(btnGetGemini);

    TextView tvGeminiModelLabel = new TextView(context);
    tvGeminiModelLabel.setText("Gemini Model:");
    tvGeminiModelLabel.setTypeface(null, Typeface.BOLD);
    tvGeminiModelLabel.setTextColor(palette.textSecondary);
    tvGeminiModelLabel.setPadding(0, pad6, 0, (int)(4 * density));
    llGemini.addView(tvGeminiModelLabel);

    final String[] geminiModels = {
      "gemini-2.0-flash",
      "gemini-2.0-flash-lite",
      "gemini-1.5-flash",
      "gemini-1.5-flash-8b",
      "gemini-1.5-pro",
      "gemini-2.0-pro-exp-02-05"
    };
    final String[] currentSelectedGeminiModel = new String[]{GeminiAiService.getModel(context)};
    final Spinner spinnerGemini = new Spinner(context);
    ArrayAdapter<String> geminiAdapter = DialogTheme.createThemedAdapter(context, geminiModels, palette, density);
    spinnerGemini.setAdapter(geminiAdapter);
    DialogTheme.styleSpinner(spinnerGemini, palette, density);
    int geminiIndex = 0;
    for (int i = 0; i < geminiModels.length; i++)
    {
      if (geminiModels[i].equalsIgnoreCase(currentSelectedGeminiModel[0]))
      {
        geminiIndex = i;
        break;
      }
    }
    spinnerGemini.setSelection(geminiIndex);
    spinnerGemini.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener()
    {
      @Override
      public void onItemSelected(AdapterView<?> parent, View view, int position, long id)
      {
        currentSelectedGeminiModel[0] = geminiModels[position];
      }

      @Override
      public void onNothingSelected(AdapterView<?> parent) {}
    });
    llGemini.addView(spinnerGemini);
    root.addView(llGemini);

    // ==========================================
    // OpenAI Compatible Container
    // ==========================================
    final LinearLayout llOpenAi = new LinearLayout(context);
    llOpenAi.setOrientation(LinearLayout.VERTICAL);
    llOpenAi.setPadding(0, pad8, 0, pad8);

    TextView tvOpenAiBaseLabel = new TextView(context);
    tvOpenAiBaseLabel.setText("Base URL (OpenAI / DeepSeek / Groq / Ollama):");
    tvOpenAiBaseLabel.setTypeface(null, Typeface.BOLD);
    tvOpenAiBaseLabel.setTextColor(palette.textSecondary);
    llOpenAi.addView(tvOpenAiBaseLabel);

    LinearLayout rowBaseUrl = new LinearLayout(context);
    rowBaseUrl.setOrientation(LinearLayout.HORIZONTAL);
    rowBaseUrl.setGravity(Gravity.CENTER_VERTICAL);

    final EditText etBaseUrl = new EditText(context);
    etBaseUrl.setHint("https://api.openai.com/v1");
    etBaseUrl.setText(OpenAiCompatibleProvider.getBaseUrl(context));
    DialogTheme.styleEditText(etBaseUrl, palette, density);
    LinearLayout.LayoutParams lpBaseUrl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
    etBaseUrl.setLayoutParams(lpBaseUrl);
    etBaseUrl.setOnFocusChangeListener(focusListener);
    etBaseUrl.setOnClickListener(clickListener);
    rowBaseUrl.addView(etBaseUrl);

    final TextView btnPasteUrl = new TextView(context);
    btnPasteUrl.setText("📋");
    btnPasteUrl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnPasteUrl.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnPasteUrl, palette, density);
    LinearLayout.LayoutParams lpPasteUrl = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpPasteUrl.setMargins((int)(4 * density), 0, 0, 0);
    btnPasteUrl.setLayoutParams(lpPasteUrl);
    btnPasteUrl.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        pasteFromClipboard(context, etBaseUrl, "Base URL");
      }
    });
    rowBaseUrl.addView(btnPasteUrl);
    llOpenAi.addView(rowBaseUrl);

    // Preset quick chips
    HorizontalScrollView scrollPresets = new HorizontalScrollView(context);
    scrollPresets.setHorizontalScrollBarEnabled(false);
    scrollPresets.setVerticalScrollBarEnabled(false);
    scrollPresets.setOverScrollMode(View.OVER_SCROLL_NEVER);
    LinearLayout rowPresets = new LinearLayout(context);
    rowPresets.setOrientation(LinearLayout.HORIZONTAL);
    scrollPresets.addView(rowPresets);

    final EditText etOpenAiModel = new EditText(context);
    etOpenAiModel.setHint("Model (e.g. llama-3.3-70b-versatile, grok-3-mini, gpt-4o-mini)");
    etOpenAiModel.setText(OpenAiCompatibleProvider.getModel(context));
    DialogTheme.styleEditText(etOpenAiModel, palette, density);
    etOpenAiModel.setOnFocusChangeListener(focusListener);
    etOpenAiModel.setOnClickListener(clickListener);

    addPresetChip(context, rowPresets, "⚡ Groq", OpenAiCompatibleProvider.GROQ_BASE_URL, OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL, etBaseUrl, etOpenAiModel, palette);
    addPresetChip(context, rowPresets, "🚀 xAI Grok", OpenAiCompatibleProvider.XAI_BASE_URL, OpenAiCompatibleProvider.XAI_DEFAULT_MODEL, etBaseUrl, etOpenAiModel, palette);
    addPresetChip(context, rowPresets, "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", etBaseUrl, etOpenAiModel, palette);
    addPresetChip(context, rowPresets, "DeepSeek", OpenAiCompatibleProvider.DEEPSEEK_BASE_URL, OpenAiCompatibleProvider.DEEPSEEK_DEFAULT_MODEL, etBaseUrl, etOpenAiModel, palette);
    addPresetChip(context, rowPresets, "OpenRouter", OpenAiCompatibleProvider.OPENROUTER_BASE_URL, "deepseek/deepseek-chat", etBaseUrl, etOpenAiModel, palette);
    addPresetChip(context, rowPresets, "Ollama Local", "http://10.0.2.2:11434/v1", "llama3.2", etBaseUrl, etOpenAiModel, palette);
    llOpenAi.addView(scrollPresets);

    TextView tvOpenAiKeyLabel = new TextView(context);
    tvOpenAiKeyLabel.setText("API Key (Groq gsk_... / Grok xai-... / OpenAI sk-...):");
    tvOpenAiKeyLabel.setTypeface(null, Typeface.BOLD);
    tvOpenAiKeyLabel.setTextColor(palette.textSecondary);
    tvOpenAiKeyLabel.setPadding(0, pad8, 0, (int)(4 * density));
    llOpenAi.addView(tvOpenAiKeyLabel);

    String savedOpenAiKey = OpenAiCompatibleProvider.getApiKey(context);
    if (savedOpenAiKey.isEmpty() && AiProvider.Manager.isOpenAiCompatibleKey(clipText))
    {
      savedOpenAiKey = clipText;
      if (clipText.startsWith("gsk_"))
      {
        etBaseUrl.setText(OpenAiCompatibleProvider.GROQ_BASE_URL);
        etOpenAiModel.setText(OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL);
        Toast.makeText(context, "📋 ক্লিপবোর্ড থেকে আপনার Groq API Key স্বয়ংক্রিয়ভাবে বসানো হয়েছে!", Toast.LENGTH_SHORT).show();
      }
      else if (clipText.startsWith("xai-"))
      {
        etBaseUrl.setText(OpenAiCompatibleProvider.XAI_BASE_URL);
        etOpenAiModel.setText(OpenAiCompatibleProvider.XAI_DEFAULT_MODEL);
        Toast.makeText(context, "📋 ক্লিপবোর্ড থেকে আপনার xAI Grok API Key স্বয়ংক্রিয়ভাবে বসানো হয়েছে!", Toast.LENGTH_SHORT).show();
      }
      else
      {
        Toast.makeText(context, "📋 ক্লিপবোর্ড থেকে API Key স্বয়ংক্রিয়ভাবে বসানো হয়েছে!", Toast.LENGTH_SHORT).show();
      }
    }

    LinearLayout rowOpenAiInput = new LinearLayout(context);
    rowOpenAiInput.setOrientation(LinearLayout.HORIZONTAL);
    rowOpenAiInput.setGravity(Gravity.CENTER_VERTICAL);

    final EditText etOpenAiKey = new EditText(context);
    etOpenAiKey.setHint("gsk_... / xai-... / sk-...");
    etOpenAiKey.setText(savedOpenAiKey);
    etOpenAiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    etOpenAiKey.setTransformationMethod(new PasswordTransformationMethod());
    DialogTheme.styleEditText(etOpenAiKey, palette, density);
    LinearLayout.LayoutParams lpOpenAiEt = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
    etOpenAiKey.setLayoutParams(lpOpenAiEt);
    etOpenAiKey.setOnFocusChangeListener(focusListener);
    etOpenAiKey.setOnClickListener(clickListener);
    etOpenAiKey.setOnLongClickListener(new View.OnLongClickListener()
    {
      @Override
      public boolean onLongClick(View v)
      {
        if (pasteFromClipboard(context, etOpenAiKey, "API Key"))
        {
          String pasted = etOpenAiKey.getText().toString().trim();
          if (pasted.startsWith("gsk_"))
          {
            etBaseUrl.setText(OpenAiCompatibleProvider.GROQ_BASE_URL);
            etOpenAiModel.setText(OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL);
          }
          else if (pasted.startsWith("xai-"))
          {
            etBaseUrl.setText(OpenAiCompatibleProvider.XAI_BASE_URL);
            etOpenAiModel.setText(OpenAiCompatibleProvider.XAI_DEFAULT_MODEL);
          }
        }
        return true;
      }
    });
    rowOpenAiInput.addView(etOpenAiKey);

    // Small Paste icon button (📋) right next to OpenAI API Key
    final TextView btnPasteOpenAi = new TextView(context);
    btnPasteOpenAi.setText("📋");
    btnPasteOpenAi.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnPasteOpenAi.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnPasteOpenAi, palette, density);
    LinearLayout.LayoutParams lpPasteOpenAi = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpPasteOpenAi.setMargins((int)(4 * density), 0, 0, 0);
    btnPasteOpenAi.setLayoutParams(lpPasteOpenAi);
    btnPasteOpenAi.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        if (pasteFromClipboard(context, etOpenAiKey, "API Key"))
        {
          String pasted = etOpenAiKey.getText().toString().trim();
          if (pasted.startsWith("gsk_"))
          {
            etBaseUrl.setText(OpenAiCompatibleProvider.GROQ_BASE_URL);
            etOpenAiModel.setText(OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL);
          }
          else if (pasted.startsWith("xai-"))
          {
            etBaseUrl.setText(OpenAiCompatibleProvider.XAI_BASE_URL);
            etOpenAiModel.setText(OpenAiCompatibleProvider.XAI_DEFAULT_MODEL);
          }
        }
      }
    });
    rowOpenAiInput.addView(btnPasteOpenAi);

    final TextView btnEyeOpenAi = new TextView(context);
    btnEyeOpenAi.setText("👁️");
    btnEyeOpenAi.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnEyeOpenAi.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnEyeOpenAi, palette, density);
    LinearLayout.LayoutParams lpEyeOpenAi = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpEyeOpenAi.setMargins((int)(4 * density), 0, 0, 0);
    btnEyeOpenAi.setLayoutParams(lpEyeOpenAi);
    btnEyeOpenAi.setOnClickListener(new View.OnClickListener()
    {
      boolean isVisible = false;
      @Override
      public void onClick(View v)
      {
        isVisible = !isVisible;
        etOpenAiKey.setTransformationMethod(isVisible ? null : new PasswordTransformationMethod());
        btnEyeOpenAi.setText(isVisible ? "🙈" : "👁️");
        etOpenAiKey.setSelection(etOpenAiKey.getText().length());
      }
    });
    rowOpenAiInput.addView(btnEyeOpenAi);

    final TextView btnClearOpenAi = new TextView(context);
    btnClearOpenAi.setText("❌");
    btnClearOpenAi.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    btnClearOpenAi.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnClearOpenAi, palette, density);
    LinearLayout.LayoutParams lpClearOpenAi = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpClearOpenAi.setMargins((int)(4 * density), 0, 0, 0);
    btnClearOpenAi.setLayoutParams(lpClearOpenAi);
    btnClearOpenAi.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        etOpenAiKey.setText("");
        Toast.makeText(context, "মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show();
      }
    });
    rowOpenAiInput.addView(btnClearOpenAi);

    llOpenAi.addView(rowOpenAiInput);

    // "Get Free Groq Key" button
    Button btnGetGroq = new Button(context);
    btnGetGroq.setText("🔑 Get Free Groq API Key (GroqCloud Console)");
    btnGetGroq.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    DialogTheme.styleSecondaryButton(btnGetGroq, palette, density);
    LinearLayout.LayoutParams lpBtnGroq = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpBtnGroq.setMargins(0, pad8, 0, pad6);
    btnGetGroq.setLayoutParams(lpBtnGroq);
    btnGetGroq.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        try
        {
          etBaseUrl.setText(OpenAiCompatibleProvider.GROQ_BASE_URL);
          etOpenAiModel.setText(OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL);
          Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://console.groq.com/keys"));
          i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
          context.startActivity(i);
        }
        catch (Exception e)
        {
          Toast.makeText(context, "Could not open browser", Toast.LENGTH_SHORT).show();
        }
      }
    });
    llOpenAi.addView(btnGetGroq);

    TextView tvOpenAiModelLabel = new TextView(context);
    tvOpenAiModelLabel.setText("Model Name:");
    tvOpenAiModelLabel.setTypeface(null, Typeface.BOLD);
    tvOpenAiModelLabel.setTextColor(palette.textSecondary);
    tvOpenAiModelLabel.setPadding(0, pad8, 0, (int)(4 * density));
    llOpenAi.addView(tvOpenAiModelLabel);

    LinearLayout rowModel = new LinearLayout(context);
    rowModel.setOrientation(LinearLayout.HORIZONTAL);
    rowModel.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lpModelEt = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
    etOpenAiModel.setLayoutParams(lpModelEt);
    rowModel.addView(etOpenAiModel);

    final TextView btnPasteModel = new TextView(context);
    btnPasteModel.setText("📋");
    btnPasteModel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
    btnPasteModel.setGravity(Gravity.CENTER);
    DialogTheme.styleIconButton(btnPasteModel, palette, density);
    LinearLayout.LayoutParams lpPasteModel = new LinearLayout.LayoutParams((int)(38 * density), (int)(38 * density));
    lpPasteModel.setMargins((int)(4 * density), 0, 0, 0);
    btnPasteModel.setLayoutParams(lpPasteModel);
    btnPasteModel.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        pasteFromClipboard(context, etOpenAiModel, "Model Name");
      }
    });
    rowModel.addView(btnPasteModel);
    llOpenAi.addView(rowModel);

    final String[] popularOpenAiModels = {
      "llama-3.3-70b-versatile",
      "llama-3.1-8b-instant",
      "openai/gpt-oss-120b",
      "openai/gpt-oss-20b",
      "meta-llama/llama-4-scout-17b-16e-instruct",
      "compound-beta",
      "grok-3-mini",
      "grok-2-latest",
      "gpt-4o-mini",
      "gpt-4o",
      "deepseek-chat",
      "deepseek-reasoner"
    };
    final java.util.List<String> dynamicModelsList = new java.util.ArrayList<>(java.util.Arrays.asList(popularOpenAiModels));
    String[] spinnerOptions = new String[dynamicModelsList.size() + 1];
    spinnerOptions[0] = "-- Choose to autofill popular model --";
    for (int i = 0; i < dynamicModelsList.size(); i++)
    {
      spinnerOptions[i + 1] = dynamicModelsList.get(i);
    }

    final Spinner spinnerOpenAi = new Spinner(context);
    ArrayAdapter<String> openAiAdapter = DialogTheme.createThemedAdapter(context, spinnerOptions, palette, density);
    spinnerOpenAi.setAdapter(openAiAdapter);
    DialogTheme.styleSpinner(spinnerOpenAi, palette, density);
    spinnerOpenAi.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener()
    {
      @Override
      public void onItemSelected(AdapterView<?> parent, View view, int position, long id)
      {
        if (position > 0 && position <= dynamicModelsList.size())
        {
          etOpenAiModel.setText(dynamicModelsList.get(position - 1));
        }
      }

      @Override
      public void onNothingSelected(AdapterView<?> parent) {}
    });
    llOpenAi.addView(spinnerOpenAi);

    final Runnable refreshLiveModels = new Runnable()
    {
      @Override
      public void run()
      {
        final String keyNow = etOpenAiKey.getText().toString().trim();
        final String urlNow = etBaseUrl.getText().toString().trim();
        if (keyNow.isEmpty()) return;
        OpenAiCompatibleProvider.fetchModelsAsync(urlNow, keyNow, new OpenAiCompatibleProvider.ModelsCallback()
        {
          @Override
          public void onModelsFetched(java.util.List<String> models)
          {
            if (models == null || models.isEmpty()) return;
            dynamicModelsList.clear();
            dynamicModelsList.addAll(models);
            String[] updatedOpts = new String[dynamicModelsList.size() + 1];
            updatedOpts[0] = "-- Choose from " + dynamicModelsList.size() + " available models --";
            for (int i = 0; i < dynamicModelsList.size(); i++)
            {
              updatedOpts[i + 1] = dynamicModelsList.get(i);
            }
            ArrayAdapter<String> newAdapter = DialogTheme.createThemedAdapter(context, updatedOpts, palette, density);
            spinnerOpenAi.setAdapter(newAdapter);

            String curModel = etOpenAiModel.getText().toString().trim();
            if (curModel.isEmpty() || !dynamicModelsList.contains(curModel))
            {
              etOpenAiModel.setText(dynamicModelsList.get(0));
            }
          }
        });
      }
    };

    if (!savedOpenAiKey.isEmpty())
    {
      refreshLiveModels.run();
    }

    etOpenAiKey.addTextChangedListener(new android.text.TextWatcher()
    {
      @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
      @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
      @Override
      public void afterTextChanged(android.text.Editable s)
      {
        String keyStr = s != null ? s.toString().trim() : "";
        if (keyStr.startsWith("gsk_") && keyStr.length() >= 20)
        {
          etBaseUrl.setText(OpenAiCompatibleProvider.GROQ_BASE_URL);
          if (!OpenAiCompatibleProvider.isCompatibleGroqModel(etOpenAiModel.getText().toString()))
          {
            etOpenAiModel.setText(OpenAiCompatibleProvider.GROQ_DEFAULT_MODEL);
          }
          refreshLiveModels.run();
        }
        else if (keyStr.startsWith("xai-") && keyStr.length() >= 20)
        {
          etBaseUrl.setText(OpenAiCompatibleProvider.XAI_BASE_URL);
          if (!etOpenAiModel.getText().toString().toLowerCase().contains("grok"))
          {
            etOpenAiModel.setText(OpenAiCompatibleProvider.XAI_DEFAULT_MODEL);
          }
          refreshLiveModels.run();
        }
        else if (keyStr.startsWith("sk-") && keyStr.length() >= 20)
        {
          refreshLiveModels.run();
        }
      }
    });

    root.addView(llOpenAi);

    // Initial Active EditText
    final EditText initialEt = (currentProvider == AiProvider.ProviderType.OPENAI_COMPATIBLE) ? etOpenAiKey : etGeminiKey;
    sActiveDialogEditText = initialEt;
    if (keyboard != null)
    {
      keyboard.notifyDialogEditTextFocused(initialEt);
    }

    // Toggle container visibility
    Runnable updateVisibility = new Runnable()
    {
      @Override
      public void run()
      {
        boolean isOpenAi = rbOpenAi.isChecked();
        llOpenAi.setVisibility(isOpenAi ? View.VISIBLE : View.GONE);
        llGemini.setVisibility(isOpenAi ? View.GONE : View.VISIBLE);
      }
    };
    updateVisibility.run();

    // ---- Friendly helpers: status card, smart paste, auto-detect, key links ----
    final Runnable refreshStatus = new Runnable()
    {
      @Override public void run()
      {
        String g = OpenAiCompatibleProvider.cleanApiKey(etGeminiKey.getText().toString());
        String o = OpenAiCompatibleProvider.cleanApiKey(etOpenAiKey.getText().toString());
        String k = !o.isEmpty() ? o : g;
        String msg;
        if (k.isEmpty())
          msg = "⚠️ এখনো কোনো key দেওয়া হয়নি।\nভয়েস টাইপিং সাধারণ মোডে চলবে। সেরা ফলের জন্য নিচে key দিন।";
        else if (k.startsWith("gsk_"))
          msg = "✅ Groq key চিনেছি।\n🎙️ লাইভ ভয়েস + দ্রুত AI সংশোধন চালু হবে।";
        else if (k.startsWith("sk-or-"))
          msg = "⚠️ OpenRouter key।\nAI সংশোধন চলবে, কিন্তু ক্লাউড ভয়েসের জন্য Groq/OpenAI/Gemini key লাগবে।";
        else if (k.startsWith("sk-"))
          msg = "✅ OpenAI key চিনেছি।\n🎙️ লাইভ ভয়েস + AI সংশোধন চালু হবে।";
        else if (k.startsWith("xai-"))
          msg = "⚠️ Grok key।\nAI সংশোধন চলবে, কিন্তু ক্লাউড ভয়েসের জন্য Groq/OpenAI/Gemini key লাগবে।";
        else if (k.startsWith("AIza"))
          msg = "✅ Gemini key চিনেছি।\n🎙️ ভয়েস ও AI সংশোধন চালু হবে (লাইভ লেখা Groq-এর চেয়ে একটু ধীর)।";
        else
          msg = "❔ key-টা চিনতে পারিনি। পুরো key কপি করেছেন তো?";
        tvStatus.setText(msg);
      }
    };
    final android.text.TextWatcher detector = new android.text.TextWatcher()
    {
      @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
      @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
      @Override public void afterTextChanged(android.text.Editable e)
      {
        String k = OpenAiCompatibleProvider.cleanApiKey(e.toString());
        if (AiProvider.Manager.isGeminiKey(k) && !rbGemini.isChecked()) rbGemini.setChecked(true);
        else if (AiProvider.Manager.isOpenAiCompatibleKey(k) && !rbOpenAi.isChecked()) rbOpenAi.setChecked(true);
        refreshStatus.run();
      }
    };
    etGeminiKey.addTextChangedListener(detector);
    etOpenAiKey.addTextChangedListener(detector);
    rgProvider.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener()
    {
      @Override public void onCheckedChanged(RadioGroup group, int checkedId)
      {
        boolean isOpenAi = rbOpenAi.isChecked();
        llOpenAi.setVisibility(isOpenAi ? View.VISIBLE : View.GONE);
        llGemini.setVisibility(isOpenAi ? View.GONE : View.VISIBLE);
        refreshStatus.run();
      }
    });
    refreshStatus.run();

    LinearLayout quickRow = new LinearLayout(context);
    quickRow.setOrientation(LinearLayout.VERTICAL);
    Button btnSmartPaste = new Button(context);
    btnSmartPaste.setText("📋 কপি করা key এক ট্যাপে বসান");
    DialogTheme.styleSecondaryButton(btnSmartPaste, palette, density);
    btnSmartPaste.setOnClickListener(new View.OnClickListener()
    {
      @Override public void onClick(View v)
      {
        String clip = OpenAiCompatibleProvider.cleanApiKey(getClipboardText(context));
        if (clip.isEmpty())
        {
          Toast.makeText(context, "⚠️ ক্লিপবোর্ড খালি। আগে key কপি করুন।", Toast.LENGTH_SHORT).show();
          return;
        }
        EditText target = AiProvider.Manager.isGeminiKey(clip) ? etGeminiKey : etOpenAiKey;
        if (AiProvider.Manager.isGeminiKey(clip)) rbGemini.setChecked(true); else rbOpenAi.setChecked(true);
        target.setText(clip);
        target.setSelection(clip.length());
        Toast.makeText(context, "✅ key বসানো হয়েছে। এবার নিচে সংরক্ষণ চাপুন।", Toast.LENGTH_SHORT).show();
      }
    });
    quickRow.addView(btnSmartPaste);
    LinearLayout linkRow = new LinearLayout(context);
    linkRow.setOrientation(LinearLayout.HORIZONTAL);
    String[][] links = {
      { "🚀 Groq key নিন (ফ্রি)", "https://console.groq.com/keys" },
      { "✨ Gemini key নিন", "https://aistudio.google.com/app/apikey" }
    };
    for (final String[] l : links)
    {
      Button b = new Button(context);
      b.setText(l[0]);
      b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
      DialogTheme.styleSecondaryButton(b, palette, density);
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      lp.setMargins(0, pad6, pad6, 0);
      b.setLayoutParams(lp);
      b.setOnClickListener(new View.OnClickListener()
      {
        @Override public void onClick(View v)
        {
          try
          {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(l[1]));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
          }
          catch (Throwable ignored) {}
        }
      });
      linkRow.addView(b);
    }
    quickRow.addView(linkRow);
    root.addView(quickRow, root.indexOfChild(rgProvider) + 1);

    rgProvider.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener()
    {
      @Override
      public void onCheckedChanged(RadioGroup group, int checkedId)
      {
        boolean isOpenAi = rbOpenAi.isChecked();
        llOpenAi.setVisibility(isOpenAi ? View.VISIBLE : View.GONE);
        llGemini.setVisibility(isOpenAi ? View.GONE : View.VISIBLE);
      }
    });

    // Emoji Preference Switch / Checkbox
    TextView tvEmojiLabel = new TextView(context);
    tvEmojiLabel.setText("Emoji Generation:");
    tvEmojiLabel.setTypeface(null, Typeface.BOLD);
    tvEmojiLabel.setTextColor(palette.textSecondary);
    tvEmojiLabel.setPadding(0, pad12, 0, (int)(4 * density));
    root.addView(tvEmojiLabel);

    final android.widget.CheckBox cbGlobalEmojify = new android.widget.CheckBox(context);
    cbGlobalEmojify.setText("Generate responses with emojis");
    cbGlobalEmojify.setChecked(GeminiAiService.isEmojifyEnabled(context));
    DialogTheme.styleCheckBox(cbGlobalEmojify, palette);
    root.addView(cbGlobalEmojify);

    // Voice Auto-Punctuation Preference Switch / Checkbox
    TextView tvVoicePunctLabel = new TextView(context);
    tvVoicePunctLabel.setText("🎙️ ভয়েস টাইপিং:");
    tvVoicePunctLabel.setTypeface(null, Typeface.BOLD);
    tvVoicePunctLabel.setTextColor(palette.textSecondary);
    tvVoicePunctLabel.setPadding(0, pad12, 0, (int)(4 * density));
    root.addView(tvVoicePunctLabel);

    final android.widget.CheckBox cbVoicePunctuation = new android.widget.CheckBox(context);
    cbVoicePunctuation.setText("কথা বলার পর AI নিজে থেকে ভুল ঠিক করবে ও যতিচিহ্ন বসাবে");
    cbVoicePunctuation.setChecked(typodev.keyboard.voice.VoicePunctuationHelper.isVoiceAiPunctuationEnabled(context));
    DialogTheme.styleCheckBox(cbVoicePunctuation, palette);
    root.addView(cbVoicePunctuation);

    TextView tvVocab = new TextView(context);
    tvVocab.setText("📝 আপনার বিশেষ নাম/শব্দ (কমা দিয়ে আলাদা করুন) — ভয়েস টাইপিং এগুলো হুবহু এই বানানে লিখবে:");
    tvVocab.setTextColor(palette.textSecondary);
    tvVocab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    tvVocab.setPadding(0, pad12, 0, (int)(4 * density));
    root.addView(tvVocab);
    final EditText etVocab = new EditText(context);
    etVocab.setHint("যেমন: হলিধানী, সাত খোলা, TechHat");
    etVocab.setText(typodev.keyboard.voice.VoicePunctuationHelper.getVoiceVocabulary(context));
    etVocab.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
    DialogTheme.styleEditText(etVocab, palette, density);
    etVocab.setOnFocusChangeListener(focusListener);
    etVocab.setOnClickListener(clickListener);
    root.addView(etVocab);

    // Open In Full System Settings Button
    Button btnOpenFullSettings = new Button(context);
    btnOpenFullSettings.setText("⚙️ Open in Full Settings (সেটিংসে খুলুন)");
    btnOpenFullSettings.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    DialogTheme.styleSecondaryButton(btnOpenFullSettings, palette, density);
    LinearLayout.LayoutParams lpSettings = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpSettings.setMargins(0, pad12, 0, 0);
    btnOpenFullSettings.setLayoutParams(lpSettings);

    final AlertDialog dialog = new AlertDialog.Builder(context)
        .setView(scrollView)
        .setPositiveButton("✅ সংরক্ষণ করুন", null)
        .setNegativeButton("বাতিল", null)
        .create();

    dialog.setCanceledOnTouchOutside(false);
    sCurrentDialog = dialog;

    btnOpenFullSettings.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        dialog.dismiss();
        try
        {
          context.startActivity(typodev.keyboard.SettingsCategoryActivity.createIntent(
              context, typodev.keyboard.SettingsCategoryActivity.CAT_AI));
        }
        catch (Throwable ignored) {}
      }
    });
    root.addView(btnOpenFullSettings);

    DialogTheme.applyDialogWindowStyle(dialog, palette, density);

    dialog.setOnShowListener(new DialogInterface.OnShowListener()
    {
      @Override
      public void onShow(DialogInterface d)
      {
        Button btnSave = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnSave != null)
        {
          btnSave.setTextColor(palette.accentColor);
          btnSave.setTypeface(null, Typeface.BOLD);
          btnSave.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        }
        Button btnCancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (btnCancel != null)
        {
          btnCancel.setTextColor(palette.textSecondary);
          btnCancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        }

        if (btnSave != null)
        {
          btnSave.setOnClickListener(new View.OnClickListener()
          {
            @Override
            public void onClick(View v)
            {
              boolean isOpenAi = rbOpenAi.isChecked();
              String geminiKeyInput = OpenAiCompatibleProvider.cleanApiKey(etGeminiKey.getText().toString());
              String openAiKeyInput = OpenAiCompatibleProvider.cleanApiKey(etOpenAiKey.getText().toString());
              String baseUrlInput = etBaseUrl.getText().toString().trim();
              String openAiModelInput = etOpenAiModel.getText().toString().trim();

              // If user accidentally pasted a Groq (gsk_), Grok (xai-), or OpenAI (sk-) key into the Gemini box
              if (AiProvider.Manager.isOpenAiCompatibleKey(geminiKeyInput))
              {
                if (openAiKeyInput.isEmpty())
                {
                  openAiKeyInput = geminiKeyInput;
                }
                geminiKeyInput = "";
                isOpenAi = true;
              }
              else if (AiProvider.Manager.isGeminiKey(openAiKeyInput))
              {
                if (geminiKeyInput.isEmpty())
                {
                  geminiKeyInput = openAiKeyInput;
                }
                openAiKeyInput = "";
                isOpenAi = false;
              }
              else if (!openAiKeyInput.isEmpty() && geminiKeyInput.isEmpty())
              {
                isOpenAi = true;
              }

              String resolvedBaseUrl = OpenAiCompatibleProvider.normalizeBaseUrl(baseUrlInput, openAiKeyInput);
              String resolvedOpenAiModel = OpenAiCompatibleProvider.resolveModel(openAiModelInput, resolvedBaseUrl, openAiKeyInput);

              // Save Gemini
              GeminiAiService.setGeminiApiKeyOnly(context, geminiKeyInput);
              GeminiAiService.setModel(context, currentSelectedGeminiModel[0]);

              // Save OpenAI / Groq / Grok
              OpenAiCompatibleProvider.setApiKey(context, openAiKeyInput);
              OpenAiCompatibleProvider.setBaseUrl(context, resolvedBaseUrl);
              OpenAiCompatibleProvider.setModel(context, resolvedOpenAiModel);

              AiProvider.Manager.setActiveProviderType(
                  context,
                  isOpenAi ? AiProvider.ProviderType.OPENAI_COMPATIBLE : AiProvider.ProviderType.GEMINI);

              // Save Emojify preference
              GeminiAiService.setEmojifyEnabled(context, cbGlobalEmojify.isChecked());

              // Save Voice Auto-Punctuation preference
              typodev.keyboard.voice.VoicePunctuationHelper.setVoiceAiPunctuationEnabled(context, cbVoicePunctuation.isChecked());
              typodev.keyboard.voice.VoicePunctuationHelper.setVoiceVocabulary(context, etVocab.getText().toString());

              Toast.makeText(context, "✅ সেটিংস সংরক্ষণ হয়েছে", Toast.LENGTH_SHORT).show();
              dialog.dismiss();
              if (listener != null) listener.onSaved();
            }
          });
        }
      }
    });

    dialog.setOnDismissListener(new DialogInterface.OnDismissListener()
    {
      @Override
      public void onDismiss(DialogInterface d)
      {
        sCurrentDialog = null;
        sIsShowing = false;
        if (keyboard != null)
        {
          keyboard.onAiSettingsClosed();
        }
      }
    });

    dialog.setOnCancelListener(new DialogInterface.OnCancelListener()
    {
      @Override
      public void onCancel(DialogInterface d)
      {
        sCurrentDialog = null;
        sIsShowing = false;
        if (keyboard != null)
        {
          keyboard.onAiSettingsClosed();
        }
      }
    });

    // Configure window attributes: attach to IME and set FLAG_ALT_FOCUSABLE_IM so IME does not restart or flicker/close the dialog
    Window win = dialog.getWindow();
    if (win != null)
    {
      if (keyboard != null && keyboard.getWindow() != null && keyboard.getWindow().getWindow() != null)
      {
        WindowManager.LayoutParams lp = win.getAttributes();
        lp.token = keyboard.getWindow().getWindow().getDecorView().getWindowToken();
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
        win.setAttributes(lp);
        win.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
      }
    }

    try
    {
      dialog.show();
    }
    catch (Throwable t)
    {
      typodev.keyboard.Logs.print_exception(t);
      sCurrentDialog = null;
      sIsShowing = false;
      if (keyboard != null)
      {
        keyboard.onAiSettingsClosed();
      }
    }
  }

  private static void addPresetChip(
      final Context context,
      LinearLayout container,
      final String label,
      final String url,
      final String model,
      final EditText etUrl,
      final EditText etModel,
      final DialogTheme.Palette palette)
  {
    final float density = context.getResources().getDisplayMetrics().density;
    Button chip = new Button(context);
    chip.setText(label);
    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    chip.setTextColor(palette.textPrimary);
    chip.setPadding((int)(10 * density), 0, (int)(10 * density), 0);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, (int)(32 * density));
    lp.setMargins((int)(2 * density), (int)(4 * density), (int)(4 * density), (int)(4 * density));
    chip.setLayoutParams(lp);

    GradientDrawable bg = new GradientDrawable();
    bg.setCornerRadius(16 * density);
    bg.setColor(palette.inputBg);
    bg.setStroke((int)(1 * density), palette.inputBorder);
    chip.setBackground(bg);

    chip.setOnClickListener(new View.OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        etUrl.setText(url);
        etModel.setText(model);
        Toast.makeText(context, label + " preset applied", Toast.LENGTH_SHORT).show();
      }
    });

    container.addView(chip);
  }
}
