// RiskersClans AUTO re-register of the clan menus (written by the mod after it rendered the clan confs and mirrored them into the clans-only folder @DIR@; nonce @NONCE@).
// Ceremony's file watcher runs a new or changed script once. loadDirectory is ADDITIVE (it never clears the GUIs other mods registered) and reads ONLY @DIR@,
// a folder that holds nothing but the clan_*.conf files (ArcPhone's and every other mod's confs are never read). Refuses to load if a foreign file is found there.
// Players see the new text the NEXT time they open a menu. Result goes to the server log: [clans-autoreload] ...
(function () {
  var out = Java.type("java.lang.System").out;
  function instanceOf(name) {
    var c = Java.type(name);
    if (c.INSTANCE !== undefined && c.INSTANCE !== null) return c.INSTANCE;
    return c.getField("INSTANCE").get(null);
  }
  try {
    var File = Java.type("java.io.File");
    var dir = new File("@DIR@");
    var files = dir.listFiles();
    var n = files === null ? 0 : files.length;
    for (var i = 0; i < n; i++) {
      var nm = "" + files[i].getName();
      if (nm.indexOf("clan_") === 0 && nm.length > 9 && nm.lastIndexOf(".conf.tmp") === nm.length - 9) continue; // interrupted atomic write, pruned by the mod
      if (!(nm.indexOf("clan_") === 0 && nm.lastIndexOf(".conf") === nm.length - 5)) {
        out.println("[clans-autoreload] FAILED: refusing to load @DIR@, foreign file " + nm);
        return;
      }
    }
    var mgr = instanceOf("aster.amo.ceremony.api.gui.config.ConfigGuiManager");
    var before = mgr.getGuiIds().size();
    mgr.loadDirectory(dir);
    var all = mgr.getGuiIds();
    var ids = @IDS@;
    var ok = 0;
    for (var j = 0; j < ids.length; j++) if (all.contains(ids[j])) ok++;
    out.println("[clans-autoreload] OK clan_guis=" + ok + "/" + ids.length + " read=" + n + " confs from @DIR@ totalGuis before=" + before + " after=" + all.size() + " (equal totals = replaced in place)");
  } catch (e) {
    out.println("[clans-autoreload] FAILED: " + e);
  }
})();
true;
