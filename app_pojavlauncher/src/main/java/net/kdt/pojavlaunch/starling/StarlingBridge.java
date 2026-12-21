package net.kdt.pojavlaunch.starling;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import net.kdt.pojavlaunch.value.MinecraftAccount;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Starts the Starling (Rust) engine that is built into Duotone, playing as the account selected in
 * Duotone. The account is handed over as a small JSON file in the app's private files folder;
 * Starling's own code (see StarlingActivity and starling-account) reads it from there.
 * Starling classes are looked up by name, so Duotone still compiles when Starling is not embedded.
 */
public final class StarlingBridge {
    private static final String STARLING_LAUNCHER = "io.github.juanluci.starling.LauncherActivity";
    private static final String SESSION_FILE = "duotone-session.json";

    private StarlingBridge() { }

    public static boolean isEmbedded() {
        try {
            Class.forName(STARLING_LAUNCHER);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** Writes the account's session where Starling's native code looks for it (owner-only file). */
    public static void writeSession(Context context, MinecraftAccount account) throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", account.username);
        json.put("uuid", account.profileId);
        json.put("access_token", account.accessToken);
        json.put("expires_at", account.expiresAt / 1000L);
        File file = new File(context.getFilesDir(), SESSION_FILE);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(json.toString().getBytes("UTF-8"));
        }
        file.setReadable(false, false);
        file.setReadable(true, true);
        file.setWritable(false, false);
        file.setWritable(true, true);
    }

    public static void deleteSession(Context context) {
        new File(context.getFilesDir(), SESSION_FILE).delete();
    }

    /** @return false if the session could not be written or Starling could not be started */
    public static boolean launch(Activity activity, MinecraftAccount account) {
        try {
            writeSession(activity, account);
            Intent intent = new Intent();
            intent.setClassName(activity, STARLING_LAUNCHER);
            activity.startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
