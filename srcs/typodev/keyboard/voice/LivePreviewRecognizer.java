package typodev.keyboard.voice;

import android.annotation.TargetApi;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Instant word-by-word live preview while {@link CloudSpeechTranscriber} records continuous audio.
 * Audio frames are boosted gently from raw VOICE_RECOGNITION level and piped via Android 13+
 * EXTRA_AUDIO_SOURCE into Google's speech recognizer in dictation mode.
 */
@TargetApi(33)
public class LivePreviewRecognizer
{
  public interface Listener
  {
    /** Live preview text for the current voice session ("" clears). Main thread. */
    void onPreview(String text);
    /** The recognizer cannot take piped audio; caller should fall back. Main thread. */
    void onUnsupported();
  }

  private final Context _ctx;
  private final String _lang;
  private final Listener _listener;
  private final Handler _main = new Handler(Looper.getMainLooper());
  private final LinkedBlockingQueue<byte[]> _queue = new LinkedBlockingQueue<>(500);

  private volatile boolean _running;
  private volatile OutputStream _out;
  private ParcelFileDescriptor _readEnd;
  private SpeechRecognizer _rec;
  private Thread _writer;
  private int _generation;
  private int _failures;
  private boolean _gotAny;

  // Preview state (main thread only)
  private String _finals = "";
  private String _lastCommittedSegment = "";
  private String _stablePartial = "";
  private String _unstablePartial = "";

  public static boolean isSupported(Context ctx)
  {
    try
    {
      return android.os.Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isRecognitionAvailable(ctx);
    }
    catch (Throwable t) { return false; }
  }

  public LivePreviewRecognizer(Context ctx, String lang, Listener listener)
  {
    _ctx = ctx.getApplicationContext();
    _lang = lang == null ? "bn-BD" : lang;
    _listener = listener;
  }

  public boolean hasOutput() { return _gotAny; }

  /** Clean transcript containing only confirmed segments and stable words (never UNSTABLE_TEXT). */
  public String getStableTranscript()
  {
    String s = trimCumulativeOverlap(_finals, _stablePartial);
    return (_finals + (s.isEmpty() ? "" : (_finals.isEmpty() ? "" : " ") + s)).trim();
  }

  public void start()
  {
    _running = true;
    _writer = new Thread(new Runnable()
    {
      @Override public void run()
      {
        while (_running)
        {
          try
          {
            byte[] b = _queue.poll(200, TimeUnit.MILLISECONDS);
            OutputStream o = _out;
            if (b != null && o != null)
            {
              try { o.write(b); } catch (Throwable ignored) { /* session rotated */ }
            }
          }
          catch (InterruptedException e) { return; }
        }
      }
    }, "live-preview-writer");
    _writer.start();
    _main.post(new Runnable() { @Override public void run() { startSession(); } });
  }

  /** Capture thread: queues unclipped 1.0x 16-bit PCM frames (close speech stays distortion-free). */
  public void offer(short[] frame)
  {
    if (!_running || frame == null) return;
    byte[] b = new byte[frame.length * 2];
    for (int i = 0; i < frame.length; i++)
    {
      short s = frame[i];
      b[2 * i] = (byte) (s & 0xff);
      b[2 * i + 1] = (byte) ((s >> 8) & 0xff);
    }
    if (!_queue.offer(b))
    {
      _queue.poll();
      _queue.offer(b);
    }
  }

  public void shutdown()
  {
    _running = false;
    _main.post(new Runnable() { @Override public void run() { endSession(); } });
    if (_writer != null) _writer.interrupt();
  }

  public void clear()
  {
    _finals = "";
    _lastCommittedSegment = "";
    _stablePartial = "";
    _unstablePartial = "";
  }

  /**
   * User manually inserted Dari, Comma, Space or Enter mid-dictation: clear accumulated preview
   * text and rotate the recognizer pipe cleanly so speech after the manual key starts fresh.
   */
  public void resetForManualKey()
  {
    clear();
    _queue.clear();
    if (_running) startSession();
  }

  // ------------------------------------------------------------------ session

  private void startSession()
  {
    if (!_running) return;
    endSession();
    final int gen = ++_generation;
    try
    {
      ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
      _readEnd = pipe[0];
      // Keep up to 500 ms (25 frames) of recent audio across pause-restarts so the first word is never clipped.
      while (_queue.size() > 25) _queue.poll();
      _out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);

      _rec = SpeechRecognizer.createSpeechRecognizer(_ctx);
      _rec.setRecognitionListener(new RecognitionListener()
      {
        private boolean cur() { return gen == _generation && _running; }
        @Override public void onReadyForSpeech(Bundle p) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onEvent(int t, Bundle p) {}

        @Override public void onPartialResults(Bundle b)
        {
          if (!cur()) return;
          String stable = extractStable(b);
          String unstable = extractUnstable(b);
          if (stable == null && unstable == null) return;
          if (!_gotAny) Log.d("TypoVoice", "LivePreviewRecognizer got first partial");
          _gotAny = true;
          _failures = 0;
          _stablePartial = stable != null ? stable : "";
          _unstablePartial = unstable != null ? unstable : "";
          emit();
        }

        @Override public void onSegmentResults(Bundle b)
        {
          if (!cur()) return;
          addFinal(extractStable(b));
        }

        @Override public void onResults(Bundle b)
        {
          if (!cur()) return;
          addFinal(extractStable(b));
          restartSoon(gen, 40);
        }

        @Override public void onEndOfSegmentedSession()
        {
          if (!cur()) return;
          restartSoon(gen, 40);
        }

        @Override public void onError(int error)
        {
          if (!cur()) return;
          if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
          {
            // Discard low-confidence UNSTABLE_TEXT noise guesses; keep only genuinely stabilized words.
            _unstablePartial = "";
            if (!_stablePartial.trim().isEmpty())
            {
              addFinal(_stablePartial);
            }
            else
            {
              emit();
            }
            restartSoon(gen, 40);
            return;
          }
          if (!_gotAny && ++_failures >= 2)
          {
            Log.d("TypoVoice", "LivePreviewRecognizer unsupported err=" + error);
            _running = false;
            endSession();
            _listener.onUnsupported();
            return;
          }
          _unstablePartial = "";
          restartSoon(gen, 250);
        }
      });

      Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
      i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
      i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, _lang);
      i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, _lang);
      i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
      i.putExtra("android.speech.extra.PARTIAL_RESULTS", true);
      i.putExtra("android.speech.extra.DICTATION_MODE", true);
      i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
      i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
      if (VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(_ctx))
      {
        i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);
        i.putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true);
      }
      i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, _readEnd);
      i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
      i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
      i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000);
      i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
      i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, _ctx.getPackageName());
      _rec.startListening(i);
    }
    catch (Throwable t)
    {
      if (++_failures >= 2)
      {
        _running = false;
        endSession();
        _listener.onUnsupported();
      }
      else restartSoon(gen, 300);
    }
  }

  private void restartSoon(final int gen, long delay)
  {
    _main.postDelayed(new Runnable()
    {
      @Override public void run() { if (gen == _generation && _running) startSession(); }
    }, delay);
  }

  private void endSession()
  {
    OutputStream o = _out;
    _out = null;
    if (o != null) try { o.close(); } catch (Throwable ignored) {}
    if (_readEnd != null) try { _readEnd.close(); } catch (Throwable ignored) {}
    _readEnd = null;
    SpeechRecognizer r = _rec;
    _rec = null;
    if (r != null)
    {
      try { r.cancel(); } catch (Throwable ignored) {}
      try { r.destroy(); } catch (Throwable ignored) {}
    }
  }

  // ------------------------------------------------------------------ preview text

  private void addFinal(String t)
  {
    _stablePartial = "";
    _unstablePartial = "";
    if (t != null)
    {
      String clean = trimCumulativeOverlap(_finals, t.trim());
      if (!clean.isEmpty() && !clean.equals(_lastCommittedSegment))
      {
        _gotAny = true;
        _lastCommittedSegment = clean;
        _finals = (_finals + " " + clean).trim();
      }
    }
    emit();
  }

  private void emit()
  {
    String stable = trimCumulativeOverlap(_finals, _stablePartial);
    StringBuilder sb = new StringBuilder();
    if (!_finals.isEmpty()) sb.append(_finals);
    if (!stable.isEmpty())
    {
      if (sb.length() > 0) sb.append(' ');
      sb.append(stable);
    }
    if (!_unstablePartial.isEmpty() && !stable.endsWith(_unstablePartial))
    {
      if (sb.length() > 0) sb.append(' ');
      sb.append(_unstablePartial);
    }
    String preview = sb.toString().trim();
    if (!preview.isEmpty() || _finals.isEmpty())
    {
      _listener.onPreview(preview);
    }
  }

  /** Guard against recognizers that keep cumulative partials across segments. */
  private static String trimCumulativeOverlap(String finals, String candidate)
  {
    if (candidate == null) return "";
    String c = candidate.trim();
    if (c.isEmpty() || finals == null || finals.isEmpty()) return c;
    if (c.equals(finals)) return "";
    if (c.startsWith(finals + " ")) return c.substring(finals.length() + 1).trim();
    if (!finals.isEmpty() && c.equals(lastSegmentCheck(finals, c))) return "";
    return c;
  }

  private static String lastSegmentCheck(String finals, String c)
  {
    return finals.endsWith(" " + c) || finals.equals(c) ? c : "";
  }

  private static String extractStable(Bundle b)
  {
    if (b == null) return null;
    try
    {
      ArrayList<String> m = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (m != null && !m.isEmpty() && m.get(0) != null && !m.get(0).trim().isEmpty())
        return m.get(0).trim();
    }
    catch (Throwable ignored) {}
    try
    {
      ArrayList<CharSequence> cs = b.getCharSequenceArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (cs != null && !cs.isEmpty() && cs.get(0) != null && !cs.get(0).toString().trim().isEmpty())
        return cs.get(0).toString().trim();
    }
    catch (Throwable ignored) {}
    return null;
  }

  private static String extractUnstable(Bundle b)
  {
    if (b == null) return null;
    try
    {
      ArrayList<String> u = b.getStringArrayList("android.speech.extra.UNSTABLE_TEXT");
      if (u != null && !u.isEmpty() && u.get(0) != null && !u.get(0).trim().isEmpty())
        return u.get(0).trim();
      CharSequence cs = b.getCharSequence("android.speech.extra.UNSTABLE_TEXT");
      if (cs != null && !cs.toString().trim().isEmpty()) return cs.toString().trim();
    }
    catch (Throwable ignored) {}
    return null;
  }
}
