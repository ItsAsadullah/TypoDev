package typodev.keyboard;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Spanned;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import typodev.keyboard.ai.SlashCommand;
import typodev.keyboard.suggestions.Suggestions;
import typodev.keyboard.suggestions.UserVocabularyStore;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 34)
public class SuggestionBackspaceAndLagFixesTest
{
  private static final class BufferEditor
  {
    final StringBuilder text = new StringBuilder();
    final StringBuilder composing = new StringBuilder();
    final AtomicInteger textBeforeCalls = new AtomicInteger();
    final AtomicInteger largeTextBeforeCalls = new AtomicInteger();
    final AtomicInteger surroundingCalls = new AtomicInteger();
    final AtomicInteger delKeyUpCalls = new AtomicInteger();
    final InputConnection connection;

    BufferEditor()
    {
      connection = (InputConnection) Proxy.newProxyInstance(
          InputConnection.class.getClassLoader(),
          new Class<?>[] { InputConnection.class },
          (proxy, method, args) -> {
            switch (method.getName())
            {
              case "commitText":
                composing.setLength(0);
                if (args[0] != null) text.append(args[0]);
                return true;
              case "setComposingText":
                composing.setLength(0);
                if (args[0] != null) composing.append(args[0]);
                return true;
              case "finishComposingText":
                if (composing.length() > 0)
                {
                  text.append(composing);
                  composing.setLength(0);
                }
                return true;
              case "deleteSurroundingText":
              {
                int before = Math.max(0, (Integer) args[0]);
                int start = Math.max(0, text.length() - before);
                text.delete(start, text.length());
                return true;
              }
              case "sendKeyEvent":
              {
                KeyEvent ev = (KeyEvent) args[0];
                if (ev != null && ev.getAction() == KeyEvent.ACTION_UP
                    && ev.getKeyCode() == KeyEvent.KEYCODE_DEL)
                {
                  delKeyUpCalls.incrementAndGet();
                  if (text.length() > 0)
                  {
                    int cp = Character.codePointBefore(text, text.length());
                    text.delete(text.length() - Character.charCount(cp), text.length());
                  }
                }
                return true;
              }
              case "getTextBeforeCursor":
              {
                int n = (Integer) args[0];
                textBeforeCalls.incrementAndGet();
                if (n >= 1024) largeTextBeforeCalls.incrementAndGet();
                String s = text.toString();
                return s.substring(Math.max(0, s.length() - n));
              }
              case "getTextAfterCursor":
                return "";
              case "getSelectedText":
                return "";
              case "getSurroundingText":
                surroundingCalls.incrementAndGet();
                return null;
              case "beginBatchEdit":
              case "endBatchEdit":
                return true;
              default:
                Class<?> rt = method.getReturnType();
                if (rt == boolean.class) return false;
                if (rt == int.class) return 0;
                return null;
            }
          });
    }
  }

  private KeyEventHandler.IReceiver createReceiver(BufferEditor editor, AtomicInteger slashChecks)
  {
    return new KeyEventHandler.IReceiver()
    {
      @Override public void handle_event_key(KeyValue.Event ev) {}
      @Override public void set_shift_state(boolean state, boolean lock) {}
      @Override public void set_compose_pending(boolean pending) {}
      @Override public void selection_state_changed(boolean ongoing) {}
      @Override public InputConnection getCurrentInputConnection() { return editor.connection; }
      @Override public Handler getHandler() { return new Handler(Looper.getMainLooper()); }
      @Override public void set_suggestions(Suggestions suggestions) {}
      @Override public CharSequence getTextBeforeCursor(int n, int flags)
      {
        return editor.connection.getTextBeforeCursor(n, flags);
      }
      @Override public boolean isSlashCommandTokenActive()
      {
        if (slashChecks != null) slashChecks.incrementAndGet();
        return false;
      }
    };
  }

  @Test
  public void tappingSuggestionThenBackspaceDeletesOneCharInsteadOfRevertingPrefix()
  {
    Context ctx = RuntimeEnvironment.getApplication();
    BufferEditor editor = new BufferEditor();
    KeyEventHandler.IReceiver receiver = createReceiver(editor, null);

    Config conf = new Config();
    conf.editor_config.should_show_candidates_view = true;
    conf.editor_config.allow_personalized_learning = true;
    conf.is_bengali_mode = true;
    conf.is_avro_mode = false;
    conf.space_bar_auto_complete = false;

    UserVocabularyStore vocab = UserVocabularyStore.instance(ctx);
    vocab.clearLearnedData();

    Suggestions suggestions = new Suggestions(receiver, conf, ctx);
    KeyEventHandler handler = new KeyEventHandler(receiver, suggestions);
    handler.started(conf);

    // User types "বাংলা"
    handler.send_text("ব");
    handler.send_text("া");
    handler.send_text("ং");
    handler.send_text("ল");
    handler.send_text("া");
    assertEquals("বাংলা", editor.text.toString());

    // User explicitly taps "বাংলাদেশ" from the suggestion bar
    handler.suggestion_entered("বাংলাদেশ");
    assertEquals("বাংলাদেশ ", editor.text.toString());

    // Pressing Backspace must delete 1 char (the trailing space), NOT revert to "বাংলা"
    handler.handle_backspace();
    assertEquals("বাংলাদেশ", editor.text.toString());
    assertEquals(1, editor.delKeyUpCalls.get());

    // Pressing Backspace again deletes only "শ" -> "বাংলাদে"
    handler.handle_backspace();
    assertEquals("বাংলাদে", editor.text.toString());
    assertEquals(2, editor.delKeyUpCalls.get());

    // Tapped word must never receive a bogus rejection penalty
    assertEquals(0f, vocab.getRejectionPenalty("বাংলাদেশ"), 0.0001f);
  }

  @Test
  public void avroSuggestionTapAndSpacebarCommitThenBackspaceDeleteNormally()
  {
    BufferEditor editor = new BufferEditor();
    KeyEventHandler.IReceiver receiver = createReceiver(editor, null);

    Config conf = new Config();
    conf.editor_config.should_show_candidates_view = true;
    conf.is_bengali_mode = true;
    conf.is_avro_mode = true;
    conf.space_bar_auto_complete = true;

    Suggestions suggestions = new Suggestions(receiver, conf, null);
    KeyEventHandler handler = new KeyEventHandler(receiver, suggestions);
    handler.started(conf);

    // 1. Type "bangla" in Avro and tap "বাংলাদেশ" in suggestion bar
    for (char c : "bangla".toCharArray()) handler.send_text(String.valueOf(c));
    handler.suggestion_entered("বাংলাদেশ");
    assertEquals("বাংলাদেশ ", editor.text.toString());

    // Backspace must delete only trailing space, then "শ", NEVER revert to "bangla"
    handler.handle_backspace();
    assertEquals("বাংলাদেশ", editor.text.toString());
    handler.handle_backspace();
    assertEquals("বাংলাদে", editor.text.toString());

    // 2. Type "khoma" in Avro and commit with Spacebar -> "ক্ষমা "
    editor.text.setLength(0);
    for (char c : "khoma".toCharArray()) handler.send_text(String.valueOf(c));
    handler.handle_space_bar();
    assertEquals("ক্ষমা ", editor.text.toString());

    // Backspace after Spacebar must delete only trailing space, NEVER revert to "khoma"
    handler.handle_backspace();
    assertEquals("ক্ষমা", editor.text.toString());
  }

  @Test
  public void automaticSpacebarAutocorrectStillUndoesOnBackspace()
  {
    BufferEditor editor = new BufferEditor();
    KeyEventHandler.IReceiver receiver = createReceiver(editor, null);

    Config conf = new Config();
    conf.editor_config.should_show_candidates_view = true;
    conf.is_bengali_mode = false;
    conf.is_avro_mode = false;
    conf.space_bar_auto_complete = true;

    Suggestions suggestions = new Suggestions(receiver, conf, null);
    KeyEventHandler handler = new KeyEventHandler(receiver, suggestions);
    handler.started(conf);

    handler.send_text("i");
    handler.send_text("m");
    assertTrue("Expected 'im' to trigger autocorrect to \"I'm\"", suggestions.should_autocorrect);
    handler.handle_space_bar();
    assertEquals("I'm ", editor.text.toString());

    // Immediate backspace after automatic spacebar autocorrect reverts to "im"
    handler.handle_backspace();
    assertEquals("im", editor.text.toString());
  }

  @Test
  public void avroTypingSkipsUnusedEditorTextBeforeCursorAndSlashChecks()
  {
    BufferEditor editor = new BufferEditor();
    AtomicInteger slashChecks = new AtomicInteger();
    KeyEventHandler.IReceiver receiver = createReceiver(editor, slashChecks);

    Config conf = new Config();
    conf.editor_config.should_show_candidates_view = true;
    conf.is_bengali_mode = true;
    conf.is_avro_mode = true;

    Suggestions suggestions = new Suggestions(receiver, conf, null);
    KeyEventHandler handler = new KeyEventHandler(receiver, suggestions);
    handler.started(conf);

    editor.textBeforeCalls.set(0);
    slashChecks.set(0);

    for (char c : "bangladesh".toCharArray())
    {
      handler.send_text(String.valueOf(c));
    }

    assertEquals("Avro composing must not query getTextBeforeCursor during word entry",
        0, editor.textBeforeCalls.get());
    assertEquals("Slash check should run at most once at start of an Avro word, not every letter",
        1, slashChecks.get());
  }

  @Test
  public void nonAvroTypingNeverCallsSlashCheckInsideIsAvroActive()
  {
    BufferEditor editor = new BufferEditor();
    AtomicInteger slashChecks = new AtomicInteger();
    KeyEventHandler.IReceiver receiver = createReceiver(editor, slashChecks);

    Config conf = new Config();
    conf.editor_config.should_show_candidates_view = true;
    conf.is_bengali_mode = false;
    conf.is_avro_mode = false;

    Suggestions suggestions = new Suggestions(receiver, conf, null);
    KeyEventHandler handler = new KeyEventHandler(receiver, suggestions);
    handler.started(conf);

    for (char c : "hello".toCharArray())
    {
      handler.send_text(String.valueOf(c));
    }
    assertEquals("Non-Avro typing must never call isSlashCommandTokenActive in isAvroActive()",
        0, slashChecks.get());
  }

  @Test
  public void staleSelectionEchoDuringFastTypingDoesNotTriggerEditorRefresh()
  {
    BufferEditor editor = new BufferEditor();
    Config conf = new Config();
    conf.editor_config.initial_sel_start = 0;
    conf.editor_config.initial_sel_end = 0;
    CurrentlyTypedWord tracker = new CurrentlyTypedWord(new Handler(Looper.getMainLooper()), w -> {});
    tracker.started(conf, editor.connection);

    editor.surroundingCalls.set(0);
    editor.textBeforeCalls.set(0);

    // Simulate rapid burst: "abc" typed before editor echoes selection for 'a'
    tracker.typed("a");
    tracker.typed("b");
    tracker.typed("c");
    assertEquals("abc", tracker.get());

    // Stale forward echo for 'a' (0 -> 1 while local cursor is 3)
    tracker.selection_updated(0, 1, 1);
    assertEquals("abc", tracker.get());
    assertEquals("Stale typing echo must not trigger getSurroundingText IPC",
        0, editor.surroundingCalls.get());
    assertEquals("Stale typing echo must not trigger getTextBeforeCursor IPC",
        0, editor.textBeforeCalls.get());

    // Final echo catches up to cursor=3
    tracker.selection_updated(2, 3, 3);
    assertEquals(0, editor.surroundingCalls.get());

    // Explicit backward cursor tap (3 -> 1) MUST refresh immediately
    tracker.selection_updated(3, 1, 1);
    assertTrue("Explicit backward cursor move must refresh from editor",
        editor.surroundingCalls.get() > 0 || editor.textBeforeCalls.get() > 0);
  }

  @Test
  public void slashCommandCacheSkipsRepeatedReadsDuringOrdinaryTypingAndStillDetectsSlash()
  {
    BufferEditor editor = new BufferEditor();
    EditorInfo info = new EditorInfo();
    info.inputType = InputType.TYPE_CLASS_TEXT;
    info.packageName = "test.chat";
    Keyboard2 keyboard = new Keyboard2()
    {
      @Override public InputConnection getTargetAppInputConnection() { return editor.connection; }
      @Override public InputConnection getCurrentInputConnection() { return editor.connection; }
      @Override public EditorInfo getCurrentInputEditorInfo() { return info; }
    };
    ServiceController.of(keyboard, null).create();
    try
    {
      keyboard.onStartInput(info, false);
      keyboard.onStartInputView(info, false);

      // Initial check on empty field reads editor once and caches empty line state
      assertNull(keyboard.getSlashCommandInput());
      int readsAfterStart = editor.largeTextBeforeCalls.get();
      assertTrue("Initial check must perform an editor read", readsAfterStart >= 1);

      // Typing ordinary sentence on the line + forward onUpdateSelection echoes
      KeyEventHandler keh = keyboard.getKeyEventHandler();
      int cursor = 0;
      for (char c : "hello world".toCharArray())
      {
        int prev = cursor;
        keh.send_text(String.valueOf(c));
        cursor++;
        keyboard.onUpdateSelection(prev, prev, cursor, cursor, -1, -1);
      }

      assertEquals("Ordinary typing must not trigger repeated 4096-char SlashCommand IPC reads",
          readsAfterStart, editor.largeTextBeforeCalls.get());

      // Now press newline and type "/re" -> slash command MUST be detected immediately
      keh.send_text("\n");
      keh.send_text("/");
      keh.send_text("r");
      keh.send_text("e");
      SlashCommand.Input input = keyboard.getSlashCommandInput();
      assertNotNull("Slash command after newline must be detected", input);
      assertEquals("re", input.prefix);
      assertTrue(input.suggestions().contains(SlashCommand.REWRITE));
      assertTrue(input.suggestions().contains(SlashCommand.REPLY));

      // Backspace on slash token updates prefix live
      keh.handle_backspace();
      SlashCommand.Input afterDel = keyboard.getSlashCommandInput();
      assertNotNull(afterDel);
      assertEquals("r", afterDel.prefix);
    }
    finally
    {
      keyboard.onDestroy();
    }
  }

  @Test
  public void banglaFontInstallStylesDynamicallyAddedViewsImmediately()
  {
    Context ctx = RuntimeEnvironment.getApplication();
    LinearLayout root = new LinearLayout(ctx);
    BanglaFont.install(root);

    TextView dynamic = new TextView(ctx);
    dynamic.setText("বাংলাদেশ");
    root.addView(dynamic);

    assertTrue("Dynamically added TextView should receive BanglaFont spans on addView",
        dynamic.getText() instanceof Spanned);
    Spanned spanned = (Spanned) dynamic.getText();
    assertEquals(1, spanned.getSpans(0, spanned.length(), BanglaFont.Span.class).length);
  }

  @Test
  public void appUpdateCheckerHandlesRedirectAndManifestWithoutGitHubApiRateLimit()
  {
    AppUpdateChecker.ReleaseInfo fromAbsRedirect = AppUpdateChecker.parseReleaseFromRedirectUrl(
        "https://github.com/ItsAsadullah/TypoDev/releases/tag/v2.1.9?ref=latest");
    assertNotNull(fromAbsRedirect);
    assertEquals("2.1.9", fromAbsRedirect.version);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/download/v2.1.9/TypoDev-2.1.9-release.apk",
        fromAbsRedirect.downloadUrl);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/tag/v2.1.9",
        fromAbsRedirect.releasePageUrl);

    AppUpdateChecker.ReleaseInfo fromRelRedirect = AppUpdateChecker.parseReleaseFromRedirectUrl(
        "/ItsAsadullah/TypoDev/releases/tag/v2.2.0/");
    assertNotNull(fromRelRedirect);
    assertEquals("2.2.0", fromRelRedirect.version);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/download/v2.2.0/TypoDev-2.2.0-release.apk",
        fromRelRedirect.downloadUrl);

    String manifestJson = "{"
        + "\"tag_name\":\"v2.1.9\","
        + "\"name\":\"TypoDev 2.1.9\","
        + "\"body\":\"Fixed HTTP 403 update check\","
        + "\"html_url\":\"https://github.com/ItsAsadullah/TypoDev/releases/tag/v2.1.9\","
        + "\"assets\":[{\"name\":\"TypoDev-2.1.9-release.apk\","
        + "\"browser_download_url\":\"https://github.com/ItsAsadullah/TypoDev/releases/download/v2.1.9/TypoDev-2.1.9-release.apk\"}]"
        + "}";
    AppUpdateChecker.ReleaseInfo manifestInfo = AppUpdateChecker.parseLatestReleaseJson(manifestJson);
    assertNotNull(manifestInfo);

    // Same version: merge preserves rich notes from CDN manifest while redirect confirms tag
    AppUpdateChecker.ReleaseInfo merged = AppUpdateChecker.selectBestRelease(fromAbsRedirect, manifestInfo);
    assertNotNull(merged);
    assertEquals("2.1.9", merged.version);
    assertEquals("Fixed HTTP 403 update check", merged.notes);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/download/v2.1.9/TypoDev-2.1.9-release.apk",
        merged.downloadUrl);

    // Newer redirect tag wins even if CDN manifest is stale and GitHub API returned 403 (null)
    AppUpdateChecker.ReleaseInfo newerWins = AppUpdateChecker.selectBestRelease(fromRelRedirect, manifestInfo);
    assertNotNull(newerWins);
    assertEquals("2.2.0", newerWins.version);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/download/v2.2.0/TypoDev-2.2.0-release.apk",
        newerWins.downloadUrl);
    assertEquals("2.2.0", AppUpdateChecker.selectBestRelease(newerWins, null).version);

    // Minimal JSON without assets still resolves direct release APK URL
    AppUpdateChecker.ReleaseInfo minimal = AppUpdateChecker.parseLatestReleaseJson("{\"tag_name\":\"v2.1.9\"}");
    assertNotNull(minimal);
    assertEquals("https://github.com/ItsAsadullah/TypoDev/releases/download/v2.1.9/TypoDev-2.1.9-release.apk",
        minimal.downloadUrl);
  }
}
