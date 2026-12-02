package app.clovis.pocket;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Reçoit l'écart de la notification « Claude travaille » par l'utilisateur (1.34). NON exporté ; intention immuable. */
public final class WorkDismissReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && WorkDecision.ACTION_DISMISSED.equals(intent.getAction())) {
            WorkNotifier.handle(context.getApplicationContext(), WorkDecision.ACTION_DISMISSED);
        }
    }
}
