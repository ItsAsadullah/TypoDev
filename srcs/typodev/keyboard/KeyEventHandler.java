package typodev.keyboard;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import java.util.Iterator;
import typodev.keyboard.suggestions.Suggestions;

public final class KeyEventHandler
  implements Config.IKeyEventHandler,
             ClipboardHistoryService.ClipboardPasteCallback,
             CurrentlyTypedWord.Callback
{
  IReceiver _recv;
  Autocapitalisation _autocap;
  Suggestions _suggestions;
  CurrentlyTypedWord _typedword;
  Config _config;
  private final StringBuilder _avroComposingLatin = new StringBuilder();
  private String _avroCurrentBangla = "";
  private boolean _pendingAvroComposingEcho = false;
  private int _expectedAvroCursorDelta = 0;
  private long _lastAvroComposingUpdateMs = 0L;
  /** State of the system modifiers. It is updated whether a modifier is down
      or up and a corresponding key event is sent. */
  Pointers.Modifiers _mods;
  /** Consistent with [_mods]. This is a mutable state rather than computed
      from [_mods] to ensure that the meta state is correct while up and down
      events are sent for the modifier keys. */
  int _meta_state = 0;
  /** Whether to force sending arrow keys to move the cursor when
      [setSelection] could be used instead. */
  boolean _move_cursor_force_fallback = false;
  /** Whether the space bar automatically enters the best suggestion. */
  boolean _space_bar_auto_complete = false;
  /** Remember the action that was handled. This is used by autocorrect. */
  LastAction _last_action = null;
  LastAction _next_last_action = null;
  private long _macroGeneration = 0;

  public KeyEventHandler(IReceiver recv, Suggestions sg)
  {
    _recv = recv;
    Handler handler = recv.getHandler();
    _autocap = new Autocapitalisation(handler,
        this.new Autocapitalisation_callback());
    _mods = Pointers.Modifiers.EMPTY;
    _suggestions = sg;
    _typedword = new CurrentlyTypedWord(handler, this);
  }

  /** Editing just started. */
  public void started(Config conf)
  {
    _macroGeneration++;
    _config = conf;
    _avroComposingLatin.setLength(0);
    _avroCurrentBangla = "";
    _pendingAvroComposingEcho = false;
    _expectedAvroCursorDelta = 0;
    InputConnection ic = _recv.getCurrentInputConnection();
    _autocap.started(conf, ic);
    _typedword.started(conf, ic);
    _suggestions.started();
    _move_cursor_force_fallback =
      conf.editor_config.should_move_cursor_force_fallback;
    _space_bar_auto_complete = conf.space_bar_auto_complete;
    _last_action = null;
    clearLastReplacement();
  }

  public void finished()
  {
    if (isAvroComposingActive())
    {
      try
      {
        InputConnection conn = _recv.getCurrentInputConnection();
        if (conn != null) conn.finishComposingText();
      }
      catch (Throwable ignored) {}
      _avroComposingLatin.setLength(0);
      _avroCurrentBangla = "";
      _pendingAvroComposingEcho = false;
      _expectedAvroCursorDelta = 0;
    }
    _macroGeneration++;
    _autocap.finished();
    _typedword.finished();
    _suggestions.finished();
    _last_action = null;
    clearLastReplacement();
  }

  public void refresh_config(Config conf)
  {
    _config = conf;
    _space_bar_auto_complete = conf.space_bar_auto_complete;
  }

  public boolean isAvroActive()
  {
    if (_config != null && _config.editor_config != null
        && (_config.editor_config.is_password || _config.editor_config.should_move_cursor_force_fallback))
    {
      return false;
    }
    boolean avroEnabled = (_config != null && _config.is_avro_mode)
        || (_suggestions != null && _suggestions.isAvroMode());
    if (!avroEnabled) return false;
    if (isAvroComposingActive()) return true;
    return !_recv.isSlashCommandTokenActive();
  }

  private boolean canLearnFromEditor() {
    return _config != null && _config.editor_config != null
        && !_config.editor_config.is_password && _config.editor_config.allow_personalized_learning;
  }

  public boolean isAvroComposingActive()
  {
    return _avroComposingLatin.length() > 0;
  }

  public String getAvroComposingLatin()
  {
    return _avroComposingLatin.toString();
  }

  public void commitAvroComposing()
  {
    if (isAvroComposingActive())
    {
      InputConnection conn = _recv.getCurrentInputConnection();
      String textToCommit = (_avroCurrentBangla != null && !_avroCurrentBangla.isEmpty())
          ? _avroCurrentBangla
          : _avroComposingLatin.toString();
      if (conn != null)
      {
        conn.commitText(textToCommit, 1);
        conn.finishComposingText();
      }
      _avroComposingLatin.setLength(0);
      _avroCurrentBangla = "";
      _pendingAvroComposingEcho = false;
      _expectedAvroCursorDelta = 0;
      _typedword.reset_after_composing(textToCommit.trim());
    }
  }

  /** Selection has been updated. */
  public void selection_updated(int oldSelStart, int newSelStart, int newSelEnd, int candidatesStart, int candidatesEnd)
  {
    if (isAvroComposingActive())
    {
      if (newSelStart != newSelEnd)
      {
        InputConnection conn = _recv.getCurrentInputConnection();
        if (conn != null)
        {
          try { conn.finishComposingText(); } catch (Throwable ignored) {}
        }
        _avroComposingLatin.setLength(0);
        _avroCurrentBangla = "";
        _pendingAvroComposingEcho = false;
        _expectedAvroCursorDelta = 0;
      }
      else if (candidatesStart >= 0 && candidatesEnd >= 0)
      {
        if (newSelStart != candidatesEnd)
        {
          InputConnection conn = _recv.getCurrentInputConnection();
          if (conn != null)
          {
            try { conn.finishComposingText(); } catch (Throwable ignored) {}
          }
          _avroComposingLatin.setLength(0);
          _avroCurrentBangla = "";
          _pendingAvroComposingEcho = false;
          _expectedAvroCursorDelta = 0;
        }
        else
        {
          _pendingAvroComposingEcho = false;
        }
      }
      else if (oldSelStart != newSelStart)
      {
        int banglaLen = (_avroCurrentBangla != null) ? _avroCurrentBangla.length() : 0;
        int actualDelta = newSelStart - oldSelStart;
        boolean isOwnComposingEcho = _pendingAvroComposingEcho
            && newSelStart >= banglaLen
            && (actualDelta == _expectedAvroCursorDelta
                || (System.currentTimeMillis() - _lastAvroComposingUpdateMs < 400L
                    && Math.abs(actualDelta - _expectedAvroCursorDelta) <= 2));
        _pendingAvroComposingEcho = false;
        if (!isOwnComposingEcho)
        {
          InputConnection conn = _recv.getCurrentInputConnection();
          if (conn != null)
          {
            try { conn.finishComposingText(); } catch (Throwable ignored) {}
          }
          _avroComposingLatin.setLength(0);
          _avroCurrentBangla = "";
          _expectedAvroCursorDelta = 0;
        }
      }
    }
    if (newSelStart != newSelEnd || (oldSelStart >= 0 && Math.abs(newSelStart - oldSelStart) > last_replacement_word_len + 1))
    {
      _last_action = LastAction.OTHER;
      last_replaced_word = null;
      last_replacement_word = null;
      last_replacement_word_len = 0;
    }
    _autocap.selection_updated(oldSelStart, newSelStart);
    if (!isAvroComposingActive())
    {
      _typedword.selection_updated(oldSelStart, newSelStart, newSelEnd);
    }
  }

  public void selection_updated(int oldSelStart, int newSelStart, int newSelEnd)
  {
    selection_updated(oldSelStart, newSelStart, newSelEnd, -1, -1);
  }

  /**
   * Returns true for keys that can be pressed WHILE voice typing is active without stopping the
   * microphone: punctuation (। , . ? ! ; : - etc.), Enter, Space, Backspace, cursor/modifier/layer keys.
   */
  private static boolean shouldKeepVoiceListening(KeyValue key)
  {
    if (key == null) return true;
    switch (key.getKind())
    {
      case Modifier:
      case Slider:
        return true;
      case Event:
        switch (key.getEvent())
        {
          case SWITCH_VOICE_TYPING:
          case SWITCH_NUMERIC:
          case SWITCH_TEXT:
          case SWITCH_GREEKMATH:
          case CAPS_LOCK:
            return true;
          default:
            return false;
        }
      case Editing:
        switch (key.getEditing())
        {
          case SPACE_BAR:
          case BACKSPACE:
          case DELETE_WORD:
          case FORWARD_DELETE_WORD:
            return true;
          default:
            return false;
        }
      case Keyevent:
        switch (key.getKeyevent())
        {
          case KeyEvent.KEYCODE_ENTER:
          case KeyEvent.KEYCODE_NUMPAD_ENTER:
          case KeyEvent.KEYCODE_DEL:
          case KeyEvent.KEYCODE_FORWARD_DEL:
          case KeyEvent.KEYCODE_SPACE:
          case KeyEvent.KEYCODE_DPAD_LEFT:
          case KeyEvent.KEYCODE_DPAD_RIGHT:
          case KeyEvent.KEYCODE_DPAD_UP:
          case KeyEvent.KEYCODE_DPAD_DOWN:
            return true;
          default:
            return false;
        }
      case Char:
        return isVoicePunctuationOrWhitespace(String.valueOf(key.getChar()));
      case String:
        return isVoicePunctuationOrWhitespace(key.getString());
      default:
        return false;
    }
  }

  private static boolean isVoicePunctuationOrWhitespace(String s)
  {
    if (s == null || s.isEmpty()) return false;
    for (int i = 0; i < s.length(); i++)
    {
      char c = s.charAt(i);
      if (Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK
          || Character.getType(c) == Character.COMBINING_SPACING_MARK)
      {
        return false;
      }
    }
    return true;
  }

  /** Finalize the live voice segment cleanly right before sending manual punctuation/Enter/Space/Backspace. */
  private static void notifyVoiceBeforeManualKey(KeyValue key)
  {
    if (key == null || !typodev.keyboard.voice.OfflineVoiceTypingService.isListening()) return;
    switch (key.getKind())
    {
      case Char:
        typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, false);
        break;
      case String:
        typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, false);
        break;
      case Editing:
        switch (key.getEditing())
        {
          case SPACE_BAR:
            typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, false);
            break;
          case BACKSPACE:
          case DELETE_WORD:
          case FORWARD_DELETE_WORD:
            typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, true);
            break;
          default:
            break;
        }
        break;
      case Keyevent:
        switch (key.getKeyevent())
        {
          case KeyEvent.KEYCODE_ENTER:
          case KeyEvent.KEYCODE_NUMPAD_ENTER:
          case KeyEvent.KEYCODE_SPACE:
            typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, false);
            break;
          case KeyEvent.KEYCODE_DEL:
          case KeyEvent.KEYCODE_FORWARD_DEL:
          case KeyEvent.KEYCODE_DPAD_LEFT:
          case KeyEvent.KEYCODE_DPAD_RIGHT:
          case KeyEvent.KEYCODE_DPAD_UP:
          case KeyEvent.KEYCODE_DPAD_DOWN:
            typodev.keyboard.voice.OfflineVoiceTypingService.onManualKeyDuringVoice(true, true);
            break;
          default:
            break;
        }
        break;
      default:
        break;
    }
  }

  /** A key is being pressed. There will not necessarily be a corresponding
      [key_up] event. */
  @Override
  public void key_down(KeyValue key, boolean isSwipe)
  {
    if (key == null)
      return;
    if (!shouldKeepVoiceListening(key))
    {
      if (typodev.keyboard.voice.OfflineVoiceTypingService.isListening())
      {
        typodev.keyboard.voice.OfflineVoiceTypingService.stopListening();
      }
    }
    // Stop auto capitalisation when pressing some keys
    switch (key.getKind())
    {
      case Modifier:
        switch (key.getModifier())
        {
          case CTRL:
          case ALT:
          case META:
            _autocap.stop();
            break;
        }
        break;
      case Compose_pending:
        _autocap.stop();
        break;
      case Slider:
        // Don't wait for the next key_up and move the cursor right away. This
        // is called after the trigger distance have been travelled.
        handle_slider(key.getSlider(), key.getSliderRepeat(), true);
        break;
      default: break;
    }
  }

  /** A key has been released. */
  @Override
  public void key_up(KeyValue key, Pointers.Modifiers mods)
  {
    if (key == null)
      return;
    if (typodev.keyboard.voice.OfflineVoiceTypingService.isListening())
    {
      notifyVoiceBeforeManualKey(key);
    }
    _next_last_action = LastAction.OTHER;
    Pointers.Modifiers old_mods = _mods;
    update_meta_state(mods);
    switch (key.getKind())
    {
      case Char: send_text(String.valueOf(key.getChar())); break;
      case String: send_text(key.getString()); break;
      case Event: _recv.handle_event_key(key.getEvent()); break;
      case Keyevent: send_key_down_up(key.getKeyevent()); break;
      case Modifier: break;
      case Editing: handle_editing_key(key.getEditing()); break;
      case Compose_pending: _recv.set_compose_pending(true); break;
      case Slider: handle_slider(key.getSlider(), key.getSliderRepeat(), false); break;
      case Macro: evaluate_macro(key.getMacro()); break;
      case Stateful: handle_stateful(key.getStateful()); break;
    }
    update_meta_state(old_mods);
    _last_action = _next_last_action;
  }

  @Override
  public void mods_changed(Pointers.Modifiers mods)
  {
    update_meta_state(mods);
  }

  public boolean is_selection_not_empty()
  {
    return _typedword != null && _typedword.is_selection_not_empty();
  }

  @Override
  public void suggestion_entered(String text)
  {
    // Explicit user taps on the suggestion bar must NOT be reverted as a whole
    // word when the user presses Backspace to edit/correct the chosen word.
    enter_suggestion(text, false);
  }

  private void clearLastReplacement()
  {
    last_replaced_word = null;
    last_replacement_word = null;
    last_replacement_word_len = 0;
  }

  private void enter_suggestion(String text, boolean allowUndoOnBackspace)
  {
    if (text == null) return;
    boolean isMagic = text.startsWith("🪄 ");
    String effectiveText = isMagic ? text.substring(3).trim() : text;
    InputConnection conn = _recv.getCurrentInputConnection();

    if (effectiveText.startsWith("🧮 AI সমাধান") || effectiveText.startsWith("✨ স্টেপ বাই স্টেপ") || effectiveText.contains("AI সমাধান"))
    {
      String mathProblem = (_suggestions != null) ? _suggestions.getActiveMathProblem() : null;
      if (mathProblem == null && conn != null)
      {
        try
        {
          CharSequence beforeSeq = conn.getTextBeforeCursor(120, 0);
          if (beforeSeq != null)
          {
            mathProblem = AlgebraFormulaEngine.extractMathProblem(beforeSeq.toString());
          }
        }
        catch (Throwable ignored) {}
      }
      _recv.showMathSolver(mathProblem != null ? mathProblem : "");
      return;
    }

    if (isAvroComposingActive())
    {
      if (conn != null)
      {
        conn.commitText(text + " ", 1);
        conn.finishComposingText();
      }
      String composedLatin = _avroComposingLatin.toString().trim();
      _avroComposingLatin.setLength(0);
      _avroCurrentBangla = "";
      _pendingAvroComposingEcho = false;
      _expectedAvroCursorDelta = 0;
      _typedword.reset_after_composing(text.trim());
      clearLastReplacement();
      _next_last_action = LastAction.OTHER;
      _last_action = LastAction.OTHER;
      _recv.onOrdinaryTextTyped(text + " ");

      String clean = text.trim();
      if (canLearnFromEditor() && _suggestions != null && _suggestions.getContext() != null)
      {
        typodev.keyboard.suggestions.UserVocabularyStore.instance(_suggestions.getContext()).learnWord(clean);

        // Learn Banglish-to-Bangla mapping ONLY when user explicitly accepts/selects a suggestion
        if (!composedLatin.isEmpty() && composedLatin.length() >= 2
            && typodev.keyboard.suggestions.BanglishEngine.isLatinOnly(composedLatin)
            && typodev.keyboard.suggestions.BanglishEngine.isBengaliScript(clean))
        {
          typodev.keyboard.suggestions.BanglishUserDictionary.instance(_suggestions.getContext())
              .learnMapping(composedLatin, clean);
        }
      }
      CharSequence textBefore = null;
      if (conn != null)
      {
        try { textBefore = conn.getTextBeforeCursor(120, 0); } catch (Throwable ignored) {}
      }
      String contextString = (textBefore != null) ? textBefore.toString() : "";
      if (!contextString.endsWith(clean + " ") && !contextString.endsWith(clean))
      {
        if (!contextString.isEmpty() && !contextString.endsWith(" "))
        {
          contextString += " ";
        }
        contextString += clean + " ";
      }
      if (_suggestions != null)
      {
        _suggestions.set_last_word(clean);
        if (canLearnFromEditor() && _suggestions.getContext() != null)
        {
          typodev.keyboard.suggestions.NextWordPredictor predictor =
              typodev.keyboard.suggestions.NextWordPredictor.instance(_suggestions.getContext());
          String priorWord = _suggestions.get_second_last_word();
          if (priorWord != null && !priorWord.isEmpty() && !priorWord.equalsIgnoreCase(clean))
          {
            predictor.learn(priorWord, clean);
          }
          predictor.learnSentence(contextString);
        }
        _suggestions.predict_sentence_completion(contextString);
      }
      return;
    }

    String old = _typedword.get();
    int cur_rel = _typedword.cursor_relative();

    boolean isCalc = (_suggestions != null && _suggestions.isCalculatorSuggestion(effectiveText));
    String calcMatched = isCalc ? _suggestions.getCalculatorMatchedText() : null;
    boolean isAlg = (_suggestions != null && _suggestions.isAlgebraSuggestion(effectiveText));
    String algMatched = isAlg ? _suggestions.getAlgebraMatchedText() : null;
    boolean maybeMath = isCalc || isAlg || looksLikeMathCandidate(effectiveText);
    String cachedBeforeStr = null;
    if (maybeMath && conn != null)
    {
      try
      {
        CharSequence beforeSeq = conn.getTextBeforeCursor(120, 0);
        if (beforeSeq != null)
        {
          cachedBeforeStr = beforeSeq.toString();
          NumericCalculator.InlineResult inlineRes = NumericCalculator.evaluateInline(cachedBeforeStr);
          if (inlineRes != null && (effectiveText.equals(inlineRes.result)
              || effectiveText.equals(inlineRes.equation)
              || effectiveText.equals(NumericCalculator.toBengaliDigits(inlineRes.result))
              || effectiveText.equals(NumericCalculator.toBengaliDigits(inlineRes.equation))))
          {
            isCalc = true;
            calcMatched = inlineRes.matchedText;
          }
        }
      }
      catch (Throwable ignored) {}
    }

    if (isCalc && calcMatched != null)
    {
      int calcRemoveBefore = Math.max(0, calcMatched.length());
      replace_surrounding_text(calcRemoveBefore, 0, effectiveText, false);
      last_replaced_word = (calcRemoveBefore > 0) ? calcMatched : "";
      last_replacement_word = effectiveText;
      last_replacement_word_len = effectiveText.length();
      _next_last_action = LastAction.SUGGESTION_ENTERED;
      _last_action = LastAction.SUGGESTION_ENTERED;
      _recv.invalidateSlashCommandCache();
      if (_suggestions != null)
      {
        _suggestions.clear();
        _recv.set_suggestions(_suggestions);
      }
      return;
    }

    if (maybeMath && cachedBeforeStr != null)
    {
      try
      {
        AlgebraFormulaEngine.AlgebraResult inlineAlg = AlgebraFormulaEngine.evaluateInline(cachedBeforeStr);
        if (inlineAlg != null && (effectiveText.equals(inlineAlg.expansion) || effectiveText.equals(inlineAlg.equation)))
        {
          isAlg = true;
          algMatched = inlineAlg.matchedText;
        }
      }
      catch (Throwable ignored) {}
    }

    if (isAlg && algMatched != null)
    {
      int algRemoveBefore = Math.max(0, algMatched.length());
      replace_surrounding_text(algRemoveBefore, 0, effectiveText, false);
      last_replaced_word = (algRemoveBefore > 0) ? algMatched : "";
      last_replacement_word = effectiveText;
      last_replacement_word_len = effectiveText.length();
      _next_last_action = LastAction.SUGGESTION_ENTERED;
      _last_action = LastAction.SUGGESTION_ENTERED;
      _recv.invalidateSlashCommandCache();
      if (_suggestions != null)
      {
        _suggestions.clear();
        _recv.set_suggestions(_suggestions);
      }
      return;
    }

    // Check if we need to remove leading '<' or '</' if the suggestion starts with '<'
    int extraBefore = 0;
    if (conn != null && effectiveText.startsWith("<"))
    {
      CharSequence before = conn.getTextBeforeCursor(old.length() + Math.abs(cur_rel) + 4, 0);
      if (before != null)
      {
        String sBefore = before.toString();
        String oldPrefix = (cur_rel < 0 && old.length() + cur_rel >= 0)
            ? old.substring(0, old.length() + cur_rel)
            : old;
        if (sBefore.endsWith("</" + oldPrefix))
        {
          extraBefore = 2;
        }
        else if (sBefore.endsWith("<" + oldPrefix))
        {
          extraBefore = 1;
        }
      }
    }

    // Code syntax (tags, function calls, CSS styles, block delimiters) should not append a trailing space
    boolean isCodeSyntax = effectiveText.startsWith("<") || effectiveText.endsWith(">")
        || effectiveText.endsWith(")") || effectiveText.endsWith(";") || effectiveText.endsWith("}")
        || effectiveText.endsWith("{") || effectiveText.endsWith(":");
    String textToInsert = isCodeSyntax ? effectiveText : (effectiveText.endsWith(" ") ? effectiveText : effectiveText + " ");

    int removeBefore = old.length() + cur_rel + extraBefore;
    if (isMagic)
    {
      if (!old.isEmpty())
      {
        String lowerOld = old.toLowerCase(java.util.Locale.ROOT);
        String lowerEff = effectiveText.toLowerCase(java.util.Locale.ROOT);
        if (lowerEff.startsWith(lowerOld))
        {
          removeBefore = old.length() + cur_rel;
        }
        else
        {
          // Magic completion is a continuation of the sentence.
          // Do NOT delete the preceding completed word (e.g. "কাজ করছি" -> keep "করছি")!
          removeBefore = 0;
        }
      }
      else
      {
        removeBefore = 0;
      }

      if (removeBefore == 0 && conn != null)
      {
        CharSequence before = conn.getTextBeforeCursor(2, 0);
        String sBefore = (before != null) ? before.toString() : "";
        if (!sBefore.isEmpty() && !sBefore.endsWith(" ") && !textToInsert.startsWith(" "))
        {
          textToInsert = " " + textToInsert;
        }
      }
    }

    replace_surrounding_text(removeBefore, -cur_rel, textToInsert, false);
    if (allowUndoOnBackspace)
    {
      last_replaced_word = (removeBefore > 0) ? old : "";
      last_replacement_word = effectiveText.trim();
      last_replacement_word_len = textToInsert.length();
      _next_last_action = LastAction.SUGGESTION_ENTERED;
      _last_action = LastAction.SUGGESTION_ENTERED;
    }
    else
    {
      clearLastReplacement();
      _next_last_action = LastAction.OTHER;
      _last_action = LastAction.OTHER;
    }
    _recv.onOrdinaryTextTyped(textToInsert);

    String clean = effectiveText.trim();
    if (canLearnFromEditor() && _suggestions != null && _suggestions.getContext() != null)
    {
      typodev.keyboard.suggestions.UserVocabularyStore.instance(_suggestions.getContext()).learnWord(clean);
    }
    CharSequence textBefore = null;
    if (conn != null)
    {
      try
      {
        textBefore = conn.getTextBeforeCursor(120, 0);
      }
      catch (Throwable ignored) {}
    }

    String contextString = (textBefore != null) ? textBefore.toString() : "";
    // If the asynchronous IPC hasn't reflected the committed suggestion text yet, strip unreplaced prefix first
    if (!contextString.endsWith(textToInsert) && !contextString.endsWith(clean + " ") && !contextString.endsWith(clean))
    {
      if (removeBefore > 0 && contextString.length() >= removeBefore)
      {
        String expectedPrefix = (cur_rel < 0 && old.length() + cur_rel >= 0)
            ? old.substring(0, old.length() + cur_rel)
            : old;
        if (!expectedPrefix.isEmpty() && contextString.endsWith(expectedPrefix))
        {
          contextString = contextString.substring(0, contextString.length() - expectedPrefix.length());
        }
      }
      if (!contextString.isEmpty() && !contextString.endsWith(" "))
      {
        contextString += " ";
      }
      contextString += textToInsert;
    }

    if (_suggestions != null)
    {
      _suggestions.set_last_word(clean);
      if (canLearnFromEditor() && _suggestions.getContext() != null)
      {
        typodev.keyboard.suggestions.NextWordPredictor predictor =
            typodev.keyboard.suggestions.NextWordPredictor.instance(_suggestions.getContext());
        String priorWord = _suggestions.get_second_last_word();
        if (priorWord != null && !priorWord.isEmpty() && !priorWord.equalsIgnoreCase(clean))
        {
          predictor.learn(priorWord, clean);
        }
        predictor.learnSentence(contextString);
      }
      _suggestions.predict_sentence_completion(contextString);
    }
  }

  private static boolean looksLikeMathCandidate(String s)
  {
    if (s == null || s.isEmpty()) return false;
    for (int i = 0; i < s.length(); i++)
    {
      char c = s.charAt(i);
      if ((c >= '0' && c <= '9') || (c >= '\u09E6' && c <= '\u09EF')
          || c == '=' || c == '+' || c == '-' || c == '\u2212'
          || c == '\u00B2' || c == '\u00B3' || c == '(' || c == ')')
      {
        return true;
      }
    }
    return false;
  }

  @Override
  public void paste_from_clipboard_pane(String content)
  {
    if (content == null || content.isEmpty()) return;
    commitAvroComposing();
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null) return;
    _autocap.typed(content);
    conn.commitText(content, 1);
    _recv.invalidateSlashCommandCache();
    _typedword.typed(content);
  }

  @Override
  public void currently_typed_word(String word)
  {
    if (isAvroComposingActive())
    {
      return;
    }
    _suggestions.currently_typed_word(word);
  }

  public void dictionary_changed()
  {
    commitAvroComposing();
    // Refresh the suggestions immediately after dictionary changed.
    _suggestions.currently_typed_word(_typedword.get());
  }

  /** Update [_mods] to be consistent with the [mods], sending key events if
      needed. */
  void update_meta_state(Pointers.Modifiers mods)
  {
    // Released modifiers
    Iterator<KeyValue> it = _mods.diff(mods);
    while (it.hasNext())
      sendMetaKeyForModifier(it.next(), false);
    // Activated modifiers
    it = mods.diff(_mods);
    while (it.hasNext())
      sendMetaKeyForModifier(it.next(), true);
    _mods = mods;
  }

  void sendMetaKey(int eventCode, int meta_flags, boolean down)
  {
    if (down)
    {
      _meta_state = _meta_state | meta_flags;
      send_keyevent(KeyEvent.ACTION_DOWN, eventCode, _meta_state);
    }
    else
    {
      send_keyevent(KeyEvent.ACTION_UP, eventCode, _meta_state);
      _meta_state = _meta_state & ~meta_flags;
    }
  }

  void sendMetaKeyForModifier(KeyValue kv, boolean down)
  {
    switch (kv.getKind())
    {
      case Modifier:
        switch (kv.getModifier())
        {
          case CTRL:
            sendMetaKey(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_CTRL_LEFT_ON | KeyEvent.META_CTRL_ON, down);
            break;
          case ALT:
            sendMetaKey(KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.META_ALT_LEFT_ON | KeyEvent.META_ALT_ON, down);
            break;
          case SHIFT:
            sendMetaKey(KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.META_SHIFT_LEFT_ON | KeyEvent.META_SHIFT_ON, down);
            break;
          case META:
            sendMetaKey(KeyEvent.KEYCODE_META_LEFT, KeyEvent.META_META_LEFT_ON | KeyEvent.META_META_ON, down);
            break;
          case FN:
            sendMetaKey(KeyEvent.KEYCODE_FUNCTION, KeyEvent.META_FUNCTION_ON, down);
            break;
          default:
            break;
        }
        break;
    }
  }

  void send_key_down_up(int keyCode)
  {
    send_key_down_up(keyCode, _meta_state);
  }

  /** Ignores currently pressed system modifiers. */
  void send_key_down_up(int keyCode, int metaState)
  {
    if (keyCode == KeyEvent.KEYCODE_ENTER && metaState == 0 && _recv.runSlashCommand()) return;
    send_keyevent(KeyEvent.ACTION_DOWN, keyCode, metaState);
    send_keyevent(KeyEvent.ACTION_UP, keyCode, metaState);
  }

  void send_keyevent(int eventAction, int eventCode, int metaState)
  {
    if (isAvroComposingActive() && eventCode != KeyEvent.KEYCODE_DEL)
    {
      commitAvroComposing();
    }
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    conn.sendKeyEvent(new KeyEvent(1, 1, eventAction, eventCode, 0,
          metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
          KeyEvent.FLAG_SOFT_KEYBOARD | KeyEvent.FLAG_KEEP_TOUCH_MODE));
    if (eventAction == KeyEvent.ACTION_UP)
    {
      _recv.invalidateSlashCommandCache();
      _autocap.event_sent(eventCode, metaState);
      _typedword.event_sent(eventCode, metaState);
    }
  }

  private static String avroLatinForBengaliSubkey(String s)
  {
    if (s == null || s.isEmpty()) return null;
    switch (s)
    {
      case "অ": return "o";
      case "আ": return "a";
      case "ই": return "i";
      case "ঈ": return "I";
      case "উ": return "u";
      case "ঊ": return "U";
      case "এ": return "e";
      case "ঐ": return "OI";
      case "ও": return "O";
      case "ঔ": return "OU";
      case "ক": return "k";
      case "খ": return "kh";
      case "গ": return "g";
      case "ঘ": return "gh";
      case "চ": return "c";
      case "ছ": return "ch";
      case "জ": return "j";
      case "ঝ": return "jh";
      case "ঞ": return "NG";
      case "ট": return "T";
      case "ঠ": return "Th";
      case "ড": return "D";
      case "ঢ": return "Dh";
      case "ণ": return "N";
      case "ত": return "t";
      case "থ": return "th";
      case "দ": return "d";
      case "ধ": return "dh";
      case "ন": return "n";
      case "প": return "p";
      case "ফ": return "ph";
      case "ব": return "b";
      case "ভ": return "bh";
      case "ম": return "m";
      case "য": return "z";
      case "র": return "r";
      case "ল": return "l";
      case "শ": return "sh";
      case "ষ": return "Sh";
      case "স": return "s";
      case "হ": return "h";
      case "ড়": return "R";
      case "ঢ়": return "Rh";
      case "য়": return "y";
      case "ং": return "ng";
      case "ক্ষ": return "kSh";
      case "জ্ঞ": return "gg";
      default: return null;
    }
  }

  void send_text(String text)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null || text == null)
      return;

    String avroInput = null;
    if (isAvroActive())
    {
      if (typodev.keyboard.suggestions.BanglishEngine.isLatinOnly(text))
      {
        avroInput = text;
      }
      else
      {
        avroInput = avroLatinForBengaliSubkey(text);
      }
    }

    if (avroInput != null)
    {
      int prevLen = (_avroCurrentBangla != null) ? _avroCurrentBangla.length() : 0;
      _avroComposingLatin.append(avroInput);
      String latinWord = _avroComposingLatin.toString();
      if (_suggestions != null)
      {
        _suggestions.currently_typed_word(latinWord);
        String topBangla = _suggestions.getTopBanglaCandidate();
        if (topBangla == null || topBangla.isEmpty())
        {
          topBangla = typodev.keyboard.suggestions.BanglishEngine.transliteratePhonetic(latinWord);
        }
        _avroCurrentBangla = (topBangla != null) ? topBangla : "";
      }
      else
      {
        _avroCurrentBangla = typodev.keyboard.suggestions.BanglishEngine.transliteratePhonetic(latinWord);
      }
      _expectedAvroCursorDelta = _avroCurrentBangla.length() - prevLen;
      _pendingAvroComposingEcho = true;
      _lastAvroComposingUpdateMs = System.currentTimeMillis();
      _autocap.typed(avroInput);
      conn.setComposingText(_avroCurrentBangla, 1);
      _recv.onOrdinaryTextTyped(_avroCurrentBangla);
      return;
    }

    if (isAvroComposingActive())
    {
      commitAvroComposing();
    }

    // Normalize split Bengali vowel signs (e.g. Jatiyo / e-Bijoy ে + া -> ো, ে + ৗ -> ৌ)
    if (("\u09BE".equals(text) || "\u09D7".equals(text)) && !_typedword.is_selection_not_empty())
    {
      try
      {
        CharSequence before = conn.getTextBeforeCursor(1, 0);
        if (before != null && before.length() == 1 && before.charAt(0) == '\u09C7')
        {
          String combined = "\u09BE".equals(text) ? "\u09CB" : "\u09CC";
          _autocap.typed(combined);
          replace_surrounding_text(1, 0, combined);
          _recv.onOrdinaryTextTyped(combined);
          return;
        }
      }
      catch (Throwable ignored) {}
    }

    _autocap.typed(text);
    conn.commitText(text, 1);
    _recv.onOrdinaryTextTyped(text);
    _typedword.typed(text);
  }

  void replace_surrounding_text(int remove_before, int remove_after,
      String new_text)
  {
    replace_surrounding_text(remove_before, remove_after, new_text, true);
  }

  void replace_surrounding_text(int remove_before, int remove_after,
      String new_text, boolean notifyCallback)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    remove_before = Math.max(0, remove_before);
    remove_after = Math.max(0, remove_after);
    conn.beginBatchEdit();
    conn.deleteSurroundingText(remove_before, remove_after);
    conn.commitText(new_text != null ? new_text : "", 1);
    _typedword.replace_surrounding_text(remove_before, remove_after, new_text, notifyCallback);
    conn.endBatchEdit();
  }

  /** See {!InputConnection.performContextMenuAction}. */
  void send_context_menu_action(int id)
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    _recv.invalidateSlashCommandCache();
    conn.performContextMenuAction(id);
  }

  @SuppressLint("InlinedApi")
  void handle_editing_key(KeyValue.Editing ev)
  {
    if (ev != KeyValue.Editing.SPACE_BAR && ev != KeyValue.Editing.BACKSPACE)
    {
      commitAvroComposing();
    }
    switch (ev)
    {
      case COPY:
        send_context_menu_action(android.R.id.copy);
        schedule_clipboard_sync();
        break;
      case PASTE: send_context_menu_action(android.R.id.paste); break;
      case CUT:
        send_context_menu_action(android.R.id.cut);
        schedule_clipboard_sync();
        break;
      case SELECT_ALL: send_context_menu_action(android.R.id.selectAll); break;
      case SHARE: send_context_menu_action(android.R.id.shareText); break;
      case PASTE_PLAIN: send_context_menu_action(android.R.id.pasteAsPlainText); break;
      case UNDO: send_context_menu_action(android.R.id.undo); break;
      case REDO: send_context_menu_action(android.R.id.redo); break;
      case REPLACE: send_context_menu_action(android.R.id.replaceText); break;
      case ASSIST: send_context_menu_action(android.R.id.textAssist); break;
      case AUTOFILL: send_context_menu_action(android.R.id.autofill); break;
      case DELETE_WORD: send_key_down_up(KeyEvent.KEYCODE_DEL, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON); break;
      case FORWARD_DELETE_WORD: send_key_down_up(KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON); break;
      case SELECTION_CANCEL: cancel_selection(); break;
      case SPACE_BAR: handle_space_bar(); break;
      case BACKSPACE: handle_backspace(); break;
    }
  }

  private void schedule_clipboard_sync()
  {
    if (_recv != null && _recv.getHandler() != null)
    {
      _recv.getHandler().postDelayed(new Runnable()
      {
        @Override
        public void run()
        {
          ClipboardHistoryService hs = ClipboardHistoryService._service;
          if (hs != null)
          {
            hs.add_current_clip();
          }
        }
      }, 150);
    }
  }

  static ExtractedTextRequest _move_cursor_req = null;

  /** Query the cursor position. The extracted text is empty. Returns [null] if
      the editor doesn't support this operation. */
  ExtractedText get_cursor_pos(InputConnection conn)
  {
    if (_move_cursor_req == null)
    {
      _move_cursor_req = new ExtractedTextRequest();
      _move_cursor_req.hintMaxChars = 0;
    }
    return conn.getExtractedText(_move_cursor_req, 0);
  }

  /** [r] might be negative, in which case the direction is reversed. */
  void handle_slider(KeyValue.Slider s, int r, boolean key_down)
  {
    _recv.invalidateSlashCommandCache();
    if (isAvroComposingActive())
    {
      commitAvroComposing();
    }
    switch (s)
    {
      case Cursor_left: move_cursor(-r); break;
      case Cursor_right: move_cursor(r); break;
      case Cursor_up: move_cursor_vertical(-r); break;
      case Cursor_down: move_cursor_vertical(r); break;
      case Selection_cursor_left: move_cursor_sel(r, true, key_down); break;
      case Selection_cursor_right: move_cursor_sel(r, false, key_down); break;
    }
  }

  void handle_stateful(KeyValue.Stateful st)
  {
    if (_suggestions == null) return;
    String cand = null;
    switch (st)
    {
      case Complete_first:
        if (_suggestions.count > 0) cand = _suggestions.suggestions[0];
        break;
      case Complete_second:
        if (_suggestions.count > 1) cand = _suggestions.suggestions[1];
        break;
      case Complete_third:
        if (_suggestions.count > 2) cand = _suggestions.suggestions[2];
        break;
      case Complete_emoji:
        cand = _suggestions.emoji_suggestion;
        break;
    }
    if (cand != null && !cand.isEmpty())
    {
      suggestion_entered(cand);
    }
  }

  /** Move the cursor right or left, if possible without sending key events.
      Unlike arrow keys, the selection is not removed even if shift is not on.
      Falls back to sending arrow keys events if the editor do not support
      moving the cursor or a modifier other than shift is pressed. */
  void move_cursor(int d)
  {
    if (d == 0) return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et != null && can_set_selection(conn))
    {
      int sel_start = et.selectionStart;
      int sel_end = et.selectionEnd;
      // Continue expanding the selection even if shift is not pressed
      if (sel_end != sel_start)
      {
        sel_end += d;
        if (sel_end == sel_start) // Avoid making the selection empty
          sel_end += d;
      }
      else
      {
        sel_end += d;
        // Leave 'sel_start' where it is if shift is pressed
        if ((_meta_state & KeyEvent.META_SHIFT_ON) == 0)
          sel_start = sel_end;
      }
      if (conn.setSelection(sel_start, sel_end))
        return; // Fallback to sending key events if [setSelection] failed
    }
    move_cursor_fallback(d);
  }

  /** Move one of the two side of a selection. If [sel_left] is true, the left
      position is moved, otherwise the right position is moved. */
  void move_cursor_sel(int d, boolean sel_left, boolean key_down)
  {
    if (d == 0) return;
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et != null && can_set_selection(conn))
    {
      int sel_start = et.selectionStart;
      int sel_end = et.selectionEnd;
      // Reorder the selection when the slider has just been pressed. The
      // selection might have been reversed if one end crossed the other end
      // with a previous slider.
      if (key_down && sel_start > sel_end)
      {
        sel_start = et.selectionEnd;
        sel_end = et.selectionStart;
      }
      do
      {
        if (sel_left)
          sel_start += d;
        else
          sel_end += d;
        // Move the cursor twice if moving it once would make the selection
        // empty and stop selection mode.
      } while (sel_start == sel_end);
      if (conn.setSelection(sel_start, sel_end))
        return; // Fallback to sending key events if [setSelection] failed
    }
    move_cursor_fallback(d);
  }

  /** Returns whether the selection can be set using [conn.setSelection()].
      This can happen on Termux or when system modifiers are activated for
      example. */
  boolean can_set_selection(InputConnection conn)
  {
    final int system_mods =
      KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON | KeyEvent.META_META_ON;
    return !_move_cursor_force_fallback && (_meta_state & system_mods) == 0;
  }

  void move_cursor_fallback(int d)
  {
    if (d < 0)
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_LEFT, -d);
    else
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_RIGHT, d);
  }

  /** Move the cursor up and down. This sends UP and DOWN key events that might
      make the focus exit the text box. */
  void move_cursor_vertical(int d)
  {
    if (d == 0) return;
    if (d < 0)
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_UP, -d);
    else
      send_key_down_up_repeat(KeyEvent.KEYCODE_DPAD_DOWN, d);
  }

  void evaluate_macro(KeyValue[] keys)
  {
    if (keys.length == 0)
      return;
    // Ignore modifiers that are activated at the time the macro is evaluated
    mods_changed(Pointers.Modifiers.EMPTY);
    evaluate_macro_loop(keys, 0, Pointers.Modifiers.EMPTY, _autocap.pause(), _macroGeneration);
  }

  /** Evaluate the macro asynchronously to make sure event are processed in the
      right order. */
  void evaluate_macro_loop(final KeyValue[] keys, int i, Pointers.Modifiers mods,
      final boolean autocap_paused, final long generation)
  {
    while (i < keys.length && generation == _macroGeneration)
    {
    boolean should_delay = false;
    KeyValue kv = KeyModifier.modify_no_modmap(keys[i], mods);
    if (kv != null)
    {
      if (kv.hasFlagsAny(KeyValue.FLAG_LATCH))
      {
        // Non-special latchable keys clear latched modifiers
        if (!kv.hasFlagsAny(KeyValue.FLAG_SPECIAL))
          mods = Pointers.Modifiers.EMPTY;
        mods = mods.with_extra_mod(kv);
      }
      else
      {
        key_down(kv, false);
        key_up(kv, mods);
        mods = Pointers.Modifiers.EMPTY;
      }
      should_delay = wait_after_macro_key(kv);
    }
    i++;
    if (i >= keys.length) // Stop looping
    {
      _autocap.unpause(autocap_paused);
      return;
    }
    else if (should_delay)
    {
      // Add a delay before sending the next key to avoid race conditions
      // causing keys to be handled in the wrong order. Notably, KeyEvent keys
      // handling is scheduled differently than the other edit functions.
      final int i_ = i;
      final Pointers.Modifiers mods_ = mods;
      _recv.getHandler().postDelayed(new Runnable() {
        public void run()
        {
          evaluate_macro_loop(keys, i_, mods_, autocap_paused, generation);
        }
      }, 1000/30);
      return;
    }
    }
  }

  boolean wait_after_macro_key(KeyValue kv)
  {
    switch (kv.getKind())
    {
      case Keyevent:
      case Editing:
      case Event:
        return true;
      case Slider:
        return _move_cursor_force_fallback;
      default:
        return false;
    }
  }

  /** Repeat calls to [send_key_down_up]. */
  void send_key_down_up_repeat(int event_code, int repeat)
  {
    while (repeat-- > 0)
      send_key_down_up(event_code);
  }

  void cancel_selection()
  {
    InputConnection conn = _recv.getCurrentInputConnection();
    if (conn == null)
      return;
    ExtractedText et = get_cursor_pos(conn);
    if (et == null) return;
    final int curs = et.selectionStart;
    // Notify the receiver as Android's [onUpdateSelection] is not triggered.
    if (conn.setSelection(curs, curs))
      _recv.selection_state_changed(false);
  }

  /** The word that was replaced by a suggestion when the last action was to
      enter a suggestion (with the space bar or the candidates view) or [null]
      otherwise. */
  String last_replaced_word = null;
  /** The candidate word that replaced [last_replaced_word]. */
  String last_replacement_word = null;
  /** Length of the text before the cursor that should be replaced by
      backspace. */
  int last_replacement_word_len = 0;

  /** Implement autocorrect when enabled in the settings and approved by AutocorrectDecision. */
  void handle_space_bar()
  {
    // Command names must remain Latin and must not be replaced by word suggestions.
    if (_recv.isSlashCommandTokenActive() || typodev.keyboard.voice.OfflineVoiceTypingService.isBusy())
    {
      send_text(" ");
      return;
    }
    if (isAvroComposingActive())
    {
      InputConnection conn = _recv.getCurrentInputConnection();
      String composedLatin = _avroComposingLatin.toString();
      String wordToCommit = (_avroCurrentBangla != null && !_avroCurrentBangla.isEmpty())
          ? _avroCurrentBangla
          : composedLatin;
      if (conn != null)
      {
        conn.commitText(wordToCommit + " ", 1);
        conn.finishComposingText();
      }
      _avroComposingLatin.setLength(0);
      _avroCurrentBangla = "";
      _pendingAvroComposingEcho = false;
      _expectedAvroCursorDelta = 0;
      _autocap.typed(" ");
      _typedword.reset_after_composing(wordToCommit.trim());
      clearLastReplacement();
      _recv.onOrdinaryTextTyped(wordToCommit + " ");

      if (canLearnFromEditor() && _suggestions != null && _suggestions.getContext() != null)
      {
        typodev.keyboard.suggestions.UserVocabularyStore.instance(_suggestions.getContext()).learnWord(wordToCommit);
      }
      CharSequence textBefore = null;
      if (conn != null)
      {
        try { textBefore = conn.getTextBeforeCursor(120, 0); } catch (Throwable ignored) {}
      }
      if (textBefore != null && textBefore.length() > 0 && _suggestions != null)
      {
        _suggestions.predict_sentence_completion(textBefore.toString());
      }
      else if (_suggestions != null && !wordToCommit.trim().isEmpty())
      {
        _suggestions.predict_next_words(wordToCommit.trim());
      }
      return;
    }

    boolean isAvroBengali = (_suggestions != null
        && _suggestions.count > 0
        && _suggestions.isAvroBanglishActive());

    boolean allowSpaceReplace = isAvroBengali || _space_bar_auto_complete;
    if (allowSpaceReplace && _suggestions.count > 0
        && (isAvroBengali || _suggestions.should_autocorrect)
        && !_typedword.is_selection_not_empty()
        && _typedword.cursor_relative() == 0)
    {
      String cand = isAvroBengali 
          ? (_suggestions.getTopBanglaCandidate() != null ? _suggestions.getTopBanglaCandidate() : _suggestions.suggestions[0])
          : _suggestions.suggestions[0];
      enter_suggestion(cand, !isAvroBengali);
    }
    else
    {
      String currentWord = _typedword.get();
      int relCursor = _typedword.cursor_relative();
      InputConnection conn = _recv.getCurrentInputConnection();
      if (conn != null)
      {
        _autocap.typed(" ");
        conn.commitText(" ", 1);
        _recv.onOrdinaryTextTyped(" ");
        _typedword.replace_surrounding_text(0, 0, " ", false);
      }
      if (relCursor == 0 && currentWord != null && !currentWord.trim().isEmpty())
      {
        String clean = currentWord.trim();
        if (canLearnFromEditor() && _suggestions != null && _suggestions.getContext() != null)
        {
          typodev.keyboard.suggestions.UserVocabularyStore.instance(_suggestions.getContext()).learnWord(clean);
        }
      }
      CharSequence textBefore = null;
      if (conn != null)
      {
        textBefore = conn.getTextBeforeCursor(120, 0);
      }
      if (textBefore != null && textBefore.length() > 0 && _suggestions != null)
      {
        _suggestions.predict_sentence_completion(textBefore.toString());
      }
      else if (_suggestions != null && currentWord != null && !currentWord.trim().isEmpty())
      {
        _suggestions.predict_next_words(currentWord.trim());
      }
      else if (_suggestions != null)
      {
        _suggestions.currently_typed_word(_typedword.get());
      }
    }
  }

  /** Undo the last autocorrect and record rejection penalty. */
  void handle_backspace()
  {
    if (typodev.keyboard.voice.OfflineVoiceTypingService.isBusy())
    {
      clearLastReplacement();
    }
    if (isAvroComposingActive())
    {
      int prevLen = (_avroCurrentBangla != null) ? _avroCurrentBangla.length() : 0;
      _avroComposingLatin.deleteCharAt(_avroComposingLatin.length() - 1);
      InputConnection conn = _recv.getCurrentInputConnection();
      if (_avroComposingLatin.length() == 0)
      {
        _pendingAvroComposingEcho = false;
        _expectedAvroCursorDelta = 0;
        if (conn != null)
        {
          conn.setComposingText("", 1);
          conn.finishComposingText();
        }
        _avroCurrentBangla = "";
        _typedword.reset_after_composing(null);
        _recv.invalidateSlashCommandCache();
        if (_suggestions != null)
        {
          _suggestions.clear();
        }
      }
      else
      {
        String latinWord = _avroComposingLatin.toString();
        if (_suggestions != null)
        {
          _suggestions.currently_typed_word(latinWord);
          String topBangla = _suggestions.getTopBanglaCandidate();
          if (topBangla == null || topBangla.isEmpty())
          {
            topBangla = typodev.keyboard.suggestions.BanglishEngine.transliteratePhonetic(latinWord);
          }
          _avroCurrentBangla = (topBangla != null) ? topBangla : "";
        }
        else
        {
          _avroCurrentBangla = typodev.keyboard.suggestions.BanglishEngine.transliteratePhonetic(latinWord);
        }
        _expectedAvroCursorDelta = _avroCurrentBangla.length() - prevLen;
        _pendingAvroComposingEcho = true;
        _lastAvroComposingUpdateMs = System.currentTimeMillis();
        if (conn != null)
        {
          conn.setComposingText(_avroCurrentBangla, 1);
        }
      }
      return;
    }

    if (_last_action == LastAction.SUGGESTION_ENTERED
        && last_replaced_word != null)
    {
      if (canLearnFromEditor() && _suggestions != null && _suggestions.getContext() != null)
      {
        String candidateThatReplaced = (last_replacement_word != null && !last_replacement_word.isEmpty())
            ? last_replacement_word
            : (_suggestions.count > 0 ? _suggestions.suggestions[0] : null);
        if (candidateThatReplaced != null && !candidateThatReplaced.isEmpty())
        {
          typodev.keyboard.suggestions.UserVocabularyStore.instance(_suggestions.getContext())
              .recordRejection(candidateThatReplaced, last_replaced_word);
        }
      }
      replace_surrounding_text(last_replacement_word_len, 0, last_replaced_word);
      _recv.invalidateSlashCommandCache();
      clearLastReplacement();
      _last_action = LastAction.OTHER;
    }
    else
    {
      send_key_down_up(KeyEvent.KEYCODE_DEL);
    }
  }

  public static interface IReceiver extends Suggestions.Callback
  {
    default boolean isSlashCommandTokenActive() { return false; }
    default boolean runSlashCommand() { return false; }
    default void onOrdinaryTextTyped(String text) {}
    default void invalidateSlashCommandCache() {}
    default void showMathSolver(String mathProblem) {}
    public void handle_event_key(KeyValue.Event ev);
    public void set_shift_state(boolean state, boolean lock);
    public void set_compose_pending(boolean pending);
    public void selection_state_changed(boolean selection_is_ongoing);
    public InputConnection getCurrentInputConnection();
    public Handler getHandler();
  }

  class Autocapitalisation_callback implements Autocapitalisation.Callback
  {
    @Override
    public void update_shift_state(boolean should_enable, boolean should_disable)
    {
      if (should_enable)
        _recv.set_shift_state(true, false);
      else if (should_disable)
        _recv.set_shift_state(false, false);
    }
  }

  public static enum LastAction
  {
    SUGGESTION_ENTERED,
    OTHER
  }
}
