package com.custom.game120hz;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.regex.Pattern;

/**
 * Android's own refresh-rate settings, written through Shizuku while a selected game is in front.
 * The phone's values are stored before the first write and put back afterwards.
 */
final class SettingsBackend extends FollowBackend {
    interface Runner { Shell.Result run(Context c, String cmd); }

    static Runner shell = Shell::execSync;
    private static final Pattern VALUE = Pattern.compile("null|-?[0-9.]+(E[0-9]+)?|Infinity");
    private static final Pattern PKG = Pattern.compile("[A-Za-z0-9_.]+");
    private static final String K_SAVED = "saved_", K_GAME = "game_mode_pkg";
    private final boolean samsung;
    private final String[][] keys;

    SettingsBackend(String id, String label, boolean samsung) {
        super(id, label);
        this.samsung = samsung;
        String[] peak = {"system", "peak_refresh_rate"}, min = {"system", "min_refresh_rate"};
        keys = samsung ? new String[][]{peak, min, {"secure", "refresh_rate_mode"}} : new String[][]{peak, min};
    }

    @Override int need(Context c) { return Shell.ready(c) ? super.need(c) : NEED_SHIZUKU; }

    @Override String pin(Context c, String pkg, int hz) {
        String err = save(c);
        if (err != null) return err;
        StringBuilder cmd = new StringBuilder();
        // Standard (0) hides the high modes on One UI; Adaptive (1) is offered on every phone that has them
        if (samsung && hz > 60 && "0".equals(sp(c).getString(K_SAVED + "refresh_rate_mode", ""))) {
            cmd.append("settings put secure refresh_rate_mode 1 && ");
        }
        cmd.append("settings put system min_refresh_rate 0.0 && settings put system peak_refresh_rate ").append(hz)
            .append(".0 && settings put system min_refresh_rate ").append(hz).append(".0");
        Shell.Result r = shell.run(c, cmd.toString());
        if (!r.ok()) return "settings: " + r.out.trim();
        // Android 15 and later hold games at 60 FPS unless a game mode says otherwise
        if (!samsung && Build.VERSION.SDK_INT >= 35 && !pkg.equals(c.getPackageName()) && PKG.matcher(pkg).matches()
            && FpsApplier.isGame(c, pkg)) {
            endGameMode(c, pkg);
            sp(c).edit().putString(K_GAME, pkg).commit();
            shell.run(c, "cmd game set --fps " + hz + " " + pkg);   // a bonus: not every ROM has it
        }
        return null;
    }

    /** Stores the phone's own values once. Nothing is written when they can't be read. */
    private String save(Context c) {
        if (dirty(c)) return null;
        StringBuilder cmd = new StringBuilder();
        for (String[] k : keys) cmd.append(cmd.length() > 0 ? " && " : "").append("settings get ").append(k[0]).append(' ').append(k[1]);
        Shell.Result r = shell.run(c, cmd.toString());
        String[] v = r.out.trim().split("\\s+");
        if (!r.ok() || v.length != keys.length) return "could not read the current settings";
        SharedPreferences.Editor e = sp(c).edit();
        for (int i = 0; i < v.length; i++) {
            if (!VALUE.matcher(v[i]).matches()) return "unexpected setting: " + v[i];
            e.putString(K_SAVED + keys[i][1], v[i]);
        }
        return e.commit() ? null : "could not store the current settings";
    }

    @Override boolean unpin(Context c) {
        if (!dirty(c)) return true;
        endGameMode(c, "");
        StringBuilder cmd = new StringBuilder("settings put system min_refresh_rate 0.0");
        for (String[] k : keys) {
            String v = sp(c).getString(K_SAVED + k[1], "null");
            cmd.append(" && settings ").append(v.equals("null") ? "delete " : "put ").append(k[0]).append(' ').append(k[1]);
            if (!v.equals("null")) cmd.append(' ').append(v);
        }
        if (!shell.run(c, cmd.toString()).ok()) return false;
        SharedPreferences.Editor e = sp(c).edit();
        for (String[] k : keys) e.remove(K_SAVED + k[1]);
        return e.commit();
    }

    private void endGameMode(Context c, String except) {
        String was = sp(c).getString(K_GAME, "");
        if (was.isEmpty() || was.equals(except)) return;
        shell.run(c, "cmd game set --fps 0 " + was + "; cmd game mode standard " + was);
        sp(c).edit().remove(K_GAME).commit();
    }

    @Override boolean dirty(Context c) { return sp(c).contains(K_SAVED + "peak_refresh_rate"); }
}
