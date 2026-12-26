package org.thoughtcrime.securesms.util;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.ConnectivityManager;
import android.os.Build;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import org.signal.core.util.logging.Log;

import java.util.Locale;

public class TelephonyUtil {
  private static final String TAG = Log.tag(TelephonyUtil.class);

  public static TelephonyManager getManager(final Context context) {
    return (TelephonyManager)context.getSystemService(Context.TELEPHONY_SERVICE);
  }

  public static String getMccMnc(final Context context) {
    final TelephonyManager tm = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
    final int configMcc = context.getResources().getConfiguration().mcc;
    final int configMnc = context.getResources().getConfiguration().mnc;
    if (tm.getSimState() == TelephonyManager.SIM_STATE_READY) {
      Log.i(TAG, "Choosing MCC+MNC info from TelephonyManager.getSimOperator()");
      return tm.getSimOperator();
    } else if (tm.getPhoneType() != TelephonyManager.PHONE_TYPE_CDMA) {
      Log.i(TAG, "Choosing MCC+MNC info from TelephonyManager.getNetworkOperator()");
      return tm.getNetworkOperator();
    } else if (configMcc != 0 && configMnc != 0) {
      Log.i(TAG, "Choosing MCC+MNC info from current context's Configuration");
      return String.format(Locale.ROOT, "%03d%d",
          configMcc,
          configMnc == Configuration.MNC_ZERO ? 0 : configMnc);
    } else {
      return null;
    }
  }

  public static String getApn(final Context context) {
    final ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
    return cm.getNetworkInfo(ConnectivityManager.TYPE_MOBILE_MMS).getExtraInfo();
  }

  public static boolean isAnyPstnLineBusy(@NonNull Context context) {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
          ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
        // getCallState() also counts self-managed VoIP calls. Let Telecom arbitrate those calls.
        TelecomManager telecom = context.getSystemService(TelecomManager.class);
        return telecom != null && telecom.isInManagedCall();
      }

      return Build.VERSION.SDK_INT < Build.VERSION_CODES.S && getManager(context).getCallState() != TelephonyManager.CALL_STATE_IDLE;
    } catch (SecurityException e) {
      Log.w(TAG, "Failed to determine if busy!", e);
      return false;
    }
  }
}
