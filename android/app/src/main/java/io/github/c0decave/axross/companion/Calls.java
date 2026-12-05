package io.github.c0decave.axross.companion;

import android.Manifest;
import android.content.ContentResolver;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.CallLog;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import io.github.c0decave.axross.companion.protocol.CallRows;
import io.github.c0decave.axross.companion.protocol.ErrorCode;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The phone's call log (read only), in the protocol's objects (calls.list). */
final class Calls {
    private final Context context;
    private final ContentResolver cr;

    Calls(Context context) {
        this.context = context;
        this.cr = context.getContentResolver();
    }

    Map<String, Object> list(int offset, int limit) throws RequestException {
        Perms.require(context, "READ_CALL_LOG");
        Map<String, Integer> slots = slots();
        List<String> accounts = new ArrayList<>();
        List<Object> out = new ArrayList<>();
        int total;
        Cursor c;
        try {
            c = cr.query(CallLog.Calls.CONTENT_URI, new String[] {
                    CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE,
                    CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.PHONE_ACCOUNT_ID,
                    CallLog.Calls.FEATURES, CallLog.Calls.NUMBER_PRESENTATION},
                    null, null, CallLog.Calls.DATE + " DESC, " + CallLog.Calls._ID + " DESC");
        } catch (SecurityException e) {
            throw RequestException.permission("READ_CALL_LOG");
        }
        if (c == null) {
            throw new RequestException(ErrorCode.INTERNAL, "the call log can't be read");
        }
        try {
            total = c.getCount();
            // (the accounts' labels in the log's order, the same on every page)
            while (c.moveToNext()) {
                String a = c.getString(6);
                if (a != null && !a.isEmpty() && !accounts.contains(a)) {
                    accounts.add(a);
                }
            }
            if (offset < total && c.moveToPosition(offset)) {
                do {
                    out.add(CallRows.call(c.getLong(0), c.getString(1), c.getString(2),
                            c.isNull(3) ? 0 : c.getInt(3), c.getLong(4), c.getLong(5), c.getString(6),
                            c.isNull(7) ? 0 : c.getInt(7), c.isNull(8) ? 1 : c.getInt(8), accounts, slots));
                } while (out.size() < limit && c.moveToNext());
            }
        } finally {
            c.close();
        }
        L.i("calls.list: " + out.size() + " of " + total);
        return CallRows.page(out, offset, limit, total);
    }

    /** Subscription ids (as the call log's account ids name them) to SIM slots. */
    private Map<String, Integer> slots() {
        Map<String, Integer> m = new HashMap<>();
        // (Perms.has(context, "READ_PHONE_STATE"), spelled out where lint sees
        // it before getActiveSubscriptionInfoList - its MissingPermission;
        // the call-log query in list needs none: it catches SecurityException)
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return m;
        }
        try {
            SubscriptionManager sm = context.getSystemService(SubscriptionManager.class);
            List<SubscriptionInfo> list = sm == null ? null : sm.getActiveSubscriptionInfoList();
            if (list != null) {
                for (SubscriptionInfo i : list) {
                    m.put(Integer.toString(i.getSubscriptionId()), i.getSimSlotIndex());
                    String icc = i.getIccId();
                    if (icc != null && !icc.isEmpty()) {
                        m.put(icc, i.getSimSlotIndex());
                    }
                }
            }
        } catch (RuntimeException e) {
            // (no slots: the calls go without them)
        }
        return m;
    }
}
