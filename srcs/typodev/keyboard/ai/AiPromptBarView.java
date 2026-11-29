package typodev.keyboard.ai;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputConnection;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import typodev.keyboard.ClipboardHistoryService;
import typodev.keyboard.InKeyboardEditTextConnection;
import typodev.keyboard.Keyboard2;
import typodev.keyboard.Logs;
import typodev.keyboard.R;
import typodev.keyboard.clipboard.PinnedClipboardStore;
import typodev.keyboard.translate.TranslationEngine;

/**
 * Live Keyboard-Open AI Assistant Bar that sits directly above Keyboard2View.
 *
 * Allows the user to:
 * 1. Keep the soft keyboard (Keyboard2View) completely open while generating AI output
 *    — zero floating AlertDialog popups that could drop IME window focus.
 * 2. Run 1-tap quick actions (Grammar, Translate, Summarize, Rewrite, Professional, Reply, Explain)
 *    or type any custom Bangla/English instruction live on the open keyboard.
 * 3. Preview, scroll, Insert, Copy, Pin, or Regenerate output inline right above the keys.
 */
public class AiPromptBarView extends LinearLayout
{
  public static final String QUICK_GRAMMAR = "grammar";
  public static final String QUICK_TRANSLATE = "translate";
  public static final String QUICK_SUMMARIZE = "summarize";
  public static final String QUICK_REWRITE = "rewrite";
  public static final String QUICK_PROFESSIONAL = "professional";
  public static final String QUICK_REPLY = "reply";
  public static final String QUICK_EXPLAIN = "explain";

  public interface OnPromptActionListener
  {
    void onConfirm(String promptText);
    void onCancel();
  }

  /** Pluggable execution hook for deterministic offline unit testing; null uses live engines. */
  public interface InlineAiExecutor
  {
    void execute(String sourceText, String quickAction, String customPrompt, AiProvider.Callback callback);
  }

  private static final class QuickChipSpec
  {
    final String id;
    final String label;

    QuickChipSpec(String id, String label)
    {
      this.id = id;
      this.label = label;
    }
  }

  private static final QuickChipSpec[] QUICK_CHIPS = new QuickChipSpec[] {
    new QuickChipSpec(QUICK_GRAMMAR, "Fix Grammar"),
    new QuickChipSpec(QUICK_TRANSLATE, "Translate BN↔EN"),
    new QuickChipSpec(QUICK_SUMMARIZE, "Summarize"),
    new QuickChipSpec(QUICK_REWRITE, "Rewrite"),
    new QuickChipSpec(QUICK_PROFESSIONAL, "Professional"),
    new QuickChipSpec(QUICK_REPLY, "Reply"),
    new QuickChipSpec(QUICK_EXPLAIN, "Explain")
  };

  /** ScrollView capped to a compact max height so Keyboard2View always stays comfortable underneath. */
  private static final class MaxHeightScrollView extends ScrollView
  {
    private int _maxHeightPx;

    MaxHeightScrollView(Context context, int maxHeightPx)
    {
      super(context);
      _maxHeightPx = maxHeightPx;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec)
    {
      if (_maxHeightPx > 0)
      {
        int mode = MeasureSpec.getMode(heightMeasureSpec);
        int size = MeasureSpec.getSize(heightMeasureSpec);
        if (mode == MeasureSpec.UNSPECIFIED)
        {
          heightMeasureSpec = MeasureSpec.makeMeasureSpec(_maxHeightPx, MeasureSpec.AT_MOST);
        }
        else if (size > _maxHeightPx)
        {
          heightMeasureSpec = MeasureSpec.makeMeasureSpec(_maxHeightPx, MeasureSpec.AT_MOST);
        }
      }
      super.onMeasure(widthMeasureSpec, heightMeasureSpec);
    }
  }

  private Keyboard2 _keyboard;
  private OnPromptActionListener _listener;
  private InlineAiExecutor _customExecutor;
  private final Handler _mainHandler = new Handler(Looper.getMainLooper());
  private float _density;

  // Theme state
  private int _colorKeyboard = Color.parseColor("#151A23");
  private int _colorKey = Color.parseColor("#212836");
  private int _colorLabel = Color.WHITE;
  private int _colorKeyActivated = Color.parseColor("#059669");
  private boolean _isDark = true;

  // Session & generation state
  private boolean _inlineMode = false;
  private boolean _openedFromClipboard = false;
  private boolean _openedFromAiPane = false;
  private String _sourceText = "";
  private boolean _isClipExpanded = false;
  private String _activeQuickAction = "";
  private String _lastCustomPrompt = "";
  private String _generatedResult = "";
  private boolean _isErrorOutput = false;
  private boolean _isGenerating = false;
  private long _requestRevision = 0;
  private long _inputSessionId = -1;

  // Row 1: Source Clip Context Row
  private LinearLayout _rowContext;
  private ImageView _ivClipIcon;
  private TextView _tvClipBadge;
  private TextView _tvClipSnippet;
  private TextView _btnDetachClip;
  private TextView _btnBackToClips;

  // Row 2: Quick Action Chips Row
  private HorizontalScrollView _scrollChips;
  private LinearLayout _rowChips;
  private final List<TextView> _quickChipViews = new ArrayList<>();
  private final List<String> _quickChipIds = new ArrayList<>();
  private TextView _chipAllTools;
  private ImageView _btnSettingsChip;

  // Row 3: API Key Setup Banner (inline, never a popup AlertDialog)
  private LinearLayout _rowSetupNotice;
  private TextView _tvSetupNotice;
  private TextView _btnSetupKey;

  // Row 4: Inline Loading & Result Preview Card
  private LinearLayout _cardResult;
  private LinearLayout _rowLoading;
  private ProgressBar _progressBar;
  private TextView _tvLoadingStatus;
  private TextView _btnStopGen;
  private MaxHeightScrollView _scrollResult;
  private TextView _tvResultPreview;
  private LinearLayout _rowResultActions;
  private LinearLayout _btnInsertResult;
  private LinearLayout _btnCopyResult;
  private LinearLayout _btnPinResult;
  private ImageView _btnRegenResult;

  // Row 5: Live Prompt Input Row
  private LinearLayout _rowInput;
  private ImageView _btnCancel;
  private EditText _etPrompt;
  private LinearLayout _btnConfirm;
  private TextView _tvSendLabel;

  public AiPromptBarView(Context context)
  {
    super(context);
    initView(context);
  }

  public AiPromptBarView(Context context, AttributeSet attrs)
  {
    super(context, attrs);
    initView(context);
  }

  public AiPromptBarView(Context context, AttributeSet attrs, int defStyleAttr)
  {
    super(context, attrs, defStyleAttr);
    initView(context);
  }

  public void init(Keyboard2 keyboard)
  {
    _keyboard = keyboard;
  }

  public void setInlineAiExecutor(InlineAiExecutor executor)
  {
    _customExecutor = executor;
  }

  public boolean isOpenedFromAiPane()
  {
    return _openedFromAiPane;
  }

  public boolean isOpenedFromClipboard()
  {
    return _openedFromClipboard;
  }

  public String getSourceText()
  {
    return _sourceText;
  }

  public String getGeneratedResult()
  {
    return _generatedResult;
  }

  public boolean isGenerating()
  {
    return _isGenerating;
  }

  private int dp(float dp)
  {
    return (int)(dp * _density + 0.5f);
  }

  private void initView(final Context context)
  {
    _density = context.getResources().getDisplayMetrics().density;

    setOrientation(VERTICAL);
    setPadding(dp(6), dp(4), dp(6), dp(4));

    // =========================================================================
    // 1. Source Clip Preview Row (Visible when working with a clipboard/input text)
    // =========================================================================
    _rowContext = new LinearLayout(context);
    _rowContext.setOrientation(HORIZONTAL);
    _rowContext.setGravity(Gravity.CENTER_VERTICAL);
    _rowContext.setPadding(dp(8), dp(4), dp(6), dp(4));
    LinearLayout.LayoutParams lpCtx = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpCtx.bottomMargin = dp(4);
    _rowContext.setLayoutParams(lpCtx);
    _rowContext.setVisibility(GONE);

    _ivClipIcon = new ImageView(context);
    _ivClipIcon.setImageResource(R.drawable.ic_toolbar_clipboard);
    LinearLayout.LayoutParams lpClipIcon = new LinearLayout.LayoutParams(dp(13), dp(13));
    lpClipIcon.rightMargin = dp(5);
    _rowContext.addView(_ivClipIcon, lpClipIcon);

    _tvClipBadge = new TextView(context);
    _tvClipBadge.setText("Clip:");
    _tvClipBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    _tvClipBadge.setTypeface(null, Typeface.BOLD);
    LinearLayout.LayoutParams lpBadge = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpBadge.rightMargin = dp(5);
    _rowContext.addView(_tvClipBadge, lpBadge);

    _tvClipSnippet = new TextView(context);
    _tvClipSnippet.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
    _tvClipSnippet.setSingleLine(true);
    _tvClipSnippet.setMaxLines(1);
    _tvClipSnippet.setEllipsize(TextUtils.TruncateAt.END);
    _tvClipSnippet.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        _isClipExpanded = !_isClipExpanded;
        updateContextRowUI();
      }
    });
    _rowContext.addView(_tvClipSnippet, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

    _btnDetachClip = new TextView(context);
    _btnDetachClip.setText("✕");
    _btnDetachClip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    _btnDetachClip.setGravity(Gravity.CENTER);
    _btnDetachClip.setPadding(dp(6), dp(2), dp(6), dp(2));
    _btnDetachClip.setContentDescription("Detach clip");
    _btnDetachClip.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        _sourceText = "";
        _isClipExpanded = false;
        updateContextRowUI();
        updatePromptHint();
      }
    });
    LinearLayout.LayoutParams lpDetach = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpDetach.leftMargin = dp(4);
    _rowContext.addView(_btnDetachClip, lpDetach);

    _btnBackToClips = new TextView(context);
    _btnBackToClips.setText("Clips");
    _btnBackToClips.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
    _btnBackToClips.setTypeface(null, Typeface.BOLD);
    _btnBackToClips.setGravity(Gravity.CENTER);
    _btnBackToClips.setPadding(dp(8), dp(3), dp(8), dp(3));
    _btnBackToClips.setVisibility(GONE);
    _btnBackToClips.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        if (_keyboard != null)
        {
          _keyboard.closeAiPromptBar(false, true);
        }
      }
    });
    LinearLayout.LayoutParams lpClipsBtn = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpClipsBtn.leftMargin = dp(5);
    _rowContext.addView(_btnBackToClips, lpClipsBtn);

    addView(_rowContext);

    // =========================================================================
    // 2. Quick Action Chips Strip (1-tap generation while keyboard stays open!)
    // =========================================================================
    LinearLayout chipsWrapper = new LinearLayout(context);
    chipsWrapper.setOrientation(HORIZONTAL);
    chipsWrapper.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lpChipsWrap = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(30));
    lpChipsWrap.bottomMargin = dp(4);
    chipsWrapper.setLayoutParams(lpChipsWrap);

    _scrollChips = new HorizontalScrollView(context);
    _scrollChips.setHorizontalScrollBarEnabled(false);
    _scrollChips.setOverScrollMode(OVER_SCROLL_NEVER);

    _rowChips = new LinearLayout(context);
    _rowChips.setOrientation(HORIZONTAL);
    _rowChips.setGravity(Gravity.CENTER_VERTICAL);

    _quickChipViews.clear();
    _quickChipIds.clear();
    for (int i = 0; i < QUICK_CHIPS.length; i++)
    {
      final QuickChipSpec spec = QUICK_CHIPS[i];
      TextView chip = new TextView(context);
      chip.setText(spec.label);
      chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
      chip.setTypeface(null, Typeface.BOLD);
      chip.setGravity(Gravity.CENTER);
      chip.setSingleLine(true);
      chip.setPadding(dp(10), 0, dp(10), 0);
      chip.setOnClickListener(new OnClickListener()
      {
        @Override
        public void onClick(View v)
        {
          triggerQuickAction(spec.id);
        }
      });
      LinearLayout.LayoutParams lpChip = new LinearLayout.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
      lpChip.rightMargin = dp(5);
      _rowChips.addView(chip, lpChip);
      _quickChipViews.add(chip);
      _quickChipIds.add(spec.id);
    }

    _chipAllTools = new TextView(context);
    _chipAllTools.setText("All Tools ↗");
    _chipAllTools.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    _chipAllTools.setTypeface(null, Typeface.BOLD);
    _chipAllTools.setGravity(Gravity.CENTER);
    _chipAllTools.setSingleLine(true);
    _chipAllTools.setPadding(dp(10), 0, dp(10), 0);
    _chipAllTools.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        if (_keyboard != null)
        {
          _keyboard.showAiPaneWithClipboardText(_sourceText);
        }
      }
    });
    LinearLayout.LayoutParams lpAllTools = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
    lpAllTools.rightMargin = dp(4);
    _rowChips.addView(_chipAllTools, lpAllTools);

    _scrollChips.addView(_rowChips);
    chipsWrapper.addView(_scrollChips, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f));

    _btnSettingsChip = new ImageView(context);
    _btnSettingsChip.setImageResource(R.drawable.ic_ai_settings);
    _btnSettingsChip.setPadding(dp(6), dp(6), dp(6), dp(6));
    _btnSettingsChip.setContentDescription("AI Settings");
    _btnSettingsChip.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        openSettingsSafely();
      }
    });
    LinearLayout.LayoutParams lpGear = new LinearLayout.LayoutParams(dp(28), dp(28));
    lpGear.leftMargin = dp(4);
    chipsWrapper.addView(_btnSettingsChip, lpGear);

    addView(chipsWrapper);

    // =========================================================================
    // 3. Inline API Key Setup Banner (Never uses an unguarded AlertDialog!)
    // =========================================================================
    _rowSetupNotice = new LinearLayout(context);
    _rowSetupNotice.setOrientation(HORIZONTAL);
    _rowSetupNotice.setGravity(Gravity.CENTER_VERTICAL);
    _rowSetupNotice.setPadding(dp(10), dp(4), dp(8), dp(4));
    _rowSetupNotice.setBackground(createPillBackground(
        adjustAlpha(Color.parseColor("#FF9800"), 0.18f), dp(8), Color.parseColor("#FF9800")));
    LinearLayout.LayoutParams lpNotice = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpNotice.bottomMargin = dp(4);
    _rowSetupNotice.setLayoutParams(lpNotice);
    _rowSetupNotice.setVisibility(GONE);

    ImageView ivKey = new ImageView(context);
    ivKey.setImageResource(R.drawable.ic_toolbar_key);
    ivKey.setColorFilter(Color.parseColor("#FF9800"), PorterDuff.Mode.SRC_IN);
    LinearLayout.LayoutParams lpKeyIcon = new LinearLayout.LayoutParams(dp(14), dp(14));
    lpKeyIcon.rightMargin = dp(6);
    _rowSetupNotice.addView(ivKey, lpKeyIcon);

    _tvSetupNotice = new TextView(context);
    _tvSetupNotice.setText("Configure Gemini/Groq/OpenAI key to generate");
    _tvSetupNotice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    _tvSetupNotice.setSingleLine(true);
    _tvSetupNotice.setEllipsize(TextUtils.TruncateAt.END);
    _rowSetupNotice.addView(_tvSetupNotice, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

    _btnSetupKey = new TextView(context);
    _btnSetupKey.setText("Setup Key");
    _btnSetupKey.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
    _btnSetupKey.setTypeface(null, Typeface.BOLD);
    _btnSetupKey.setTextColor(Color.WHITE);
    _btnSetupKey.setGravity(Gravity.CENTER);
    _btnSetupKey.setPadding(dp(9), dp(3), dp(9), dp(3));
    _btnSetupKey.setBackground(createPillBackground(Color.parseColor("#E65100"), dp(7), Color.TRANSPARENT));
    _btnSetupKey.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        openSettingsSafely();
      }
    });
    LinearLayout.LayoutParams lpSetupBtn = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpSetupBtn.leftMargin = dp(6);
    _rowSetupNotice.addView(_btnSetupKey, lpSetupBtn);

    addView(_rowSetupNotice);

    // =========================================================================
    // 4. Inline Loading & Result Preview Card (Compact above open keyboard)
    // =========================================================================
    _cardResult = new LinearLayout(context);
    _cardResult.setOrientation(VERTICAL);
    _cardResult.setPadding(dp(10), dp(6), dp(10), dp(6));
    LinearLayout.LayoutParams lpResultCard = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lpResultCard.bottomMargin = dp(4);
    _cardResult.setLayoutParams(lpResultCard);
    _cardResult.setVisibility(GONE);

    // 4A. Loading Row
    _rowLoading = new LinearLayout(context);
    _rowLoading.setOrientation(HORIZONTAL);
    _rowLoading.setGravity(Gravity.CENTER_VERTICAL);
    _rowLoading.setVisibility(GONE);

    _progressBar = new ProgressBar(context, null, android.R.attr.progressBarStyleSmall);
    _rowLoading.addView(_progressBar, new LinearLayout.LayoutParams(dp(16), dp(16)));

    _tvLoadingStatus = new TextView(context);
    _tvLoadingStatus.setText("Generating...");
    _tvLoadingStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    _tvLoadingStatus.setPadding(dp(8), 0, dp(8), 0);
    _rowLoading.addView(_tvLoadingStatus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

    _btnStopGen = new TextView(context);
    _btnStopGen.setText("Stop");
    _btnStopGen.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
    _btnStopGen.setTypeface(null, Typeface.BOLD);
    _btnStopGen.setGravity(Gravity.CENTER);
    _btnStopGen.setPadding(dp(8), dp(2), dp(8), dp(2));
    _btnStopGen.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        cancelPendingRequests();
      }
    });
    _rowLoading.addView(_btnStopGen, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    _cardResult.addView(_rowLoading);

    // 4B. Capped Scrollable Result Text
    _scrollResult = new MaxHeightScrollView(context, dp(76));
    _scrollResult.setVerticalScrollBarEnabled(true);
    _scrollResult.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
    _scrollResult.setVisibility(GONE);

    _tvResultPreview = new TextView(context);
    _tvResultPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
    _tvResultPreview.setLineSpacing(dp(2), 1.0f);
    _tvResultPreview.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
    _scrollResult.addView(_tvResultPreview, new ScrollView.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    _cardResult.addView(_scrollResult, new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    // 4C. Result 1-Tap Action Buttons Row (Insert, Copy, Pin, Regenerate)
    _rowResultActions = new LinearLayout(context);
    _rowResultActions.setOrientation(HORIZONTAL);
    _rowResultActions.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams lpResActs = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, dp(28));
    lpResActs.topMargin = dp(6);
    _rowResultActions.setLayoutParams(lpResActs);
    _rowResultActions.setVisibility(GONE);

    _btnInsertResult = createMiniActionPill(context, R.drawable.ic_clip_paste, "Insert", true, new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        insertGeneratedResult();
      }
    });
    LinearLayout.LayoutParams lpIns = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f);
    lpIns.rightMargin = dp(5);
    _rowResultActions.addView(_btnInsertResult, lpIns);

    _btnCopyResult = createMiniActionPill(context, R.drawable.ic_clip_copy, "Copy", false, new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        copyGeneratedResult();
      }
    });
    LinearLayout.LayoutParams lpCpy = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
    lpCpy.rightMargin = dp(5);
    _rowResultActions.addView(_btnCopyResult, lpCpy);

    _btnPinResult = createMiniActionPill(context, R.drawable.ic_clip_pin, "Pin", false, new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        pinGeneratedResult();
      }
    });
    LinearLayout.LayoutParams lpPin = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
    lpPin.rightMargin = dp(5);
    _rowResultActions.addView(_btnPinResult, lpPin);

    _btnRegenResult = new ImageView(context);
    _btnRegenResult.setImageResource(R.drawable.ic_ai_refresh);
    _btnRegenResult.setPadding(dp(6), dp(6), dp(6), dp(6));
    _btnRegenResult.setContentDescription("Regenerate");
    _btnRegenResult.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        regenerateLast();
      }
    });
    _rowResultActions.addView(_btnRegenResult, new LinearLayout.LayoutParams(dp(28), dp(28)));

    _cardResult.addView(_rowResultActions);
    addView(_cardResult);

    // =========================================================================
    // 5. Live Prompt Input Row (Connected to open Keyboard2View!)
    // =========================================================================
    _rowInput = new LinearLayout(context);
    _rowInput.setOrientation(HORIZONTAL);
    _rowInput.setGravity(Gravity.CENTER_VERTICAL);

    _btnCancel = new ImageView(context);
    _btnCancel.setImageResource(R.drawable.ic_ai_close);
    _btnCancel.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
    _btnCancel.setPadding(dp(9), dp(9), dp(9), dp(9));
    _btnCancel.setContentDescription("Close AI bar");
    _btnCancel.setBackground(createPillBackground(Color.parseColor("#374151"), dp(17), Color.TRANSPARENT));
    _btnCancel.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        handleCloseClicked();
      }
    });
    LinearLayout.LayoutParams lpCancel = new LinearLayout.LayoutParams(dp(34), dp(34));
    lpCancel.setMargins(0, 0, dp(6), 0);
    _rowInput.addView(_btnCancel, lpCancel);

    _etPrompt = new EditText(context);
    _etPrompt.setHint("প্রম্পট লিখুন (Type prompt for AI)...");
    _etPrompt.setHintTextColor(Color.parseColor("#888888"));
    _etPrompt.setTextColor(Color.WHITE);
    _etPrompt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
    _etPrompt.setBackground(createPillBackground(Color.parseColor("#2C2C2C"), dp(8), Color.parseColor("#444444")));
    _etPrompt.setPadding(dp(10), dp(5), dp(10), dp(5));
    _etPrompt.setSingleLine(true);
    _etPrompt.setHorizontallyScrolling(true);
    _etPrompt.setFocusable(true);
    _etPrompt.setFocusableInTouchMode(true);
    _etPrompt.setShowSoftInputOnFocus(false);
    _etPrompt.setCursorVisible(true);
    _etPrompt.setLongClickable(true);
    LinearLayout.LayoutParams lpEt = new LinearLayout.LayoutParams(0, dp(36), 1.0f);
    _rowInput.addView(_etPrompt, lpEt);

    _btnConfirm = new LinearLayout(context);
    _btnConfirm.setOrientation(HORIZONTAL);
    _btnConfirm.setGravity(Gravity.CENTER);
    _btnConfirm.setPadding(dp(10), 0, dp(10), 0);
    _btnConfirm.setBackground(createPillBackground(Color.parseColor("#059669"), dp(8), Color.TRANSPARENT));

    ImageView ivSend = new ImageView(context);
    ivSend.setImageResource(R.drawable.ic_ai_send);
    ivSend.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
    LinearLayout.LayoutParams lpSendIcon = new LinearLayout.LayoutParams(dp(14), dp(14));
    lpSendIcon.setMargins(0, 0, dp(5), 0);
    _btnConfirm.addView(ivSend, lpSendIcon);

    _tvSendLabel = new TextView(context);
    _tvSendLabel.setText("Generate");
    _tvSendLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    _tvSendLabel.setTypeface(null, Typeface.BOLD);
    _tvSendLabel.setTextColor(Color.WHITE);
    _btnConfirm.addView(_tvSendLabel);

    _btnConfirm.setOnClickListener(new OnClickListener()
    {
      @Override
      public void onClick(View v)
      {
        handleConfirmTriggered();
      }
    });
    LinearLayout.LayoutParams lpConfirm = new LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
    lpConfirm.setMargins(dp(6), 0, 0, 0);
    _rowInput.addView(_btnConfirm, lpConfirm);

    addView(_rowInput);
    applyTheme(_colorKeyboard, _colorKey, _colorLabel, _colorKeyActivated);
  }

  private LinearLayout createMiniActionPill(Context context, int iconRes, String label, boolean primary, OnClickListener listener)
  {
    LinearLayout btn = new LinearLayout(context);
    btn.setOrientation(HORIZONTAL);
    btn.setGravity(Gravity.CENTER);
    btn.setPadding(dp(8), 0, dp(8), 0);
    btn.setTag(primary ? "primary" : "secondary");

    ImageView iv = new ImageView(context);
    iv.setImageResource(iconRes);
    LinearLayout.LayoutParams lpIv = new LinearLayout.LayoutParams(dp(13), dp(13));
    lpIv.rightMargin = dp(4);
    btn.addView(iv, lpIv);

    TextView tv = new TextView(context);
    tv.setText(label);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    tv.setTypeface(null, Typeface.BOLD);
    tv.setSingleLine(true);
    btn.addView(tv);

    btn.setOnClickListener(listener);
    return btn;
  }

  // ===========================================================================
  // Opening, Closing & Input Routing
  // ===========================================================================

  /**
   * Opens the inline keyboard-open AI generator above Keyboard2View.
   */
  public void openInlineMode(String sourceText, boolean fromClipboard, boolean fromAiPane, String initialQuickAction)
  {
    cancelPendingRequests();
    _inlineMode = true;
    _openedFromClipboard = fromClipboard;
    _openedFromAiPane = fromAiPane;
    _sourceText = (sourceText != null) ? sourceText.trim() : "";
    _isClipExpanded = false;
    _activeQuickAction = "";
    _lastCustomPrompt = "";
    _generatedResult = "";
    _isErrorOutput = false;
    _inputSessionId = (_keyboard != null) ? _keyboard.getInputSessionId() : -1;

    if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(GONE);
    if (_cardResult != null) _cardResult.setVisibility(GONE);
    setPromptText("");
    updateContextRowUI();
    updatePromptHint();
    refreshQuickChipsTheme();

    if (initialQuickAction != null && !initialQuickAction.trim().isEmpty())
    {
      triggerQuickAction(initialQuickAction.trim());
    }
  }

  public void focusPrompt()
  {
    if (_etPrompt != null)
    {
      _etPrompt.requestFocus();
      _etPrompt.setSelection(_etPrompt.length());
    }
  }

  public void onSettingsUpdated()
  {
    if (_rowSetupNotice != null && AiProvider.Manager.hasConfiguredApiKey(getContext()))
    {
      _rowSetupNotice.setVisibility(GONE);
    }
  }

  public void cancelPendingRequests()
  {
    ++_requestRevision;
    _isGenerating = false;
    if (_rowLoading != null) _rowLoading.setVisibility(GONE);
    if (_generatedResult.isEmpty() && !_isErrorOutput && _cardResult != null)
    {
      _cardResult.setVisibility(GONE);
    }
  }

  @Override
  protected void onDetachedFromWindow()
  {
    cancelPendingRequests();
    super.onDetachedFromWindow();
  }

  private void handleCloseClicked()
  {
    cancelPendingRequests();
    if (_inlineMode && _keyboard != null)
    {
      _keyboard.closeAiPromptBar(_openedFromAiPane, false);
      return;
    }
    if (_listener != null)
    {
      _listener.onCancel();
    }
  }

  private void handleConfirmTriggered()
  {
    if (_keyboard != null)
    {
      _keyboard.commitComposingForAiBar();
    }
    String prompt = getPromptText();
    if (_inlineMode)
    {
      runPromptOrDefaultInline(prompt);
      return;
    }
    if (_listener != null)
    {
      _listener.onConfirm(prompt);
    }
  }

  // ===========================================================================
  // Inline AI & Translation Execution (Keyboard Stays Open!)
  // ===========================================================================

  public void triggerQuickAction(String quickId)
  {
    if (quickId == null || quickId.isEmpty()) return;
    if (_keyboard != null)
    {
      _keyboard.commitComposingForAiBar();
    }

    String workingSource = !_sourceText.isEmpty() ? _sourceText : getPromptText();
    if (workingSource.isEmpty())
    {
      Toast.makeText(getContext(), "প্রথমে প্রম্পট লিখুন বা ক্লিপ সিলেক্ট করুন", Toast.LENGTH_SHORT).show();
      focusPrompt();
      return;
    }

    _activeQuickAction = quickId;
    _lastCustomPrompt = "";
    refreshQuickChipsTheme();

    if (QUICK_TRANSLATE.equals(quickId) && _customExecutor == null)
    {
      executeInlineTranslate(workingSource);
      return;
    }

    if (_customExecutor == null && !AiProvider.Manager.hasConfiguredApiKey(getContext()))
    {
      if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(VISIBLE);
      return;
    }
    if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(GONE);

    startLoadingState("Generating...");
    final long revision = _requestRevision;
    final long sessionId = _inputSessionId;

    AiProvider.Callback cb = createGuardedCallback(revision, sessionId);
    if (_customExecutor != null)
    {
      _customExecutor.execute(workingSource, quickId, "", cb);
      return;
    }

    AiActionEngine.Category category;
    String optionId;
    if (QUICK_GRAMMAR.equals(quickId))
    {
      category = AiActionEngine.Category.GRAMMAR;
      optionId = "grammar_all";
    }
    else if (QUICK_SUMMARIZE.equals(quickId))
    {
      category = AiActionEngine.Category.SUMMARIZE;
      optionId = "sum_short";
    }
    else if (QUICK_PROFESSIONAL.equals(quickId))
    {
      category = AiActionEngine.Category.REWRITE;
      optionId = "prof";
    }
    else if (QUICK_REPLY.equals(quickId))
    {
      category = AiActionEngine.Category.REPLY;
      optionId = "reply_friendly";
    }
    else if (QUICK_EXPLAIN.equals(quickId))
    {
      category = AiActionEngine.Category.EXPLAIN;
      optionId = "exp_bn";
    }
    else
    {
      category = AiActionEngine.Category.REWRITE;
      optionId = "rephrase";
    }

    boolean emojify = GeminiAiService.isEmojifyEnabled(getContext());
    AiActionEngine.executeAction(
        getContext(),
        workingSource,
        category,
        optionId,
        "default",
        "",
        emojify,
        cb);
  }

  private void runPromptOrDefaultInline(String promptText)
  {
    String prompt = (promptText != null) ? promptText.trim() : "";
    if (prompt.isEmpty())
    {
      if (!_activeQuickAction.isEmpty())
      {
        triggerQuickAction(_activeQuickAction);
      }
      else if (!_sourceText.isEmpty())
      {
        triggerQuickAction(QUICK_REWRITE);
      }
      else
      {
        Toast.makeText(getContext(), "প্রম্পট লিখুন (Type a prompt first)", Toast.LENGTH_SHORT).show();
        focusPrompt();
      }
      return;
    }

    if (_customExecutor == null && !AiProvider.Manager.hasConfiguredApiKey(getContext()))
    {
      if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(VISIBLE);
      return;
    }
    if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(GONE);

    _activeQuickAction = "";
    _lastCustomPrompt = prompt;
    refreshQuickChipsTheme();

    startLoadingState("Generating...");
    final long revision = _requestRevision;
    final long sessionId = _inputSessionId;
    AiProvider.Callback cb = createGuardedCallback(revision, sessionId);

    if (_customExecutor != null)
    {
      _customExecutor.execute(_sourceText, "", prompt, cb);
      return;
    }

    boolean emojify = GeminiAiService.isEmojifyEnabled(getContext());
    AiActionEngine.executeAction(
        getContext(),
        _sourceText,
        AiActionEngine.Category.ASK_AI,
        "custom",
        "default",
        prompt,
        emojify,
        cb);
  }

  private void executeInlineTranslate(String text)
  {
    boolean hasBengali = containsBengali(text);
    String src = hasBengali ? "bn" : "en";
    String target = hasBengali ? "en" : "bn";

    if (_rowSetupNotice != null) _rowSetupNotice.setVisibility(GONE);
    startLoadingState("Translating (" + src.toUpperCase(Locale.ROOT) + " → " + target.toUpperCase(Locale.ROOT) + ")...");
    final long revision = _requestRevision;
    final long sessionId = _inputSessionId;
    final AiProvider.Callback cb = createGuardedCallback(revision, sessionId);

    TranslationEngine.translate(getContext(), text, src, target, new TranslationEngine.TranslationCallback()
    {
      @Override
      public void onSuccess(String translatedText, boolean isOffline)
      {
        cb.onSuccess(translatedText);
      }

      @Override
      public void onError(String error)
      {
        cb.onError("Translation error: " + error);
      }
    });
  }

  private void regenerateLast()
  {
    String currentTyped = getPromptText();
    if (!currentTyped.isEmpty())
    {
      runPromptOrDefaultInline(currentTyped);
    }
    else if (!_lastCustomPrompt.isEmpty())
    {
      runPromptOrDefaultInline(_lastCustomPrompt);
    }
    else if (!_activeQuickAction.isEmpty())
    {
      triggerQuickAction(_activeQuickAction);
    }
    else if (!_sourceText.isEmpty())
    {
      triggerQuickAction(QUICK_REWRITE);
    }
  }

  private void startLoadingState(String statusText)
  {
    ++_requestRevision;
    _inputSessionId = (_keyboard != null) ? _keyboard.getInputSessionId() : -1;
    _isGenerating = true;
    _generatedResult = "";
    _isErrorOutput = false;

    if (_cardResult != null) _cardResult.setVisibility(VISIBLE);
    if (_rowLoading != null) _rowLoading.setVisibility(VISIBLE);
    if (_tvLoadingStatus != null) _tvLoadingStatus.setText(statusText);
    if (_scrollResult != null) _scrollResult.setVisibility(GONE);
    if (_rowResultActions != null) _rowResultActions.setVisibility(GONE);
  }

  private AiProvider.Callback createGuardedCallback(final long revision, final long sessionId)
  {
    return new AiProvider.Callback()
    {
      @Override
      public void onSuccess(final String resultText)
      {
        runOnMainThread(new Runnable()
        {
          @Override
          public void run()
          {
            if (!isCurrentRequest(revision, sessionId)) return;
            _isGenerating = false;
            _isErrorOutput = false;
            _generatedResult = (resultText != null) ? resultText.trim() : "";
            if (_rowLoading != null) _rowLoading.setVisibility(GONE);
            if (_cardResult != null) _cardResult.setVisibility(VISIBLE);
            if (_scrollResult != null)
            {
              _scrollResult.setVisibility(VISIBLE);
              _scrollResult.scrollTo(0, 0);
            }
            if (_tvResultPreview != null)
            {
              _tvResultPreview.setTextColor(_colorLabel);
              _tvResultPreview.setText(_generatedResult);
            }
            if (_rowResultActions != null)
            {
              _rowResultActions.setVisibility(_generatedResult.isEmpty() ? GONE : VISIBLE);
            }
          }
        });
      }

      @Override
      public void onError(final String errorMessage)
      {
        runOnMainThread(new Runnable()
        {
          @Override
          public void run()
          {
            if (!isCurrentRequest(revision, sessionId)) return;
            _isGenerating = false;
            _isErrorOutput = true;
            _generatedResult = "";
            if (_rowLoading != null) _rowLoading.setVisibility(GONE);
            if (_cardResult != null) _cardResult.setVisibility(VISIBLE);
            if (_scrollResult != null) _scrollResult.setVisibility(VISIBLE);
            if (_tvResultPreview != null)
            {
              _tvResultPreview.setTextColor(Color.parseColor("#F87171"));
              _tvResultPreview.setText(errorMessage != null ? errorMessage : "Generation failed.");
            }
            if (_rowResultActions != null) _rowResultActions.setVisibility(GONE);
          }
        });
      }
    };
  }

  private void runOnMainThread(Runnable r)
  {
    if (Looper.myLooper() == Looper.getMainLooper())
    {
      r.run();
    }
    else
    {
      _mainHandler.post(r);
    }
  }

  private boolean isCurrentRequest(long revision, long sessionId)
  {
    if (revision != _requestRevision) return false;
    if (_keyboard != null && sessionId != _keyboard.getInputSessionId()) return false;
    return getVisibility() == View.VISIBLE;
  }

  // ===========================================================================
  // Output Actions: Insert (keeps keyboard open!), Copy, Pin, Settings
  // ===========================================================================

  public void insertGeneratedResult()
  {
    if (_generatedResult == null || _generatedResult.isEmpty()) return;
    final String output = _generatedResult;

    if (_keyboard == null || _inputSessionId != _keyboard.getInputSessionId())
    {
      copyToSystemClipboard(output);
      Toast.makeText(getContext(), "Copied to clipboard", Toast.LENGTH_SHORT).show();
      return;
    }

    InputConnection targetIc = _keyboard.getTargetAppInputConnection();
    boolean committed = false;
    if (targetIc != null)
    {
      try
      {
        targetIc.beginBatchEdit();
        try
        {
          targetIc.finishComposingText();
          committed = targetIc.commitText(output, 1);
        }
        finally
        {
          targetIc.endBatchEdit();
        }
      }
      catch (Throwable t)
      {
        Logs.print_exception(t);
      }
    }

    // Close the AI bar and keep Keyboard2View open for immediate continued typing!
    _keyboard.closeAiPromptBar(false, false);

    if (!committed)
    {
      copyToSystemClipboard(output);
      ClipboardHistoryService.paste(output);
    }
  }

  public void copyGeneratedResult()
  {
    if (_generatedResult == null || _generatedResult.isEmpty()) return;
    copyToSystemClipboard(_generatedResult);
    Toast.makeText(getContext(), "Copied to clipboard", Toast.LENGTH_SHORT).show();
  }

  public void pinGeneratedResult()
  {
    if (_generatedResult == null || _generatedResult.isEmpty()) return;
    PinnedClipboardStore.instance(getContext()).pinClip(_generatedResult);
    Toast.makeText(getContext(), "Pinned to clipboard", Toast.LENGTH_SHORT).show();
  }

  private void copyToSystemClipboard(String text)
  {
    try
    {
      Context ctx = getContext();
      ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
      if (cm != null)
      {
        cm.setPrimaryClip(ClipData.newPlainText("AI Result", text));
      }
      ClipboardHistoryService.setRecentCopiedClip(text);
      ClipboardHistoryService hs = ClipboardHistoryService.get_service(ctx);
      if (hs != null) hs.add_clip(text);
    }
    catch (Throwable ignored) {}
  }

  private void openSettingsSafely()
  {
    if (_keyboard == null) return;
    AiSettingsDialog.show(getContext(), _keyboard, new AiSettingsDialog.OnSettingsSavedListener()
    {
      @Override
      public void onSaved()
      {
        onSettingsUpdated();
      }
    });
  }

  // ===========================================================================
  // Prompt Text & InputConnection API
  // ===========================================================================

  public void setOnPromptActionListener(OnPromptActionListener listener)
  {
    _listener = listener;
  }

  public void setPromptText(String text)
  {
    if (_etPrompt != null)
    {
      _etPrompt.setText(text != null ? text : "");
      if (text != null && text.length() > 0)
      {
        _etPrompt.setSelection(text.length());
      }
    }
  }

  public String getPromptText()
  {
    return (_etPrompt != null && _etPrompt.getText() != null)
        ? _etPrompt.getText().toString().trim() : "";
  }

  /**
   * Creates an InputConnection that redirects all typed characters, Avro composing spans,
   * backspaces, and IME actions directly into the live prompt box while Keyboard2View stays open.
   */
  public InputConnection createInputConnection()
  {
    return new InKeyboardEditTextConnection(_etPrompt, new Runnable()
    {
      @Override
      public void run()
      {
        handleConfirmTriggered();
      }
    });
  }

  public InputConnection getPromptInputConnection()
  {
    return createInputConnection();
  }

  // ===========================================================================
  // Theme & UI Helpers
  // ===========================================================================

  private void updateContextRowUI()
  {
    if (_rowContext == null) return;
    if (_sourceText == null || _sourceText.isEmpty())
    {
      _rowContext.setVisibility(GONE);
      return;
    }
    _rowContext.setVisibility(VISIBLE);
    _btnBackToClips.setVisibility(_openedFromClipboard ? VISIBLE : GONE);

    String display = _isClipExpanded ? _sourceText : _sourceText.replace('\n', ' ');
    _tvClipSnippet.setSingleLine(!_isClipExpanded);
    _tvClipSnippet.setMaxLines(_isClipExpanded ? 3 : 1);
    _tvClipSnippet.setText(display);
  }

  private void updatePromptHint()
  {
    if (_etPrompt == null) return;
    if (_sourceText != null && !_sourceText.isEmpty())
    {
      _etPrompt.setHint("কী করতে চান লিখুন বা উপরের অপশন চাপুন...");
    }
    else
    {
      _etPrompt.setHint("প্রম্পট লিখুন (Type prompt for AI)...");
    }
  }

  public void applyTheme(int colorKeyboard, int colorKey, int colorLabel, int colorKeyActivated)
  {
    if (colorKeyboard != 0) _colorKeyboard = colorKeyboard;
    if (colorKey != 0) _colorKey = colorKey;
    if (colorLabel != 0) _colorLabel = colorLabel;
    if (colorKeyActivated != 0) _colorKeyActivated = colorKeyActivated;

    double darkness = 1.0 - (0.299 * Color.red(_colorKeyboard)
        + 0.587 * Color.green(_colorKeyboard)
        + 0.114 * Color.blue(_colorKeyboard)) / 255.0;
    _isDark = darkness >= 0.5;

    setBackgroundColor(_colorKeyboard);
    int accent = getVibrantAccent();
    int strokeSubtle = adjustAlpha(_colorLabel, 0.22f);

    if (_rowContext != null)
    {
      _rowContext.setBackground(createPillBackground(_colorKey, dp(8), strokeSubtle));
      _ivClipIcon.setColorFilter(accent, PorterDuff.Mode.SRC_IN);
      _tvClipBadge.setTextColor(accent);
      _tvClipSnippet.setTextColor(_colorLabel);
      _btnDetachClip.setTextColor(adjustAlpha(_colorLabel, 0.75f));
      _btnBackToClips.setTextColor(_colorLabel);
      _btnBackToClips.setBackground(createPillBackground(adjustAlpha(accent, 0.22f), dp(6), adjustAlpha(accent, 0.55f)));
    }

    if (_tvSetupNotice != null)
    {
      _tvSetupNotice.setTextColor(_colorLabel);
    }

    if (_btnSettingsChip != null)
    {
      _btnSettingsChip.setColorFilter(_colorLabel, PorterDuff.Mode.SRC_IN);
      _btnSettingsChip.setBackground(createPillBackground(_colorKey, dp(14), strokeSubtle));
    }

    if (_cardResult != null)
    {
      _cardResult.setBackground(createPillBackground(_colorKey, dp(10), strokeSubtle));
      _tvLoadingStatus.setTextColor(adjustAlpha(_colorLabel, 0.85f));
      _btnStopGen.setTextColor(_colorLabel);
      _btnStopGen.setBackground(createPillBackground(adjustAlpha(_colorLabel, 0.14f), dp(6), strokeSubtle));
      if (!_isErrorOutput && _tvResultPreview != null)
      {
        _tvResultPreview.setTextColor(_colorLabel);
      }
      styleMiniActionPill(_btnInsertResult, accent, Color.WHITE, Color.TRANSPARENT);
      styleMiniActionPill(_btnCopyResult, adjustAlpha(_colorLabel, 0.10f), _colorLabel, strokeSubtle);
      styleMiniActionPill(_btnPinResult, adjustAlpha(_colorLabel, 0.10f), _colorLabel, strokeSubtle);
      if (_btnRegenResult != null)
      {
        _btnRegenResult.setColorFilter(_colorLabel, PorterDuff.Mode.SRC_IN);
        _btnRegenResult.setBackground(createPillBackground(adjustAlpha(_colorLabel, 0.10f), dp(14), strokeSubtle));
      }
    }

    if (_btnCancel != null)
    {
      _btnCancel.setColorFilter(_colorLabel, PorterDuff.Mode.SRC_IN);
      _btnCancel.setBackground(createPillBackground(_colorKey, dp(17), strokeSubtle));
    }
    if (_etPrompt != null)
    {
      _etPrompt.setTextColor(_colorLabel);
      _etPrompt.setHintTextColor(adjustAlpha(_colorLabel, 0.48f));
      _etPrompt.setBackground(createPillBackground(_colorKey, dp(8), adjustAlpha(_colorLabel, 0.25f)));
    }
    if (_btnConfirm != null)
    {
      int confirmBg = _isDark ? Color.parseColor("#059669") : Color.parseColor("#047857");
      _btnConfirm.setBackground(createPillBackground(confirmBg, dp(8), Color.TRANSPARENT));
    }

    refreshQuickChipsTheme();
  }

  private void styleMiniActionPill(LinearLayout btn, int bg, int fg, int stroke)
  {
    if (btn == null) return;
    btn.setBackground(createPillBackground(bg, dp(7), stroke));
    for (int i = 0; i < btn.getChildCount(); i++)
    {
      View child = btn.getChildAt(i);
      if (child instanceof ImageView)
      {
        ((ImageView) child).setColorFilter(fg, PorterDuff.Mode.SRC_IN);
      }
      else if (child instanceof TextView)
      {
        ((TextView) child).setTextColor(fg);
      }
    }
  }

  private void refreshQuickChipsTheme()
  {
    int accent = getVibrantAccent();
    int strokeSubtle = adjustAlpha(_colorLabel, 0.22f);
    for (int i = 0; i < _quickChipViews.size(); i++)
    {
      TextView chip = _quickChipViews.get(i);
      String id = _quickChipIds.get(i);
      boolean active = id.equals(_activeQuickAction);
      if (active)
      {
        chip.setTextColor(Color.WHITE);
        chip.setBackground(createPillBackground(accent, dp(13), Color.TRANSPARENT));
      }
      else
      {
        chip.setTextColor(_colorLabel);
        chip.setBackground(createPillBackground(_colorKey, dp(13), strokeSubtle));
      }
    }
    if (_chipAllTools != null)
    {
      _chipAllTools.setTextColor(accent);
      _chipAllTools.setBackground(createPillBackground(
          adjustAlpha(accent, 0.16f), dp(13), adjustAlpha(accent, 0.55f)));
    }
  }

  private int getVibrantAccent()
  {
    double kbLum = (0.299 * Color.red(_colorKeyboard)
        + 0.587 * Color.green(_colorKeyboard)
        + 0.114 * Color.blue(_colorKeyboard)) / 255.0;
    double actLum = (0.299 * Color.red(_colorKeyActivated)
        + 0.587 * Color.green(_colorKeyActivated)
        + 0.114 * Color.blue(_colorKeyActivated)) / 255.0;
    if (Color.alpha(_colorKeyActivated) == 255 && Math.abs(actLum - kbLum) >= 0.22)
    {
      return _colorKeyActivated;
    }
    return _isDark ? Color.parseColor("#38BDF8") : Color.parseColor("#1D4ED8");
  }

  private static boolean containsBengali(String s)
  {
    if (s == null) return false;
    for (int i = 0; i < s.length(); i++)
    {
      char c = s.charAt(i);
      if (c >= '\u0980' && c <= '\u09FF') return true;
    }
    return false;
  }

  private GradientDrawable createPillBackground(int bgColor, int cornerRadius, int strokeColor)
  {
    GradientDrawable gd = new GradientDrawable();
    gd.setColor(bgColor);
    gd.setCornerRadius(cornerRadius);
    if (strokeColor != Color.TRANSPARENT)
    {
      gd.setStroke(dp(1), strokeColor);
    }
    return gd;
  }

  private int adjustAlpha(int color, float factor)
  {
    int alpha = Math.round(255 * factor);
    return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
  }
}
