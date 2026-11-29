package castech.emvtxn;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * REV-03 (6.2.29 mock): the full-screen reversal notice frontline staff asked for
 * ("they don't know it's happening"). Laid over whatever screen is showing.
 *
 * <ul>
 *   <li>{@link State#IN_PROGRESS}: amber, spinner, no button. Replaced by the result.</li>
 *   <li>{@link State#REVERSED}: red, needs OK. The host confirmed the reversal.</li>
 *   <li>{@link State#NOT_COMPLETED}: red, needs OK. The reversal could not be delivered.</li>
 * </ul>
 * All calls must be made on the UI thread.
 */
public final class ReversalBanner {

    public enum State { IN_PROGRESS, REVERSED, NOT_COMPLETED }

    private static View showing;

    private ReversalBanner() {}

    /** Shows (or replaces) the banner. {@code onOk} runs after the worker taps OK; may be null. */
    public static void show(Activity activity, State state, long amountCents, long whenMillis, Runnable onOk) {
        if (activity == null || activity.isFinishing()) return;
        ViewGroup root = activity.findViewById(android.R.id.content);
        if (root == null) return;
        hide();

        View v = LayoutInflater.from(activity).inflate(R.layout.overlay_reversal_banner, root, false);
        View card = v.findViewById(R.id.reversal_banner_card);
        TextView title = v.findViewById(R.id.reversal_banner_title);
        TextView instruction = v.findViewById(R.id.reversal_banner_instruction);
        TextView detail = v.findViewById(R.id.reversal_banner_detail);
        TextView amount = v.findViewById(R.id.reversal_banner_amount);
        View progress = v.findViewById(R.id.reversal_banner_progress);
        Button ok = v.findViewById(R.id.reversal_banner_ok);

        amount.setText(formatAmountAndTime(amountCents, whenMillis));

        int color;
        switch (state) {
            case IN_PROGRESS:
                color = activity.getResources().getColor(R.color.reversal_banner_amber);
                title.setText(R.string.reversal_banner_title_in_progress);
                instruction.setText(R.string.reversal_banner_instruction_in_progress);
                detail.setVisibility(View.GONE);
                progress.setVisibility(View.VISIBLE);
                ok.setVisibility(View.GONE);
                break;
            case REVERSED:
                color = activity.getResources().getColor(R.color.reversal_banner_red);
                title.setText(R.string.reversal_banner_title_reversed);
                instruction.setText(R.string.reversal_banner_instruction_reversed);
                detail.setText(R.string.reversal_banner_detail_reversed);
                progress.setVisibility(View.GONE);
                ok.setVisibility(View.VISIBLE);
                break;
            default:
                color = activity.getResources().getColor(R.color.reversal_banner_red);
                title.setText(R.string.reversal_banner_title_not_completed);
                instruction.setText(R.string.reversal_banner_instruction_not_completed);
                detail.setText(R.string.reversal_banner_detail_not_completed);
                progress.setVisibility(View.GONE);
                ok.setVisibility(View.VISIBLE);
                break;
        }
        card.setBackgroundColor(color);
        ok.setTextColor(color);
        ok.setOnClickListener(b -> {
            hide();
            if (onOk != null) onOk.run();
        });

        root.addView(v, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        v.bringToFront();
        showing = v;

        if (state != State.IN_PROGRESS && GlobalPara.audio != null) {
            try { GlobalPara.audio.playAlertSound(); } catch (Throwable ignore) {}
        }
    }

    public static boolean isShowing() {
        return showing != null;
    }

    public static void hide() {
        View v = showing;
        showing = null;
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    /** "$70.00 · 10:32 AM" */
    static String formatAmountAndTime(long amountCents, long whenMillis) {
        String time = new SimpleDateFormat("h:mm a", Locale.US).format(new Date(whenMillis));
        return String.format(Locale.US, "$%d.%02d · %s", amountCents / 100, amountCents % 100, time);
    }
}
