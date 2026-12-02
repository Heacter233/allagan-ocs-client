package cn.allagan.ocs;

import android.content.Context;
import android.content.SharedPreferences;

/** 端点与公钥的取值优先级：设置 > 构筑者预制（BuildConfig）> 无。 */
public final class Config {

    private Config() {}

    public static String userEndpoint(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("ocs", Context.MODE_PRIVATE);
        String value = prefs.getString("endpoint", "");
        return value == null ? "" : value.trim();
    }

    public static String resolveEndpoint(Context ctx) {
        String user = userEndpoint(ctx);
        if (!user.isEmpty()) return user;
        String built = com.limelight.BuildConfig.OCS_ENDPOINT;
        return (built == null || built.trim().isEmpty()) ? null : built.trim();
    }

    public static String publicKey() {
        return com.limelight.BuildConfig.OCS_PUBKEY == null ? "" : com.limelight.BuildConfig.OCS_PUBKEY.trim();
    }

    /** 给用户看的一句话：这个地址是哪来的。 */
    public static String describe(Context ctx) {
        String user = userEndpoint(ctx);
        if (!user.isEmpty()) return user;
        String built = resolveEndpoint(ctx);
        return built == null ? "未配置" : "构筑者已预制链接";
    }
}

