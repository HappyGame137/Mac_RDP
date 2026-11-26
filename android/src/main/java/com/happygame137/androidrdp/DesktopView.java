package com.happygame137.androidrdp;

import android.content.Context;
import android.graphics.Canvas;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import com.freerdp.freerdpcore.presentation.RailWindowManager;
import com.freerdp.freerdpcore.presentation.SessionInputManager;
import com.freerdp.freerdpcore.presentation.SessionView;

final class DesktopView extends SessionView {
    private SessionInputManager input;
    private RailWindowManager railWindows;
    private Runnable firstDraw;

    DesktopView(Context context) {
        super(context);
        setId(com.freerdp.freerdpcore.R.id.sessionView);
        setContentDescription("远程桌面");
    }

    void setInputManager(SessionInputManager input) {
        this.input = input;
    }

    void setRailWindows(RailWindowManager windows) {
        railWindows = windows;
    }

    void repaint(Runnable firstDraw) {
        if (this.firstDraw == null) {
            this.firstDraw = firstDraw;
        }
        postInvalidateOnAnimation();
    }

    @Override public void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (firstDraw != null) {
            Runnable callback = firstDraw;
            firstDraw = null;
            post(callback);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (railWindows != null && !railWindows.hitsWindow(event.getX(), event.getY())) {
                return false;
            }
            requestFocus();
        }
        return super.onTouchEvent(event);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (railWindows != null && (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_SCROLL)
                && !railWindows.hitsWindow(event.getX(), event.getY())) {
            return false;
        }
        return super.onGenericMotionEvent(event);
    }

    void pressKey(int code) {
        input.onAndroidKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        input.onAndroidKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    @Override public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo attrs) {
        attrs.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        attrs.imeOptions = EditorInfo.IME_ACTION_NONE | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING;
        return new BaseInputConnection(this, true) {
            private void send(CharSequence text) {
                for (int i = 0; i < text.length(); i++) {
                    char ch = text.charAt(i);
                    if (ch == '\n') {
                        pressKey(KeyEvent.KEYCODE_ENTER);
                    } else {
                        input.processUnicodeKey(ch);
                    }
                }
            }

            @Override public boolean commitText(CharSequence text, int cursor) {
                send(text);
                removeComposingSpans(getEditable());
                getEditable().clear();
                return true;
            }

            @Override public boolean finishComposingText() {
                send(getEditable());
                getEditable().clear();
                return super.finishComposingText();
            }

            @Override public boolean deleteSurroundingText(int before, int after) {
                if (getEditable().length() > 0) {
                    return super.deleteSurroundingText(before, after);
                }
                for (int i = 0; i < Math.min(before, 64); i++) {
                    pressKey(KeyEvent.KEYCODE_DEL);
                }
                for (int i = 0; i < Math.min(after, 64); i++) {
                    pressKey(KeyEvent.KEYCODE_FORWARD_DEL);
                }
                return true;
            }

            @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                if (getEditable().length() > 0) {
                    return super.deleteSurroundingTextInCodePoints(before, after);
                }
                return deleteSurroundingText(before, after);
            }
        };
    }
}
