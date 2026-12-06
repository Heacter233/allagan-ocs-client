package cn.allagan.ocs;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 用户码卡片：一台 PC 一张卡，字段落在 SharedPreferences。 */
public final class OcsCard {
    public String code = "";
    public String name = "";
    public String localIp = "";
    public String host = "";
    public String ports = "";
    public long lastSeen = 0;

    private static final String PREFS = "ocs_cards";
    private static final String KEY = "cards";

    public static List<OcsCard> load(Context ctx) {
        List<OcsCard> out = new ArrayList<>();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                OcsCard c = new OcsCard();
                c.code = o.optString("code", "");
                c.name = o.optString("name", "");
                c.localIp = o.optString("localIp", "");
                c.host = o.optString("host", "");
                c.ports = o.optString("ports", "");
                c.lastSeen = o.optLong("lastSeen", 0);
                if (!c.code.isEmpty() && !c.localIp.isEmpty()) out.add(c);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void save(Context ctx, List<OcsCard> cards) {
        try {
            JSONArray arr = new JSONArray();
            for (OcsCard c : cards) {
                JSONObject o = new JSONObject();
                o.put("code", c.code);
                o.put("name", c.name);
                o.put("localIp", c.localIp);
                o.put("host", c.host);
                o.put("ports", c.ports);
                o.put("lastSeen", c.lastSeen);
                arr.put(o);
            }
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putString(KEY, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static OcsCard findByCode(Context ctx, String code) {
        for (OcsCard c : load(ctx)) {
            if (c.code.equalsIgnoreCase(code)) return c;
        }
        return null;
    }

    public static OcsCard upsert(Context ctx, OcsCard card) {
        List<OcsCard> cards = load(ctx);
        for (int i = 0; i < cards.size(); i++) {
            if (cards.get(i).code.equalsIgnoreCase(card.code)) {
                card.localIp = cards.get(i).localIp; // 已分配的回环地址保持不变
                cards.set(i, card);
                save(ctx, cards);
                return card;
            }
        }
        if (card.localIp == null || card.localIp.isEmpty()) {
            java.util.Set<String> taken = new java.util.HashSet<>();
            for (OcsCard c : cards) if (!c.code.equalsIgnoreCase(card.code) && c.localIp != null) taken.add(c.localIp);
            card.localIp = LoopbackProxy.nextLocalIp(taken);
        }
        cards.add(card);
        save(ctx, cards);
        return card;
    }

    public static void remove(Context ctx, String code) {
        List<OcsCard> cards = load(ctx);
        // removeIf 是 API 24；minSdk 21 上会 NoSuchMethodError
        java.util.Iterator<OcsCard> it = cards.iterator();
        while (it.hasNext()) {
            if (it.next().code.equalsIgnoreCase(code)) it.remove();
        }
        save(ctx, cards);
    }
}
