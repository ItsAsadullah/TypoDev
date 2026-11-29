package typodev.keyboard.suggestions;

import android.content.Context;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import juloo.cdict.Cdict;
import typodev.keyboard.dict.Dictionaries;
import typodev.keyboard.Config;
import typodev.keyboard.ComposeKey;
import typodev.keyboard.ComposeKeyData;
import typodev.keyboard.NumericCalculator;
import typodev.keyboard.AlgebraFormulaEngine;

/** Keep track of the word being typed and provide suggestions for
    [CandidatesView]. */
public final class Suggestions
{
  Callback _callback;
  Config _config;
  boolean _enabled;

  /** Current suggestions. The best suggestion is at index [0]. */
  public String[] suggestions = new String[MAX_COUNT];
  /** Number of suggestions at the beginning of the [suggestions] array that
      are not [null]. */
  public int count = 0;
  public String emoji_suggestion = null;
  /** Number of suggestions in [suggestions]. */
  public static final int MAX_COUNT = 15;

  Context _context;
  private final java.util.Set<String> _clipboardShortcutTexts = new java.util.HashSet<>();

  public Suggestions(Callback c, Config conf)
  {
    this(c, conf, null);
  }

  public Suggestions(Callback c, Config conf, Context context)
  {
    _callback = c;
    _config = conf;
    _context = context;
  }

  public Context getContext()
  {
    return _context;
  }

  public void started()
  {
    _enabled = (_config == null || _config.suggestions_enabled)
        && _config != null
        && _config.editor_config.should_show_candidates_view
        && !_config.editor_config.is_password;
    _second_last_word = "";
    _last_word = "";
    clear();
    _callback.set_suggestions(this);
  }

  public void finished()
  {
    _enabled = false;
    _second_last_word = "";
    _last_word = "";
    clear();
  }

  private String _second_last_word = "";
  private String _last_word = "";

  public void set_last_word(String w)
  {
    if (w != null && !w.trim().isEmpty())
    {
      String clean = w.trim();
      if (!_last_word.equalsIgnoreCase(clean))
      {
        _second_last_word = _last_word;
        _last_word = clean;
      }
    }
  }

  public String get_last_word()
  {
    return _last_word;
  }

  public String get_second_last_word()
  {
    return _second_last_word;
  }

  public boolean isBengaliMode()
  {
    if (_config != null)
    {
      if (_config.is_bengali_mode)
        return true;
      if ("BN".equalsIgnoreCase(_config.current_dictionary_short_name))
        return true;
      if (_config.current_dictionary_name != null &&
          _config.current_dictionary_name.toLowerCase(java.util.Locale.ROOT).contains("bengali"))
        return true;
    }
    return false;
  }

  public boolean isAvroMode()
  {
    return _config != null && _config.is_avro_mode;
  }

  public static boolean containsBengaliChar(String s)
  {
    if (s == null) return false;
    for (int i = 0; i < s.length(); i++)
    {
      char c = s.charAt(i);
      if (c >= '\u0980' && c <= '\u09FF')
      {
        return true;
      }
    }
    return false;
  }

  public void predict_sentence_completion(String textBefore)
  {
    if (!_enabled)
      return;

    if (textBefore == null || textBefore.isEmpty())
    {
      _last_word = "";
      _second_last_word = "";
      clear();
      _callback.set_suggestions(this);
      return;
    }

    if (textBefore.endsWith("\n") || textBefore.endsWith("\r"))
    {
      _last_word = "";
      _second_last_word = "";
      clear();
      _callback.set_suggestions(this);
      return;
    }

    clear();
    boolean bengaliMode = isBengaliMode() || containsBengaliChar(textBefore);
    if (_config == null || _config.editor_config == null || !_config.editor_config.is_password)
    {
      NumericCalculator.InlineResult calcResult = NumericCalculator.evaluateInline(textBefore);
      if (calcResult != null)
      {
        populateCalculatorSuggestions(calcResult, bengaliMode || isAvroMode());
        _callback.set_suggestions(this);
        return;
      }
      AlgebraFormulaEngine.AlgebraResult algResult = AlgebraFormulaEngine.evaluateInline(textBefore);
      if (algResult != null)
      {
        populateAlgebraSuggestions(algResult);
        _callback.set_suggestions(this);
        return;
      }
      if (AlgebraFormulaEngine.isMathProblem(textBefore))
      {
        String mathProblem = AlgebraFormulaEngine.extractMathProblem(textBefore);
        if (mathProblem != null)
        {
          populateGeneralMathSolverSuggestion(mathProblem);
          _callback.set_suggestions(this);
          return;
        }
      }
    }

    // If text ends with angle bracket e.g. "<" or "</", show tag suggestions directly IF in developer mode
    if (_config != null && _config.developer_mode && (textBefore.endsWith("</") || textBefore.endsWith("<")))
    {
      List<Candidate> devCands = DevSyntaxEngine.instance().queryCandidates("", textBefore, MAX_COUNT);
      int i = 0;
      for (Candidate c : devCands)
      {
        if (i >= MAX_COUNT) break;
        suggestions[i++] = c.word;
      }
      count = i;
      _callback.set_suggestions(this);
      return;
    }

    NextWordPredictor predictor = NextWordPredictor.instance(_context);

    List<String> nextWords = predictor.predictFromSentence(textBefore, MAX_COUNT);
    int i = 0;
    for (String nw : nextWords)
    {
      if (i >= MAX_COUNT) break;
      if (!bengaliMode && containsBengaliChar(nw))
        continue;
      if (BlockedSuggestionsStore.instance(_context).isBlocked(nw))
        continue;
      suggestions[i++] = nw;
    }
    count = i;
    _callback.set_suggestions(this);
  }

  public void predict_next_words(String prevWord)
  {
    if (!_enabled)
      return;

    CharSequence textBefore = null;
    if (_callback != null)
    {
      try
      {
        textBefore = _callback.getTextBeforeCursor(120, 0);
      }
      catch (Throwable ignored) {}
    }

    if (textBefore != null)
    {
      String tb = textBefore.toString();
      if (_config != null && _config.editor_config != null && _config.editor_config.allow_personalized_learning)
      {
        NextWordPredictor.instance(_context).learnSentence(tb);
      }
      set_last_word(prevWord);
      predict_sentence_completion(tb);
      return;
    }

    clear();
    String context = "";
    String priorWord = _last_word;
    String priorPriorWord = _second_last_word;

    if (priorWord != null && !priorWord.isEmpty() && !priorWord.equalsIgnoreCase(prevWord))
    {
      context = (priorWord + " " + prevWord).trim();
    }
    else if (priorPriorWord != null && !priorPriorWord.isEmpty() && !priorPriorWord.equalsIgnoreCase(prevWord))
    {
      context = (priorPriorWord + " " + prevWord).trim();
    }

    set_last_word(prevWord);
    NextWordPredictor predictor = NextWordPredictor.instance(_context);
    // Learn transitions from prior words to this newly completed word
    if (_config.editor_config.allow_personalized_learning
        && priorWord != null && !priorWord.isEmpty() && !priorWord.equalsIgnoreCase(prevWord))
    {
      predictor.learn(priorWord, prevWord);
      if (priorPriorWord != null && !priorPriorWord.isEmpty())
      {
        predictor.learn(priorPriorWord + " " + priorWord, prevWord);
      }
    }

    List<String> nextWords = predictor.predict(context, prevWord, MAX_COUNT);
    boolean bengaliMode = isBengaliMode() || containsBengaliChar(prevWord);
    int i = 0;
    for (String nw : nextWords)
    {
      if (i >= MAX_COUNT) break;
      if (!bengaliMode && containsBengaliChar(nw))
        continue;
      if (BlockedSuggestionsStore.instance(_context).isBlocked(nw))
        continue;
      suggestions[i++] = nw;
    }
    count = i;
    _callback.set_suggestions(this);
  }

  public void currently_typed_word(String word)
  {
    if (!_enabled)
      return;

    if (word == null || word.isEmpty())
    {
      if (_callback != null && _callback.isSelectionActive())
      {
        _last_word = "";
        _second_last_word = "";
        clear();
        _callback.set_suggestions(this);
        return;
      }

      CharSequence textBefore = null;
      if (_callback != null)
      {
        try
        {
          textBefore = _callback.getTextBeforeCursor(120, 0);
        }
        catch (Throwable ignored) {}
      }

      if (textBefore != null)
      {
        predict_sentence_completion(textBefore.toString());
      }
      else if (_last_word != null && !_last_word.isEmpty())
      {
        predict_sentence_completion(_last_word + " ");
      }
      else
      {
        predict_sentence_completion("");
      }
      return;
    }
    query_suggestions(word);
    _callback.set_suggestions(this);
  }

  public boolean should_autocorrect = false;
  public String verbatim_word = null;
  public Candidate top_candidate = null;
  private boolean _isAvroBanglishActive = false;
  private String _calc_matched_text = null;
  private String _calc_result = null;
  private String _calc_equation = null;

  public boolean isAvroBanglishActive()
  {
    return _isAvroBanglishActive;
  }

  public boolean isCalculatorActive()
  {
    return _calc_matched_text != null;
  }

  public boolean isCalculatorSuggestion(String candidate)
  {
    if (_calc_matched_text == null || candidate == null) return false;
    return candidate.equals(_calc_result)
        || candidate.equals(_calc_equation)
        || (_calc_result != null && candidate.equals(NumericCalculator.toBengaliDigits(_calc_result)))
        || (_calc_equation != null && candidate.equals(NumericCalculator.toBengaliDigits(_calc_equation)));
  }

  private void populateCalculatorSuggestions(NumericCalculator.InlineResult calcResult, boolean includeBengaliVariants)
  {
    _calc_matched_text = calcResult.matchedText;
    _calc_result = calcResult.result;
    _calc_equation = calcResult.equation;
    int idx = 0;
    suggestions[idx++] = calcResult.result;
    suggestions[idx++] = calcResult.equation;
    if (includeBengaliVariants && !NumericCalculator.containsBengaliDigits(calcResult.compactExpression))
    {
      String bnRes = NumericCalculator.toBengaliDigits(calcResult.result);
      String bnEq = NumericCalculator.toBengaliDigits(calcResult.equation);
      if (!bnRes.equals(calcResult.result))
      {
        suggestions[idx++] = bnRes;
        suggestions[idx++] = bnEq;
      }
    }
    count = idx;
    should_autocorrect = false;
    top_candidate = new Candidate(calcResult.result, Candidate.Source.VERBATIM, 255, 0, 1.0f);
  }

  public String getCalculatorMatchedText()
  {
    return _calc_matched_text;
  }

  private String _algebra_matched_text = null;
  private String _algebra_result = null;
  private String _algebra_equation = null;
  private String _math_problem_text = null;

  public boolean isAlgebraActive()
  {
    return _algebra_matched_text != null;
  }

  public boolean isAlgebraSuggestion(String candidate)
  {
    if (_algebra_matched_text == null || candidate == null) return false;
    return candidate.equals(_algebra_result) || candidate.equals(_algebra_equation);
  }

  public String getAlgebraMatchedText()
  {
    return _algebra_matched_text;
  }

  public String getActiveMathProblem()
  {
    return _math_problem_text;
  }

  public boolean isMathSolverSuggestion(String candidate)
  {
    if (candidate == null) return false;
    return candidate.startsWith("🧮 AI সমাধান") || candidate.startsWith("✨ স্টেপ বাই স্টেপ");
  }

  private void populateAlgebraSuggestions(AlgebraFormulaEngine.AlgebraResult algResult)
  {
    _algebra_matched_text = algResult.matchedText;
    _algebra_result = algResult.expansion;
    _algebra_equation = algResult.equation;
    _math_problem_text = algResult.matchedText;
    int idx = 0;
    suggestions[idx++] = algResult.expansion;
    suggestions[idx++] = algResult.equation;
    suggestions[idx++] = "🧮 AI সমাধান (স্টেপ বাই স্টেপ)";
    count = idx;
    should_autocorrect = false;
    top_candidate = new Candidate(algResult.expansion, Candidate.Source.VERBATIM, 255, 0, 1.0f);
  }

  private void populateGeneralMathSolverSuggestion(String problem)
  {
    _math_problem_text = problem;
    suggestions[0] = "🧮 AI সমাধান (স্টেপ বাই স্টেপ)";
    suggestions[1] = "✨ স্টেপ বাই স্টেপ সমাধান";
    count = 2;
    should_autocorrect = false;
  }

  public String getTopBanglaCandidate()
  {
    if (_isAvroBanglishActive)
    {
      if (count > 1 && suggestions[1] != null && BanglishEngine.isBengaliScript(suggestions[1]))
      {
        return suggestions[1];
      }
      if (top_candidate != null && BanglishEngine.isBengaliScript(top_candidate.word))
      {
        return top_candidate.word;
      }
    }
    return null;
  }

  public void clear()
  {
    count = 0;
    for (int i = 0; i < MAX_COUNT; i++)
      suggestions[i] = null;
    emoji_suggestion = null;
    should_autocorrect = false;
    verbatim_word = null;
    top_candidate = null;
    _isAvroBanglishActive = false;
    _calc_matched_text = null;
    _calc_result = null;
    _calc_equation = null;
    _algebra_matched_text = null;
    _algebra_result = null;
    _algebra_equation = null;
    _math_problem_text = null;
    if (_onlineDebounce != null)
    {
      android.os.Handler handler = getOnlineHandler();
      if (handler != null)
      {
        handler.removeCallbacks(_onlineDebounce);
      }
      _onlineDebounce = null;
    }
    _onlineRequestSeq++;
  }

  int query_suggestions(String word)
  {
    clear();
    if (_config != null && _config.editor_config != null && _config.editor_config.is_password)
    {
      return 0;
    }
    try
    {
      String rawWord = word;
      verbatim_word = rawWord;

      Cdict dict = _config.current_dictionary;
      boolean first_char_upper = (word != null && !word.isEmpty() && Character.isUpperCase(word.charAt(0)));
      String subWord = apply_substitutions(word);
      boolean bengaliMode = isBengaliMode() || containsBengaliChar(rawWord);
      boolean isAvroBanglish = isAvroMode() && BanglishEngine.isLatinOnly(rawWord) && rawWord != null && !rawWord.isEmpty();

      String calcBeforeStr = "";
      String effectiveCalcText = (rawWord != null) ? rawWord : "";
      if (!isAvroBanglish)
      {
        CharSequence calcBeforeSeq = null;
        if (_callback != null)
        {
          try
          {
            calcBeforeSeq = _callback.getTextBeforeCursor(120, 0);
          }
          catch (Throwable ignored) {}
        }
        calcBeforeStr = (calcBeforeSeq != null) ? calcBeforeSeq.toString() : "";
        if (calcBeforeStr.isEmpty())
        {
          effectiveCalcText = (rawWord != null) ? rawWord : "";
        }
        else if (rawWord == null || rawWord.isEmpty() || calcBeforeStr.endsWith(rawWord))
        {
          effectiveCalcText = calcBeforeStr;
        }
        else
        {
          effectiveCalcText = calcBeforeStr + rawWord;
        }

        NumericCalculator.InlineResult calcResult = NumericCalculator.evaluateInline(effectiveCalcText);
        if (calcResult != null)
        {
          populateCalculatorSuggestions(calcResult, isBengaliMode() || isAvroMode() || containsBengaliChar(effectiveCalcText));
          return count;
        }

        AlgebraFormulaEngine.AlgebraResult algResult = AlgebraFormulaEngine.evaluateInline(effectiveCalcText);
        if (algResult != null)
        {
          populateAlgebraSuggestions(algResult);
          return count;
        }
        if (AlgebraFormulaEngine.isMathProblem(effectiveCalcText))
        {
          String mathProblem = AlgebraFormulaEngine.extractMathProblem(effectiveCalcText);
          if (mathProblem != null)
          {
            populateGeneralMathSolverSuggestion(mathProblem);
            return count;
          }
        }
      }

      List<Candidate> rawCandidates = new ArrayList<>(48);
      _clipboardShortcutTexts.clear();
      if (_context != null) {
        List<Candidate> clipShortcuts = typodev.keyboard.clipboard.PinnedClipboardStore.instance(_context).queryShortcutCandidates(rawWord, 6);
        rawCandidates.addAll(clipShortcuts);
        for (Candidate candidate : clipShortcuts) _clipboardShortcutTexts.add(candidate.word);
      }

      if (isAvroBanglish)
      {
        try
        {
          List<Candidate> bnCands = BanglishEngine.instance().generateCandidates(rawWord, 8, _context);
          rawCandidates.addAll(bnCands);

          // Boost with matching popular words from CoreLexiconManager and personal UserVocabularyStore
          // ONLY for words with length >= 2 (single letters like 'e', 'a' must NEVER be expanded into words like 'এর', 'এবং'!)
          if (_context != null && rawWord.length() >= 2)
          {
            CoreLexiconManager coreLex = CoreLexiconManager.instance(_context);
            UserVocabularyStore userStore = UserVocabularyStore.instance(_context);

            for (int ci = 0; ci < Math.min(2, bnCands.size()); ci++)
            {
              String candWord = bnCands.get(ci).word;
              if (candWord != null && !candWord.isEmpty() && BanglishEngine.isBengaliScript(candWord))
              {
                // Query personal vocabulary for previously used words with this prefix
                List<Candidate> userMatches = userStore.queryCandidates(candWord, 2);
                for (Candidate uc : userMatches)
                {
                  if (BanglishEngine.isBengaliScript(uc.word) && !uc.word.equals(candWord))
                  {
                    rawCandidates.add(uc);
                  }
                }

                // Query built-in core lexicon for popular words with this prefix
                List<Candidate> coreMatches = coreLex.queryPrefix(candWord, 2);
                for (Candidate cc : coreMatches)
                {
                  if (BanglishEngine.isBengaliScript(cc.word) && !cc.word.equals(candWord))
                  {
                    rawCandidates.add(cc);
                  }
                }
              }
            }
          }
        }
        catch (Throwable ignored) {}
        rawCandidates.add(new Candidate(rawWord, Candidate.Source.VERBATIM, 60, 0, 1.0f));
      }
      else
      {
      rawCandidates.addAll(ArabicSuggestionEngine.queryCandidates(rawWord, 6));
      // 0. Developer Coding Syntax & Tag Suggestions (ONLY in developer_mode)
      if (_config != null && _config.developer_mode)
      {
        List<Candidate> devCands = DevSyntaxEngine.instance().queryCandidates(rawWord, calcBeforeStr, 8);
        rawCandidates.addAll(devCands);
      }

      // 1. English Grammar, Contractions, Spellings, Inflections & Ordinals
      if (!bengaliMode || !containsBengaliChar(rawWord))
      {
        List<Candidate> grammarCands = EnglishGrammarEngine.instance().queryCandidates(rawWord, 8);
        rawCandidates.addAll(grammarCands);
      }

      // 2. Snippet / Word Manager (high priority shortcuts)
      if (_context != null && word != null && word.length() >= 2)
      {
        try
        {
          java.util.List<typodev.keyboard.snippet.Snippet> snippets =
              typodev.keyboard.snippet.SnippetStore.instance(_context)
                  .findByShortcutPrefix(word);
          for (typodev.keyboard.snippet.Snippet sn : snippets)
          {
            boolean isExact = word.equalsIgnoreCase(sn.shortcut);
            int minLen = Math.max(2, (int)Math.ceil(sn.shortcut.length() * 0.75));
            if (!isExact && word.length() < minLen) continue;
            String expansion = sn.expansion;
            if (expansion != null && !expansion.isEmpty())
            {
              rawCandidates.add(new Candidate(expansion, Candidate.Source.SNIPPET, 240, 0, 1.0f));
            }
          }
        }
        catch (Throwable ignored) {}
      }

      // 3. Personal & Learned Vocabulary (highest user affinity)
      if (_context != null)
      {
        try
        {
          List<Candidate> userCands = UserVocabularyStore.instance(_context).queryCandidates(rawWord, 6);
          for (Candidate c : userCands)
          {
            if (!bengaliMode && containsBengaliChar(c.word)) continue;
            rawCandidates.add(c);
          }
        }
        catch (Throwable ignored) {}
      }

      // 4. Offline Core Lexicon (built-in English & Bengali high-frequency words)
      try
      {
        List<Candidate> coreCands = CoreLexiconManager.instance(_context).queryPrefix(rawWord, 12);
        for (Candidate c : coreCands)
        {
          if (!bengaliMode && containsBengaliChar(c.word)) continue;
          rawCandidates.add(c);
        }
      }
      catch (Throwable ignored) {}

      // 5. Native Cdict dictionary (if loaded)
      if (dict != null)
      {
        try
        {
          Cdict.Result r = dict.find(subWord);
          if (r.found)
          {
            int f = Math.min(255, dict.freq(r.index) * 17);
            String dw = dict.word(r.index);
            if (bengaliMode || !containsBengaliChar(dw))
            {
              rawCandidates.add(new Candidate(dw, Candidate.Source.CDICT, f, 0, 1.0f));
            }
          }
          int[] suffixes = dict.suffixes(r, 10);
          for (int sIdx : suffixes)
          {
            String sw = dict.word(sIdx);
            if (!bengaliMode && containsBengaliChar(sw)) continue;
            int f = Math.min(255, dict.freq(sIdx) * 17);
            float ratio = (float) subWord.length() / (float) sw.length();
            rawCandidates.add(new Candidate(sw, Candidate.Source.CDICT, f, 0, ratio));
          }
          if (subWord.length() >= 3)
          {
            int[] dist = dict.distance(subWord, 1, 6);
            for (int dIdx : dist)
            {
              String dw = dict.word(dIdx);
              if (!bengaliMode && containsBengaliChar(dw)) continue;
              int f = Math.min(255, dict.freq(dIdx) * 17);
              rawCandidates.add(new Candidate(dw, Candidate.Source.TYPO_CORRECTION, f, 1, 0.8f));
            }
          }
        }
        catch (Throwable ignored) {}
      }

      // 6. External downloaded/imported dictionaries (frequency-aware)
      if (_context != null)
      {
        try
        {
          typodev.keyboard.dict.ExternalDictionaryManager ext =
              typodev.keyboard.dict.ExternalDictionaryManager.instance(_context);
          List<Candidate> extCands = ext.queryCandidates(rawWord, 10);
          for (Candidate c : extCands)
          {
            if (!bengaliMode && containsBengaliChar(c.word)) continue;
            rawCandidates.add(c);
          }

          if (!rawWord.equals(subWord))
          {
            List<Candidate> subExtCands = ext.queryCandidates(subWord, 6);
            for (Candidate c : subExtCands)
            {
              if (!bengaliMode && containsBengaliChar(c.word)) continue;
              rawCandidates.add(c);
            }
          }
        }
        catch (Throwable ignored) {}
      }

      // 7. Banglish-to-Bangla Transliteration Candidate Generation (ONLY IN BENGALI MODE)
      if (bengaliMode && BanglishEngine.isLatinOnly(rawWord) && rawWord.length() >= 2)
      {
        try
        {
          List<Candidate> bnCands = BanglishEngine.instance().generateCandidates(rawWord, 5, _context);
          for (Candidate bc : bnCands)
          {
            if (bc != null)
            {
              // In non-Avro mode, Banglish candidates are tap-to-select, not forced on Spacebar
              if (bc.source == Candidate.Source.AUTOCORRECT)
              {
                bc.source = Candidate.Source.BANGLISH;
              }
              rawCandidates.add(bc);
            }
          }
        }
        catch (Throwable ignored) {}
      }

      // 8. Levenshtein Typo Corrections from Core Lexicon
      if (rawWord.length() >= 3)
      {
        try
        {
          List<Candidate> coreTypos = CoreLexiconManager.instance(_context).queryTypoCorrections(rawWord, 4);
          for (Candidate c : coreTypos)
          {
            if (!bengaliMode && containsBengaliChar(c.word)) continue;
            rawCandidates.add(c);
          }
        }
        catch (Throwable ignored) {}
      }
      }

      // 9. Context Collocation & Predictive Boost from preceding words in sentence
      // Skip in Avro/Banglish mode: NextWordPredictor is English-trained and adds noise for Bengali.
      if (!isAvroBanglish) {
        String priorText = calcBeforeStr;
        if (!priorText.isEmpty() && rawWord != null && !rawWord.isEmpty())
        {
          if (priorText.endsWith(rawWord))
          {
            priorText = priorText.substring(0, priorText.length() - rawWord.length());
          }
        }
        if (priorText.isEmpty() && _last_word != null && !_last_word.equalsIgnoreCase(rawWord))
        {
          priorText = _last_word + " ";
        }

        if (!priorText.trim().isEmpty())
        {
          try
          {
            List<String> expectedNextWords = NextWordPredictor.instance(_context).predictFromSentence(priorText, 16);
            if (expectedNextWords != null && !expectedNextWords.isEmpty())
            {
              String lowerRaw = rawWord.toLowerCase(Locale.ROOT);
              for (int predIdx = 0; predIdx < expectedNextWords.size(); predIdx++)
              {
                String pred = expectedNextWords.get(predIdx);
                if (pred == null || pred.isEmpty()) continue;
                if (!bengaliMode && containsBengaliChar(pred)) continue;

                String lowerPred = pred.toLowerCase(Locale.ROOT);
                boolean matchesPrefix = lowerPred.startsWith(lowerRaw);
                if (matchesPrefix)
                {
                  float ctxScore = Math.max(0.5f, 1.0f - (predIdx * 0.05f));
                  int freqBoost = Math.max(200, 255 - (predIdx * 2));
                  boolean found = false;
                  for (Candidate c : rawCandidates)
                  {
                    if (c.word.equalsIgnoreCase(pred))
                    {
                      c.source = Candidate.Source.AUTOCORRECT;
                      c.contextScore = Math.max(c.contextScore, ctxScore);
                      c.frequency = Math.max(c.frequency, freqBoost);
                      found = true;
                      break;
                    }
                  }
                  if (!found)
                  {
                    float ratio = (float)lowerRaw.length() / (float)pred.length();
                    rawCandidates.add(new Candidate(pred, Candidate.Source.AUTOCORRECT, freqBoost, 0, ratio, ctxScore));
                  }
                }
              }
            }
          }
          catch (Throwable ignored) {}
        }
      } // end: !isAvroBanglish NextWordPredictor block

      // 10. Filter blocked suggestions, apply user rejection/recency stats, and enforce strict English mode
      // Cache reference to avoid repeated singleton lookup in tight loop
      BlockedSuggestionsStore blockedStore = BlockedSuggestionsStore.instance(_context);
      UserVocabularyStore userVocabStore = (_context != null) ? UserVocabularyStore.instance(_context) : null;
      List<Candidate> candidatesToRank = new ArrayList<>(rawCandidates.size());
      for (Candidate c : rawCandidates)
      {
        if (c != null && c.word != null)
        {
          if (!_clipboardShortcutTexts.contains(c.word)
              && c.source != Candidate.Source.SNIPPET
              && UserVocabularyStore.isCorruptedMixedToken(c.word))
            continue;
          if (!bengaliMode && containsBengaliChar(c.word) && !_clipboardShortcutTexts.contains(c.word))
            continue;
          if (blockedStore.isBlocked(c.word))
            continue;
          if (userVocabStore != null)
          {
            c.rejectionPenalty = Math.max(c.rejectionPenalty, userVocabStore.getRejectionPenalty(c.word));
            c.recencyScore = Math.max(c.recencyScore, userVocabStore.getRecencyBoost(c.word));
          }
          candidatesToRank.add(c);
        }
      }

      // 11. Composite Scoring & Ranking
      List<Candidate> ranked = CandidateRanker.rank(candidatesToRank, MAX_COUNT);

      // 12. Autocorrect Evaluation
      should_autocorrect = false;
      top_candidate = null;
      if (!ranked.isEmpty())
      {
        top_candidate = ranked.get(0);
        Candidate second = ranked.size() > 1 ? ranked.get(1) : null;

        if (_clipboardShortcutTexts.contains(top_candidate.word)) {
          should_autocorrect = false;
        }
        else if (isAvroBanglish && top_candidate != null && BanglishEngine.isBengaliScript(top_candidate.word))
        {
          should_autocorrect = (top_candidate.rejectionPenalty <= 0.2f);
        }
        else
        {
          if (_config != null && !_config.space_bar_auto_complete)
          {
            should_autocorrect = false;
          }
          else
          {
            boolean isWordValid = CoreLexiconManager.instance(_context).containsWord(rawWord);
            if (!isWordValid && _context != null)
            {
              isWordValid = UserVocabularyStore.instance(_context).containsWord(rawWord)
                  || typodev.keyboard.dict.ExternalDictionaryManager.instance(_context).containsWord(rawWord);
            }
            if (!isWordValid && dict != null)
            {
              isWordValid = dict.find(subWord).found;
            }

            boolean isProtected = (_context != null && UserVocabularyStore.instance(_context).isProtectedWord(rawWord));

            should_autocorrect = AutocorrectDecision.shouldAutocorrect(
                rawWord, top_candidate, second, isWordValid, isProtected, AutocorrectDecision.Sensitivity.BALANCED);
          }
        }
      }

      // 13. Populate Suggestions Array
      _isAvroBanglishActive = isAvroBanglish;
      int i = 0;
      if (isAvroBanglish)
      {
        // Gboard / Ridmik style for Avro/Banglish:
        // Slot 0: Exact typed Latin word (e.g. "khoma")
        // Slot 1..N: Bengali transliteration candidates (e.g. "ক্ষমা", "খোমা", "খমা")
        suggestions[i++] = rawWord;
        for (Candidate c : ranked)
        {
          if (i >= MAX_COUNT) break;
          if (c.word.equalsIgnoreCase(rawWord)) continue;
          suggestions[i++] = c.word;
        }
        if (i == 1)
        {
          String fallbackBn = BanglishEngine.transliteratePhonetic(rawWord);
          if (fallbackBn != null && !fallbackBn.isEmpty() && !fallbackBn.equalsIgnoreCase(rawWord))
          {
            suggestions[i++] = fallbackBn;
          }
        }
      }
      else
      {
        for (Candidate c : ranked)
        {
          if (i >= MAX_COUNT) break;
          suggestions[i++] = c.word;
        }
      }
      count = i;

      if (first_char_upper)
        capitalize_results();
      emoji_suggestion = query_emoji(subWord);
      if (emoji_suggestion != null && blockedStore.isBlocked(emoji_suggestion))
      {
        emoji_suggestion = null;
      }

      // Trigger background Online/AI Transliteration for unknown or complex Banglish words
      if (isAvroBanglish && rawWord != null && rawWord.length() >= 3 && _context != null)
      {
        triggerOnlineBanglishFallback(rawWord);
      }

      return i;
    }
    catch (Exception e)
    {
      typodev.keyboard.Logs.exn("Suggestions", e);
      return 0;
    }
  }

  private boolean containsSuggestion(String word, int currentCount)
  {
    for (int k = 0; k < currentCount; k++)
    {
      if (suggestions[k] != null && suggestions[k].equalsIgnoreCase(word))
      {
        return true;
      }
    }
    return false;
  }

  private static boolean hasInternalUpperCase(String s)
  {
    if (s == null || s.length() <= 1) return false;
    for (int k = 1; k < s.length(); k++)
    {
      if (Character.isUpperCase(s.charAt(k))) return true;
    }
    return false;
  }

  void capitalize_results()
  {
    for (int i = 0; i < count; i++)
    {
      if (suggestions[i] != null && !suggestions[i].isEmpty())
      {
        String s = suggestions[i];
        if (_clipboardShortcutTexts.contains(s)) continue;
        // Do not capitalize tags, code snippets, URLs, or formulas
        if (s.startsWith("<") || s.contains("(") || s.contains(";") || s.contains(":") || s.contains("="))
        {
          continue;
        }
        // Do not clobber mixed-case brand/camelCase words like iPhone, eBay, macOS, GitHub, useState
        if (Character.isLowerCase(s.charAt(0)) && hasInternalUpperCase(s))
        {
          continue;
        }
        // Do not alter words that already have internal capitalization or apostrophes (e.g. I'm, Father's, 3ʳᵈ)
        if (s.startsWith("I'") || s.startsWith("i'"))
        {
          suggestions[i] = "I" + s.substring(1);
          continue;
        }
        suggestions[i] = typodev.keyboard.Utils.capitalize_string(s);
      }
    }
  }

  String query_emoji(String word)
  {
    Cdict dict = _config.emoji_dictionary;
    // Disable emoji suggestion for short words
    if (dict == null || word.length() < 3)
      return null;
    Cdict.Result r = dict.find(word);
    if (r.found)
      return dict.word(r.index);
    int[] s = dict.suffixes(r, 1);
    if (s.length > 0)
      return dict.word(s[0]);
    return null;
  }

  /** Apply the same substitutions that were used when building the
      dictionaries to find word aliases. This catches missing diacritics for
      example. */
  String apply_substitutions(String w)
  {
    StringBuilder b = new StringBuilder(w);
    int len = w.length();
    for (int i = 0; i < len; i++)
    {
      char r =
        ComposeKey.transform_char(ComposeKeyData.substitutions, b.charAt(i));
      if (r != 0) b.setCharAt(i, r);
    }
    return b.toString();
  }

  private android.os.Handler _onlineHandler = null;
  private Runnable _onlineDebounce = null;
  private long _onlineRequestSeq = 0;

  private android.os.Handler getOnlineHandler()
  {
    if (_onlineHandler == null)
    {
      try
      {
        android.os.Looper looper = android.os.Looper.getMainLooper();
        if (looper != null)
        {
          _onlineHandler = new android.os.Handler(looper);
        }
      }
      catch (Throwable ignored) {}
    }
    return _onlineHandler;
  }

  private void triggerOnlineBanglishFallback(final String rawWord)
  {
    final android.os.Handler handler = getOnlineHandler();
    if (handler == null) return;

    if (_onlineDebounce != null)
    {
      handler.removeCallbacks(_onlineDebounce);
    }
    final long reqSeq = ++_onlineRequestSeq;

    _onlineDebounce = new Runnable()
    {
      @Override
      public void run()
      {
        if (!_enabled || reqSeq != _onlineRequestSeq || verbatim_word == null || !verbatim_word.equalsIgnoreCase(rawWord))
        {
          return;
        }

        // If user already learned this locally, skip network request
        String learned = BanglishUserDictionary.instance(_context).getTopBengali(rawWord);
        if (learned != null)
        {
          return;
        }

        BanglishOnlineTransliterator.fetchTransliteration(rawWord, _context, new BanglishOnlineTransliterator.Callback()
        {
          @Override
          public void onSuccess(final String query, final List<String> results)
          {
            if (!_enabled || reqSeq != _onlineRequestSeq
                || verbatim_word == null || !verbatim_word.equalsIgnoreCase(query)
                || results == null || results.isEmpty())
            {
              return;
            }

            BlockedSuggestionsStore blockedStore = BlockedSuggestionsStore.instance(_context);
            boolean updated = false;
            for (String bn : results)
            {
              if (bn == null || bn.trim().isEmpty() || !BanglishEngine.isBengaliScript(bn)) continue;
              String cleanBn = bn.trim();
              if (blockedStore.isBlocked(cleanBn)) continue;
              boolean exists = false;
              for (int s = 0; s < count; s++)
              {
                if (cleanBn.equals(suggestions[s]))
                {
                  exists = true;
                  break;
                }
              }
              if (!exists && count < MAX_COUNT)
              {
                suggestions[count++] = cleanBn;
                updated = true;
              }
            }

            if (updated && _callback != null)
            {
              _callback.set_suggestions(Suggestions.this);
            }
          }

          @Override
          public void onError(String query, String error) {}
        });
      }
    };

    handler.postDelayed(_onlineDebounce, 220);
  }

  static final int[] NO_RESULTS = new int[0];

  public static interface Callback
  {
    public void set_suggestions(Suggestions suggestions);
    default CharSequence getTextBeforeCursor(int n, int flags) { return null; }
    default boolean isSelectionActive() { return false; }
  }
}
