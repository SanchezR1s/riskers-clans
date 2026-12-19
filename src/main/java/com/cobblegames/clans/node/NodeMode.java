package com.cobblegames.clans.node;

/**
 * Per-node behaviour (design 3.1). One jar everywhere; config.json nodeMode picks the row.
 * FULL: Survival and Survival 2. DISPLAY_MENU: Minigames (tag, /clan read-only menus, ranking). DISPLAY: Lobby and Build (tag, info/top/ayuda).
 * Display nodes never load or touch Cobblemon, Impactor or Courier classes.
 */
public enum NodeMode {
    //          commands writes economy missions workers
    FULL(        true,   true,  true,    true,    true),
    DISPLAY_MENU(true,   false, false,   false,   false),
    DISPLAY(     true,   false, false,   false,   false);

    public final boolean registersCommands;
    /** May this node run membership/tag/bank writes? Display nodes answer "Solo disponible en Survival / Survival 2". */
    public final boolean allowsWrites;
    /** Deposit and create-clan (Impactor). Also needs config economy.enabled. */
    public final boolean allowsEconomy;
    /** Cobblemon hooks counting mission points. Also needs config missions.enabled. */
    public final boolean countsMissions;
    /** Weekly job lease, prize worker, tier worker, tax. */
    public final boolean runsWorkers;

    NodeMode(boolean registersCommands, boolean allowsWrites, boolean allowsEconomy, boolean countsMissions, boolean runsWorkers) {
        this.registersCommands = registersCommands;
        this.allowsWrites = allowsWrites;
        this.allowsEconomy = allowsEconomy;
        this.countsMissions = countsMissions;
        this.runsWorkers = runsWorkers;
    }
}
