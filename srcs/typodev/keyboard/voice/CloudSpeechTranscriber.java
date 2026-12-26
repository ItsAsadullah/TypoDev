package typodev.keyboard.voice;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import org.json.JSONArray;
import org.json.JSONObject;
import typodev.keyboard.ai.GeminiAiService;
import typodev.keyboard.ai.OpenAiCompatibleProvider;

/**
 * Gap-free cloud dictation. The microphone is recorded continuously (no recognizer restarts,
 * no beeps, no dropped words). Speech is cut into segments at natural pauses, each segment is
 * transcribed by Groq Whisper / OpenAI Whisper / Gemini, and results are delivered strictly
 * in spoken order on the main thread.
 */
public class CloudSpeechTranscriber
{
  public interface Listener
  {
    /** Mic level on a roughly -2..10 scale, for the spectrum button. Main thread. */
    void onLevel(float level);
    /** Next transcribed segment, in order. Main thread. */
    void onText(String text);
    /** Live preview of the sentence being spoken right now ("" clears it). Main thread. */
    void onPartial(String text);
    /** The speaker paused and everything spoken so far has been delivered. Main thread. */
    void onPause();
    /** One-line problem description (shown once). Main thread. */
    void onError(String message);
    /** Capture was stopped and every pending segment has been delivered. Main thread. */
    void onDrained();
  }

  public interface PcmSink { void onFrame(short[] frame); }
  public interface ChunkCallback { void onChunkTranscribed(String text); }
  private volatile PcmSink _sink;
  private volatile boolean _partialsEnabled = true;
  private final LinkedBlockingQueue<ChunkCallback> _flushQueue = new LinkedBlockingQueue<>();
  private static final short[] SILENT_FRAME = new short[320];
  public void setSink(PcmSink s) { _sink = s; }
  public void setPartialsEnabled(boolean on) { _partialsEnabled = on; }

  /**
   * Splits and transcribes everything spoken up to this exact moment (e.g. when user presses Enter
   * or Dari mid-dictation), resetting the active recording buffer so subsequent speech starts clean.
   */
  public void flushCurrentChunk(ChunkCallback cb)
  {
    if (cb == null || _cancelled || !_capturing) return;
    _flushQueue.offer(cb);
  }

  private enum Engine { GROQ, OPENAI, GEMINI }

  private static final int SAMPLE_RATE = 16000;
  private static final int FRAME = 320;                 // 20 ms
  private static final int END_SILENCE_FRAMES = 28;     // 560 ms pause (cloud-preview fallback only)
  private static final int MAX_SEGMENT_FRAMES = 1250;   // 25 s hard cut (cloud-preview fallback only)
  private static final int MIN_SPEECH_FRAMES = 10;      // cloud-preview fallback only
  private static final int PREROLL_FRAMES = 25;         // 500 ms kept before speech starts
  private static final int MAX_SILENCE_RUN_FRAMES = 90; // compress pauses > 1.8 s so Whisper never hallucinates
  private static final int RESUME_PREROLL_FRAMES = 10;  // 200 ms kept before speech resumes after a long pause
  private static final int TRAILING_KEEP_FRAMES = 20;   // 400 ms tail kept at stop so final consonants are never clipped

  private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
  /** Previews run one at a time so their results stay in spoken order. */
  private static final ExecutorService PREVIEW_POOL = Executors.newSingleThreadExecutor();
  private static final int PARTIAL_EVERY_FRAMES = 40;  // live preview roughly every second
  /** Whole-session audio is sent in pieces of at most this length (Whisper/Gemini upload limits). */
  private static final int MAX_FINAL_BYTES = SAMPLE_RATE * 2 * 600; // 10 minutes

  private final Context _ctx;
  private final String _lang;
  private final Listener _listener;
  private final Handler _main = new Handler(Looper.getMainLooper());
  private final Engine _engine;
  private final String _key;

  private volatile boolean _capturing;
  private volatile boolean _cancelled;
  private volatile boolean _captureFinished;
  private Thread _thread;

  private int _nextSeq = 0;      // capture thread
  private int _nextDeliver = 0;  // main thread
  private int _pending = 0;      // main thread: submitted, not yet delivered
  private final Map<Integer, String> _results = new HashMap<>();
  private String _context = "";  // tail of previous transcript, used as a Whisper prompt
  private boolean _errorShown = false;
  private volatile boolean _idle = true;
  private volatile int _liveGen = 0;
  private final java.util.concurrent.atomic.AtomicInteger _partialIds = new java.util.concurrent.atomic.AtomicInteger();
  private final java.util.concurrent.atomic.AtomicInteger _partialsInFlight = new java.util.concurrent.atomic.AtomicInteger();
  private int _shownPartialId = 0; // main thread
  /** Every utterance of this session (silences trimmed); transcribed in one go at stop. */
  private final ByteArrayOutputStream _session = new ByteArrayOutputStream();
  /** Cloud-preview fallback: preview text of finished utterances (main thread). */
  private String _previewDone = "";

  public CloudSpeechTranscriber(Context ctx, String langCode, Listener listener)
  {
    _ctx = ctx.getApplicationContext();
    _lang = langCode == null ? "bn-BD" : langCode;
    _listener = listener;
    String[] ek = resolve(_ctx);
    _engine = ek == null ? Engine.GEMINI : Engine.valueOf(ek[0]);
    _key = ek == null ? "" : ek[1];
  }

  /** Returns {engine, key} or null if no usable key is configured. */
  private static String[] resolve(Context ctx)
  {
    try
    {
      String k = OpenAiCompatibleProvider.getApiKey(ctx);
      if (k != null && !k.isEmpty())
      {
        if (k.startsWith("gsk_")) return new String[] { "GROQ", k };
        if (k.startsWith("sk-") && !k.startsWith("sk-or-")) return new String[] { "OPENAI", k };
      }
    }
    catch (Throwable ignored) {}
    try
    {
      String g = GeminiAiService.getGeminiApiKey(ctx);
      if (g != null && !g.trim().isEmpty()) return new String[] { "GEMINI", g.trim() };
    }
    catch (Throwable ignored) {}
    return null;
  }

  public static boolean isAvailable(Context ctx)
  {
    return ctx != null && resolve(ctx.getApplicationContext()) != null;
  }

  // ---------------------------------------------------------------- capture

  public void start()
  {
    _capturing = true;
    _thread = new Thread(new Runnable() { @Override public void run() { captureLoop(); } }, "cloud-voice-capture");
    _thread.start();
  }

  /** Stop recording, flush the last segment, then call onDrained once everything is delivered. */
  public void stop()
  {
    _capturing = false;
  }

  /** Abort: drop everything, no further callbacks. */
  public void cancel()
  {
    _cancelled = true;
    _capturing = false;
  }

  private void captureLoop()
  {
    AudioRecord rec = null;
    NoiseSuppressor ns = null;
    try
    {
      int min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT);
      int bufBytes = Math.max(min, FRAME * 2 * 10);
      rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
      if (rec.getState() != AudioRecord.STATE_INITIALIZED)
      {
        postError("মাইক্রোফোন চালু করা যায়নি");
        return;
      }
      int audioSessionId = rec.getAudioSessionId();
      try
      {
        if (NoiseSuppressor.isAvailable())
        {
          ns = NoiseSuppressor.create(audioSessionId);
          if (ns != null) ns.setEnabled(true);
        }
      }
      catch (Throwable ignored) {}
      // NOTE: Do NOT enable AutomaticGainControl — AGC amplifies distant background voices during
      // pauses and causes gain-pumping distortion when switching to close near-field speech.
      rec.startRecording();

      short[] frame = new short[FRAME];
      // Continuous recording with near-field speech gate so distant room chatter is ignored.
      ArrayDeque<short[]> leadPreroll = new ArrayDeque<>();
      ArrayDeque<short[]> resumePreroll = new ArrayDeque<>();
      ArrayDeque<short[]> sinkPreroll = new ArrayDeque<>();
      boolean heardAnySpeech = false;
      boolean sinkGateOpen = false;
      int sinkHoldFrames = 0;
      int sessionSpeechFrames = 0;
      int sessionLoud = 0;
      int consecutiveSilentFrames = 0;
      double noise = 320;

      // Separate lightweight utterance buffer used ONLY when cloud-preview fallback is active.
      ArrayDeque<short[]> previewPreroll = new ArrayDeque<>();
      ByteArrayOutputStream seg = new ByteArrayOutputStream();
      boolean inSpeech = false;
      int speechFrames = 0;
      int silentFrames = 0;
      int segFrames = 0;
      int loud = 0;
      int lastPartialFrame = 0;
      int idleFrames = 0;

      while (_capturing && !_cancelled)
      {
        ChunkCallback flushCb;
        while ((flushCb = _flushQueue.poll()) != null)
        {
          byte[] chunkPcm = null;
          if (heardAnySpeech && sessionSpeechFrames >= 3 && _session.size() > 0)
          {
            byte[] all = _session.toByteArray();
            int writtenTrailing = Math.min(consecutiveSilentFrames, MAX_SILENCE_RUN_FRAMES);
            int trimFrames = Math.max(0, writtenTrailing - TRAILING_KEEP_FRAMES);
            int effLen = Math.max(FRAME * 2, all.length - trimFrames * FRAME * 2);
            chunkPcm = new byte[effLen];
            System.arraycopy(all, 0, chunkPcm, 0, effLen);
          }
          _session.reset();
          leadPreroll.clear();
          resumePreroll.clear();
          sinkPreroll.clear();
          heardAnySpeech = false;
          sinkGateOpen = false;
          sinkHoldFrames = 0;
          sessionSpeechFrames = 0;
          sessionLoud = 0;
          consecutiveSilentFrames = 0;
          seg.reset();
          inSpeech = false;
          loud = 0;
          _liveGen++;
          _main.post(new Runnable() { @Override public void run() { _previewDone = ""; } });
          transcribeFlushedChunk(chunkPcm, flushCb);
        }

        int n = 0;
        while (n < FRAME)
        {
          int r = rec.read(frame, n, FRAME - n);
          if (r <= 0) { n = -1; break; }
          n += r;
        }
        if (n < 0) break;

        double sum = 0;
        for (int i = 0; i < FRAME; i++) sum += (double) frame[i] * frame[i];
        double rms = Math.sqrt(sum / FRAME);

        // Near-field conversational threshold: rejects distant background voices across the room
        // while keeping normal close-mic speech completely intact.
        double softThr = Math.max(580, noise * 3.1);
        boolean softVoiced = rms > softThr;
        if (!softVoiced)
        {
          double sampleNoise = Math.min(rms, 950);
          noise = Math.max(250, Math.min(1200, noise * 0.97 + sampleNoise * 0.03));
        }

        // Feed near-field gated, unclipped 1.0x audio to LivePreviewRecognizer so distant chatter is muted.
        PcmSink sink = _sink;
        if (sink != null)
        {
          if (softVoiced)
          {
            if (!sinkGateOpen)
            {
              sinkGateOpen = true;
              for (short[] pf : sinkPreroll) sink.onFrame(pf);
              sinkPreroll.clear();
            }
            sinkHoldFrames = 24; // keep open 480 ms after voice drops so trailing consonants never clip
            sink.onFrame(frame);
          }
          else if (sinkGateOpen)
          {
            sink.onFrame(frame);
            if (--sinkHoldFrames <= 0) sinkGateOpen = false;
          }
          else
          {
            sinkPreroll.addLast(frame.clone());
            while (sinkPreroll.size() > 14) sinkPreroll.removeFirst(); // 280 ms pre-roll
            sink.onFrame(SILENT_FRAME);
          }
        }

        final float level = (float) Math.max(-2, Math.min(10, Math.log10(Math.max(rms, 1)) * 3.2 - 5));
        postLevel(softVoiced ? level : Math.min(level, 1.5f));

        // --- 1. Continuous whole-session audio capture ---
        if (!heardAnySpeech)
        {
          leadPreroll.addLast(frame.clone());
          while (leadPreroll.size() > PREROLL_FRAMES) leadPreroll.removeFirst();
          sessionLoud = softVoiced ? sessionLoud + 1 : 0;
          if (sessionLoud >= 3)
          {
            heardAnySpeech = true;
            sessionSpeechFrames = sessionLoud;
            consecutiveSilentFrames = 0;
            for (short[] f : leadPreroll) write(_session, f);
            leadPreroll.clear();
          }
        }
        else
        {
          if (softVoiced)
          {
            if (consecutiveSilentFrames > MAX_SILENCE_RUN_FRAMES)
            {
              for (short[] f : resumePreroll) write(_session, f);
              resumePreroll.clear();
            }
            write(_session, frame);
            sessionSpeechFrames++;
            consecutiveSilentFrames = 0;
          }
          else
          {
            consecutiveSilentFrames++;
            if (consecutiveSilentFrames <= MAX_SILENCE_RUN_FRAMES)
            {
              write(_session, frame);
            }
            else
            {
              resumePreroll.addLast(frame.clone());
              while (resumePreroll.size() > RESUME_PREROLL_FRAMES) resumePreroll.removeFirst();
            }
          }
        }

        // --- 2. Cloud-preview fallback tracking (only used if phone preview is unavailable) ---
        double previewThr = Math.max(600, noise * 3.1);
        boolean voiced = rms > previewThr;
        if (!inSpeech)
        {
          previewPreroll.addLast(frame.clone());
          while (previewPreroll.size() > 15) previewPreroll.removeFirst();
          loud = voiced ? loud + 1 : 0;
          idleFrames++;
          if (idleFrames == 60) postPauseCheck(0);
          if (loud >= 2)
          {
            inSpeech = true;
            _idle = false;
            idleFrames = 0;
            speechFrames = 0;
            silentFrames = 0;
            segFrames = 0;
            seg.reset();
            for (short[] f : previewPreroll) { write(seg, f); segFrames++; }
            previewPreroll.clear();
            lastPartialFrame = segFrames;
          }
        }
        else
        {
          write(seg, frame);
          segFrames++;
          if (voiced) { speechFrames++; silentFrames = 0; } else silentFrames++;
          if (_partialsEnabled && segFrames - lastPartialFrame >= PARTIAL_EVERY_FRAMES
              && speechFrames >= MIN_SPEECH_FRAMES && silentFrames < 15)
          {
            lastPartialFrame = segFrames;
            submitPartial(seg.toByteArray());
          }
          if (silentFrames >= END_SILENCE_FRAMES || segFrames >= MAX_SEGMENT_FRAMES)
          {
            if (_partialsEnabled && speechFrames >= MIN_SPEECH_FRAMES)
            {
              submitPreviewFinal(seg.toByteArray());
            }
            _liveGen++;
            _idle = true;
            inSpeech = false;
            loud = 0;
            seg.reset();
          }
        }
      }

      // Mic stopped: transcribe everything that was said, with full context, in one request.
      if (!_cancelled && heardAnySpeech && sessionSpeechFrames >= 3 && _session.size() > 0)
      {
        byte[] all = _session.toByteArray();
        // Trim excess trailing silence beyond 400 ms so Whisper never hallucinates on dead air.
        int writtenTrailingSilent = Math.min(consecutiveSilentFrames, MAX_SILENCE_RUN_FRAMES);
        int trimFrames = Math.max(0, writtenTrailingSilent - TRAILING_KEEP_FRAMES);
        int trimBytes = trimFrames * FRAME * 2;
        int effectiveLen = Math.max(FRAME * 2, all.length - trimBytes);
        for (int off = 0; off < effectiveLen; off += MAX_FINAL_BYTES)
        {
          int len = Math.min(MAX_FINAL_BYTES, effectiveLen - off);
          byte[] part = new byte[len];
          System.arraycopy(all, off, part, 0, len);
          submit(part);
        }
      }
    }
    catch (Throwable t)
    {
      postError("ভয়েস রেকর্ডিং সমস্যা: " + t.getClass().getSimpleName());
    }
    finally
    {
      if (ns != null) { try { ns.release(); } catch (Throwable ignored) {} }
      if (rec != null)
      {
        try { rec.stop(); } catch (Throwable ignored) {}
        try { rec.release(); } catch (Throwable ignored) {}
      }
      _main.post(new Runnable()
      {
        @Override public void run()
        {
          _captureFinished = true;
          checkDrained();
        }
      });
    }
  }

  private void transcribeFlushedChunk(final byte[] pcm, final ChunkCallback cb)
  {
    if (pcm == null || pcm.length == 0)
    {
      _main.post(new Runnable() { @Override public void run() { if (!_cancelled) cb.onChunkTranscribed(""); } });
      return;
    }
    final String ctxTail;
    synchronized (this) { ctxTail = _context; }
    POOL.execute(new Runnable()
    {
      @Override public void run()
      {
        String text = "";
        try
        {
          byte[] wav = toWav(pcm);
          for (int attempt = 0; attempt < 2 && text.isEmpty(); attempt++)
          {
            try { text = transcribe(wav, ctxTail, false); break; }
            catch (java.io.IOException ignored) {}
          }
        }
        catch (Throwable ignored) {}
        final String res = clean(text);
        if (!res.isEmpty())
        {
          synchronized (CloudSpeechTranscriber.this)
          {
            String c = (_context + " " + res).trim();
            _context = c.length() > 200 ? c.substring(c.length() - 200) : c;
          }
        }
        _main.post(new Runnable()
        {
          @Override public void run() { if (!_cancelled) cb.onChunkTranscribed(res); }
        });
      }
    });
  }

  /** Cloud-preview fallback: lock in a fast transcript of a finished utterance (display only). */
  private void submitPreviewFinal(final byte[] pcm)
  {
    PREVIEW_POOL.execute(new Runnable()
    {
      @Override public void run()
      {
        if (_cancelled || !_capturing) return;
        String text = "";
        try { text = clean(transcribe(toWav(pcm), "", true)); } catch (Throwable ignored) {}
        final String res = text;
        _main.post(new Runnable()
        {
          @Override public void run()
          {
            if (_cancelled || !_capturing || res.isEmpty()) return;
            _previewDone = (_previewDone + " " + res).trim();
            _listener.onPartial(_previewDone);
          }
        });
      }
    });
  }

  private static void write(ByteArrayOutputStream out, short[] f)
  {
    for (short s : f) { out.write(s & 0xff); out.write((s >> 8) & 0xff); }
  }

  private void postLevel(final float level)
  {
    _main.post(new Runnable()
    {
      @Override public void run() { if (!_cancelled) _listener.onLevel(level); }
    });
  }

  private void postError(final String msg)
  {
    _main.post(new Runnable()
    {
      @Override public void run()
      {
        if (!_cancelled && !_errorShown) { _errorShown = true; _listener.onError(msg); }
      }
    });
  }

  // ------------------------------------------------------------- transcribe

  private void submit(final byte[] pcm)
  {
    final int seq = _nextSeq++;
    final String ctxTail;
    synchronized (this) { ctxTail = _context; }
    _main.post(new Runnable() { @Override public void run() { _pending++; } });
    POOL.execute(new Runnable()
    {
      @Override public void run()
      {
        String text = "";
        try
        {
          byte[] wav = toWav(pcm);
          for (int attempt = 0; attempt < 2 && text.isEmpty(); attempt++)
          {
            try { text = transcribe(wav, ctxTail, false); break; }
            catch (java.io.IOException e)
            {
              if (attempt == 1) postError("ভয়েস সার্ভারে সংযোগ হচ্ছে না। ইন্টারনেট ও API key দেখুন।");
            }
          }
        }
        catch (Throwable t)
        {
          postError("ভয়েস প্রসেস করা যায়নি: " + t.getMessage());
        }
        final String result = clean(text);
        _main.post(new Runnable()
        {
          @Override public void run() { deliver(seq, result); }
        });
      }
    });
  }

  private void postPauseCheck(long delayMs)
  {
    _main.postDelayed(new Runnable()
    {
      @Override public void run()
      {
        if (!_cancelled && _idle && _pending == 0 && !_captureFinished) _listener.onPause();
      }
    }, delayMs);
  }

  /** Live preview: transcribe the audio of the sentence so far with the fast model. */
  private void submitPartial(final byte[] pcm)
  {
    if (_partialsInFlight.get() > 0) return; // never queue previews
    _partialsInFlight.incrementAndGet();
    final int id = _partialIds.incrementAndGet();
    final int gen = _liveGen;
    final String ctxTail;
    synchronized (this) { ctxTail = _context; }
    PREVIEW_POOL.execute(new Runnable()
    {
      @Override public void run()
      {
        String text = "";
        try { text = clean(transcribe(toWav(pcm), "", true)); }
        catch (Throwable ignored) {}
        finally { _partialsInFlight.decrementAndGet(); }
        final String res = text;
        _main.post(new Runnable()
        {
          @Override public void run()
          {
            if (_cancelled || !_capturing || gen != _liveGen || id <= _shownPartialId || res.isEmpty()) return;
            _shownPartialId = id;
            _listener.onPartial((_previewDone + " " + res).trim());
          }
        });
      }
    });
  }

  // Main thread: release results in spoken order.
  private void deliver(int seq, String text)
  {
    if (_cancelled) return;
    _results.put(seq, text);
    while (_results.containsKey(_nextDeliver))
    {
      String t = _results.remove(_nextDeliver++);
      _pending--;
      if (t != null && !t.isEmpty())
      {
        synchronized (this)
        {
          String c = (_context + " " + t).trim();
          _context = c.length() > 200 ? c.substring(c.length() - 200) : c;
        }
        _listener.onText(t);
      }
    }
    checkDrained();
    if (_pending == 0 && _idle && !_captureFinished) postPauseCheck(500);
  }

  private void checkDrained()
  {
    if (_cancelled || !_captureFinished || _pending > 0) return;
    _captureFinished = false; // fire once
    _listener.onDrained();
  }

  private static final String[] HALLUCINATIONS = {
    "thank you", "thanks for watching", "thank you for watching", "bye", "you",
    "ধন্যবাদ", "সাবস্ক্রাইব করুন", "সাবটাইটেল"
  };

  private static String clean(String t)
  {
    if (t == null) return "";
    String s = t.trim();
    String bare = s.toLowerCase(Locale.ROOT).replaceAll("[\\p{Punct}।\\s]+$", "").trim();
    for (String h : HALLUCINATIONS) if (bare.equals(h) && s.length() < 24) return "";
    return s;
  }

  private String transcribe(byte[] wav, String ctxTail, boolean fast) throws java.io.IOException
  {
    String lang2 = _lang.length() >= 2 ? _lang.substring(0, 2).toLowerCase(Locale.ROOT) : "bn";
    if (_engine == Engine.GEMINI) return transcribeGemini(wav, lang2);
    String base = _engine == Engine.GROQ ? OpenAiCompatibleProvider.GROQ_BASE_URL : "https://api.openai.com/v1";
    String model = _engine == Engine.GROQ ? (fast ? "whisper-large-v3-turbo" : "whisper-large-v3") : "whisper-1";
    String vocab = VoicePunctuationHelper.getVoiceVocabulary(_ctx);
    // Only the user's own words + earlier text. Example sentences here leak into the transcript.
    String hint = vocab.isEmpty() ? "" : vocab + "।";
    String tail = ctxTail.length() > 100 ? ctxTail.substring(ctxTail.length() - 100) : ctxTail;
    String prompt = (hint + " " + tail).trim();

    // Short clips: language auto-detection is unreliable, so a Bengali keyboard forces Bengali.
    // Longer clips: auto-detect (Bengali / Hindi / English); if the guess is some other
    // language, redo the request as Bengali.
    boolean shortClip = wav.length < 44 + SAMPLE_RATE * 2 * 2;
    String force = (lang2.equals("bn") && shortClip) ? "bn" : null;
    JSONObject r = whisperCall(wav, base, model, prompt, force);
    if (r == null) return "";
    String det = r.optString("language", "").toLowerCase(Locale.ROOT);
    Log.d("TypoVoice", "Whisper engine=" + _engine + " model=" + model + " sec=" + ((wav.length - 44) / (SAMPLE_RATE * 2)) + " detLang=" + det + " chars=" + r.optString("text", "").length());
    if (force == null && lang2.equals("bn"))
    {
      if (!det.isEmpty() && !det.equals("bengali") && !det.equals("hindi") && !det.equals("english")
          && !det.equals("bn") && !det.equals("hi") && !det.equals("en"))
      {
        JSONObject r2 = whisperCall(wav, base, model, prompt, "bn");
        if (r2 != null) r = r2;
      }
    }
    return r.optString("text", "");
  }

  private JSONObject whisperCall(byte[] wav, String base, String model, String prompt, String lang)
      throws java.io.IOException
  {
    String boundary = "----tb" + System.nanoTime();
    HttpURLConnection c = (HttpURLConnection) new URL(base + "/audio/transcriptions").openConnection();
    try
    {
      c.setRequestMethod("POST");
      c.setConnectTimeout(10000);
      c.setReadTimeout(wav.length > SAMPLE_RATE * 2 * 30 ? 180000 : 30000);
      c.setDoOutput(true);
      c.setRequestProperty("Authorization", "Bearer " + _key);
      c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
      try (OutputStream os = c.getOutputStream())
      {
        field(os, boundary, "model", model);
        if (lang != null) field(os, boundary, "language", lang);
        field(os, boundary, "temperature", "0");
        field(os, boundary, "response_format", "verbose_json");
        if (!prompt.isEmpty()) field(os, boundary, "prompt", prompt);
        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\n"
            + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        os.write(wav);
        os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
      }
      int code = c.getResponseCode();
      String body = read(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
      if (code == 401 || code == 403) { postError("API key ঠিক নয় বা অনুমতি নেই (" + code + ")"); return null; }
      if (code == 429) throw new java.io.IOException("rate limited");
      if (code < 200 || code >= 300) { postError("ভয়েস সার্ভার ত্রুটি " + code); return null; }
      return new JSONObject(body);
    }
    catch (org.json.JSONException e) { throw new java.io.IOException(e); }
    finally { c.disconnect(); }
  }

  private String transcribeGemini(byte[] wav, String lang2) throws java.io.IOException
  {
    String model = GeminiAiService.getModel(_ctx);
    if (model == null || model.isEmpty()) model = GeminiAiService.DEFAULT_MODEL;
    HttpURLConnection c = (HttpURLConnection) new URL(
        "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + _key)
        .openConnection();
    try
    {
      JSONObject root = new JSONObject();
      JSONArray parts = new JSONArray();
      parts.put(new JSONObject().put("text",
          "Transcribe this audio exactly as spoken, word for word, without skipping or changing any word (keep the speaker's own word forms). "
          + "Numbers spoken as words stay words, except numbering like 'চার নং' / 'এক নম্বর' which is written with digits (৪নং, ১ নম্বর). "
          + (VoicePunctuationHelper.getVoiceVocabulary(_ctx).isEmpty() ? "" : "These names/words are spelled exactly like this: " + VoicePunctuationHelper.getVoiceVocabulary(_ctx) + ". ")
          + "The speaker mostly speaks "
          + "Bengali, Hindi or English, sometimes mixed. Write each language in its own script (Bengali in Bengali script, Hindi in Devanagari, English in Latin letters). "
          + "Add natural punctuation. Output ONLY the transcript. If there is no clear speech, output nothing."));
      parts.put(new JSONObject().put("inline_data", new JSONObject()
          .put("mime_type", "audio/wav")
          .put("data", Base64.encodeToString(wav, Base64.NO_WRAP))));
      root.put("contents", new JSONArray().put(new JSONObject().put("parts", parts)));
      root.put("generationConfig", new JSONObject().put("temperature", 0));
      c.setRequestMethod("POST");
      c.setConnectTimeout(10000);
      c.setReadTimeout(wav.length > SAMPLE_RATE * 2 * 30 ? 180000 : 40000);
      c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      try (OutputStream os = c.getOutputStream()) { os.write(root.toString().getBytes(StandardCharsets.UTF_8)); }
      int code = c.getResponseCode();
      String body = read(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
      if (code == 400 || code == 401 || code == 403) { postError("Gemini API key ঠিক নয় (" + code + ")"); return ""; }
      if (code == 429 || code >= 500) throw new java.io.IOException("server " + code);
      if (code < 200 || code >= 300) return "";
      JSONArray cands = new JSONObject(body).optJSONArray("candidates");
      if (cands == null || cands.length() == 0) return "";
      JSONArray p = cands.getJSONObject(0).getJSONObject("content").optJSONArray("parts");
      if (p == null || p.length() == 0) return "";
      return p.getJSONObject(0).optString("text", "");
    }
    catch (org.json.JSONException e) { return ""; }
    finally { c.disconnect(); }
  }

  private static void field(OutputStream os, String b, String name, String value) throws java.io.IOException
  {
    os.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n" + value + "\r\n")
        .getBytes(StandardCharsets.UTF_8));
  }

  private static String read(InputStream in) throws java.io.IOException
  {
    if (in == null) return "";
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[4096];
    int n;
    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    in.close();
    return out.toString("UTF-8");
  }

  static byte[] toWav(byte[] pcm)
  {
    byte[] boosted = normalizePcm(pcm);
    int len = boosted.length;
    byte[] h = new byte[44];
    putStr(h, 0, "RIFF"); putInt(h, 4, 36 + len); putStr(h, 8, "WAVE"); putStr(h, 12, "fmt ");
    putInt(h, 16, 16); h[20] = 1; h[22] = 1; putInt(h, 24, SAMPLE_RATE);
    putInt(h, 28, SAMPLE_RATE * 2); h[32] = 2; h[34] = 16; putStr(h, 36, "data"); putInt(h, 40, len);
    byte[] wav = new byte[44 + len];
    System.arraycopy(h, 0, wav, 0, 44);
    System.arraycopy(boosted, 0, wav, 44, len);
    return wav;
  }

  /**
   * Gentle normalization ONLY for moderate near-field speech (never amplifies quiet distant room
   * chatter peak < 1800, and caps gain at 2.0x so close speech is never distorted).
   */
  static byte[] normalizePcm(byte[] pcm)
  {
    if (pcm == null || pcm.length < 2) return pcm;
    int peak = 0;
    for (int i = 0; i + 1 < pcm.length; i += 2)
    {
      int s = (short) ((pcm[i] & 0xff) | ((pcm[i + 1] & 0xff) << 8));
      int a = s < 0 ? -s : s;
      if (a > peak) peak = a;
    }
    if (peak < 1800 || peak >= 16000) return pcm;
    double gain = Math.min(2.0, 20000.0 / peak);
    if (gain <= 1.15) return pcm;
    byte[] out = new byte[pcm.length];
    for (int i = 0; i + 1 < pcm.length; i += 2)
    {
      int s = (short) ((pcm[i] & 0xff) | ((pcm[i + 1] & 0xff) << 8));
      int scaled = (int) Math.round(s * gain);
      if (scaled > 32767) scaled = 32767;
      else if (scaled < -32768) scaled = -32768;
      out[i] = (byte) (scaled & 0xff);
      out[i + 1] = (byte) ((scaled >> 8) & 0xff);
    }
    return out;
  }

  private static void putStr(byte[] b, int o, String s) { for (int i = 0; i < s.length(); i++) b[o + i] = (byte) s.charAt(i); }
  private static void putInt(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24); }
}
