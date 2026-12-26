package io.github.c0decave.axross.companion;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.c0decave.axross.companion.protocol.Pairing;

/**
 * The pairing question: the number, to compare with the computer's screen,
 * and Yes or No. Opened from the notification ({@link Notes#pairQuestion});
 * exported to nobody, takes nothing from its intent (the number comes from
 * {@link SecureGlue}, never from an extra). Yes only counts together with
 * the computer's own yes (docs/PROTOCOL.md, "Authenticated channel").
 *
 * <p>UNCOMPILED: see {@link SecureGlue}.
 */
public final class PairActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // (the number is not for a screenshot or a screen share)
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        String sas = SecureGlue.sas();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText(R.string.pair_title);
        title.setTextSize(20);
        box.addView(title);
        if (sas == null) {
            TextView none = new TextView(this);
            none.setText(R.string.pair_none);
            box.addView(none);
            Button close = new Button(this);
            close.setText(R.string.pair_close);
            close.setOnClickListener(v -> finish());
            box.addView(close);
            setContentView(box);
            return;
        }
        TextView number = new TextView(this);
        number.setText(sas);
        number.setTextSize(40);
        number.setGravity(Gravity.CENTER);
        number.setPadding(0, pad, 0, pad);
        box.addView(number);
        TextView how = new TextView(this);
        how.setText(getString(R.string.pair_text, SecureGlue.fingerprint()));
        box.addView(how);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        Button no = new Button(this);
        no.setText(R.string.pair_no);
        no.setOnClickListener(v -> answer(false));
        Button yes = new Button(this);
        yes.setText(R.string.pair_yes);
        // (taps through an overlay are ignored: tapjacking)
        yes.setFilterTouchesWhenObscured(true);
        yes.setOnClickListener(v -> answer(true));
        buttons.addView(no);
        buttons.addView(yes);
        box.addView(buttons);
        setContentView(box);
    }

    private void answer(boolean yes) {
        Pairing p = SecureGlue.pairing();
        if (p != null) {
            p.userAnswer(yes);
        }
        finish();
    }
}
