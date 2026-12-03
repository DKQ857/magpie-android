// PackageInstaller's answer to our commit: either "here is the dialog the user
// must confirm" (STATUS_PENDING_USER_ACTION), or the outcome.

package ai.usemagpie.android;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.util.Log;
import android.widget.Toast;

public class UpdateInstallReceiver extends BroadcastReceiver {

    private static final String TAG = "magpie";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !intent.hasExtra(PackageInstaller.EXTRA_STATUS)) {
            return; // not an installer's broadcast
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    context.startActivity(confirm);
                }
                break;
            }
            case PackageInstaller.STATUS_SUCCESS:
                Toast.makeText(context, "已安装新版本", Toast.LENGTH_SHORT).show();
                break;
            default: {
                String why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                Log.w(TAG, "install failed: " + status + " " + why);
                Toast.makeText(context, "没有装成：" + why, Toast.LENGTH_LONG).show();
                break;
            }
        }
    }
}
