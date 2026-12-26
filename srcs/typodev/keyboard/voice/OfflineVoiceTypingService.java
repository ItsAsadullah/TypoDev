package typodev.keyboard.voice;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.widget.Toast;
import android.view.inputmethod.InputConnection;
import java.util.ArrayList;
import typodev.keyboard.Keyboard2;

/**
 * Continuous high-performance voice typing service like Google Keyboard / Ridmik.
 * Features:
 * 1. Continuous listening that does NOT stop when user takes a breath or pauses.
 * 2. Real-time live composing text directly into the active editor field.
 * 3. Real-time audio RMS spectrum feedback for the microphone button.
 * 4. Inactivity watchdog that automatically finishes after 8 seconds of continuous silence.
 * 5. Manual toggle/stop support.
 */
public class OfflineVoiceTypingService
{
  private static SpeechRecognizer _speechRecognizer = null;
  private static boolean _isListening = false;
  private static String _lastPartialText = "";
  private static String _lastStablePartialText = "";
  private static String _lastRawPartialText = "";
  private static String _lastRawStablePartialText = "";
  private static final StringBuilder _sessionCommittedText = new StringBuilder();
  private static Keyboard2 _activeKeyboard = null;
  private static Context _appContext = null;
  private static InputConnection _activeInputConnection = null;
  private static long _activeInputSession;
  private static long _recognizerGeneration;
  private static Runnable _restartRunnable;

  private static Handler _handler = null;
  private static final long INACTIVITY_TIMEOUT_MS = 30000; // 30 seconds of continuous silence
  private static int _emptyTimeoutCount = 0;

  private static final Runnable _inactivityRunnable = new Runnable()
  {
    @Override
    public void run()
    {
      if (_isListening)
      {
        stopListening();
      }
    }
  };

  private static Handler getHandler()
  {
    if (_handler == null)
    {
      try
      {
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper != null)
        {
          _handler = new Handler(mainLooper);
        }
      }
      catch (Throwable ignored) {}
    }
    return _handler;
  }

  private static boolean isMainLooper()
  {
    try
    {
      Looper mainLooper = Looper.getMainLooper();
      return mainLooper == null || Looper.myLooper() == mainLooper;
    }
    catch (Throwable ignored)
    {
      return true;
    }
  }

  private static void postToMain(Runnable r)
  {
    Handler h = getHandler();
    if (h != null)
    {
      h.post(r);
    }
    else
    {
      r.run();
    }
  }

  private static void postDelayedToMain(Runnable r, long delayMillis)
  {
    Handler h = getHandler();
    if (h != null)
    {
      h.postDelayed(r, delayMillis);
    }
  }

  private static void removeCallbacksFromMain(Runnable r)
  {
    Handler h = getHandler();
    if (h != null)
    {
      h.removeCallbacks(r);
    }
  }

  public static boolean isListening()
  {
    return _isListening;
  }

  /** True while recording OR while finalizing/polishing the just-stopped recording. */
  public static boolean isBusy()
  {
    return _isListening || _cloud != null || _isFinalizingCloud;
  }

  private static void resetInactivityTimer()
  {
    removeCallbacksFromMain(_inactivityRunnable);
    if (_isListening)
    {
      postDelayedToMain(_inactivityRunnable, INACTIVITY_TIMEOUT_MS);
    }
  }

  public static void toggleListening(final Context context, final Keyboard2 keyboard)
  {
    if (!isMainLooper())
    {
      postToMain(new Runnable()
      {
        @Override
        public void run()
        {
          toggleListening(context, keyboard);
        }
      });
      return;
    }

    if (_isListening)
    {
      stopListening();
    }
    else if (_cloud != null || _isFinalizingCloud)
    {
      // Still waiting for the just-finished cloud transcription / AI polish; don't drop it on an accidental tap.
      if (context != null)
        Toast.makeText(context, "⏳ আগের কথা প্রসেস হচ্ছে, একটু অপেক্ষা করুন…", Toast.LENGTH_SHORT).show();
    }
    else
    {
      startListening(context, keyboard);
    }
  }

  public static boolean isNetworkConnected(Context context)
  {
    try
    {
      ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
      if (cm != null)
      {
        NetworkInfo net = cm.getActiveNetworkInfo();
        return net != null && net.isConnected();
      }
    }
    catch (Throwable ignored) {}
    return false;
  }

  public static void startListening(final Context context, final Keyboard2 keyboard)
  {
    if (!isMainLooper())
    {
      postToMain(new Runnable()
      {
        @Override
        public void run()
        {
          startListening(context, keyboard);
        }
      });
      return;
    }

    if (context == null || keyboard == null) return;
    cancelListening();
    if (keyboard.getKeyEventHandler() != null)
    {
      try
      {
        keyboard.getKeyEventHandler().commitAvroComposing();
      }
      catch (Throwable ignored) {}
    }
    _appContext = context.getApplicationContext();
    _activeKeyboard = keyboard;
    _activeInputConnection = keyboard.getCurrentInputConnection();
    _activeInputSession = keyboard.getInputSessionId();
    _lastPartialText = "";
    _lastStablePartialText = "";
    _lastRawPartialText = "";
    _lastRawStablePartialText = "";
    _sessionCommittedText.setLength(0);
    _emptyTimeoutCount = 0;
    _isListening = true;
    muteBeeps(context);
    _unpolished.setLength(0);
    _cloudRawBuffer.setLength(0);
    _polishContext = "";
    _stopLockedAnchor = "";
    _isFinalizingCloud = false;

    // 1. Check microphone permission
    if (context != null && context.checkCallingOrSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
    {
      VoicePermissionActivity.requestVoicePermission(context, keyboard);
      _isListening = false;
      unmuteBeeps();
      _activeKeyboard = null;
      _activeInputConnection = null;
      return;
    }

    // Preferred: gap-free cloud dictation when an API key is configured.
    if (CloudSpeechTranscriber.isAvailable(context))
    {
      startCloud(context, keyboard);
      resetInactivityTimer();
      return;
    }

    // 2. Check SpeechRecognizer availability
    if (context != null && !SpeechRecognizer.isRecognitionAvailable(context))
    {
      Toast.makeText(context, "স্পিচ রিকগনিশন সার্ভিস পাওয়া যায়নি। Google Speech Services সক্রিয় করুন।", Toast.LENGTH_LONG).show();
      _isListening = false;
      unmuteBeeps();
      _activeKeyboard = null;
      _activeInputConnection = null;
      if (keyboard != null && keyboard.getCandidatesView() != null)
      {
        keyboard.getCandidatesView().onVoiceListeningStopped();
      }
      return;
    }

    if (keyboard != null && keyboard.getCandidatesView() != null)
    {
      keyboard.getCandidatesView().onVoiceListeningStarted();
    }

    startRecognizerInternal(context);
    resetInactivityTimer();
  }

  private static Intent createSpeechIntent(Keyboard2 keyboard, Context context)
  {
    String langCode = (keyboard != null) ? keyboard.getCurrentLanguageCode() : "bn-BD";
    Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, langCode);
    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langCode);
    intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
    intent.putExtra("android.speech.extra.PARTIAL_RESULTS", true);
    intent.putExtra("android.speech.extra.DICTATION_MODE", true);
    intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5);
    // Tolerate natural pauses so sentences are not cut mid-thought (better accuracy/context).
    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
    // Android 13+: one long continuous session that reports each sentence as a segment, so the
    // recognizer never restarts between sentences (no beeps, no dropped words).
    if (android.os.Build.VERSION.SDK_INT >= 33 && !_segmentedDisabled)
    {
      intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,
          RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS);
      intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10L * 60 * 1000);
      _segmentedActive = true;
    }
    else
    {
      _segmentedActive = false;
    }
    if (android.os.Build.VERSION.SDK_INT >= 33
        && VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(context)) {
      intent.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);
      intent.putExtra(RecognizerIntent.EXTRA_HIDE_PARTIAL_TRAILING_PUNCTUATION, true);
    }
    if (context != null)
    {
      intent.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
    }
    return intent;
  }

  private static String extractStableTextFromBundle(Bundle bundle)
  {
    if (bundle == null) return null;

    // 1. Standard RESULTS_RECOGNITION ArrayList<String>
    try
    {
      ArrayList<String> matches = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (matches != null && !matches.isEmpty())
      {
        String first = matches.get(0);
        if (first != null && !first.trim().isEmpty())
        {
          return first.trim();
        }
      }
    }
    catch (Throwable ignored) {}

    // 2. RESULTS_RECOGNITION CharSequenceArrayList
    try
    {
      ArrayList<CharSequence> cseqList = bundle.getCharSequenceArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
      if (cseqList != null && !cseqList.isEmpty())
      {
        CharSequence first = cseqList.get(0);
        if (first != null && !first.toString().trim().isEmpty())
        {
          return first.toString().trim();
        }
      }
    }
    catch (Throwable ignored) {}

    // 3. RESULTS_RECOGNITION String[]
    try
    {
      String[] strArray = bundle.getStringArray(SpeechRecognizer.RESULTS_RECOGNITION);
      if (strArray != null && strArray.length > 0 && strArray[0] != null && !strArray[0].trim().isEmpty())
      {
        return strArray[0].trim();
      }
    }
    catch (Throwable ignored) {}

    return null;
  }

  private static String extractUnstableTextFromBundle(Bundle bundle)
  {
    if (bundle == null) return null;
    try
    {
      ArrayList<String> unstable = bundle.getStringArrayList("android.speech.extra.UNSTABLE_TEXT");
      if (unstable != null && !unstable.isEmpty())
      {
        String first = unstable.get(0);
        if (first != null && !first.trim().isEmpty())
        {
          return first.trim();
        }
      }
      CharSequence cs = bundle.getCharSequence("android.speech.extra.UNSTABLE_TEXT");
      if (cs != null && !cs.toString().trim().isEmpty())
      {
        return cs.toString().trim();
      }
    }
    catch (Throwable ignored) {}
    return null;
  }

  private static String extractTextFromBundle(Bundle bundle)
  {
    return extractTextFromBundle(bundle, true);
  }

  private static String extractTextFromBundle(Bundle bundle, boolean includeUnstable)
  {
    if (bundle == null) return null;
    String stable = extractStableTextFromBundle(bundle);
    if (!includeUnstable)
    {
      return stable;
    }
    String unstable = extractUnstableTextFromBundle(bundle);
    if (stable != null && !stable.isEmpty() && unstable != null && !unstable.isEmpty())
    {
      if (stable.endsWith(unstable)) return stable;
      return stable + " " + unstable;
    }
    if (stable != null && !stable.isEmpty()) return stable;
    return unstable;
  }

  private static void startRecognizerInternal(final Context context)
  {
    if (!_isListening) return;

    destroyRecognizer();

    try
    {
      _speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context);
    }
    catch (Exception e)
    {
      _speechRecognizer = null;
    }

    if (_speechRecognizer == null)
    {
      Toast.makeText(context, "SpeechRecognizer চালু করা সম্ভব হয়নি", Toast.LENGTH_SHORT).show();
      stopListening();
      return;
    }

    final long generation = _recognizerGeneration;
    _speechRecognizer.setRecognitionListener(new RecognitionListener()
    {
      private boolean isCurrent()
      {
        return generation == _recognizerGeneration && isCurrentInput();
      }

      @Override
      public void onReadyForSpeech(Bundle params)
      {
        if (!isCurrent()) return;
        resetInactivityTimer();
        if (_activeKeyboard != null && _activeKeyboard.getCandidatesView() != null)
        {
          _activeKeyboard.getCandidatesView().onVoiceReadyForSpeech();
        }
      }

      @Override
      public void onBeginningOfSpeech()
      {
        if (!isCurrent()) return;
        _emptyTimeoutCount = 0;
        resetInactivityTimer();
      }

      @Override
      public void onRmsChanged(float rmsdB)
      {
        if (!isCurrent()) return;
        if (rmsdB > 3.5f)
        {
          resetInactivityTimer();
        }
        if (_isListening && _activeKeyboard != null && _activeKeyboard.getCandidatesView() != null)
        {
          _activeKeyboard.getCandidatesView().onVoiceRmsChanged(rmsdB);
        }
      }

      @Override
      public void onBufferReceived(byte[] buffer) {}

      @Override
      public void onEndOfSpeech() {}

      @Override
      public void onPartialResults(Bundle partialResults)
      {
        if (!isCurrent()) return;
        if (partialResults != null && _isListening)
        {
          String langCode = (_activeKeyboard != null) ? _activeKeyboard.getCurrentLanguageCode() : "bn-BD";
          String stable = extractStableTextFromBundle(partialResults);
          if (stable != null && !stable.trim().isEmpty())
          {
            _lastRawStablePartialText = stable.trim();
            _lastStablePartialText = VoicePunctuationHelper.applyVoiceCommands(_appContext, stable, langCode);
          }
          String text = extractTextFromBundle(partialResults, true);
          if (text != null && !text.trim().isEmpty())
          {
            _emptyTimeoutCount = 0;
            resetInactivityTimer();
            _lastRawPartialText = text.trim();
            String processed = VoicePunctuationHelper.applyVoiceCommands(_appContext, text, langCode);
            _lastPartialText = processed;
            // Real-time live update into the editor field as composing text
            if (_activeKeyboard != null)
            {
              _activeKeyboard.setVoiceComposingText(processed);
              // Real-time live visual candidate bar feedback
              if (_activeKeyboard.getCandidatesView() != null)
              {
                _activeKeyboard.getCandidatesView().onVoicePartialResult(processed);
              }
            }
          }
        }
      }

      @Override
      public void onResults(Bundle results)
      {
        if (!isCurrent()) return;
        commitFinal(results);
        // Fast ultra-low-latency restart so following speech is never dropped
        fastRestartListening();
      }

      @Override
      public void onSegmentResults(Bundle segmentResults)
      {
        if (!isCurrent()) return;
        _gotSegment = true;
        commitFinal(segmentResults);
      }

      @Override
      public void onEndOfSegmentedSession()
      {
        if (!isCurrent()) return;
        fastRestartListening();
      }

      @Override
      public void onError(int error)
      {
        if (!isCurrent()) return;
        if (_segmentedActive && !_gotSegment && error != SpeechRecognizer.ERROR_NO_MATCH
            && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        {
          _segmentedDisabled = true; // recognizer may not support segmented sessions
        }

        switch (error)
        {
          case SpeechRecognizer.ERROR_NO_MATCH:
          case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
            // Natural pause in speech: commit any existing partial text and resume listening fast
            String fallbackText = !_lastRawStablePartialText.trim().isEmpty()
                ? _lastRawStablePartialText
                : (!_lastRawPartialText.trim().isEmpty()
                    ? _lastRawPartialText
                    : (!_lastStablePartialText.trim().isEmpty() ? _lastStablePartialText : _lastPartialText));
            if (!fallbackText.trim().isEmpty() && _activeKeyboard != null)
            {
              _emptyTimeoutCount = 0;
              resetInactivityTimer();
              String langCode = _activeKeyboard.getCurrentLanguageCode();
              String processed = VoicePunctuationHelper.applyVoiceCommands(_appContext, fallbackText, langCode);
              if (VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(_appContext))
              {
                processed = VoicePunctuationHelper.applyInstantFormatting(processed, langCode);
              }
              _activeKeyboard.commitVoiceSegment(processed);
              if (_activeKeyboard.getCandidatesView() != null)
              {
                _activeKeyboard.getCandidatesView().onVoiceResult(processed);
              }
              if (_sessionCommittedText.length() > 0)
              {
                _sessionCommittedText.append(" ");
              }
              _sessionCommittedText.append(processed);
              _lastPartialText = "";
              _lastStablePartialText = "";
              _lastRawPartialText = "";
              _lastRawStablePartialText = "";
              fastRestartListening();
            }
            else
            {
              if (_activeInputConnection != null)
              {
                try { _activeInputConnection.finishComposingText(); } catch (Throwable ignored) {}
              }
              _emptyTimeoutCount++;
              if (_emptyTimeoutCount >= 6)
              {
                stopListening();
              }
              else
              {
                fastRestartListening();
              }
            }
            break;

          case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
            postDelayedToMain(new Runnable()
            {
              @Override
              public void run()
              {
                if (generation == _recognizerGeneration && isCurrentInput() && _isListening)
                {
                  fastRestartListening();
                }
              }
            }, 400);
            break;

          case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
            Toast.makeText(context, "মাইক্রোফোন অনুমতি প্রয়োজন", Toast.LENGTH_SHORT).show();
            VoicePermissionActivity.requestVoicePermission(context, _activeKeyboard);
            stopListening();
            break;

          case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
          case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
            Toast.makeText(context, typodev.keyboard.R.string.voice_language_unavailable,
                Toast.LENGTH_LONG).show();
            stopListening();
            break;

          case SpeechRecognizer.ERROR_NETWORK:
          case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
            if (!isNetworkConnected(context))
            {
              Toast.makeText(context, "ভয়েস টাইপিংয়ের জন্য ইন্টারনেট সংযোগ প্রয়োজন", Toast.LENGTH_SHORT).show();
              stopListening();
            }
            else
            {
              fastRestartListening();
            }
            break;

          case SpeechRecognizer.ERROR_CLIENT:
            // Recover gracefully if still listening so transient client state does not kill the mic
            if (_isListening && isCurrent())
            {
              postDelayedToMain(new Runnable()
              {
                @Override
                public void run()
                {
                  if (generation == _recognizerGeneration && isCurrentInput() && _isListening && _appContext != null)
                  {
                    startRecognizerInternal(_appContext);
                  }
                }
              }, 400);
            }
            break;

          default:
            fastRestartListening();
            break;
        }
      }

      @Override
      public void onEvent(int eventType, Bundle params) {}
    });

    try
    {
      Intent intent = createSpeechIntent(_activeKeyboard, context);
      _gotSegment = false;
      _speechRecognizer.startListening(intent);
    }
    catch (Exception e)
    {
      destroyRecognizer();
      fastRestartListening();
    }
  }

  private static void commitFinal(Bundle results)
  {


        String recognizedText = extractTextFromBundle(results, false);
        if (recognizedText == null || recognizedText.trim().isEmpty())
        {
          recognizedText = !_lastRawStablePartialText.trim().isEmpty()
              ? _lastRawStablePartialText
              : (!_lastRawPartialText.trim().isEmpty()
                  ? _lastRawPartialText
                  : (!_lastStablePartialText.trim().isEmpty() ? _lastStablePartialText : _lastPartialText));
        }

        if (recognizedText != null && !recognizedText.trim().isEmpty())
        {
          _emptyTimeoutCount = 0;
          resetInactivityTimer();
          String langCode = (_activeKeyboard != null) ? _activeKeyboard.getCurrentLanguageCode() : "bn-BD";
          String processed = VoicePunctuationHelper.applyVoiceCommands(_appContext, recognizedText, langCode);
          if (VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(_appContext))
          {
            processed = VoicePunctuationHelper.applyInstantFormatting(processed, langCode);
          }
          processed = VoicePunctuationHelper.applyNumberedDigits(processed);
          if (_activeKeyboard != null)
          {
            _activeKeyboard.commitVoiceSegment(processed);
            if (_activeKeyboard.getCandidatesView() != null)
            {
              _activeKeyboard.getCandidatesView().onVoiceResult(processed);
            }
          }
          if (_sessionCommittedText.length() > 0)
          {
            _sessionCommittedText.append(" ");
          }
          _sessionCommittedText.append(processed);
          _lastPartialText = "";
          _lastStablePartialText = "";
          _lastRawPartialText = "";
          _lastRawStablePartialText = "";
        }

  }


  private static void fastRestartListening()
  {
    if (!_isListening) return;
    if (_restartRunnable != null)
    {
      removeCallbacksFromMain(_restartRunnable);
      _restartRunnable = null;
    }

    final long generation = _recognizerGeneration;
    _restartRunnable = new Runnable()
    {
      @Override
      public void run()
      {
        _restartRunnable = null;
        if (generation != _recognizerGeneration || !isCurrentInput() || !_isListening) return;

        // Reuse the live recognizer: no re-bind gap, so fast speech is not lost.
        if (_speechRecognizer != null && _activeKeyboard != null && _appContext != null)
        {
          try
          {
            _speechRecognizer.startListening(createSpeechIntent(_activeKeyboard, _appContext));
            return;
          }
          catch (Throwable t) { /* fall back to clean recreation */ }
        }
        if (_appContext != null)
        {
          startRecognizerInternal(_appContext);
        }
      }
    };
    postDelayedToMain(_restartRunnable, 40);
  }

  private static boolean isCurrentInput()
  {
    return _isListening && _activeKeyboard != null
        && _activeInputSession == _activeKeyboard.getInputSessionId()
        && _activeInputConnection == _activeKeyboard.getCurrentInputConnection();
  }

  /** End an editor lifecycle without inserting unfinished speech into a new field. */
  public static void cancelListening()
  {
    if (!isMainLooper())
    {
      postToMain(new Runnable() { @Override public void run() { cancelListening(); } });
      return;
    }
    VoicePermissionActivity.cancelPendingRequest();
    ++_finalizingGeneration;
    boolean hadActiveVoice = _isListening || _cloud != null || _isFinalizingCloud;
    InputConnection connToClear = _activeInputConnection != null ? _activeInputConnection : _finalizingIc;
    _isFinalizingCloud = false;
    _finalizingIc = null;
    unmuteBeeps();
    if (_cloud != null)
    {
      if (_preview != null) { _preview.shutdown(); _preview = null; }
      _cloud.cancel();
      _cloud = null;
      _isListening = false;
      removeCallbacksFromMain(_inactivityRunnable);
    }
    _cloudRawBuffer.setLength(0);
    _stopLockedAnchor = "";
    if (hadActiveVoice && connToClear != null)
    {
      try
      {
        connToClear.setComposingText("", 1);
        connToClear.finishComposingText();
      }
      catch (Throwable ignored) {}
    }
    _lastPartialText = "";
    _lastStablePartialText = "";
    _lastRawPartialText = "";
    _lastRawStablePartialText = "";
    _sessionCommittedText.setLength(0);
    stopListening();
  }

  public static void stopListening()
  {
    if (!isMainLooper())
    {
      postToMain(new Runnable()
      {
        @Override
        public void run()
        {
          stopListening();
        }
      });
      return;
    }

    if (_cloud != null && _isListening)
    {
      stopCloud();
      return;
    }

    boolean currentInput = isCurrentInput();
    _isListening = false;
    unmuteBeeps();
    _emptyTimeoutCount = 0;
    removeCallbacksFromMain(_inactivityRunnable);
    if (_restartRunnable != null)
    {
      removeCallbacksFromMain(_restartRunnable);
      _restartRunnable = null;
    }

    if (_speechRecognizer != null)
    {
      try
      {
        _speechRecognizer.stopListening();
      }
      catch (Exception ignored) {}
    }

    Keyboard2 kb = _activeKeyboard;
    Context ctx = _appContext;

    // Commit any uncommitted partial segment using raw text so voice commands aren't double-applied
    String pendingPartial = !_lastRawStablePartialText.trim().isEmpty()
        ? _lastRawStablePartialText
        : (!_lastRawPartialText.trim().isEmpty()
            ? _lastRawPartialText
            : (!_lastStablePartialText.trim().isEmpty()
                ? _lastStablePartialText
                : _lastPartialText));
    if (currentInput && !pendingPartial.trim().isEmpty() && kb != null)
    {
      String langCode = kb.getCurrentLanguageCode();
      String processed = VoicePunctuationHelper.applyVoiceCommands(ctx, pendingPartial, langCode);
      if (VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(ctx))
      {
        processed = VoicePunctuationHelper.applyInstantFormatting(processed, langCode);
      }
      kb.commitVoiceSegment(processed);
      if (_sessionCommittedText.length() > 0)
      {
        _sessionCommittedText.append(" ");
      }
      _sessionCommittedText.append(processed);
      _lastPartialText = "";
      _lastStablePartialText = "";
      _lastRawPartialText = "";
      _lastRawStablePartialText = "";
    }

    destroyRecognizer();

    if (kb != null)
    {
      if (currentInput)
      {
        kb.finishVoiceTyping();
      }
      else if (kb.getCandidatesView() != null)
      {
        kb.getCandidatesView().onVoiceListeningStopped();
      }
    }

    final String sessionText = _sessionCommittedText.toString().trim();
    _sessionCommittedText.setLength(0);

    if (currentInput && !sessionText.isEmpty() && kb != null && ctx != null)
    {
      final String langCode = kb.getCurrentLanguageCode();
      String currentText = sessionText;
      if (VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(ctx))
      {
        String instant = VoicePunctuationHelper.applyInstantFormatting(sessionText, langCode);
        if (!instant.equals(sessionText) && kb.replaceVoiceSessionText(sessionText, instant))
          currentText = instant;
      }
      VoicePunctuationHelper.processAiPunctuation(ctx, kb, currentText, langCode);
    }
    _unpolished.setLength(0);
    _polishContext = "";

    _activeKeyboard = null;
    _activeInputConnection = null;
    _appContext = null;
    _lastPartialText = "";
    _lastStablePartialText = "";
    _lastRawPartialText = "";
    _lastRawStablePartialText = "";
  }

  private static CloudSpeechTranscriber _cloud = null;
  private static boolean _segmentedActive = false;
  private static boolean _segmentedDisabled = false;
  private static boolean _gotSegment = false;

  /** True while the recognizer is showing not-yet-final words as composing text. */
  public static boolean hasLivePartial()
  {
    return (_isListening || _isFinalizingCloud) && !_lastRawPartialText.isEmpty();
  }

  private static final StringBuilder _unpolished = new StringBuilder();
  private static final StringBuilder _cloudRawBuffer = new StringBuilder();
  private static String _polishContext = "";
  private static String _stopLockedAnchor = "";
  private static boolean _isFinalizingCloud = false;
  private static long _finalizingGeneration = 0;
  private static InputConnection _finalizingIc = null;

  /**
   * Choose the best primary transcript and secondary cross-check reference.
   * For Bengali, Google's dictation recognizer is far more accurate on Bangladeshi words, suffixes
   * and numbers than Whisper, so Google leads whenever available while Whisper serves as pause-gap backup.
   */
  private static String[] selectPrimaryAndBackup(String lang, String googleText, String whisperText, String anchorFallback)
  {
    String g = googleText == null ? "" : googleText.trim();
    String w = whisperText == null ? "" : whisperText.trim();
    String a = anchorFallback == null ? "" : anchorFallback.trim();
    boolean isBn = lang != null && lang.toLowerCase(java.util.Locale.ROOT).startsWith("bn");
    if (isBn && !g.isEmpty())
    {
      int gw = g.split("\\s+").length;
      int ww = w.isEmpty() ? 0 : w.split("\\s+").length;
      if (w.isEmpty() || ww <= Math.ceil(gw * 1.6))
      {
        return new String[] { g, w };
      }
      return new String[] { w, g };
    }
    if (!w.isEmpty()) return new String[] { w, g };
    if (!g.isEmpty()) return new String[] { g, "" };
    return new String[] { a, "" };
  }

  /**
   * Called synchronously from KeyEventHandler right BEFORE inserting manual punctuation (। , ? !),
   * Enter (\n), Space, or Backspace during active voice typing. Finalizes the current spoken segment
   * cleanly in place and resets the active audio chunk so voice typing continues without turning off
   * and never duplicates earlier speech onto the new line.
   */
  public static void onManualKeyDuringVoice(boolean attachesToWord, final boolean isBackspace)
  {
    if (!_isListening) return;
    resetInactivityTimer();
    final Keyboard2 kb = _activeKeyboard;
    final Context ctx = _appContext;
    final long sessionId = _activeInputSession;
    final InputConnection ic = _activeInputConnection;
    final String lang = (kb != null) ? kb.getCurrentLanguageCode() : "bn-BD";

    if (_cloud != null)
    {
      final String lockedAnchor = _lastRawPartialText.trim();
      final String googleSnap = (_preview != null) ? _preview.getStableTranscript() : "";
      _lastRawPartialText = "";
      _googlePreviewSnapshot = "";
      if (_preview != null) _preview.resetForManualKey();

      if (ic != null)
      {
        try
        {
          if (!lockedAnchor.isEmpty())
          {
            ic.commitText(lockedAnchor, 1);
          }
          else
          {
            ic.setComposingText("", 1);
            ic.finishComposingText();
          }
        }
        catch (Throwable ignored) {}
      }

      _cloud.flushCurrentChunk(new CloudSpeechTranscriber.ChunkCallback()
      {
        @Override public void onChunkTranscribed(String chunkWhisper)
        {
          if (isBackspace || lockedAnchor.isEmpty() || kb == null || ctx == null) return;
          if (!sameInput(kb, sessionId, ic)) return;
          String[] pb = selectPrimaryAndBackup(lang, googleSnap, chunkWhisper, lockedAnchor);
          if (pb[0].isEmpty()) return;
          String prepared = VoicePunctuationHelper.applyVoiceCommands(ctx, pb[0], lang);
          prepared = VoicePunctuationHelper.applyNumberedDigits(prepared);
          final String fallback = prepared;
          boolean started = VoicePunctuationHelper.polishBeforeCommit(
              ctx, prepared, pb[1], null, lang, new VoicePunctuationHelper.PolishCallback()
          {
            @Override public void onResult(String finalText, boolean polishedByAi)
            {
              if (!sameInput(kb, sessionId, ic)) return;
              String chosen = (polishedByAi && finalText != null && !finalText.trim().isEmpty())
                  ? finalText : fallback;
              if (!chosen.equals(lockedAnchor))
              {
                kb.replaceVoiceAnchorText(lockedAnchor, chosen);
              }
            }
          });
          if (!started && !fallback.equals(lockedAnchor))
          {
            kb.replaceVoiceAnchorText(lockedAnchor, fallback);
          }
        }
      });
      return;
    }

    // Non-cloud SpeechRecognizer fallback mode: commit current partial before manual key & keep listening.
    String pending = !_lastRawStablePartialText.trim().isEmpty()
        ? _lastRawStablePartialText
        : (!_lastRawPartialText.trim().isEmpty() ? _lastRawPartialText : _lastPartialText);
    _lastPartialText = "";
    _lastStablePartialText = "";
    _lastRawPartialText = "";
    _lastRawStablePartialText = "";
    if (ic != null)
    {
      try
      {
        if (!pending.trim().isEmpty())
        {
          String processed = VoicePunctuationHelper.applyVoiceCommands(ctx, pending.trim(), lang);
          processed = VoicePunctuationHelper.applyNumberedDigits(processed);
          ic.commitText(processed, 1);
          if (_sessionCommittedText.length() > 0) _sessionCommittedText.append(" ");
          _sessionCommittedText.append(processed);
        }
        else
        {
          ic.setComposingText("", 1);
          ic.finishComposingText();
        }
      }
      catch (Throwable ignored) {}
    }
    if (_speechRecognizer != null)
    {
      fastRestartListening();
    }
  }

  private static boolean sameInput(Keyboard2 kb, long session, InputConnection ic)
  {
    return kb != null && session == kb.getInputSessionId() && ic == kb.getCurrentInputConnection();
  }

  private static void startCloud(final Context context, final Keyboard2 keyboard)
  {
    final Context appCtx = context.getApplicationContext();
    if (keyboard.getCandidatesView() != null)
    {
      keyboard.getCandidatesView().onVoiceListeningStarted();
      keyboard.getCandidatesView().onVoiceReadyForSpeech();
    }
    final CloudSpeechTranscriber[] self = new CloudSpeechTranscriber[1];
    self[0] = new CloudSpeechTranscriber(appCtx, keyboard.getCurrentLanguageCode(),
        new CloudSpeechTranscriber.Listener()
    {
      @Override public void onLevel(float level)
      {
        if (_cloud != self[0]) return;
        if (level > 3.5f && _isListening) resetInactivityTimer();
        if (level > 3.5f && _preview != null && !_preview.hasOutput() && ++_speechFramesNoPreview > 100)
        {
          // ~2 s of speech and the phone recognizer showed nothing: it cannot take piped
          // audio, so switch the live preview to the cloud engine and unmute system beeps.
          _preview.shutdown();
          _preview = null;
          unmuteBeeps();
          self[0].setSink(null);
          self[0].setPartialsEnabled(true);
        }
        if (_activeKeyboard != null && _activeKeyboard.getCandidatesView() != null)
          _activeKeyboard.getCandidatesView().onVoiceRmsChanged(level);
      }

      @Override public void onText(String raw)
      {
        // Buffer the cloud transcript in memory — NEVER flash unpolished Whisper text onto the screen!
        if (_cloud != self[0] || raw == null || raw.trim().isEmpty()) return;
        _cloudFinalReceived = true;
        if (_cloudRawBuffer.length() > 0) _cloudRawBuffer.append(" ");
        _cloudRawBuffer.append(raw.trim());
      }

      @Override public void onPartial(String text)
      {
        if (_cloud != self[0] || !sameInput(_activeKeyboard, _activeInputSession, _activeInputConnection)) return;
        if (text == null || _cloudFinalReceived) return;
        if (_preview != null) return; // the instant phone preview is in charge
        showLive(text);
      }

      @Override public void onPause()
      {
        // Final text is produced only when the mic is stopped; nothing to do on pauses.
      }

      @Override public void onError(String message)
      {
        if (_cloud != self[0]) return;
        Toast.makeText(appCtx, message, Toast.LENGTH_LONG).show();
      }

      @Override public void onDrained()
      {
        if (_cloud != self[0]) return;
        finishCloudSession();
      }
    });
    _cloud = self[0];
    _unpolished.setLength(0);
    _cloudRawBuffer.setLength(0);
    _polishContext = "";
    _textsWithoutPreview = 0;
    _speechFramesNoPreview = 0;
    _cloudFinalReceived = false;
    _isFinalizingCloud = false;
    _stopLockedAnchor = "";
    _googlePreviewSnapshot = "";
    _preview = null;
    if (LivePreviewRecognizer.isSupported(appCtx))
    {
      final LivePreviewRecognizer[] pv = new LivePreviewRecognizer[1];
      pv[0] = new LivePreviewRecognizer(appCtx, keyboard.getCurrentLanguageCode(),
          new LivePreviewRecognizer.Listener()
      {
        @Override public void onPreview(String text)
        {
          if (_preview != pv[0] || _cloud != self[0]) return;
          if (text != null && !text.trim().isEmpty()) _googlePreviewSnapshot = text.trim();
          showLive(text);
        }

        @Override public void onUnsupported()
        {
          if (_preview != pv[0]) return;
          _preview = null;
          unmuteBeeps();
          self[0].setSink(null);
          self[0].setPartialsEnabled(true);
        }
      });
      _preview = pv[0];
      self[0].setPartialsEnabled(false);
      self[0].setSink(new CloudSpeechTranscriber.PcmSink()
      {
        @Override public void onFrame(short[] f) { pv[0].offer(f); }
      });
      pv[0].start();
    }
    _cloud.start();
  }

  private static LivePreviewRecognizer _preview = null;
  private static int _textsWithoutPreview = 0;
  private static int _speechFramesNoPreview = 0;
  private static boolean _cloudFinalReceived = false;
  private static String _googlePreviewSnapshot = "";

  /** Show not-yet-final words at the cursor as composing text ("" clears). */
  private static void showLive(String text)
  {
    if (_activeKeyboard == null || !sameInput(_activeKeyboard, _activeInputSession, _activeInputConnection)) return;
    String lang = _activeKeyboard.getCurrentLanguageCode();
    String live = (text == null || text.isEmpty()) ? "" : VoicePunctuationHelper.applyVoiceCommands(_appContext, text, lang);
    String nextLive = live == null ? "" : live;
    // If resuming right after manual punctuation (e.g. '।' or ',') with no space after it, insert a single space once.
    if (_lastRawPartialText.isEmpty() && !nextLive.isEmpty() && _activeInputConnection != null)
    {
      try
      {
        CharSequence prev = _activeInputConnection.getTextBeforeCursor(1, 0);
        if (prev != null && prev.length() == 1 && !Character.isWhitespace(prev.charAt(0)))
        {
          _activeInputConnection.commitText(" ", 1);
        }
      }
      catch (Throwable ignored) {}
    }
    _lastRawPartialText = nextLive;
    _activeKeyboard.setVoiceComposingText(_lastRawPartialText);
    if (!_lastRawPartialText.isEmpty())
    {
      if (_activeKeyboard.getCandidatesView() != null)
        _activeKeyboard.getCandidatesView().onVoicePartialResult(_lastRawPartialText);
      if (_isListening) resetInactivityTimer();
    }
  }

  /**
   * User stopped dictation: immediately lock the live preview as plain committed text once (so
   * pressing Enter or editor selection changes can NEVER duplicate a hanging composing span),
   * then polish and replace that locked anchor in place.
   */
  private static void stopCloud()
  {
    _isListening = false;
    _isFinalizingCloud = true;
    unmuteBeeps();
    removeCallbacksFromMain(_inactivityRunnable);
    if (_activeKeyboard != null && _activeKeyboard.getCandidatesView() != null)
      _activeKeyboard.getCandidatesView().onVoiceProcessing("⏳ লেখা তৈরি হচ্ছে…");

    _stopLockedAnchor = _lastRawPartialText.trim();
    _lastRawPartialText = "";
    if (_preview != null)
    {
      String stableGoogle = _preview.getStableTranscript();
      if (!stableGoogle.isEmpty()) _googlePreviewSnapshot = stableGoogle;
      _preview.shutdown();
      _preview = null;
    }

    if (_activeInputConnection != null)
    {
      try
      {
        if (!_stopLockedAnchor.isEmpty())
        {
          _activeInputConnection.commitText(_stopLockedAnchor, 1);
        }
        else
        {
          _activeInputConnection.setComposingText("", 1);
          _activeInputConnection.finishComposingText();
        }
      }
      catch (Throwable ignored) {}
    }

    if (_cloud != null) _cloud.stop(); // onDrained -> finishCloudSession
  }

  private static void applyFinalVoiceText(Keyboard2 kb, InputConnection ic, String lockedAnchor, String finalText)
  {
    if (kb == null) return;
    String clean = finalText == null ? "" : finalText.trim();
    if (lockedAnchor != null && !lockedAnchor.isEmpty())
    {
      if (!clean.isEmpty())
      {
        kb.replaceVoiceAnchorText(lockedAnchor, clean);
        if (kb.getCandidatesView() != null) kb.getCandidatesView().onVoiceResult(clean);
      }
    }
    else if (!clean.isEmpty())
    {
      try
      {
        if (ic != null) ic.beginBatchEdit();
        kb.commitVoiceSegment(clean);
        if (kb.getCandidatesView() != null) kb.getCandidatesView().onVoiceResult(clean);
      }
      catch (Throwable ignored) {}
      finally
      {
        if (ic != null) { try { ic.endBatchEdit(); } catch (Throwable ignored) {} }
      }
    }
    kb.finishVoiceTyping();
  }

  private static void finishCloudSession()
  {
    final Keyboard2 kb = _activeKeyboard;
    final Context ctx = _appContext;
    final long sessionId = _activeInputSession;
    final InputConnection ic = _activeInputConnection;
    boolean same = sameInput(kb, sessionId, ic);
    _sessionCommittedText.setLength(0);
    _cloud = null;
    if (_preview != null) { _preview.shutdown(); _preview = null; }

    String rawFromCloud = _cloudRawBuffer.toString().trim();
    _cloudRawBuffer.setLength(0);
    String googleRef = _googlePreviewSnapshot;
    _googlePreviewSnapshot = "";
    final String lockedAnchor = _stopLockedAnchor;
    _stopLockedAnchor = "";

    if (!same || kb == null)
    {
      _isFinalizingCloud = false;
      _lastRawPartialText = "";
      _unpolished.setLength(0);
      _polishContext = "";
      _activeKeyboard = null;
      _activeInputConnection = null;
      _appContext = null;
      if (kb != null && kb.getCandidatesView() != null) kb.getCandidatesView().onVoiceListeningStopped();
      return;
    }

    final String lang = kb.getCurrentLanguageCode();
    String[] pb = selectPrimaryAndBackup(lang, googleRef, rawFromCloud, lockedAnchor);
    String baseText = pb[0];
    String crossCheckRef = pb[1];

    if (baseText.isEmpty())
    {
      _isFinalizingCloud = false;
      _lastRawPartialText = "";
      _activeKeyboard = null;
      _activeInputConnection = null;
      _appContext = null;
      kb.finishVoiceTyping();
      return;
    }

    String prepared = VoicePunctuationHelper.applyVoiceCommands(ctx, baseText, lang);
    prepared = VoicePunctuationHelper.applyNumberedDigits(prepared);
    final String fallbackCommit = VoicePunctuationHelper.isVoiceSpokenPunctuationEnabled(ctx)
        ? VoicePunctuationHelper.applyInstantFormatting(prepared, lang)
        : prepared;

    final long finGen = ++_finalizingGeneration;
    _finalizingIc = null; // composing span was already finalized cleanly in stopCloud()
    boolean startedAi = (ctx != null) && VoicePunctuationHelper.polishBeforeCommit(
        ctx, prepared, crossCheckRef, null, lang, new VoicePunctuationHelper.PolishCallback()
    {
      @Override public void onResult(String finalText, boolean polishedByAi)
      {
        if (finGen != _finalizingGeneration) return;
        _isFinalizingCloud = false;
        _lastRawPartialText = "";
        if (!sameInput(kb, sessionId, ic))
        {
          if (!_isListening && _cloud == null && kb.getCandidatesView() != null)
            kb.getCandidatesView().onVoiceListeningStopped();
          return;
        }
        String toCommit = (polishedByAi && finalText != null && !finalText.trim().isEmpty())
            ? finalText : fallbackCommit;
        applyFinalVoiceText(kb, ic, lockedAnchor, toCommit);
        if (polishedByAi && ctx != null)
        {
          try { Toast.makeText(ctx, "✨ লেখা গুছানো সম্পন্ন", Toast.LENGTH_SHORT).show(); }
          catch (Throwable ignored) {}
        }
      }
    });

    if (startedAi)
    {
      if (kb.getCandidatesView() != null)
        kb.getCandidatesView().onVoiceProcessing("✨ লেখা গুছানো হচ্ছে…");
    }
    else
    {
      _isFinalizingCloud = false;
      _lastRawPartialText = "";
      applyFinalVoiceText(kb, ic, lockedAnchor, fallbackCommit);
    }

    _unpolished.setLength(0);
    _polishContext = "";
    _activeKeyboard = null;
    _activeInputConnection = null;
    _appContext = null;
  }

  private static android.media.AudioManager _audioManager = null;
  private static boolean _beepsMuted = false;
  private static final int[] BEEP_STREAMS = {
    android.media.AudioManager.STREAM_MUSIC,
    android.media.AudioManager.STREAM_NOTIFICATION,
    android.media.AudioManager.STREAM_SYSTEM
  };

  /** Silence the recognizer's start/stop "tung" sounds while dictating. */
  private static void muteBeeps(Context context)
  {
    if (_beepsMuted || context == null) return;
    try
    {
      _audioManager = (android.media.AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
      if (_audioManager == null) return;
      for (int s : BEEP_STREAMS)
      {
        try { _audioManager.adjustStreamVolume(s, android.media.AudioManager.ADJUST_MUTE, 0); }
        catch (Throwable ignored) {}
      }
      _beepsMuted = true;
    }
    catch (Throwable ignored) {}
  }

  private static void unmuteBeeps()
  {
    if (!_beepsMuted || _audioManager == null) return;
    for (int s : BEEP_STREAMS)
    {
      try { _audioManager.adjustStreamVolume(s, android.media.AudioManager.ADJUST_UNMUTE, 0); }
      catch (Throwable ignored) {}
    }
    _beepsMuted = false;
  }

  private static void destroyRecognizer()
  {
    ++_recognizerGeneration;
    SpeechRecognizer recognizer = _speechRecognizer;
    _speechRecognizer = null;
    if (recognizer != null)
    {
      try
      {
        recognizer.cancel();
      }
      catch (Exception ignored) {}
      try { recognizer.destroy(); }
      catch (Exception ignored) {}
    }
  }
}