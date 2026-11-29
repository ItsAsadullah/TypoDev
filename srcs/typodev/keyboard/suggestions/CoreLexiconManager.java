package typodev.keyboard.suggestions;

import android.content.Context;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import typodev.keyboard.R;

/**
 * Built-in, 100% offline core lexicon manager for English and Bengali.
 * Provides instant suggestions out-of-the-box on fresh install without internet.
 */
public class CoreLexiconManager
{
  public static class WordEntry
  {
    public final String word;
    public final int frequency; // 1 to 255

    public WordEntry(String word, int frequency)
    {
      this.word = word;
      this.frequency = frequency;
    }
  }

  private static volatile CoreLexiconManager _instance;
  private static final int MAX_LEN_BUCKET = 32;

  private static final Comparator<WordEntry> WORD_COMPARATOR = new Comparator<WordEntry>()
  {
    @Override
    public int compare(WordEntry a, WordEntry b)
    {
      return a.word.compareToIgnoreCase(b.word);
    }
  };

  private static final Comparator<Candidate> FREQ_DESC_COMPARATOR = new Comparator<Candidate>()
  {
    @Override
    public int compare(Candidate a, Candidate b)
    {
      return Integer.compare(b.frequency, a.frequency);
    }
  };

  public static CoreLexiconManager instance(Context context)
  {
    CoreLexiconManager cur = _instance;
    if (cur != null && (cur._loadedFromResources || context == null))
    {
      return cur;
    }
    synchronized (CoreLexiconManager.class)
    {
      if (_instance == null)
      {
        _instance = new CoreLexiconManager(context != null ? context.getApplicationContext() : null);
      }
      else if (!_instance._loadedFromResources && context != null)
      {
        _instance.reloadWithContext(context.getApplicationContext());
      }
      return _instance;
    }
  }

  private final List<WordEntry> _englishWords = new ArrayList<>();
  private final List<WordEntry> _bengaliWords = new ArrayList<>();
  private volatile List<List<WordEntry>> _englishByLen = Collections.emptyList();
  private volatile List<List<WordEntry>> _bengaliByLen = Collections.emptyList();
  private volatile boolean _isLoaded = false;
  private volatile boolean _loadedFromResources = false;

  public CoreLexiconManager(Context context)
  {
    if (context != null)
    {
      loadLexicons(context);
    }
    else
    {
      loadEmbeddedFallback();
    }
  }

  private synchronized void reloadWithContext(Context context)
  {
    if (_loadedFromResources || context == null) return;
    List<WordEntry> enTmp = new ArrayList<>();
    List<WordEntry> bnTmp = new ArrayList<>();
    try
    {
      InputStream enIs = context.getResources().openRawResource(R.raw.core_lexicon_en);
      loadStream(enIs, enTmp);
      InputStream bnIs = context.getResources().openRawResource(R.raw.core_lexicon_bn);
      loadStream(bnIs, bnTmp);
      if (!enTmp.isEmpty() || !bnTmp.isEmpty())
      {
        sortLexicon(enTmp);
        sortLexicon(bnTmp);
        _englishWords.clear();
        _englishWords.addAll(enTmp);
        _bengaliWords.clear();
        _bengaliWords.addAll(bnTmp);
        _englishByLen = buildLengthBuckets(_englishWords);
        _bengaliByLen = buildLengthBuckets(_bengaliWords);
        _loadedFromResources = true;
        _isLoaded = true;
      }
    }
    catch (Exception ignored) {}
  }

  public boolean isLoaded()
  {
    return _isLoaded;
  }

  private void loadLexicons(Context context)
  {
    try
    {
      // Load English
      InputStream enIs = context.getResources().openRawResource(R.raw.core_lexicon_en);
      loadStream(enIs, _englishWords);

      // Load Bengali
      InputStream bnIs = context.getResources().openRawResource(R.raw.core_lexicon_bn);
      loadStream(bnIs, _bengaliWords);

      sortLexicon(_englishWords);
      sortLexicon(_bengaliWords);
      _englishByLen = buildLengthBuckets(_englishWords);
      _bengaliByLen = buildLengthBuckets(_bengaliWords);
      _loadedFromResources = true;
      _isLoaded = true;
    }
    catch (Exception e)
    {
      loadEmbeddedFallback();
    }
  }

  private void loadStream(InputStream is, List<WordEntry> dest)
  {
    try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8)))
    {
      String line;
      while ((line = br.readLine()) != null)
      {
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
        int tab = trimmed.indexOf('\t');
        if (tab > 0)
        {
          String w = trimmed.substring(0, tab).trim();
          int freq = 1;
          try
          {
            freq = Integer.parseInt(trimmed.substring(tab + 1).trim());
          }
          catch (Exception ignored) {}
          if (!w.isEmpty()) dest.add(new WordEntry(w, freq));
        }
        else
        {
          dest.add(new WordEntry(trimmed, 100));
        }
      }
    }
    catch (Exception ignored) {}
  }

  private void sortLexicon(List<WordEntry> list)
  {
    Collections.sort(list, WORD_COMPARATOR);
  }

  private static List<List<WordEntry>> buildLengthBuckets(List<WordEntry> words)
  {
    List<List<WordEntry>> buckets = new ArrayList<>(MAX_LEN_BUCKET + 1);
    for (int i = 0; i <= MAX_LEN_BUCKET; i++)
    {
      buckets.add(new ArrayList<WordEntry>());
    }
    for (int i = 0, n = words.size(); i < n; i++)
    {
      WordEntry e = words.get(i);
      int bucketIdx = Math.min(e.word.length(), MAX_LEN_BUCKET);
      buckets.get(bucketIdx).add(e);
    }
    return buckets;
  }

  private void loadEmbeddedFallback()
  {
    // Minimal fallback for JVM unit testing without Android resources
    String[] en = {
        "the:255", "be:254", "to:253", "of:252", "and:251", "a:250", "in:249", "that:248",
        "have:247", "it:246", "for:245", "not:244", "on:243", "with:242", "he:241",
        "as:240", "you:239", "do:238", "at:237", "this:236", "but:235", "his:234",
        "by:233", "from:232", "they:231", "we:230", "say:229", "her:228", "she:227",
        "what:226", "who:225", "which:224", "when:223", "where:222", "why:221",
        "hello:220", "keyboard:210", "typing:200", "termux:190", "developer:185",
        "android:180", "smart:170", "update:160", "download:150", "message:140",
        "father:220", "assignment:210", "knowledge:215", "mother:210", "brother:200",
        "computer:195", "programming:190", "software:185", "coding:180"
    };
    for (String s : en)
    {
      String[] p = s.split(":");
      _englishWords.add(new WordEntry(p[0], Integer.parseInt(p[1])));
    }

    String[] bn = {
        "আমি:255", "তুমি:254", "আমরা:253", "আপনি:252", "তিনি:251", "সে:250", "তারা:249",
        "আমার:248", "তোমার:247", "আমাদের:246", "আপনার:245", "ভালো:238", "আছি:237",
        "আছো:236", "আছেন:235", "ভালোবাসি:233", "ধন্যবাদ:231", "অনেক:230", "খুব:229",
        "সুন্দর:228", "কেমন:227", "কি:226", "কোথায়:225", "কখন:224", "কেন:223", "সবাই:219",
        "যা:245", "যে:244", "যদি:243", "যেমন:232", "যখন:230", "যাবে:220", "যাব:215",
        "গাড়ি:220", "বাড়ি:215", "বড়:210", "পড়া:205", "তাড়াতাড়ি:200", "ছেড়ে:195", "পাহাড়:190",
        "রাখা:225", "জেনে:224", "রেখেছি:220", "রাখব:218",
        "হবে:210", "হয়েছে:205", "করছি:200", "করব:195", "আর:240", "আরো:235", "কিন্তু:230",
        "বর্তমান:240", "বর্তমানে:238", "ক্ষমা:235", "কষ্ট:225", "শিক্ষা:235", "পরীক্ষা:235",
        "জ্ঞান:230", "শব্দ:225", "যুক্তাক্ষর:220", "ধর্ম:225", "কর্ম:225", "প্রথম:240", "সমস্যা:230"
    };
    for (String s : bn)
    {
      String[] p = s.split(":");
      _bengaliWords.add(new WordEntry(p[0], Integer.parseInt(p[1])));
    }

    sortLexicon(_englishWords);
    sortLexicon(_bengaliWords);
    _englishByLen = buildLengthBuckets(_englishWords);
    _bengaliByLen = buildLengthBuckets(_bengaliWords);
    _isLoaded = true;
  }

  /**
   * Fast prefix search returning Candidate objects with true frequencies.
   */
  public List<Candidate> queryPrefix(String prefix, int maxResults)
  {
    if (prefix == null || prefix.trim().isEmpty() || maxResults <= 0)
    {
      return Collections.emptyList();
    }

    String cleanPrefix = prefix.trim();
    boolean isBengali = BanglishEngine.isBengaliScript(cleanPrefix);
    List<WordEntry> list = isBengali ? _bengaliWords : _englishWords;

    if (list.isEmpty()) return Collections.emptyList();

    int len = list.size();
    int idx = Collections.binarySearch(list, new WordEntry(cleanPrefix, 0), WORD_COMPARATOR);

    if (idx < 0)
    {
      idx = -(idx + 1);
    }

    int pLen = cleanPrefix.length();
    List<Candidate> matches = new ArrayList<>(Math.min(maxResults * 2, 32));

    for (int i = idx; i < len && matches.size() < maxResults * 3; i++)
    {
      WordEntry entry = list.get(i);
      if (entry.word.regionMatches(true, 0, cleanPrefix, 0, pLen))
      {
        float ratio = (float) pLen / (float) entry.word.length();
        matches.add(new Candidate(entry.word, Candidate.Source.BUILTIN_MAIN, entry.frequency, 0, ratio));
      }
      else
      {
        break;
      }
    }

    // Sort matching prefix results by frequency descending
    Collections.sort(matches, FREQ_DESC_COMPARATOR);

    if (matches.size() > maxResults)
    {
      return matches.subList(0, maxResults);
    }
    return matches;
  }

  /**
   * Queries distance-1 edit typos from core lexicon for words length >= 3.
   */
  public List<Candidate> queryTypoCorrections(String word, int maxResults)
  {
    if (word == null || word.length() < 3 || maxResults <= 0)
    {
      return Collections.emptyList();
    }

    String clean = word.trim().toLowerCase(Locale.ROOT);
    int cleanLen = clean.length();
    boolean isBengali = BanglishEngine.isBengaliScript(clean);
    List<List<WordEntry>> buckets = isBengali ? _bengaliByLen : _englishByLen;

    List<Candidate> typos = new ArrayList<>();
    if (buckets != null && !buckets.isEmpty())
    {
      int minB = Math.max(1, Math.min(cleanLen - 1, MAX_LEN_BUCKET));
      int maxB = Math.min(cleanLen + 1, MAX_LEN_BUCKET);
      for (int b = minB; b <= maxB; b++)
      {
        List<WordEntry> bucket = buckets.get(b);
        for (int idx = 0, size = bucket.size(); idx < size; idx++)
        {
          WordEntry entry = bucket.get(idx);
          String dictWord = entry.word;
          int dictLen = dictWord.length();
          if (Math.abs(dictLen - cleanLen) > 1) continue;
          int dist = computeLevenshteinDistance1CaseInsensitive(clean, dictWord);
          if (dist == 1)
          {
            float ratio = (float) Math.min(cleanLen, dictLen) / (float) Math.max(cleanLen, dictLen);
            typos.add(new Candidate(dictWord, Candidate.Source.TYPO_CORRECTION, entry.frequency, 1, ratio));
          }
        }
      }
    }

    if (typos.isEmpty()) return Collections.emptyList();

    Collections.sort(typos, FREQ_DESC_COMPARATOR);

    if (typos.size() > maxResults)
    {
      return typos.subList(0, maxResults);
    }
    return typos;
  }

  /**
   * Fast check whether word exists in core lexicon.
   */
  public boolean containsWord(String word)
  {
    if (word == null || word.trim().isEmpty()) return false;
    String clean = word.trim();
    boolean isBengali = BanglishEngine.isBengaliScript(clean);
    List<WordEntry> list = isBengali ? _bengaliWords : _englishWords;

    return Collections.binarySearch(list, new WordEntry(clean, 0), WORD_COMPARATOR) >= 0;
  }

  /**
   * Ultra-fast check whether Damerau-Levenshtein distance is exactly 1 (or 0, or > 1).
   * Supports insertions, deletions, substitutions, and adjacent transpositions.
   */
  public static int computeLevenshteinDistance1(String s1, String s2)
  {
    return computeLevenshteinDistance1CaseInsensitive(
        s1.toLowerCase(Locale.ROOT), s2);
  }

  /**
   * Allocation-free case-insensitive Damerau-Levenshtein distance-1 check (s1 assumed lowercase).
   */
  private static int computeLevenshteinDistance1CaseInsensitive(String s1Lower, String s2)
  {
    int len1 = s1Lower.length();
    int len2 = s2.length();
    if (Math.abs(len1 - len2) > 1) return 2;

    if (len1 == len2)
    {
      int mismatch1 = -1;
      int mismatch2 = -1;
      int mismatches = 0;
      for (int k = 0; k < len1; k++)
      {
        if (s1Lower.charAt(k) != Character.toLowerCase(s2.charAt(k)))
        {
          mismatches++;
          if (mismatch1 == -1) mismatch1 = k;
          else if (mismatch2 == -1) mismatch2 = k;
          else return 2;
        }
      }
      if (mismatches == 0) return 0;
      if (mismatches == 1) return 1;
      if (mismatches == 2 && mismatch2 == mismatch1 + 1)
      {
        if (s1Lower.charAt(mismatch1) == Character.toLowerCase(s2.charAt(mismatch2))
            && s1Lower.charAt(mismatch2) == Character.toLowerCase(s2.charAt(mismatch1)))
        {
          return 1;
        }
      }
      return 2;
    }

    int i = 0;
    int j = 0;
    int diff = 0;

    while (i < len1 && j < len2)
    {
      if (s1Lower.charAt(i) != Character.toLowerCase(s2.charAt(j)))
      {
        diff++;
        if (diff > 1) return 2;
        if (len1 > len2) i++;
        else j++;
      }
      else
      {
        i++;
        j++;
      }
    }

    if (i < len1 || j < len2)
    {
      diff++;
    }

    return diff == 1 ? 1 : (diff == 0 ? 0 : 2);
  }
}
