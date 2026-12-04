package io.github.c0decave.axross.companion;

import android.content.Context;
import android.os.Build;
import android.telephony.CellSignalStrength;
import android.telephony.CellSignalStrengthGsm;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.CellSignalStrengthWcdma;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import io.github.c0decave.axross.companion.protocol.Json;
import io.github.c0decave.axross.companion.protocol.RadioNames;
import io.github.c0decave.axross.companion.protocol.RequestException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * telephony.info (revision 5): the radio's state per active SIM - the
 * operator, the network types, roaming, the SIM's state and the signal.
 * READ_PHONE_STATE only: no location permission, so no cell identities
 * ("cells" is null and "cells_reason" says why), and never the IMSI, the
 * ICCID, the IMEI or a phone number.
 */
final class Radio {
    private Radio() {
    }

    static Map<String, Object> info(Context c) throws RequestException {
        Perms.require(c, "READ_PHONE_STATE");
        SubscriptionManager sm = c.getSystemService(SubscriptionManager.class);
        TelephonyManager base = c.getSystemService(TelephonyManager.class);
        List<Object> out = new ArrayList<>();
        if (sm != null && base != null) {
            List<SubscriptionInfo> list;
            try {
                list = sm.getActiveSubscriptionInfoList();
            } catch (SecurityException e) {
                throw RequestException.permission("READ_PHONE_STATE");
            }
            if (list != null) {
                for (SubscriptionInfo i : list) {
                    out.add(subscription(base.createForSubscriptionId(i.getSubscriptionId()), i));
                }
            }
        }
        return Json.obj("subscriptions", out, "cells", null, "cells_reason", "no_location_permission");
    }

    private static Map<String, Object> subscription(TelephonyManager tm, SubscriptionInfo i)
            throws RequestException {
        int slot = i.getSimSlotIndex();
        String dataType;
        String voiceType;
        try {
            dataType = RadioNames.networkType(tm.getDataNetworkType());
            voiceType = RadioNames.networkType(tm.getVoiceNetworkType());
        } catch (SecurityException e) {
            throw RequestException.permission("READ_PHONE_STATE");
        }
        // (getSimState(slot) since API 26, the project's minimum)
        String simState = slot >= 0 ? RadioNames.simState(tm.getSimState(slot)) : "unknown";
        String operator = tm.getNetworkOperator();
        return Json.obj(
                "sub_id", (long) i.getSubscriptionId(),
                "slot_index", (long) slot,
                "operator_name", emptyToNull(tm.getNetworkOperatorName()),
                // (MCC+MNC of the network: 5 or 6 digits, else null)
                "operator_numeric", operator != null && operator.matches("[0-9]{5,6}") ? operator : null,
                "sim_state", simState,
                "roaming", tm.isNetworkRoaming(),
                "data_network_type", dataType,
                "voice_network_type", voiceType,
                // (TelephonyDisplayInfo needs a listener: not in this revision)
                "override_network_type", null,
                "signal", signal(tm));
    }

    private static Object signal(TelephonyManager tm) {
        if (Build.VERSION.SDK_INT < 28) {
            return null;
        }
        SignalStrength s;
        try {
            s = tm.getSignalStrength();
        } catch (RuntimeException e) {
            return null;
        }
        if (s == null) {
            return null;
        }
        Object lte = null;
        Object nr = null;
        Object gsm = null;
        Object wcdma = null;
        if (Build.VERSION.SDK_INT >= 29) {
            for (CellSignalStrength x : s.getCellSignalStrengths()) {
                if (x instanceof CellSignalStrengthLte && lte == null) {
                    CellSignalStrengthLte l = (CellSignalStrengthLte) x;
                    lte = Json.obj(
                            "rsrp", RadioNames.value(l.getRsrp(), -140, -43),
                            "rsrq", RadioNames.value(l.getRsrq(), -34, 3),
                            "rssnr", RadioNames.value(l.getRssnr(), -20, 30),
                            "rssi", RadioNames.value(l.getRssi(), -113, -51));
                } else if (x instanceof CellSignalStrengthNr && nr == null) {
                    CellSignalStrengthNr n = (CellSignalStrengthNr) x;
                    nr = Json.obj(
                            "ss_rsrp", RadioNames.value(n.getSsRsrp(), -140, -44),
                            "ss_rsrq", RadioNames.value(n.getSsRsrq(), -43, 20),
                            "ss_sinr", RadioNames.value(n.getSsSinr(), -23, 40),
                            "csi_rsrp", RadioNames.value(n.getCsiRsrp(), -140, -44),
                            "csi_rsrq", RadioNames.value(n.getCsiRsrq(), -43, 20),
                            "csi_sinr", RadioNames.value(n.getCsiSinr(), -23, 23));
                } else if (x instanceof CellSignalStrengthGsm && gsm == null) {
                    CellSignalStrengthGsm g = (CellSignalStrengthGsm) x;
                    int rssi = Build.VERSION.SDK_INT >= 30 ? g.getRssi() : g.getDbm();
                    gsm = Json.obj("rssi", RadioNames.value(rssi, -113, -51));
                } else if (x instanceof CellSignalStrengthWcdma && wcdma == null) {
                    CellSignalStrengthWcdma w = (CellSignalStrengthWcdma) x;
                    int ecno = Build.VERSION.SDK_INT >= 30 ? w.getEcNo() : RadioNames.UNAVAILABLE;
                    wcdma = Json.obj(
                            "rscp", RadioNames.value(w.getDbm(), -120, -24),
                            "ecno", RadioNames.value(ecno, -24, 1));
                }
            }
        }
        return Json.obj("level", (long) s.getLevel(), "lte", lte, "nr", nr, "gsm", gsm, "wcdma", wcdma);
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
